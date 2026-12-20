/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

/** One allocation for many aligned slices. Only upload and readback arenas are mapped. */
public final class VulkanBuffer implements AutoCloseable {
    private final VkDevice device;
    private final int size;
    private long handle;
    private VulkanDevice.Allocation memory;
    private ByteBuffer mapped;

    public VulkanBuffer(VulkanDevice gpu, int bytes, int usage, boolean host) {
        if (bytes <= 0) { throw new IllegalArgumentException("Empty Vulkan buffer"); }
        device = gpu.handle();
        size = bytes;
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var info = VkBufferCreateInfo.calloc(stack).sType$Default().size(bytes).usage(usage);
            check(vkCreateBuffer(device, info, null, result), "Create buffer");
            handle = result.get(0);
            var requirements = VkMemoryRequirements.malloc(stack);
            vkGetBufferMemoryRequirements(device, handle, requirements);
            int flags = host ? VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
                  : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
            // CPU readback scans whole images. Keep write-only upload buffers on the driver's default type.
            boolean readback = host && (usage & VK_BUFFER_USAGE_TRANSFER_DST_BIT) != 0;
            int preferred = readback ? VK_MEMORY_PROPERTY_HOST_CACHED_BIT : 0;
            var allocation = VkMemoryAllocateInfo.calloc(stack).sType$Default().allocationSize(requirements.size())
                  .memoryTypeIndex(gpu.memoryType(requirements.memoryTypeBits(), flags, preferred));
            memory = gpu.new Allocation(allocation, false, stack);
            check(vkBindBufferMemory(device, handle, memory.handle(), 0), "Bind buffer");
            if (host) {
                var address = stack.mallocPointer(1);
                check(vkMapMemory(device, memory.handle(), 0, bytes, 0, address), "Map buffer");
                mapped = MemoryUtil.memByteBuffer(address.get(0), bytes);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Reuse a mapped buffer only once the command slot's fence has retired its previous read. */
    public static VulkanBuffer fit(VulkanDevice gpu, VulkanBuffer buffer, int bytes, int usage) {
        return fit(gpu, buffer, bytes, usage, 0);
    }

    /** Keep a fixed prefix at its actual size. Only the changing tail benefits from geometric growth. */
    static VulkanBuffer fit(VulkanDevice gpu, VulkanBuffer buffer, int bytes, int usage, int fixedBytes) {
        if (buffer != null && buffer.size() >= bytes) { return buffer; }
        if (buffer != null) { buffer.close(); }
        return new VulkanBuffer(gpu, capacity(bytes, fixedBytes), usage, true);
    }

    static int capacity(int bytes, int fixedBytes) {
        int tail = bytes - fixedBytes;
        if (tail > (1 << 30)) { return bytes; }
        int capacity = Integer.highestOneBit(Math.max(4, tail) - 1) * 2;
        return capacity > Integer.MAX_VALUE - fixedBytes ? bytes : fixedBytes + capacity;
    }

    /** One retained vertex stream per command slot. Camera changes only update push constants. */
    static final class Vertices implements AutoCloseable {
        private VulkanBuffer buffer;
        private long version = -1;

        long update(VulkanDevice gpu, ByteBuffer source, long revision) {
            if (version != revision) {
                int bytes = source.position();
                buffer = fit(gpu, buffer, bytes, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
                buffer.mapped().put(0, source, 0, bytes);
                version = revision;
            }
            return buffer.handle();
        }

        @Override
        public void close() {
            if (buffer != null) { buffer.close(); }
        }
    }

    public long handle() { return handle; }

    /** Borrowed through close. Wait for the consuming fence before overwriting data. */
    public ByteBuffer mapped() {
        if (mapped == null) { throw new IllegalStateException("Buffer is not mapped"); }
        return mapped;
    }

    int size() { return size; }
    long allocatedBytes() { return memory.bytes(); }

    @Override
    public void close() {
        if (handle == 0) { return; }
        if (mapped != null) { vkUnmapMemory(device, memory.handle()); mapped = null; }
        vkDestroyBuffer(device, handle, null);
        if (memory != null) { memory.close(); }
        handle = 0;
    }
}
