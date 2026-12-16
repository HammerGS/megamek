/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** One reusable frame slot. The caller may record another slot while this one is in flight. */
public final class VulkanCommands implements AutoCloseable {
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final VkCommandBuffer cmd;
    private long pool, fence;
    private boolean submitted;

    public VulkanCommands(VulkanDevice gpu) {
        this.gpu = gpu;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            check(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                  .queueFamilyIndex(gpu.family()), null, result), "Create frame pool");
            pool = result.get(0);
            var ptr = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                  .commandPool(pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), ptr),
                  "Allocate frame command buffer");
            cmd = new VkCommandBuffer(ptr.get(0), device);
            check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, result), "Create fence");
            fence = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public VkCommandBuffer begin() {
        await();
        try (var stack = MemoryStack.stackPush()) {
            check(vkResetCommandPool(device, pool, 0), "Reset frame pool");
            check(vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                  .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "Begin frame");
            return cmd;
        }
    }

    public void submit() { submit(0, 0); }

    /** A swapchain blit waits for its image at transfer and signals completion for presentation. */
    void submit(long acquired, long complete) {
        try (var stack = MemoryStack.stackPush()) {
            check(vkEndCommandBuffer(cmd), "End frame");
            var submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(cmd));
            if (acquired != 0) {
                submit.waitSemaphoreCount(1).pWaitSemaphores(stack.longs(acquired))
                      .pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_TRANSFER_BIT));
            }
            if (complete != 0) { submit.pSignalSemaphores(stack.longs(complete)); }
            check(vkResetFences(device, fence), "Reset frame fence");
            // Board and preview workers own separate command pools but submit to one queue.
            synchronized (gpu.queue()) {
                check(vkQueueSubmit(gpu.queue(), submit, fence), "Submit frame");
            }
            submitted = true;
        }
    }

    public void await() {
        if (submitted) {
            check(vkWaitForFences(device, fence, true, -1L), "Wait for frame");
            submitted = false;
        }
    }

    public static void beforeHostRead(VkCommandBuffer cmd, int sourceStage, int access) {
        try (var stack = MemoryStack.stackPush()) {
            var barrier = VkMemoryBarrier.calloc(1, stack).sType$Default()
                  .srcAccessMask(access).dstAccessMask(VK_ACCESS_HOST_READ_BIT);
            vkCmdPipelineBarrier(cmd, sourceStage, VK_PIPELINE_STAGE_HOST_BIT, 0, barrier, null, null);
        }
    }

    @Override
    public void close() {
        try {
            await();
        } finally {
            vkDestroyFence(device, fence, null);
            vkDestroyCommandPool(device, pool, null);
            fence = pool = 0;
        }
    }
}
