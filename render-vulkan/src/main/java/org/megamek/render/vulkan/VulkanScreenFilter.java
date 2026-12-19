/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Fullscreen filters share one sampler, a fixed set of inputs and the output pixel dimensions. */
final class VulkanScreenFilter implements AutoCloseable {
    private static final int SAMPLE = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final int count;
    private long descriptors, layout, sampler, pool, set;

    VulkanScreenFilter(VulkanDevice gpu, int count, int filter) {
        this.gpu = gpu;
        device = gpu.handle();
        this.count = count;
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                bindings.get(i).binding(i).descriptorCount(1).descriptorType(SAMPLE).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create screen filter descriptors");
            descriptors = result.get(0);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(filter).magFilter(filter)
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, result), "Create screen filter sampler");
            sampler = result.get(0);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).size(16);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result), "Create screen filter layout");
            layout = result.get(0);
            var sizes = VkDescriptorPoolSize.calloc(1, stack).type(SAMPLE).descriptorCount(count);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .maxSets(1).pPoolSizes(sizes), null, result), "Create screen filter descriptor pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result), "Allocate screen filter descriptors");
            set = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long sampler() { return sampler; }

    /** Update after the previous frame using this set has retired. */
    void inputs(VulkanImage... sources) {
        if (sources.length != count) { throw new IllegalArgumentException("Unexpected filter inputs"); }
        try (var stack = MemoryStack.stackPush()) {
            var writes = VkWriteDescriptorSet.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                var source = VkDescriptorImageInfo.calloc(1, stack).imageView(sources[i].view())
                      .sampler(sampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1)
                      .descriptorType(SAMPLE).pImageInfo(source);
            }
            vkUpdateDescriptorSets(device, writes, null);
        }
    }

    void bind(MemoryStack stack, VkCommandBuffer cmd, int width, int height) {
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, stack.longs(set), null);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0,
              stack.floats(1f / width, 1f / height, width, height));
        VulkanGraphicsPipeline.viewport(cmd, width, height, stack);
    }

    long colorPass(int format, boolean clear, boolean output) {
        int stage = output ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        int access = output ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_SHADER_READ_BIT;
        int draw = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, write = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        try (var stack = MemoryStack.stackPush()) {
            var color = VkAttachmentDescription.calloc(1, stack).format(format).samples(VK_SAMPLE_COUNT_1_BIT)
                  .loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                  .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                  .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                  .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                  .finalLayout(output ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .colorAttachmentCount(1).pColorAttachments(VkAttachmentReference.calloc(1, stack)
                        .attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL));
            var deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(stage | draw).srcAccessMask(access | write).dstStageMask(draw).dstAccessMask(write);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                  .srcStageMask(draw).srcAccessMask(write).dstStageMask(stage).dstAccessMask(access);
            var result = stack.mallocLong(1);
            check(vkCreateRenderPass(device, VkRenderPassCreateInfo.calloc(stack).sType$Default()
                  .pAttachments(color).pSubpasses(subpass).pDependencies(deps), null, result), "Create screen filter pass");
            return result.get(0);
        }
    }

    long pipeline(long cache, long pass, ByteBuffer vertex, ByteBuffer fragment, boolean restoreDepth) {
        try (var stack = MemoryStack.stackPush()) {
            var depth = restoreDepth ? VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(true).depthWriteEnable(true).depthCompareOp(VK_COMPARE_OP_ALWAYS) : null;
            return VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, fragment,
                  VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default(), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                  depth, restoreDepth ? VulkanGraphicsPipeline.opaque(stack)
                        : VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(15));
        }
    }

    @Override
    public void close() {
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroySampler(device, sampler, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
    }
}
