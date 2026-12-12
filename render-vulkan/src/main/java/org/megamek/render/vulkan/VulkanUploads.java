/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * One bounded, persistently mapped upload buffer for a reusable command slot. Record any number of
 * meshes and materials between begin and finish. The caller submits the slot and owns the destinations
 * through their last use. Discard a failed recording by beginning again without submitting it.
 */
public final class VulkanUploads implements AutoCloseable {
    private final VulkanCommands slot;
    private final VulkanBuffer staging;
    private VkCommandBuffer cmd;
    private int used;
    private boolean buffers;

    /** Sum the destinations' uploadBytes() for an exact fit. */
    public VulkanUploads(VulkanDevice gpu, VulkanCommands slot, int capacity) {
        this.slot = slot;
        staging = new VulkanBuffer(gpu, capacity, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
    }

    /** Begin the slot, waiting for its previous use before recycling the mapped ranges. */
    public VkCommandBuffer begin() {
        cmd = slot.begin();
        used = 0;
        buffers = false;
        return cmd;
    }

    record Range(VkCommandBuffer cmd, long buffer, int offset, ByteBuffer mapped) { }

    static int alignedBytes(int bytes) { return Math.addExact(bytes, 3) & -4; }

    Range reserve(int bytes) {
        if (cmd == null) { throw new IllegalStateException("No upload recording"); }
        var mapped = staging.mapped();
        int length = alignedBytes(bytes);
        if (bytes <= 0 || length > mapped.capacity() - used) {
            throw new IllegalArgumentException("Upload requires " + length + " bytes, " + (mapped.capacity() - used) + " left");
        }
        int offset = used;
        used += length;
        return new Range(cmd, staging.handle(), offset, mapped.slice(offset, bytes).order(ByteOrder.nativeOrder()));
    }

    void copyTo(Range source, VulkanBuffer destination) {
        int bytes = source.mapped().capacity();
        if (bytes > destination.size()) { throw new IllegalArgumentException("Upload exceeds destination"); }
        try (var stack = MemoryStack.stackPush()) {
            vkCmdCopyBuffer(cmd, staging.handle(), destination.handle(),
                  VkBufferCopy.calloc(1, stack).srcOffset(source.offset()).size(bytes));
            buffers = true;
        }
    }

    /** Publish all mesh copies once before compute and draw. Materials record their image transitions directly. */
    public void finish() {
        if (cmd == null) { throw new IllegalStateException("No upload recording"); }
        if (buffers) {
            try (var stack = MemoryStack.stackPush()) {
                var barrier = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                      .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_INDEX_READ_BIT
                            | VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                      | VK_PIPELINE_STAGE_VERTEX_INPUT_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
                      | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, 0, barrier, null, null);
            }
        }
        cmd = null;
    }

    @Override
    public void close() {
        try {
            slot.await();
        } finally {
            cmd = null;
            staging.close();
        }
    }
}
