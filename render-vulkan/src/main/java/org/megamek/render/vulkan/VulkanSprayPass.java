/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Instanced spray strips with read-only scene depth. Launch data is immutable across all frames. */
public final class VulkanSprayPass implements AutoCloseable {
    private static final int STRIDE = 13;
    private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    private final VkDevice device;
    private final VulkanMaterials materials;
    private final VulkanVolumes volumes;
    private final int count;
    private final VulkanBuffer buffer;
    private long pipeline, layout;

    /** Each launch stores its origin and palette, direction, particle parameters and the sheet's UV at impact. */
    public VulkanSprayPass(VulkanDevice gpu, long cache, VulkanTarget target, VulkanMaterials materials,
          VulkanVolumes volumes, float[] launches, ByteBuffer vertex, ByteBuffer fragment) {
        if (launches.length == 0 || launches.length % STRIDE != 0) {
            throw new IllegalArgumentException("Invalid spray launch data");
        }
        device = gpu.handle();
        this.materials = materials;
        this.volumes = volumes;
        count = launches.length / STRIDE;
        buffer = new VulkanBuffer(gpu, launches.length * Float.BYTES, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true);
        try (var stack = MemoryStack.stackPush()) {
            buffer.mapped().asFloatBuffer().put(launches);
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(STAGES).size(32 * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(materials.layout(), volumes.layout())).pPushConstantRanges(range), null, result),
                  "Create spray layout");
            layout = result.get(0);
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(STRIDE * Float.BYTES)
                  .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var attributes = VkVertexInputAttributeDescription.calloc(4, stack);
            attributes.get(0).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            attributes.get(1).location(1).offset(4 * Float.BYTES).format(VK_FORMAT_R32G32B32_SFLOAT);
            attributes.get(2).location(2).offset(7 * Float.BYTES).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            attributes.get(3).location(3).offset(11 * Float.BYTES).format(VK_FORMAT_R32G32_SFLOAT);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(true).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, vertex, fragment, input,
                  VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, depth, VulkanGraphicsPipeline.premultiplied(stack));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] parameters) {
        try (var stack = MemoryStack.stackPush()) {
            target.beginLines(cmd);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                  stack.longs(materials.waterSet(), volumes.descriptors(target, stack)), null);
            vkCmdPushConstants(cmd, layout, STAGES, 0, stack.floats(parameters));
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(buffer.handle()), stack.longs(0));
            vkCmdDraw(cmd, 4, count, 0, 0);
            target.end(cmd);
        }
    }

    @Override
    public void close() {
        if (pipeline != 0) { vkDestroyPipeline(device, pipeline, null); pipeline = 0; }
        if (layout != 0) { vkDestroyPipelineLayout(device, layout, null); layout = 0; }
        buffer.close();
    }
}
