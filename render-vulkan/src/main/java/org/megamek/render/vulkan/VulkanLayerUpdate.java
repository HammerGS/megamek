/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageMemoryBarrier;

/** Reuse a retired square material array without changing the layer indices encoded in the new mesh. */
final class VulkanLayerUpdate {
    record Move(int from, int to) { }

    record Range(int first, int layers) { }

    final int firstLayer, packedLayers;
    final List<Range> uploads = new ArrayList<>();
    final List<List<Move>> passes = new ArrayList<>();

    /** Reserve space for small edits. Also release excess capacity after switching to a smaller palette. */
    static int capacity(int layers, int limit) {
        // Six new materials already cost 16 MiB across both 512² RGBA mip chains. A local edit
        // needs the same room for rubble and scorch layers on a large palette as on a smaller one.
        int reserve = Math.min(6, Math.min((layers + 7) / 8, layers / 5));
        return layers + Math.min(reserve, Math.max(0, limit - layers));
    }

    static boolean fits(int layers, int capacity) {
        return layers <= capacity && capacity <= layers + layers / 5;
    }

    /** Each mip contains every layer. Include the complete authored chain, even the smallest mip. */
    static byte[][] fingerprints(MessageDigest hash, ByteBuffer pixels, int size, int levels, int layers, int stride) {
        var result = new byte[layers][];
        for (int layer = 0; layer < layers; layer++) {
            int start = pixels.position();
            for (int level = 0; level < levels; level++) {
                int side = Math.max(1, size >> level);
                int bytes = side * side * stride;
                hash.update(pixels.slice(start + layer * bytes, bytes));
                start += layers * bytes;
            }
            result[layer] = hash.digest();
        }
        return result;
    }

    VulkanLayerUpdate(byte[][] before, byte[][] after) { this(before, after, -1); }

    VulkanLayerUpdate(byte[][] before, byte[][] after, int insertion) {
        // On a compact insertion only those new layers exist on the host. Shift the unchanged suffix
        // in disjoint groups from the end, then let the usual planner reuse any identical channels.
        int shift = insertion < 0 ? 0 : after.length - before.length;
        firstLayer = Math.max(0, insertion);
        packedLayers = insertion < 0 ? after.length : shift;
        for (int end = before.length; shift > 0 && end > firstLayer; end -= shift) {
            var pass = new ArrayList<Move>();
            for (int i = Math.max(firstLayer, end - shift); i < end; i++) { pass.add(new Move(i, i + shift)); }
            passes.add(pass);
        }
        var upload = new BitSet();
        int scratch = after.length < before.length ? after.length : -1;
        var resident = new HashMap<ByteBuffer, Integer>();
        for (int i = 0; i < before.length; i++) {
            resident.put(ByteBuffer.wrap(before[i]), i < firstLayer ? i : i + shift);
        }
        int[] readers = new int[Math.max(before.length, after.length)];
        int[] source = new int[after.length];
        Arrays.fill(source, -1);
        for (int i = firstLayer; i < firstLayer + packedLayers; i++) {
            if (shift == 0 && i < before.length && Arrays.equals(before[i], after[i])) { continue; }
            upload.set(i);
            int from = resident.getOrDefault(ByteBuffer.wrap(after[i]), -1);
            if (from >= 0) {
                source[i] = from;
                readers[from]++;
            } else {
                scratch = i;
            }
        }
        // Drain acyclic moves from their destinations back to their sources. Within each pass the sets of
        // sources and destinations are disjoint.
        var ready = new ArrayList<Move>();
        for (int i = 0; i < source.length; i++) {
            if (source[i] >= 0 && readers[i] == 0) { ready.add(new Move(source[i], i)); }
        }
        while (!ready.isEmpty()) {
            var pass = ready;
            passes.add(pass);
            ready = new ArrayList<>();
            for (var move : pass) {
                upload.clear(move.to);
                int i = move.from;
                if (--readers[i] == 0 && i < source.length && source[i] >= 0) {
                    ready.add(new Move(source[i], i));
                }
            }
        }
        // Only disjoint cycles remain. Save one layer in a retired slot or a slot about to receive new data.
        // A pure permutation with no such slot uploads one layer per cycle from the original CPU pixels.
        for (int i = 0; i < after.length; i++) {
            if (readers[i] == 0) { continue; }
            if (scratch >= 0) { passes.add(List.of(new Move(i, scratch))); }
            int at = i;
            do {
                readers[at] = 0;
                int from = source[at] == i ? scratch : source[at];
                if (from >= 0) {
                    passes.add(List.of(new Move(from, at)));
                    upload.clear(at);
                }
                at = source[at];
            } while (at != i);
        }
        for (int at = upload.nextSetBit(0); at >= 0;) {
            int end = upload.nextClearBit(at);
            uploads.add(new Range(at, end - at));
            at = upload.nextSetBit(end);
        }
    }

    /** Copy whole authored mip chains before overwriting any of their source layers with staged data. */
    void move(VkCommandBuffer cmd, VulkanImage image, int size, int levels) {
        try (var stack = MemoryStack.stackPush()) {
            int transfer = VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
            int stages = VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
                  | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            var barrier = VkImageMemoryBarrier.calloc(1, stack);
            VulkanLayerAtlas.transition(barrier.get(0), image, 0, image.layers(), levels,
                  VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                  VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT, transfer);
            var regions = VkImageCopy.calloc(levels, stack);
            for (int mip = 0; mip < levels; mip++) {
                var region = regions.get(mip);
                region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(mip).layerCount(1);
                region.dstSubresource().set(region.srcSubresource());
                int side = Math.max(1, size >> mip);
                region.extent().set(side, side, 1);
            }
            for (var pass : passes) {
                vkCmdPipelineBarrier(cmd, stages, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
                for (var move : pass) {
                    for (int mip = 0; mip < levels; mip++) {
                        var region = regions.get(mip);
                        region.srcSubresource().baseArrayLayer(move.from);
                        region.dstSubresource().baseArrayLayer(move.to);
                    }
                    vkCmdCopyImage(cmd, image.handle(), VK_IMAGE_LAYOUT_GENERAL,
                          image.handle(), VK_IMAGE_LAYOUT_GENERAL, regions);
                }
                stages = VK_PIPELINE_STAGE_TRANSFER_BIT;
                barrier.oldLayout(VK_IMAGE_LAYOUT_GENERAL).srcAccessMask(transfer);
            }
        }
    }
}
