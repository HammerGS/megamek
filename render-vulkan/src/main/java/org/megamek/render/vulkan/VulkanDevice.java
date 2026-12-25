/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.AMDDeviceCoherentMemory.VK_MEMORY_PROPERTY_DEVICE_COHERENT_BIT_AMD;
import static org.lwjgl.vulkan.EXTSurfaceMaintenance1.VK_EXT_SURFACE_MAINTENANCE_1_EXTENSION_NAME;
import static org.lwjgl.vulkan.EXTSwapchainMaintenance1.VK_EXT_SWAPCHAIN_MAINTENANCE_1_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRGetSurfaceCapabilities2.VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRPortabilityEnumeration.*;
import static org.lwjgl.vulkan.KHRPortabilitySubset.VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK11.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.ToLongFunction;

import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

/**
 * A headless or surface-backed device. A surface requires the same queue for graphics, compute and present.
 * One owner. Offscreen workers share the synchronized queue and retire before device shutdown.
 * Use -Dorg.lwjgl.system.stackSize=256 at launch for LWJGL 3.3.3's internal driver-extension enumeration.
 */
public final class VulkanDevice implements AutoCloseable {
    private VkInstance instance;
    private long surface;
    private ToLongFunction<VkInstance> surfaceFactory;
    private boolean surfaceMaintenance, presentFences;
    private VkPhysicalDevice physical;
    private VkDevice device;
    private VkQueue queue;
    private int family;
    private long alignment, uniformAlignment;
    private String name;
    private int vendorId, apiVersion, driverVersion;
    private boolean portability;
    private boolean indirectFirstInstance, independentBlend, bc4;
    private int indirectLimit, maxImageArrayLayers;
    private float maxAnisotropy;
    private int[] memoryTypes;
    private int allocations;
    private long imageBytes, bufferBytes, localBytes, peakBytes;

    private VulkanDevice() { }

    /** Select a device by name substring. With no preference, choose a discrete device when available. */
    public static VulkanDevice open(String preference) {
        return open(preference, new String[0], null, null);
    }

    /** The host supplies required native WSI extensions and creates a surface on the window thread.
     * The callback may run again on surface loss. Keep the native window alive until this device is closed. */
    public static VulkanDevice open(String preference, String[] instanceExtensions,
          ToLongFunction<VkInstance> createSurface, IntPredicate preferredVendor) {
        var result = new VulkanDevice();
        try {
            result.createInstance(instanceExtensions, createSurface != null);
            if (createSurface != null) {
                result.surfaceFactory = createSurface;
                result.recreateSurface();
            }
            result.select(preference.toLowerCase(Locale.ROOT), preferredVendor);
            result.createDevice();
            return result;
        } catch (RuntimeException | Error failure) {
            result.close();
            throw failure;
        }
    }

    public VkDevice handle() { return device; }
    public VkPhysicalDevice physical() { return physical; }
    public boolean indirectFirstInstance() { return indirectFirstInstance; }
    public boolean independentBlend() { return independentBlend; }

    /** First optimal-tiling image format with every required operation on this driver. */
    int imageFormat(MemoryStack stack, int required, int... choices) {
        var properties = VkFormatProperties.malloc(stack);
        for (int format : choices) {
            vkGetPhysicalDeviceFormatProperties(physical, format, properties);
            if ((properties.optimalTilingFeatures() & required) == required) { return format; }
        }
        throw new IllegalStateException("Missing image format for features " + required);
    }

    public boolean bc4() { return bc4; }
    public int indirectLimit() { return indirectLimit; }
    public float maxAnisotropy() { return maxAnisotropy; }
    public int maxImageArrayLayers() { return maxImageArrayLayers; }
    public VkQueue queue() { return queue; }
    public int family() { return family; }
    public long storageAlignment() { return alignment; }
    public int uniformAlignment() { return (int) uniformAlignment; }
    public String name() { return name; }
    public int vendorId() { return vendorId; }
    /** Vendor-specific packed version, as reported by the driver. */
    public long driverVersion() { return Integer.toUnsignedLong(driverVersion); }
    public boolean portability() { return portability; }

    /** The selected physical device's supported Vulkan API version, which may exceed the instance target. */
    public String apiVersion() {
        return VK_API_VERSION_MAJOR(apiVersion) + "." + VK_API_VERSION_MINOR(apiVersion)
              + "." + VK_API_VERSION_PATCH(apiVersion);
    }

