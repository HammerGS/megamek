/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** One immutable noise field and the current read-only scene depth for volume ray marching. */
public final class VulkanVolumes implements AutoCloseable {
    private static final int FLOATS = 32;
    private final VulkanDevice gpu;
    private final IdentityHashMap<VkCommandBuffer, VulkanBuffer> slots = new IdentityHashMap<>();
    private long pipelineLayout, pipeline;
    private static final int SIDE = 256;
    private final VkDevice device;
    private final VulkanImage noise;
    private VulkanImage depth;
    private long layout, pool, set, sampler;

    public VulkanVolumes(VulkanDevice gpu, long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment) {
        this.gpu = gpu;
        device = gpu.handle();
        noise = VulkanImage.sprite(gpu, SIDE, SIDE, 1, VK_FORMAT_R8G8_UNORM);
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
            var sizes = VkDescriptorPoolSize.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                int type = i == 0 ? VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                bindings.get(i).binding(i).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).descriptorType(type);
                sizes.get(i).type(type).descriptorCount(1);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create volume descriptor layout");
            layout = result.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .pPoolSizes(sizes).maxSets(1), null, result), "Create volume descriptor pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(layout)), result), "Allocate volume descriptors");
            set = result.get(0);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR), null, result), "Create noise sampler");
            sampler = result.get(0);

            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).size(64);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(layout)).pPushConstantRanges(range), null, result), "Create layer layout");
            pipelineLayout = result.get(0);
            var stream = VkVertexInputBindingDescription.calloc(1, stack).stride(FLOATS * Float.BYTES)
                  .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(stream).pVertexAttributeDescriptions(attributes(stack));
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), pipelineLayout, vertex, fragment,
                  input, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                        .sType$Default(), VulkanGraphicsPipeline.premultiplied(stack));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    static VkVertexInputAttributeDescription.Buffer attributes(MemoryStack stack) {
        var attributes = VkVertexInputAttributeDescription.calloc(FLOATS / 4, stack);
        for (int i = 0; i < attributes.capacity(); i++) {
            attributes.get(i).location(i).offset(16 * i).format(VK_FORMAT_R32G32B32A32_SFLOAT);
        }
        return attributes;
    }

    long layout() { return layout; }
    long noiseView() { return noise.view(); }
    long noiseSampler() { return sampler; }
    public int uploadBytes() { return noise.uploaded() ? 0 : SIDE * SIDE * 2; }

    public void upload(VulkanUploads uploads, byte[] rg) {
        noise.upload(uploads, SIDE, SIDE, rg);
    }

    long descriptors(VulkanTarget target, MemoryStack stack) {
        if (depth != target.depth()) {
            // Resizing retires every command using the previous attachment before changing the view.
            depth = target.depth();
            var writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(depth.view())
                        .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
            writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(noise.view()).sampler(sampler)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            vkUpdateDescriptorSets(device, writes, null);
        }
        return set;
    }

    /** Draw once per recording. The retired slot supplies eight flat vec4s to a screen triangle. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] data, float[] pixelToWorld) {
        if (data.length != FLOATS || pixelToWorld.length != 16) { throw new IllegalArgumentException("Invalid layer"); }
        var slot = slots.get(cmd);
        if (slot == null) {
            slot = new VulkanBuffer(gpu, FLOATS * Float.BYTES, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true);
            slots.put(cmd, slot);
        }
        slot.mapped().asFloatBuffer().put(data);
        try (var stack = MemoryStack.stackPush()) {
            long descriptor = descriptors(target, stack);
            target.beginLines(cmd);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 0, stack.longs(descriptor), null);
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, stack.floats(pixelToWorld));
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(slot.handle()), stack.longs(0));
            vkCmdDraw(cmd, 3, 1, 0, 0);
            target.end(cmd);
        }
    }

    @Override
    public void close() {
        slots.values().forEach(VulkanBuffer::close);
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, pipelineLayout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroySampler(device, sampler, null);
        vkDestroyDescriptorSetLayout(device, layout, null);
        noise.close();
    }
}
