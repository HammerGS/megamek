/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;

/**
 * Ordered draws of indexed templates. Adjacent instances of the same index range share a draw. Different
 * prefixes can still share a Vulkan command where the device supports multi-draw and nonzero firstInstance.
 */
public final class VulkanDrawList implements AutoCloseable {
    private static final int WORDS = InstancePass.COMMAND_WORDS;
    private static final int STRIDE = WORDS * Integer.BYTES;
    private final VulkanDevice gpu;
    private final int limit;
    private final IdentityHashMap<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private int[] commands = new int[32 * WORDS];
    private int size;
    private long revision;

    private static final class Slot {
        VulkanBuffer buffer;
        long revision = -1;
    }

    public VulkanDrawList(VulkanDevice gpu, boolean explicitOffsets) {
        this.gpu = gpu;
        limit = !explicitOffsets && gpu.indirectFirstInstance() ? gpu.indirectLimit() : 1;
    }

    /** Rebuild once when visibility changes. A slot only receives a new copy after its fence has retired. */
    public void clear() {
        size = 0;
    }

    public int size() { return size; }

    /** Set groupStart to the size at the last pipeline or push constant change. */
    public void add(int groupStart, int firstIndex, int indices, int firstInstance, int instances) {
        if (groupStart < 0 || groupStart > size || firstIndex < 0 || indices <= 0 || firstInstance < 0
              || instances <= 0 || instances > Integer.MAX_VALUE - firstInstance) {
            throw new IllegalArgumentException("Invalid template range");
        }
        revision++;
        int at = size * WORDS;
        if (size > groupStart && commands[at - WORDS] == indices && commands[at - WORDS + 2] == firstIndex
              && commands[at - WORDS + 4] + commands[at - WORDS + 1] == firstInstance) {
            commands[at - WORDS + 1] += instances;
            return;
        }
        if (at == commands.length) { commands = Arrays.copyOf(commands, at * 2); }
        commands[at] = indices;
        commands[at + 1] = instances;
        commands[at + 2] = firstIndex;
        // vertexOffset stays zero.
        commands[at + 4] = firstInstance;
        size++;
    }

    /**
     * Bind short-indexed geometry and instance data for all groups. For static instances pass null and
     * their byte offset in geometry. Otherwise the used prefix of data follows the commands in the slot.
     */
    public void bind(VkCommandBuffer cmd, long geometry, long indices, long instances, int[] data, int words) {
        if (data != null) { Objects.checkFromIndexSize(0, words, data.length); }
        if (size == 0 || geometry == 0 || indices < 0 || (indices & 1) != 0 || instances < 0
              || (data == null ? words != 0 : words <= 0 || instances != 0)) {
            throw new IllegalArgumentException("Invalid template buffers");
        }
        long source = geometry;
        int commandBytes = limit > 1 && size > 1 ? Math.multiplyExact(size, STRIDE) : 0;
        if (commandBytes != 0 || data != null) {
            var slot = slots.computeIfAbsent(cmd, ignored -> new Slot());
            if (slot.revision != revision) {
                int bytes = Math.addExact(commandBytes, Math.multiplyExact(words, Integer.BYTES));
                slot.buffer = VulkanBuffer.fit(gpu, slot.buffer, bytes,
                      VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
                var mapped = slot.buffer.mapped().asIntBuffer();
                if (commandBytes != 0) { mapped.put(commands, 0, size * WORDS); }
                if (data != null) { mapped.put(data, 0, words); }
                slot.revision = revision;
            }
            if (data != null) {
                source = slot.buffer.handle();
                instances = commandBytes;
            }
        }
        try (var stack = MemoryStack.stackPush()) {
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(geometry, source), stack.longs(0, instances));
            vkCmdBindIndexBuffer(cmd, geometry, indices, VK_INDEX_TYPE_UINT16);
        }
    }

    /** Draw a group after binding its pipeline. Return the number of actual Vulkan draw calls. */
    public int draw(VkCommandBuffer cmd, int first, int end) {
        Objects.checkFromToIndex(first, end, size);
        if (limit == 1 || end - first <= 1) {
            for (int i = first; i < end; i++) {
                int at = i * WORDS;
                vkCmdDrawIndexed(cmd, commands[at], commands[at + 1], commands[at + 2], 0, commands[at + 4]);
            }
            return end - first;
        }
        long buffer = slots.get(cmd).buffer.handle();
        int calls = 0;
        while (first < end) {
            int count = Math.min(limit, end - first);
            vkCmdDrawIndexedIndirect(cmd, buffer, (long) first * STRIDE, count, STRIDE);
            first += count;
            calls++;
        }
        return calls;
    }

    @Override
    public void close() {
        for (var slot : slots.values()) {
            if (slot.buffer != null) { slot.buffer.close(); }
        }
        slots.clear();
    }
}
