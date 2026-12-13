/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Procedural triangle strip on the far plane of a reversed-depth scene. Does not touch geometry or depth. */
public final class VulkanBackground implements AutoCloseable {
    private final VkDevice device;
    private final int floats;
    private long layout, pipeline;

    public VulkanBackground(VulkanDevice gpu, long cache, long renderPass, ByteBuffer vertex, ByteBuffer fragment,
          int floats) {
        if (floats < 1 || floats > 32) { throw new IllegalArgumentException("Invalid background push size"); }
        this.floats = floats;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT)
                  .size(floats * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pPushConstantRanges(range), null, result), "Create background layout");
            layout = result.get(0);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default();
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(true).depthCompareOp(VK_COMPARE_OP_EQUAL);
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, renderPass, layout, vertex, fragment, input,
                  VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, depth, VulkanGraphicsPipeline.opaque(stack));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public void draw(VkCommandBuffer cmd, VulkanTarget target, int vertices, float[] parameters) {
        if (vertices < 3 || parameters.length != floats) { throw new IllegalArgumentException("Invalid background"); }
        try (var stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, stack.floats(parameters));
            vkCmdDraw(cmd, vertices, 1, 0, 0);
        }
    }

    @Override
    public void close() {
        if (pipeline != 0) { vkDestroyPipeline(device, pipeline, null); pipeline = 0; }
        if (layout != 0) { vkDestroyPipelineLayout(device, layout, null); layout = 0; }
    }
}
