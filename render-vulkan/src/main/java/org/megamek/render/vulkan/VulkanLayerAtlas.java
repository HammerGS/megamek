/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.IdentityHashMap;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * A growable RGBA8_UNORM array sampled on one graphics queue. Submit updates in recording order, before drawing.
 * A command buffer identifies one frame slot: reuse it only after its fence and retire all slots before close.
 */
public final class VulkanLayerAtlas implements AutoCloseable {
    private static final int STAGES = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
          | VK_PIPELINE_STAGE_TRANSFER_BIT;
    private static final int ACCESS = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;

    private static final class Slot {
        VulkanBuffer staging;
        VulkanImage retired;

        void retire() {
            if (retired != null) { retired.close(); retired = null; }
        }
    }

    private final VulkanDevice gpu;
    private final int side, levels, bytes;
    private final IdentityHashMap<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private final BitSet dirty = new BitSet();
    // Bound native stack use even for a full board upload.
    private final int[] batch = new int[64];
    private int[] offsets = new int[0];
    private int baseOnly, reserved, used;
    private VulkanImage image;
    private VkCommandBuffer cmd;
    private Slot slot;

    public VulkanLayerAtlas(VulkanDevice gpu, int side) {
        if (side < 1) { throw new IllegalArgumentException("Empty atlas layer"); }
        this.gpu = gpu;
        this.side = side;
        levels = Integer.SIZE - Integer.numberOfLeadingZeros(side);
        bytes = Math.multiplyExact(Math.multiplyExact(side, side), 4);
    }

    public int capacity() { return offsets.length; }

    /** Release the previous image on frames that no longer display an overlay. */
    public void retire(VkCommandBuffer cmd) {
        var frame = slots.get(cmd);
        if (frame != null) { frame.retire(); }
    }

    /** Borrowed until growth. Bind the current view only to a descriptor set whose previous use has retired. */
    VulkanImage image() { return image; }

    /**
     * Reserve up to dirtyLayers distinct writes. The first baseOnlyLayers use mip zero exclusively.
     * Call even without writes to retire this slot's old image. Zero capacity leaves an empty atlas unallocated.
     */
    public void begin(VkCommandBuffer cmd, int capacity, int baseOnlyLayers, int dirtyLayers) {
        if (this.cmd != null) { throw new IllegalStateException("Atlas update already open"); }
        if (cmd == null || capacity < capacity() || capacity > gpu.maxImageArrayLayers()
              || baseOnlyLayers < 0 || baseOnlyLayers > capacity || dirtyLayers < 0 || dirtyLayers > capacity) {
            throw new IllegalArgumentException("Invalid atlas update");
        }
        slot = slots.computeIfAbsent(cmd, ignored -> new Slot());
        slot.retire();
        reserved = Math.multiplyExact(bytes, dirtyLayers);
        if (reserved > 0) {
            slot.staging = VulkanBuffer.fit(gpu, slot.staging, reserved, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        }
        this.cmd = cmd;
        baseOnly = baseOnlyLayers;
        dirty.clear();
        used = 0;
        if (capacity > capacity()) { grow(capacity); }
    }

    /** Copy a tightly packed base level now, preserving the caller's buffer position. */
    public void put(int layer, ByteBuffer rgba) {
        if (cmd == null || used == reserved) { throw new IllegalStateException("No reserved atlas space"); }
        if (layer < 0 || layer >= capacity() || dirty.get(layer) || rgba.remaining() != bytes) {
            throw new IllegalArgumentException("Invalid or duplicate atlas layer " + layer);
        }
        slot.staging.mapped().put(used, rgba, rgba.position(), bytes);
        dirty.set(layer);
        offsets[layer] = used;
        used += bytes;
    }

    public void end() {
        if (cmd == null) { throw new IllegalStateException("No atlas update open"); }
        int layer = dirty.nextSetBit(0);
        while (layer >= 0) {
            int n = 0;
            boolean base = layer < baseOnly;
            do {
                batch[n++] = layer;
                layer = dirty.nextSetBit(layer + 1);
            } while (layer >= 0 && n < batch.length && (layer < baseOnly) == base);
            upload(n, base ? 1 : levels);
        }
        cmd = null;
    }

    static void transition(VkImageMemoryBarrier barrier, VulkanImage image, int first, int count, int levels,
          int from, int to, int before, int after) {
        barrier.sType$Default().image(image.handle()).oldLayout(from).newLayout(to)
              .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
              .srcAccessMask(before).dstAccessMask(after).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
              .baseArrayLayer(first).layerCount(count).levelCount(levels);
    }

    private void grow(int capacity) {
        int previous = capacity();
        var next = VulkanImage.layerAtlas(gpu, side, levels, capacity, VK_FORMAT_R8G8B8A8_UNORM);
        slot.retired = image;
        image = next;
        offsets = new int[capacity];
        try (var stack = MemoryStack.stackPush()) {
            // Even unused layers are part of the sampled view and must have its declared layout.
            var barriers = VkImageMemoryBarrier.calloc(previous == 0 ? 1 : 2, stack);
            if (previous == 0) {
                transition(barriers.get(0), image, 0, capacity, levels, VK_IMAGE_LAYOUT_UNDEFINED,
                      VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, ACCESS);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, STAGES, 0, null, null, barriers);
                return;
            }
            transition(barriers.get(0), slot.retired, 0, previous, levels, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                  VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, ACCESS, VK_ACCESS_TRANSFER_READ_BIT);
            transition(barriers.get(1), image, 0, capacity, levels, VK_IMAGE_LAYOUT_UNDEFINED,
                  VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT);
            vkCmdPipelineBarrier(cmd, STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barriers);

            var copies = VkImageCopy.calloc(levels, stack);
            for (int level = 0; level < levels; level++) {
                var region = copies.get(level);
                region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(previous);
                region.dstSubresource().set(region.srcSubresource());
                region.extent().set(side >> level, side >> level, 1);
            }
            vkCmdCopyImage(cmd, slot.retired.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                  image.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copies);
            // A newly copied layer may be overwritten immediately in this same command buffer.
            readable(barriers, 0, levels);
        }
    }

