/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanInstancePass.Slice;

/**
 * Immutable indexed geometry, runs and placements, plus a command stream and its compacted instance output.
 * One batch uses one index type, graphics pipeline and material set. Upload once per revision. The owner
 * must retire the last draw before overwriting the visibility ranges or closing this batch.
 */
public final class VulkanIndexedBatch implements AutoCloseable {
    private final VulkanBuffer arena;
    private final VulkanInstancePass visibility;
    private long descriptor;
    private final int indexOffset, visibleOffset, commandOffset, count;
    private final int[] offsets;

    /** Commands and part records follow InstancePass. Part W is the first output instance. */
    public VulkanIndexedBatch(VulkanDevice gpu, VulkanInstancePass visibility, VulkanCommands transfer,
          float[] vertices, int[] indices, float[] instances, int[] jobs, int[] parts, float[] bounds,
          int[] commands, boolean explicitOffsets) {
        this.visibility = visibility;
        count = commands.length / InstancePass.COMMAND_WORDS;
        if (count == 0 || count * InstancePass.COMMAND_WORDS != commands.length || count * InstancePass.PART_WORDS != parts.length
              || vertices.length % 16 != 0 || instances.length % InstancePass.INSTANCE_FLOATS != 0) {
            throw new IllegalArgumentException("Invalid indexed batch");
        }
        offsets = explicitOffsets || !gpu.indirectFirstInstance() ? new int[count] : null;
        int align = Math.max(16, Math.toIntExact(gpu.storageAlignment()));
        indexOffset = Math.multiplyExact(vertices.length, Float.BYTES);
        int source = after(indexOffset, indices.length, align);
        int runs = after(source, instances.length, align);
        int groups = after(runs, jobs.length, align);
        int spheres = after(groups, parts.length, align);
        commandOffset = after(spheres, bounds.length, align);
        visibleOffset = after(commandOffset, commands.length, align);
        int size = after(visibleOffset, instances.length, align);
        arena = new VulkanBuffer(gpu, size, VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
              | VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT,
              false);
        try (var staging = new VulkanBuffer(gpu, visibleOffset, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true)) {
            var bytes = staging.mapped();
            var floats = bytes.asFloatBuffer();
            var words = bytes.asIntBuffer();
            floats.put(0, vertices);
            words.put(indexOffset / 4, indices);
            floats.put(source / 4, instances);
            words.put(runs / 4, jobs);
            words.put(groups / 4, parts);
            floats.put(spheres / 4, bounds);
            words.put(commandOffset / 4, commands);
            for (int i = 0; i < count; i++) {
                int first = parts[InstancePass.PART_WORDS * i + 3];
                if (offsets != null) { offsets[i] = first; }
                words.put(commandOffset / 4 + i * InstancePass.COMMAND_WORDS + 4, offsets == null ? first : 0);
            }
            descriptor = visibility.bindings(slice(source, instances.length), slice(visibleOffset, instances.length),
                  slice(runs, jobs.length), slice(commandOffset, commands.length), slice(groups, parts.length),
                  slice(spheres, bounds.length));
            arena.upload(transfer.begin(), staging, visibleOffset);
            transfer.submit();
            transfer.await();
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private static int after(int offset, int words, int alignment) {
        return Math.toIntExact((offset + words * 4L + alignment - 1) & -alignment);
    }

    private Slice slice(int offset, int words) {
        return new Slice(arena.handle(), offset, (long) words * Integer.BYTES);
    }

    /** Record all independent culls, then one VulkanInstancePass.beforeDraw outside the render pass. */
    public void cull(VkCommandBuffer cmd, float[] planes, float radius) {
        visibility.cull(cmd, descriptor, planes, radius, 0, count);
    }

    public int draw(VkCommandBuffer cmd, VulkanMeshPass mesh) {
        return mesh.draw(cmd, arena.handle(), 0, indexOffset, visibleOffset, commandOffset, count, offsets);
    }

    @Override
    public void close() {
        if (descriptor != 0) {
            visibility.release(descriptor);
            descriptor = 0;
        }
        arena.close();
    }
}
