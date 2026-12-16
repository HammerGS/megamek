/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Optional timestamp queries for one command slot. Record a start and up to maxIntervals end markers.
 * The measured intervals describe completion on the GPU timeline. Adjacent workloads may overlap.
 */
public final class VulkanTimings implements AutoCloseable {
    private final VkDevice device;
    private final VulkanCommands slot;
    private final long[] ticks;
    private final long mask;
    private final double nanosPerTick;
    private long pool;
    private int written, available;

    public VulkanTimings(VulkanDevice gpu, VulkanCommands slot, int maxIntervals) {
        if (maxIntervals < 1) { throw new IllegalArgumentException("Empty GPU timing range"); }
        this.device = gpu.handle();
        this.slot = slot;
        ticks = new long[Math.addExact(maxIntervals, 1)];
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(gpu.physical(), count, null);
            var queues = VkQueueFamilyProperties.malloc(count.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(gpu.physical(), count, queues);
            int bits = queues.get(gpu.family()).timestampValidBits();
            var properties = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(gpu.physical(), properties);
            nanosPerTick = properties.limits().timestampPeriod();
            mask = bits == 0 ? 0 : -1L >>> (Long.SIZE - bits);
            if (mask == 0 || nanosPerTick <= 0) { return; }
            var info = VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                  .queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(ticks.length);
            var result = stack.mallocLong(1);
            check(vkCreateQueryPool(device, info, null, result), "Create GPU timestamp queries");
            pool = result.get(0);
        }
    }

    /** Call outside a render pass on the owner's command buffer, once per measured submission. */
    public void begin(VkCommandBuffer cmd) {
        if (pool == 0) { return; }
        vkCmdResetQueryPool(cmd, pool, 0, ticks.length);
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, pool, 0);
        written = 1;
    }

    public void mark(VkCommandBuffer cmd) {
        if (pool == 0) { return; }
        if (written == 0 || written == ticks.length) { throw new IllegalStateException("Unexpected GPU timestamp"); }
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, written++);
    }

    /** Read on slot reuse after submission, before the next begin. Never wait on individual queries. */
    public boolean read() {
        available = 0;
        if (written == 0) { return false; }
        slot.await();
        int count = written;
        written = 0;
        if (count < 2) { return false; }
        int status = vkGetQueryPoolResults(device, pool, 0, count, ticks, Long.BYTES, VK_QUERY_RESULT_64_BIT);
        if (status == VK_NOT_READY) { return false; }
        check(status, "Read GPU timestamp queries");
        available = count - 1;
        return true;
    }

    /** Zero-based interval from the last read. Returns -1 if unavailable. */
    public long elapsedNanos(int interval) {
        if (interval < 0 || interval >= available) { return -1; }
        // Subtract before masking so a counter wrap within the interval is handled correctly.
        long delta = (ticks[interval + 1] - ticks[interval]) & mask;
        return delta < 0 ? -1 : Math.round(delta * nanosPerTick);
    }

    @Override
    public void close() {
        if (pool == 0) { return; }
        try {
            if (written != 0) { slot.await(); }
        } finally {
            vkDestroyQueryPool(device, pool, null);
            pool = 0;
            written = available = 0;
        }
    }
}