    /** One transfer dependency per mip, shared by all dirty layers in the batch. */
    private void upload(int n, int mips) {
        try (var stack = MemoryStack.stackPush()) {
            var barriers = VkImageMemoryBarrier.calloc(n, stack);
            var copies = VkBufferImageCopy.calloc(n, stack);
            for (int i = 0; i < n; i++) {
                int layer = batch[i];
                transition(barriers.get(i), image, layer, 1, mips, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                      VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, ACCESS, VK_ACCESS_TRANSFER_WRITE_BIT);
                var region = copies.get(i).bufferOffset(offsets[layer]);
                region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseArrayLayer(layer).layerCount(1);
                region.imageExtent().set(side, side, 1);
            }
            vkCmdPipelineBarrier(cmd, STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barriers);
            vkCmdCopyBufferToImage(cmd, slot.staging.handle(), image.handle(),
                  VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copies);
            if (mips > 1) {
                var blits = VkImageBlit.calloc(n, stack);
                for (int level = 1; level < mips; level++) {
                    int size = side >> level;
                    int parent = side >> (level - 1);
                    for (int i = 0; i < n; i++) {
                        barriers.get(i).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                              .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                              .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT).subresourceRange()
                              .baseMipLevel(level - 1).levelCount(1);
                        var blit = blits.get(i);
                        blit.srcSubresource().set(copies.get(i).imageSubresource()).mipLevel(level - 1);
                        blit.dstSubresource().set(copies.get(i).imageSubresource()).mipLevel(level);
                        blit.srcOffsets(1).set(parent, parent, 1);
                        blit.dstOffsets(1).set(size, size, 1);
                    }
                    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                          0, null, null, barriers);
                    vkCmdBlitImage(cmd, image.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image.handle(),
                          VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blits, VK_FILTER_LINEAR);
                }
                readable(barriers, 0, mips - 1);
                for (int i = 0; i < n; i++) { barriers.get(i).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL); }
            }
            readable(barriers, mips - 1, 1);
        }
    }

    private void readable(VkImageMemoryBarrier.Buffer barriers, int first, int count) {
        for (int i = 0; i < barriers.remaining(); i++) {
            var barrier = barriers.get(i);
            barrier.oldLayout(barrier.newLayout()).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(ACCESS)
                  .subresourceRange().baseMipLevel(first).levelCount(count);
        }
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, STAGES, 0, null, null, barriers);
    }

    @Override
    public void close() {
        for (var frame : slots.values()) {
            frame.retire();
            if (frame.staging != null) { frame.staging.close(); }
        }
        slots.clear();
        if (image != null) { image.close(); image = null; }
        offsets = new int[0];
        cmd = null;
        slot = null;
    }
}
