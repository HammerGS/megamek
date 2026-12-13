/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** A separable inverse FFT on the graphics queue. Retire the field after its last sampling draw completes. */
public final class VulkanWaveField implements AutoCloseable {
    private static final int[] TYPES = { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
          VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE };
    private static final int FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int PUSH_BYTES = 2 * Float.BYTES + Integer.BYTES;

    private final VkDevice device;
    private final int size;
    private final VulkanBuffer seed, rows;
    private final VulkanImage field;
    private long descriptors, sampler, pool, set, pipelineLayout, pipeline;

    /** The spectrum contains one vec4 per texel. The shader transforms one row or column per workgroup. */
    public VulkanWaveField(VulkanDevice gpu, long cache, ByteBuffer shader, int size, float[] spectrum) {
        if (size < 1 || Integer.bitCount(size) != 1 || spectrum.length != 4L * size * size) {
            throw new IllegalArgumentException("Expected a square power-of-two wave spectrum");
        }
        device = gpu.handle();
        this.size = size;
        try (var stack = MemoryStack.stackPush()) {
            var properties = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(gpu.physical(), FORMAT, properties);
            if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) == 0) {
                throw new IllegalStateException("Wave field requires linear filtering of RGBA16F");
            }
            int bytes = Math.multiplyExact(spectrum.length, Float.BYTES);
            seed = new VulkanBuffer(gpu, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
            seed.mapped().asFloatBuffer().put(spectrum);
            rows = new VulkanBuffer(gpu, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false);
            field = new VulkanImage(gpu, size, size, FORMAT, VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                  VK_IMAGE_ASPECT_COLOR_BIT);
            bindings(stack);

            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(PUSH_BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result), "Create wave layout");
            pipelineLayout = result.get(0);
            long module = VulkanDevice.shaderModule(device, shader);
            try {
                var stage = VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
                      .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
                check(vkCreateComputePipelines(device, cache, VkComputePipelineCreateInfo.calloc(1, stack)
                      .sType$Default().stage(stage).layout(pipelineLayout), null, result), "Create wave pipeline");
                pipeline = result.get(0);
            } finally {
                vkDestroyShaderModule(device, module, null);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void bindings(MemoryStack stack) {
        var result = stack.mallocLong(1);
        var bindings = VkDescriptorSetLayoutBinding.calloc(TYPES.length, stack);
        for (int i = 0; i < TYPES.length; i++) {
            bindings.get(i).binding(i).descriptorType(TYPES[i]).descriptorCount(1)
                  .stageFlags(i == 0 ? VK_SHADER_STAGE_FRAGMENT_BIT : VK_SHADER_STAGE_COMPUTE_BIT);
        }
        check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
              .pBindings(bindings), null, result), "Create wave descriptor layout");
        descriptors = result.get(0);
        check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
              .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR), null, result), "Create wave sampler");
        sampler = result.get(0);
        var sizes = VkDescriptorPoolSize.calloc(3, stack);
        sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1);
        sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(2);
        sizes.get(2).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1);
        check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
              .maxSets(1).pPoolSizes(sizes), null, result), "Create wave pool");
        pool = result.get(0);
        check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
              .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result), "Allocate wave descriptors");
        set = result.get(0);
        var writes = VkWriteDescriptorSet.calloc(TYPES.length, stack);
        for (int i = 0; i < TYPES.length; i++) {
            writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1).descriptorType(TYPES[i]);
        }
        writes.get(0).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(field.view()).sampler(sampler)
              .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        writes.get(1).pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(seed.handle()).range(seed.size()));
        writes.get(2).pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(rows.handle()).range(rows.size()));
        writes.get(3).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(field.view())
              .imageLayout(VK_IMAGE_LAYOUT_GENERAL));
        vkUpdateDescriptorSets(device, writes, null);
    }

    /** Use as the second descriptor layout of a mesh pass. Binding zero samples the repeating wave field. */
    public long layout() { return descriptors; }
    public long set() { return set; }

    /** Record outside a render pass, before sampling. Gravity is in metres per second squared. */
    public void update(VkCommandBuffer cmd, float seconds, float gravity) {
        try (var stack = MemoryStack.stackPush()) {
            int compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
            int fragment = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            int readWrite = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
            var memory = VkMemoryBarrier.calloc(1, stack).sType$Default()
                  .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(readWrite);
            // Columns replace the whole image. Wait for previous draws and reuse of the row buffer across submissions.
            var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(field.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                  .srcAccessMask(readWrite).dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
            image.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            vkCmdPipelineBarrier(cmd, compute | fragment, compute, 0, memory, null, image);

            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
            var push = stack.malloc(PUSH_BYTES).putFloat(seconds).putFloat(gravity).putInt(0).flip();
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            vkCmdDispatch(cmd, size, 1, 1);
            vkCmdPipelineBarrier(cmd, compute, compute, 0, memory, null, null);
            push.putInt(2 * Float.BYTES, 1);
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            vkCmdDispatch(cmd, size, 1, 1);

            image.oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, compute, fragment, 0, null, null, image);
        }
    }

    @Override
    public void close() {
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, pipelineLayout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
        vkDestroySampler(device, sampler, null);
        pipeline = pipelineLayout = pool = descriptors = sampler = set = 0;
        if (field != null) { field.close(); }
        if (rows != null) { rows.close(); }
        if (seed != null) { seed.close(); }
    }
}
