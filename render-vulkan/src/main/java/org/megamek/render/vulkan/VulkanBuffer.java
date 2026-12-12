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
    private long handle, memory;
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
            var allocation = VkMemoryAllocateInfo.calloc(stack).sType$Default().allocationSize(requirements.size())
                  .memoryTypeIndex(gpu.memoryType(requirements.memoryTypeBits(), flags));
            check(vkAllocateMemory(device, allocation, null, result), "Allocate buffer");
            memory = result.get(0);
            check(vkBindBufferMemory(device, handle, memory, 0), "Bind buffer");
            if (host) {
                var address = stack.mallocPointer(1);
                check(vkMapMemory(device, memory, 0, bytes, 0, address), "Map buffer");
                mapped = MemoryUtil.memByteBuffer(address.get(0), bytes);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public long handle() { return handle; }

    /** Borrowed through close. Wait for the consuming fence before overwriting data. */
    public ByteBuffer mapped() {
        if (mapped == null) { throw new IllegalStateException("Buffer is not mapped"); }
        return mapped;
    }

    public void upload(VkCommandBuffer cmd, VulkanBuffer staging, int bytes) {
        if (bytes <= 0 || bytes > size || bytes > staging.size) { throw new IllegalArgumentException("Upload size"); }
        try (var stack = MemoryStack.stackPush()) {
            vkCmdCopyBuffer(cmd, staging.handle, handle, VkBufferCopy.calloc(1, stack).size(bytes));
            var barrier = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_INDEX_READ_BIT
                        | VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                  | VK_PIPELINE_STAGE_VERTEX_INPUT_BIT | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, 0, barrier, null, null);
        }
    }

    @Override
    public void close() {
        if (mapped != null) { vkUnmapMemory(device, memory); mapped = null; }
        vkDestroyBuffer(device, handle, null);
        vkFreeMemory(device, memory, null);
        handle = memory = 0;
    }
}
