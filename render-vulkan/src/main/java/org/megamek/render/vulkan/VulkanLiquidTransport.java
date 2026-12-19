/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Advect a pair of world-aligned surface samples on the graphics queue. No draw, readback or per-frame upload. */
final class VulkanLiquidTransport implements AutoCloseable {
    private static final int RATE = 10;
    private static final int PUSH_BYTES = 11 * Float.BYTES;
    private final VkDevice device;
    private final int width, height;
    private final float scaleX, scaleY, originX, originY;
    private final boolean molten, running;
    private final VulkanImage history;
    private long descriptors, pool, set, layout, pipeline;
    private int latest = Integer.MIN_VALUE;
    private float lastSurf = Float.NEGATIVE_INFINITY;

    VulkanLiquidTransport(VulkanDevice gpu, long cache, ByteBuffer code, int columns, int rows,
          long field, long sampler, float samplesPerHex, int firstX, int firstY, boolean molten, boolean running) {
        device = gpu.handle();
        this.molten = molten;
        this.running = running;
        originX = firstX / samplesPerHex;
        originY = firstY / samplesPerHex;
        // The atlas covers the entire river, including bends behind the camera. Cap history at 8 MiB per liquid.
        double scale = Math.max(1, Math.sqrt((double) columns * rows) / 1024);
        width = Math.max(1, (int) (columns / scale));
        height = Math.max(1, (int) (rows / scale));
        scaleX = samplesPerHex / columns;
        scaleY = samplesPerHex / rows;
        history = VulkanImage.liquidHistory(gpu, width, height);
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(3, stack);
            for (int i = 0; i < 3; i++) {
                int type = i == 2 ? VK_DESCRIPTOR_TYPE_STORAGE_IMAGE : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                bindings.get(i).binding(i).descriptorType(type).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create transport descriptors");
            descriptors = result.get(0);
            var sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .maxSets(1).pPoolSizes(sizes), null, result), "Create transport pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result), "Allocate transport set");
            set = result.get(0);
            var writes = VkWriteDescriptorSet.calloc(3, stack);
            for (int i = 0; i < 3; i++) {
                var info = VkDescriptorImageInfo.calloc(1, stack).imageView(i == 0 ? field : history.view())
                      .imageLayout(i == 0 ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_GENERAL);
                if (i != 2) { info.sampler(sampler); }
                writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1)
                      .descriptorType(bindings.get(i).descriptorType()).pImageInfo(info);
            }
            vkUpdateDescriptorSets(device, writes, null);
            var push = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(PUSH_BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(push), null, result), "Create transport layout");
            layout = result.get(0);
            pipeline = VulkanDevice.computePipeline(device, cache, layout, code);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long view() { return history.view(); }

    /** Keep the two samples bracketing liquid time. Rewind and long seeks rebuild instead of simulating a backlog. */
    float update(VkCommandBuffer cmd, float seconds, float windX, float windY, float strength) {
        // Initialize both layers even on a calm lake so the bound view has a valid layout.
        // Let the last bubbles drain before suspending a basin with no current.
        if (!running) {
            if (strength > 0) { lastSurf = seconds; }
            else if (latest != Integer.MIN_VALUE && seconds >= lastSurf + 12) { return -1; }
        }
        float sample = seconds * RATE;
        int next = (int) Math.floor(sample) + 1;
        float blend = (next & 1) == 1 ? sample - (next - 1) : next - sample;
        if (latest == next) { return blend; }
        boolean reset = latest == Integer.MIN_VALUE || next < latest || next > latest + 4;
        try (var stack = MemoryStack.stackPush()) {
            int compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
            int readers = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
            int readWrite = VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT;
            var barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(history.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(reset ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_GENERAL)
                  .newLayout(VK_IMAGE_LAYOUT_GENERAL).srcAccessMask(readWrite).dstAccessMask(readWrite);
            barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(2);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(set), null);
            var push = stack.malloc(PUSH_BYTES);
            for (int i = reset ? next - 1 : latest + 1; i <= next; i++) {
                vkCmdPipelineBarrier(cmd, compute | readers, compute, 0, null, null, barrier);
                barrier.oldLayout(VK_IMAGE_LAYOUT_GENERAL);
                push.clear().putFloat(scaleX).putFloat(scaleY).putFloat((float) i / RATE).putFloat(1f / RATE)
                      .putInt(i & 1).putInt((molten ? 1 : 0) | (reset && i < next ? 2 : 0))
                      .putFloat(originX).putFloat(originY).putFloat(windX).putFloat(windY).putFloat(strength).flip();
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                vkCmdDispatch(cmd, (width + 7) / 8, (height + 7) / 8, 1);
            }
            barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, compute, readers, 0, null, null, barrier);
            latest = next;
        }
        return blend;
    }

    @Override
    public void close() {
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
        history.close();
    }
}
