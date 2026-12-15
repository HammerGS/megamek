/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.util.Arrays;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Sun transmission and reflected optical coverage. A single graphics queue owns all updates and draws. */
public final class VulkanCloudField implements AutoCloseable {
    private final VkDevice device;
    private final int groups;
    private final float[] previous = new float[20];
    private final VulkanImage field;
    private boolean ready, filtered, readable;
    private long layout, pool, set, pipelineLayout, pipeline;

    /** The volume noise and sampler must outlive this pass. */
    public VulkanCloudField(VulkanDevice gpu, long cache, VulkanVolumes volumes, ByteBuffer shader, int side) {
        if (side <= 0 || side % 8 != 0) { throw new IllegalArgumentException("Expected whole 8x8 workgroups"); }
        groups = side / 8;
        device = gpu.handle();
        field = VulkanImage.field(gpu, side);
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
            var sizes = VkDescriptorPoolSize.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                int type = i == 0 ? VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
                bindings.get(i).binding(i).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).descriptorType(type);
                sizes.get(i).type(type).descriptorCount(1);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create cloud descriptor layout");
            layout = result.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .pPoolSizes(sizes).maxSets(1), null, result), "Create cloud pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(layout)), result), "Allocate cloud descriptors");
            set = result.get(0);
            var writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(volumes.noiseView())
                        .sampler(volumes.noiseSampler()).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(field.alternateView())
                        .imageLayout(VK_IMAGE_LAYOUT_GENERAL));
            vkUpdateDescriptorSets(device, writes, null);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                  .size(previous.length * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(layout)).pPushConstantRanges(range), null, result), "Create cloud layout");
            pipelineLayout = result.get(0);
            pipeline = VulkanDevice.computePipeline(device, cache, pipelineLayout, shader);
            volumes.cloudField(stack, field.view());
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long view() { return field.view(); }

    /** Clear weather skips generation. The shader's unused sampler still needs a legal image layout. */
    void prepareSampling(VkCommandBuffer cmd, MemoryStack stack) {
        if (ready || readable) { return; }
        var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(field.handle())
              .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
              .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
              .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
        image.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(1);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
              0, null, null, image);
        readable = true;
    }

    /** Record before the first receiver. Camera motion alone never invalidates the world-space field. */
    public void update(VkCommandBuffer cmd, float[] parameters, boolean reflections) {
        if (parameters.length != previous.length) { throw new IllegalArgumentException("Expected five cloud vectors"); }
        if (ready && (filtered || !reflections) && Arrays.equals(previous, parameters)) { return; }
        try (var stack = MemoryStack.stackPush()) {
            int compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
            int fragment = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            int transfer = VK_PIPELINE_STAGE_TRANSFER_BIT;
            var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(field.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                  .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT
                        | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
            image.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS).layerCount(1);
            vkCmdPipelineBarrier(cmd, fragment | compute | transfer, compute, 0, null, null, image);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, stack.floats(parameters));
            vkCmdDispatch(cmd, groups, groups, 1);
            image.oldLayout(VK_IMAGE_LAYOUT_GENERAL).srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
            if (reflections) {
                image.newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                      .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
                vkCmdPipelineBarrier(cmd, compute, transfer, 0, null, null, image);
                field.mipmaps(stack, cmd, image);
            } else {
                image.newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                vkCmdPipelineBarrier(cmd, compute, fragment, 0, null, null, image);
            }
            System.arraycopy(parameters, 0, previous, 0, previous.length);
            ready = true;
            filtered = reflections;
        }
    }

    @Override
    public void close() {
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, pipelineLayout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, layout, null);
        field.close();
    }
}