    long surface() { return surface; }
    boolean presentFences() { return presentFences; }

    /** Called on the window thread, only after the old swapchain was released. */
    void recreateSurface() {
        destroySurface();
        surface = surfaceFactory.applyAsLong(instance);
        if (surface == 0) { throw new IllegalStateException("No Vulkan surface"); }
        if (physical != null && !canPresent(physical, family)) {
            throw new IllegalStateException("Replacement surface requires a different presentation queue");
        }
    }

    private void destroySurface() {
        if (surface != 0) {
            vkDestroySurfaceKHR(instance, surface, null);
            surface = 0;
        }
    }

    private void createInstance(String[] required, boolean windowed) {
        try (var stack = MemoryStack.stackPush()) {
            int version = VK.getInstanceVersionSupported();
            if (version < VK_API_VERSION_1_1) { throw new IllegalStateException("Vulkan 1.1 or newer is required"); }
            var app = VkApplicationInfo.calloc(stack).sType$Default()
                  .pApplicationName(stack.UTF8("Board renderer")).apiVersion(VK_API_VERSION_1_1);
            var info = VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app);
            // A loader can hide portability devices (including MoltenVK) without both the extension and flag.
            var available = extensions(null);
            var names = new HashSet<>(List.of(required));
            if (available.contains(VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME)) {
                names.add(VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME);
                info.flags(VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR);
            }
            if (windowed) {
                names.add(VK_KHR_SURFACE_EXTENSION_NAME);
                surfaceMaintenance = available.contains(VK_EXT_SURFACE_MAINTENANCE_1_EXTENSION_NAME)
                      && available.contains(VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION_NAME);
                if (surfaceMaintenance) {
                    names.add(VK_EXT_SURFACE_MAINTENANCE_1_EXTENSION_NAME);
                    names.add(VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION_NAME);
                }
            }
            if (!names.isEmpty()) {
                var strings = stack.mallocPointer(names.size());
                for (String name : names) {
                    if (!available.contains(name)) { throw new IllegalStateException("Missing " + name); }
                    strings.put(stack.UTF8(name));
                }
                info.ppEnabledExtensionNames(strings.flip());
            }
            var pointer = stack.mallocPointer(1);
            check(vkCreateInstance(info, null, pointer), "vkCreateInstance");
            try {
                instance = new VkInstance(pointer.get(0), info);
            } catch (RuntimeException | Error failure) {
                destroyUnwrapped(stack, pointer.get(0), pointer.get(0), "vkDestroyInstance");
                throw failure;
            }
        }
    }

    // LWJGL can fail enumerating capabilities after a successful native create, e.g. on a small thread stack.
    // Its normal destroy wrappers require a fully constructed Java object, unavailable in this failure path.
    private static void destroyUnwrapped(MemoryStack stack, long instance, long handle, String command) {
        long destroy = nvkGetInstanceProcAddr(instance, MemoryUtil.memAddress(stack.ASCII(command)));
        if (destroy != 0) { JNI.callPPV(handle, 0, destroy); }
    }

    private static Set<String> extensions(VkPhysicalDevice gpu) {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            check(gpu == null ? vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, null)
                  : vkEnumerateDeviceExtensionProperties(gpu, (ByteBuffer) null, count, null), "Count extensions");
            // The list of device extensions can exceed the entire LWJGL thread stack.
            try (var available = VkExtensionProperties.malloc(count.get(0))) {
                check(gpu == null ? vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, available)
                      : vkEnumerateDeviceExtensionProperties(gpu, (ByteBuffer) null, count, available), "Read extensions");
                var names = new HashSet<String>();
                for (int i = 0; i < count.get(0); i++) { names.add(available.get(i).extensionNameString()); }
                return names;
            }
        }
    }

    /** A host's adapter preference only applies to physical GPUs. Software remains a last resort. */
    static int rank(int type, int vendor, IntPredicate preferredVendor) {
        return switch (type) {
            case VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU -> {
                if (preferredVendor != null && preferredVendor.test(vendor)) { yield 5; }
                yield type == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU ? 4 : 3;
            }
            case VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU -> 2;
            case VK_PHYSICAL_DEVICE_TYPE_CPU -> 0;
            default -> 1;
        };
    }

    /** Vulkan reports its limits as unsigned: a driver without one gives 0xFFFFFFFF, which Java reads as -1. */
    static boolean supportsStorageBuffers(int limit) {
        return Integer.compareUnsigned(limit, VulkanInstancePass.STORAGE_COUNT) >= 0;
    }

    private void select(String preference, IntPredicate preferredVendor) {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            check(vkEnumeratePhysicalDevices(instance, count, null), "Count devices");
            if (count.get(0) == 0) { throw new IllegalStateException("No Vulkan devices"); }
            var devices = stack.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(instance, count, devices), "Read devices");
            var properties = VkPhysicalDeviceProperties.malloc(stack);
            int best = -1;
            for (int i = 0; i < count.get(0); i++) {
                var candidate = new VkPhysicalDevice(devices.get(i), instance);
                vkGetPhysicalDeviceProperties(candidate, properties);
                int rank = rank(properties.deviceType(), properties.vendorID(), preferredVendor);
                if (rank <= best) { continue; }
                var limits = properties.limits();
                if (!properties.deviceNameString().toLowerCase(Locale.ROOT).contains(preference)
                      || properties.apiVersion() < VK_API_VERSION_1_1
                      || !supportsStorageBuffers(limits.maxPerStageDescriptorStorageBuffers())
                      || !supportsStorageBuffers(limits.maxDescriptorSetStorageBuffers())) { continue; }
                int index = queueIndex(candidate);
                if (index < 0) { continue; }
                var supported = extensions(candidate);
                if (surface != 0 && (!supported.contains(VK_KHR_SWAPCHAIN_EXTENSION_NAME)
                      || !VulkanSwapchain.supported(candidate, surface))) { continue; }
                best = rank;
                portability = supported.contains(VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME);
                presentFences = surfaceMaintenance && supported.contains(VK_EXT_SWAPCHAIN_MAINTENANCE_1_EXTENSION_NAME);
                physical = candidate;
                name = properties.deviceNameString();
                vendorId = properties.vendorID();
                apiVersion = properties.apiVersion();
                driverVersion = properties.driverVersion();
                family = index;
                alignment = limits.minStorageBufferOffsetAlignment();
                uniformAlignment = limits.minUniformBufferOffsetAlignment();
                maxAnisotropy = limits.maxSamplerAnisotropy();
                maxImageArrayLayers = limits.maxImageArrayLayers();
                indirectLimit = (int) Math.min(Integer.MAX_VALUE, Integer.toUnsignedLong(limits.maxDrawIndirectCount()));
                if (best == (preferredVendor == null ? 4 : 5)) { break; }
            }
            if (physical == null) {
                throw new IllegalStateException("No compatible Vulkan device matching '" + preference
                      + "' with six storage buffers and a graphics/compute queue"
                      + (surface == 0 ? "" : " supporting present and swapchain blits"));
            }
        }
    }

    private int queueIndex(VkPhysicalDevice gpu) {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(gpu, count, null);
            var queues = VkQueueFamilyProperties.malloc(count.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(gpu, count, queues);
            int required = VK_QUEUE_COMPUTE_BIT | VK_QUEUE_GRAPHICS_BIT;
            for (int i = 0; i < count.get(0); i++) {
                if ((queues.get(i).queueFlags() & required) == required && canPresent(gpu, i)) { return i; }
            }
            return -1;
        }
    }

    private boolean canPresent(VkPhysicalDevice gpu, int index) {
        if (surface == 0) { return true; }
        try (var stack = MemoryStack.stackPush()) {
            var supported = stack.mallocInt(1);
            check(vkGetPhysicalDeviceSurfaceSupportKHR(gpu, index, surface, supported), "Check presentation support");
            return supported.get(0) == VK_TRUE;
        }
    }

    private boolean supportsBc4(MemoryStack stack) {
        var format = VkFormatProperties.malloc(stack);
        vkGetPhysicalDeviceFormatProperties(physical, VK_FORMAT_BC4_UNORM_BLOCK, format);
        int required = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT
              | VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
        return (format.optimalTilingFeatures() & required) == required;
    }

    private void createDevice() {
        try (var stack = MemoryStack.stackPush()) {
            var queues = VkDeviceQueueCreateInfo.calloc(1, stack).sType$Default()
                  .queueFamilyIndex(family).pQueuePriorities(stack.floats(1f));
            var memory = VkPhysicalDeviceMemoryProperties.malloc(stack);
            vkGetPhysicalDeviceMemoryProperties(physical, memory);
            memoryTypes = new int[memory.memoryTypeCount()];
            for (int i = 0; i < memoryTypes.length; i++) { memoryTypes[i] = memory.memoryTypes(i).propertyFlags(); }
            var available = VkPhysicalDeviceFeatures.malloc(stack);
            vkGetPhysicalDeviceFeatures(physical, available);
            indirectFirstInstance = available.drawIndirectFirstInstance();
            independentBlend = available.independentBlend();
            bc4 = available.textureCompressionBC() && !Boolean.getBoolean("org.megamek.render.vulkan.disableBC4")
                  && supportsBc4(stack);
            if (!available.samplerAnisotropy()) { maxAnisotropy = 1; }
            boolean multi = available.multiDrawIndirect();
            if (!multi) { indirectLimit = 1; }
            var enabled = VkPhysicalDeviceFeatures.calloc(stack).drawIndirectFirstInstance(indirectFirstInstance)
                  .multiDrawIndirect(multi).independentBlend(independentBlend).textureCompressionBC(bc4)
                  .samplerAnisotropy(maxAnisotropy > 1);
            var info = VkDeviceCreateInfo.calloc(stack).sType$Default().pQueueCreateInfos(queues)
                  .pEnabledFeatures(enabled);
            var names = stack.mallocPointer(3);
            if (portability) { names.put(stack.UTF8(VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME)); }
            if (surface != 0) { names.put(stack.UTF8(VK_KHR_SWAPCHAIN_EXTENSION_NAME)); }
            if (presentFences) {
                var maintenance = VkPhysicalDeviceSwapchainMaintenance1FeaturesEXT.calloc(stack).sType$Default();
                vkGetPhysicalDeviceFeatures2(physical, VkPhysicalDeviceFeatures2.calloc(stack).sType$Default()
                      .pNext(maintenance));
                presentFences = maintenance.swapchainMaintenance1();
                if (presentFences) {
                    names.put(stack.UTF8(VK_EXT_SWAPCHAIN_MAINTENANCE_1_EXTENSION_NAME));
                    info.pNext(maintenance);
                }
            }
            if (names.position() > 0) { info.ppEnabledExtensionNames(names.flip()); }
            var pointer = stack.mallocPointer(1);
            check(vkCreateDevice(physical, info, null, pointer), "vkCreateDevice");
            try {
                device = new VkDevice(pointer.get(0), physical, info);
            } catch (RuntimeException | Error failure) {
                destroyUnwrapped(stack, instance.address(), pointer.get(0), "vkDestroyDevice");
                throw failure;
            }
            vkGetDeviceQueue(device, family, 0, pointer);
            queue = new VkQueue(pointer.get(0), device);
        }
    }

    /** Read build-time SPIR-V from the owning library, including when its packages are sealed. */
    public static ByteBuffer readShader(Class<?> owner, String name) throws IOException {
        String path = "spv/" + name + ".spv";
        try (var source = owner.getResourceAsStream(path)) {
            if (source == null) { throw new IOException("Missing Vulkan shader " + path); }
            byte[] bytes = source.readAllBytes();
            var code = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder()).put(bytes).flip();
            if (bytes.length < 5 * Integer.BYTES || bytes.length % Integer.BYTES != 0 || code.getInt(0) != 0x07230203) {
                throw new IOException("Invalid SPIR-V header in " + path);
            }
            return code;
        }
    }

    /** The caller owns the pipeline. The shader module lives only for the duration of creation. */
    public static long computePipeline(VkDevice device, long cache, long layout, ByteBuffer code) {
        long module = shaderModule(device, code);
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var stage = VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
                  .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
            check(vkCreateComputePipelines(device, cache, VkComputePipelineCreateInfo.calloc(1, stack)
                  .sType$Default().stage(stage).layout(layout), null, result), "Create compute pipeline");
            return result.get(0);
        } finally {
            vkDestroyShaderModule(device, module, null);
        }
    }

    /** Only during pipeline creation. The caller releases the module after the pipeline has been created. */
    static long shaderModule(VkDevice device, ByteBuffer code) {
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default()
                  .pCode(code), null, result), "Create shader module");
            return result.get(0);
        }
    }

    /**
     * Explicit device allocations only. Local bytes overlap the image and buffer totals and can be shared RAM.
     * Excludes swapchain images, driver caches and Java-owned direct buffers.
     */
    public record MemoryUsage(int count, long imageBytes, long bufferBytes, long localBytes) {
        public long bytes() { return imageBytes + bufferBytes; }
    }

    public synchronized MemoryUsage memoryUsage() { return new MemoryUsage(allocations, imageBytes, bufferBytes, localBytes); }
    public synchronized long peakAllocationBytes() { return peakBytes; }

    /** Workers can allocate or retire the last reference concurrently with presentation. */
    private synchronized void account(int count, long bytes, boolean image, boolean local) {
        allocations += count;
        if (image) { imageBytes += bytes; } else { bufferBytes += bytes; }
        if (local) { localBytes += bytes; }
        peakBytes = Math.max(peakBytes, imageBytes + bufferBytes);
    }

    /** Account for the driver's required size, including alignment and padding. */
    final class Allocation implements AutoCloseable {
        private final long bytes;
        private final boolean image, local;
        private long handle;

        Allocation(VkMemoryAllocateInfo info, boolean image, MemoryStack stack) {
            this.image = image;
            bytes = info.allocationSize();
            local = (memoryTypes[info.memoryTypeIndex()] & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) != 0;
            var result = stack.mallocLong(1);
            check(vkAllocateMemory(device, info, null, result), image ? "Allocate image" : "Allocate buffer");
            handle = result.get(0);
            account(1, bytes, image, local);
        }

        long handle() { return handle; }
        long bytes() { return bytes; }

        @Override
        public void close() {
            if (handle == 0) { return; }
            vkFreeMemory(device, handle, null);
            handle = 0;
            account(-1, -bytes, image, local);
        }
    }

    /** Select only types allowed by the resource's memory requirements. */
    public int memoryType(int allowed, int flags) {
        return memoryType(allowed, flags, 0);
    }

    int memoryType(int allowed, int flags, int preferred) {
        return chooseMemoryType(memoryTypes, allowed, flags, preferred);
    }

    static int chooseMemoryType(int[] types, int allowed, int flags, int preferred) {
        int fallback = -1;
        for (int i = 0; i < types.length; i++) {
            int type = types[i];
            if ((allowed & (1 << i)) == 0 || (type & flags) != flags) { continue; }
            // The device does not enable the optional deviceCoherentMemory feature.
            if ((type & VK_MEMORY_PROPERTY_DEVICE_COHERENT_BIT_AMD) != 0) { continue; }
            if ((type & preferred) == preferred) { return i; }
            if (fallback < 0) { fallback = i; }
        }
        if (fallback >= 0) { return fallback; }
        throw new IllegalStateException("No compatible Vulkan memory type for flags " + flags);
    }

    public static void check(int status, String operation) {
        if (status == VK_ERROR_OUT_OF_DEVICE_MEMORY || status == VK_ERROR_OUT_OF_HOST_MEMORY) {
            throw new MemoryFull(operation, status);
        }
        if (status == VK_ERROR_SURFACE_LOST_KHR) { throw new SurfaceLost(operation); }
        if (status == VK_ERROR_INCOMPATIBLE_DRIVER) {
            throw new IllegalStateException("No compatible Vulkan driver was found (" + operation
                  + " returned VK_ERROR_INCOMPATIBLE_DRIVER, VkResult " + status + ")");
        }
        if (status != VK_SUCCESS) { throw new IllegalStateException(operation + " returned VkResult " + status); }
    }

    static final class MemoryFull extends IllegalStateException {
        MemoryFull(String operation, int status) { super(operation + " returned VkResult " + status); }
    }

    static final class SurfaceLost extends IllegalStateException {
        SurfaceLost(String operation) { super(operation + " returned VK_ERROR_SURFACE_LOST_KHR"); }
    }

    @Override
    public void close() {
        if (device != null) {
            vkDestroyDevice(device, null);
            device = null;
        }
        destroySurface();
        surfaceFactory = null;
        if (instance != null) {
            vkDestroyInstance(instance, null);
            instance = null;
        }
    }
}
