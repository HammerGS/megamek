/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** A compute pass that samples scene colour into a persistent table shared by the composite and projected UI. */
public final class VulkanSceneSamples implements AutoCloseable {
    private static final int[] TYPES = { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
          VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT };
    private static final int GRAPHICS = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
    private final VulkanDevice gpu;
    private final VkDevice device;
    private VulkanBuffer table;
    private VulkanImage color, depth;
    private long descriptors, pool, set, sampler, layout, pipeline;

    public VulkanSceneSamples(VulkanDevice gpu, long cache, ByteBuffer compute) {
        this.gpu = gpu;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(TYPES.length, stack);
            var sizes = VkDescriptorPoolSize.calloc(TYPES.length, stack);
            for (int i = 0; i < TYPES.length; i++) {
                bindings.get(i).binding(i).descriptorType(TYPES[i]).descriptorCount(1);
                sizes.get(i).type(TYPES[i]).descriptorCount(1);
            }
            bindings.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT | VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
            bindings.get(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            bindings.get(2).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create scene sample descriptors");
            descriptors = result.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .maxSets(1).pPoolSizes(sizes), null, result), "Create scene sample pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result), "Allocate scene sample set");
            set = result.get(0);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR)
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, result), "Create scene sample filter");
            sampler = result.get(0);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(128);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result), "Create scene sample layout");
            layout = result.get(0);
            pipeline = VulkanDevice.computePipeline(device, cache, layout, compute);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Install the initial values only after all submissions using the previous table have retired. */
    public ByteBuffer reset(int bytes) {
        table = VulkanBuffer.fit(gpu, table, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        color = null;
        return table.mapped().clear();
    }

    VulkanBuffer table() { return table; }
    long descriptors() { return descriptors; }
    long set() { return set; }

    /** Projected UI still needs the table and output depth when its ink is fixed and no sampling runs. */
    public void bind(VulkanTarget source, VulkanTarget output) {
        if (color == source.color() && depth == output.depth()) { return; }
        try (var stack = MemoryStack.stackPush()) {
            bind(stack, source.color(), output.depth());
        }
    }

    private void bind(MemoryStack stack, VulkanImage source, VulkanImage outputDepth) {
        var writes = VkWriteDescriptorSet.calloc(TYPES.length, stack);
        for (int i = 0; i < TYPES.length; i++) {
            writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1).descriptorType(TYPES[i]);
        }
        writes.get(0).pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(table.handle()).range(VK_WHOLE_SIZE));
        writes.get(1).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(source.view()).sampler(sampler)
              .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        writes.get(2).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(outputDepth.view())
              .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
        vkUpdateDescriptorSets(device, writes, null);
        color = source;
        depth = outputDepth;
    }

    /** Read the scene in place before upscaling. The UI tests depth at the final output resolution. */
    public void sample(VkCommandBuffer cmd, VulkanTarget source, VulkanTarget output, float[] parameters, int x, int y) {
        bind(source, output);
        try (var stack = MemoryStack.stackPush()) {
            var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(color.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT)
                  .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            image.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            // One history survives frame slots. Finish the preceding graphics reads before writing it again.
            int graphics = GRAPHICS | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
            int compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
            var memory = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            vkCmdPipelineBarrier(cmd, graphics | compute, compute, 0, memory, null, image);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(set), null);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, stack.floats(parameters));
            vkCmdDispatch(cmd, x, y, 1);
            image.oldLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_SHADER_READ_BIT)
                  .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT);
            memory.dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, compute, graphics, 0, memory, null, image);
        }
    }

    @Override public void close() {
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroySampler(device, sampler, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
        if (table != null) { table.close(); }
    }
}
