/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** One device-local 2D image, its dedicated memory and its full views. Passes own all layout transitions. */
final class VulkanImage implements AutoCloseable {
    private final VkDevice device;
    private long handle, view, alternateView;
    private VulkanDevice.Allocation memory;

    VulkanImage(VulkanDevice gpu, int width, int height, int format, int usage, int aspect) {
        this(gpu, width, height, format, usage, aspect, VK_FORMAT_UNDEFINED);
    }

    VulkanImage(VulkanDevice gpu, int width, int height, int format, int usage, int aspect, int alternateFormat) {
        this(gpu, width, height, format, usage, aspect, VK_IMAGE_VIEW_TYPE_2D, 1, 1, alternateFormat);
    }

    static VulkanImage materialArray(VulkanDevice gpu, int width, int height, int levels, int layers, int format) {
        // A sampler2DArray needs an array view even when only one layer was uploaded.
        return new VulkanImage(gpu, width, height, format, VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
              VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_VIEW_TYPE_2D_ARRAY, levels, layers, VK_FORMAT_UNDEFINED);
    }

    static VulkanImage sprite(VulkanDevice gpu, int width, int height, int levels, int format) {
        int usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (levels > 1) { usage |= VK_IMAGE_USAGE_TRANSFER_SRC_BIT; }
        return new VulkanImage(gpu, width, height, format, usage, VK_IMAGE_ASPECT_COLOR_BIT,
              VK_IMAGE_VIEW_TYPE_2D, levels, 1, VK_FORMAT_UNDEFINED);
    }

    private VulkanImage(VulkanDevice gpu, int width, int height, int format, int usage, int aspect,
          int viewType, int levels, int layers, int alternateFormat) {
        device = gpu.handle();
        if (width < 1 || height < 1 || layers < 1 || levels < 1
              || levels > Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(width, height))) {
            throw new IllegalArgumentException("Invalid image dimensions or mip count");
        }
        try (var stack = MemoryStack.stackPush()) {
            int flags = alternateFormat == VK_FORMAT_UNDEFINED ? 0 : VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT;
            var limits = VkImageFormatProperties.malloc(stack);
            check(vkGetPhysicalDeviceImageFormatProperties(gpu.physical(), format, VK_IMAGE_TYPE_2D,
                  VK_IMAGE_TILING_OPTIMAL, usage, flags, limits), "Check Vulkan image format " + format);
            if (width > limits.maxExtent().width() || height > limits.maxExtent().height()
                  || levels > limits.maxMipLevels() || layers > limits.maxArrayLayers()) {
                throw new IllegalArgumentException("Image exceeds device limits for format " + format
                      + " (" + width + "x" + height + ", " + layers + " layers, " + levels + " mips)");
            }
            var info = VkImageCreateInfo.calloc(stack).sType$Default().imageType(VK_IMAGE_TYPE_2D)
                  .flags(flags).format(format).mipLevels(levels).arrayLayers(layers).samples(VK_SAMPLE_COUNT_1_BIT)
                  .tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().set(width, height, 1);
            var result = stack.mallocLong(1);
            check(vkCreateImage(device, info, null, result), "Create image");
            handle = result.get(0);

            var requirements = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, handle, requirements);
            var allocation = VkMemoryAllocateInfo.calloc(stack).sType$Default().allocationSize(requirements.size())
                  .memoryTypeIndex(gpu.memoryType(requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT))
                  .pNext(VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().image(handle));
            memory = gpu.new Allocation(allocation, true, stack);
            check(vkBindImageMemory(device, handle, memory.handle(), 0), "Bind image");

            var viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default().image(handle).format(format)
                  .viewType(viewType);
            viewInfo.subresourceRange().aspectMask(aspect).levelCount(levels).layerCount(layers);
            check(vkCreateImageView(device, viewInfo, null, result), "Create image view");
            view = result.get(0);
            if (alternateFormat != VK_FORMAT_UNDEFINED) {
                check(vkCreateImageView(device, viewInfo.format(alternateFormat), null, result),
                      "Create alternate view");
                alternateView = result.get(0);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long handle() { return handle; }
    long view() { return view; }
    long alternateView() { return alternateView; }

    @Override
    public void close() {
        if (handle == 0) { return; }
        if (alternateView != 0) { vkDestroyImageView(device, alternateView, null); }
        vkDestroyImageView(device, view, null);
        vkDestroyImage(device, handle, null);
        if (memory != null) { memory.close(); }
        alternateView = view = handle = 0;
    }
}
