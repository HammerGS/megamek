/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Persistently mapped upload space. Small batches record into one borrowed command slot. Large board
 * uploads alternate two disjoint regions and command slots on the same queue. Only the slot about to
 * be reused needs to finish. Keep destination resources alive through the final submission.
 */
public final class VulkanUploads implements AutoCloseable {
    private static final int WINDOW = 16 << 20;

    private final VulkanCommands first, second;
    private final VulkanBuffer staging;
    private final int capacity;
    private VulkanCommands current;
    private VkCommandBuffer cmd;
    private int used;
    private boolean buffers;

    /** An exact fit for a caller that keeps recording and submits its own command buffer. */
    public VulkanUploads(VulkanDevice gpu, VulkanCommands slot, int bytes) {
        this(gpu, slot, bytes, false);
    }

    /**
     * Append transfers to an already recording frame outside a render pass. Call finish before consuming them.
     * The frame owns submission and must retire before this staging memory is closed.
     */
    public static VulkanUploads record(VulkanDevice gpu, VkCommandBuffer frame, int bytes) {
        var uploads = new VulkanUploads(gpu, null, bytes, false);
        uploads.cmd = frame;
        return uploads;
    }

    /** Submit full regions during loading. Record the shadow pass on finish()'s buffer, then call submit(). */
    public static VulkanUploads streaming(VulkanDevice gpu, VulkanCommands slot, long bytes) {
        return streaming(gpu, slot, bytes, false);
    }

    /** A growing mesh can copy old regions directly, leaving less data to stage while two arenas are live. */
    public static VulkanUploads streaming(VulkanDevice gpu, VulkanCommands slot, long bytes, boolean relocating) {
        int limit = stagingLimit(relocating);
        return new VulkanUploads(gpu, slot, (int) Math.min(bytes, limit), bytes > limit);
    }

    static int stagingLimit(boolean relocating) { return relocating ? WINDOW * 3 / 2 : 2 * WINDOW; }

    private VulkanUploads(VulkanDevice gpu, VulkanCommands slot, int bytes, boolean streaming) {
        first = slot;
        capacity = streaming ? bytes / 2 : bytes;
        staging = new VulkanBuffer(gpu, bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
        try {
            second = streaming ? new VulkanCommands(gpu) : null;
        } catch (RuntimeException | Error failure) {
            staging.close();
            throw failure;
        }
    }

    public int stagingBytes() { return staging.size(); }
    int capacity() { return capacity; }

    public VkCommandBuffer begin() {
        current = first;
        used = 0;
        buffers = false;
        cmd = first.begin();
        return cmd;
    }

    VkCommandBuffer command() {
        if (cmd == null) { throw new IllegalStateException("No upload recording"); }
        return cmd;
    }

    record Range(VkCommandBuffer cmd, long buffer, int offset, ByteBuffer mapped) { }

    static int alignedBytes(int bytes) { return Math.addExact(bytes, 3) & -4; }

    /** Consume the returned range before reserving another. A full region may be submitted immediately. */
    Range reserve(int bytes) { return reserve(bytes, 4); }

    /** Compressed image copies also align the buffer offset to the texel block size. */
    Range reserve(int bytes, int alignment) {
        command();
        int length = alignedBytes(bytes);
        if (bytes <= 0 || length > capacity) { throw new IllegalArgumentException("Invalid upload size " + bytes); }
        int padding = -used & (alignment - 1);
        if (length > capacity - used - padding) {
            if (second == null) { throw new IllegalArgumentException("Upload exceeds staging buffer"); }
            current.submit();
            current = current == first ? second : first;
            cmd = current.begin();
            used = 0;
        } else {
            used += padding;
        }
        int offset = (current == first ? 0 : capacity) + used;
        used += length;
        return new Range(cmd, staging.handle(), offset, staging.mapped().slice(offset, bytes).order(ByteOrder.nativeOrder()));
    }

    interface Writer {
        void put(ByteBuffer target, int start, int words);
    }

    /** Fill as much of each region as possible, including when a single mesh exceeds the staging buffer. */
    void copyTo(VulkanBuffer destination, int offset, int words, Writer writer) {
        if (offset < 0 || words < 0 || offset + 4L * words > destination.size()) {
            throw new IllegalArgumentException("Upload exceeds destination");
        }
        try (var stack = MemoryStack.stackPush()) {
            var region = VkBufferCopy.calloc(1, stack);
            for (int start = 0; start < words;) {
                int available = (used == capacity ? capacity : capacity - used) / 4;
                int count = Math.min(words - start, available);
                var range = reserve(count * 4);
                writer.put(range.mapped(), start, count);
                region.srcOffset(range.offset()).dstOffset(offset + start * 4L).size(count * 4L);
                vkCmdCopyBuffer(cmd, staging.handle(), destination.handle(), region);
                buffers = true;
                start += count;
            }
        }
    }

    /** Retired mesh uploads on this queue become transfer sources when a larger arena replaces the old one. */
    void readTransfers(VulkanBuffer source) {
        VulkanIndexedBatch.updateBarrier(command(), source, 0, source.size(), VK_PIPELINE_STAGE_TRANSFER_BIT,
              VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT);
    }

    void copy(VulkanBuffer source, VulkanBuffer destination, int first, int target, int words) {
        try (var stack = MemoryStack.stackPush()) {
            var region = VkBufferCopy.calloc(1, stack).srcOffset(first * 4L).dstOffset(target * 4L).size(words * 4L);
            vkCmdCopyBuffer(command(), source.handle(), destination.handle(), region);
            buffers = true;
        }
    }

    /** This barrier also covers writes in earlier submissions on the same queue. */
    public VkCommandBuffer finish() {
        var last = command();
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
        return last;
    }

    public void submit() { current.submit(); }

    /** Also used before releasing the destination of an interrupted load. */
    void await() {
        try {
            if (first != null) { first.await(); }
        } finally {
            if (second != null) { second.await(); }
        }
    }

    @Override
    public void close() {
        try {
            if (first != null) { first.await(); }
        } finally {
            try {
                if (second != null) { second.close(); }
            } finally {
                staging.close();
            }
        }
    }
}
