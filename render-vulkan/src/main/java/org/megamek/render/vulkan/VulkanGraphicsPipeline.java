/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Graphics pipeline state shared by the scene and the 2D overlay. The caller owns the pipeline and layout. */
public final class VulkanGraphicsPipeline {
    private VulkanGraphicsPipeline() { }

    /** A solid shadow omits the fragment shader. Pass null for absent depth or color attachments. */
    public static long create(VulkanDevice device, long cache, long renderPass, long layout, ByteBuffer vertex,
          ByteBuffer fragment, VkPipelineVertexInputStateCreateInfo input, int topology,
          VkPipelineDepthStencilStateCreateInfo depth, VkPipelineColorBlendAttachmentState.Buffer attachments) {
        return create(device, cache, renderPass, layout, vertex, fragment, input, topology, depth, attachments,
              VK_CULL_MODE_NONE);
    }

    public static long create(VulkanDevice device, long cache, long renderPass, long layout, ByteBuffer vertex,
          ByteBuffer fragment, VkPipelineVertexInputStateCreateInfo input, int topology,
          VkPipelineDepthStencilStateCreateInfo depth, VkPipelineColorBlendAttachmentState.Buffer attachments,
          int cullMode, int... fragmentConstants) {
        var vk = device.handle();
        long vert = 0, frag = 0;
        try (var stack = MemoryStack.stackPush()) {
            vert = VulkanDevice.shaderModule(vk, vertex);
            var stages = VkPipelineShaderStageCreateInfo.calloc(fragment == null ? 1 : 2, stack);
            var main = stack.UTF8("main");
            stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vert).pName(main);
            if (fragment != null) {
                frag = VulkanDevice.shaderModule(vk, fragment);
                var stage = stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(frag).pName(main);
                if (fragmentConstants.length > 0) {
                    var entries = VkSpecializationMapEntry.calloc(fragmentConstants.length, stack);
                    var data = stack.malloc(fragmentConstants.length * Integer.BYTES);
                    for (int i = 0; i < fragmentConstants.length; i++) {
                        entries.get(i).constantID(i).offset(data.position()).size(Integer.BYTES);
                        data.putInt(fragmentConstants[i]);
                    }
                    stage.pSpecializationInfo(VkSpecializationInfo.calloc(stack).pMapEntries(entries).pData(data.flip()));
                }
            }
            var assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default().topology(topology);
            var viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
            var dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
                  .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            var raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                  .polygonMode(VK_POLYGON_MODE_FILL).cullMode(cullMode)
                  .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE).lineWidth(1);
            var sampling = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                  .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            var blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
            if (attachments != null) { blend.pAttachments(attachments); }
            var pipelineInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default().pStages(stages)
                  .pVertexInputState(input).pInputAssemblyState(assembly).pViewportState(viewport)
                  .pDynamicState(dynamic).pRasterizationState(raster).pMultisampleState(sampling)
                  .pDepthStencilState(depth).pColorBlendState(blend).layout(layout).renderPass(renderPass);
            var result = stack.mallocLong(1);
            check(vkCreateGraphicsPipelines(vk, cache, pipelineInfo, null, result), "Create graphics pipeline");
            return result.get(0);
        } finally {
            vkDestroyShaderModule(vk, frag, null);
            vkDestroyShaderModule(vk, vert, null);
        }
    }

    /** The scene pass reserves two outputs, with an unused ID slot on display-only targets. */
    static VkPipelineColorBlendAttachmentState.Buffer opaque(MemoryStack stack) {
        var outputs = VkPipelineColorBlendAttachmentState.calloc(2, stack);
        for (int i = 0; i < outputs.capacity(); i++) { outputs.get(i).colorWriteMask(15); }
        return outputs;
    }

    /** Straight coverage blends RGB over the opaque scene. Leave its alpha intact and write the ID unblended. */
    static VkPipelineColorBlendAttachmentState.Buffer coverage(MemoryStack stack) {
        var outputs = opaque(stack);
        outputs.get(0).colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT)
              .blendEnable(true).srcColorBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA)
              .dstColorBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
        return outputs;
    }

    static VkPipelineColorBlendAttachmentState.Buffer premultiplied(MemoryStack stack) {
        return premultiplied(stack, 1);
    }

    static VkPipelineColorBlendAttachmentState.Buffer premultiplied(MemoryStack stack, int count) {
        var blend = VkPipelineColorBlendAttachmentState.calloc(count, stack);
        for (int i = 0; i < count; i++) {
            blend.get(i).colorWriteMask(15).blendEnable(true)
                  .srcColorBlendFactor(VK_BLEND_FACTOR_ONE).dstColorBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                  .srcAlphaBlendFactor(VK_BLEND_FACTOR_ONE).dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
        }
        return blend;
    }

    public static void viewport(VkCommandBuffer cmd, int width, int height, MemoryStack stack) {
        var viewport = VkViewport.calloc(1, stack).width(width).height(height).maxDepth(1);
        vkCmdSetViewport(cmd, 0, viewport);
        var scissor = VkRect2D.calloc(1, stack);
        scissor.extent().set(width, height);
        vkCmdSetScissor(cmd, 0, scissor);
    }
}
