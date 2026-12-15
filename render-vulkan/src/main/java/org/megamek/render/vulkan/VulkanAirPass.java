/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Instanced spray and heat plumes share the noise field and read-only depth of the installed scene. */
public final class VulkanAirPass implements AutoCloseable {
    private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    private final VkDevice device;
    private final VulkanMaterials materials;
    private final VulkanVolumes volumes;
    private final int count;
    private final VulkanBuffer buffer;
    private long pipeline, layout;

    /** A plume has a centre and horizontal and vertical radii. A spray strip carries its launch and impact UV. */
    public VulkanAirPass(VulkanDevice gpu, long cache, VulkanTarget target, VulkanMaterials materials,
          VulkanVolumes volumes, float[] instances, ByteBuffer vertex, ByteBuffer fragment) {
        boolean heat = materials == null;
        int stride = heat ? 5 : 13;
        if (instances.length == 0 || instances.length % stride != 0) {
            throw new IllegalArgumentException("Invalid air effect data");
        }
        device = gpu.handle();
        this.materials = materials;
        this.volumes = volumes;
        count = instances.length / stride;
        buffer = new VulkanBuffer(gpu, instances.length * Float.BYTES, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true);
        try (var stack = MemoryStack.stackPush()) {
            buffer.mapped().asFloatBuffer().put(instances);
            long source = heat ? target.colorLayout() : materials.layout();
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(STAGES).size(32 * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(source, volumes.layout())).pPushConstantRanges(range), null, result),
                  "Create air effect layout");
            layout = result.get(0);
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(stride * Float.BYTES)
                  .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var attributes = VkVertexInputAttributeDescription.calloc(heat ? 2 : 4, stack);
            attributes.get(0).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            attributes.get(1).location(1).offset(4 * Float.BYTES)
                  .format(heat ? VK_FORMAT_R32_SFLOAT : VK_FORMAT_R32G32B32_SFLOAT);
            if (!heat) {
                attributes.get(2).location(2).offset(7 * Float.BYTES).format(VK_FORMAT_R32G32B32A32_SFLOAT);
                attributes.get(3).location(3).offset(11 * Float.BYTES).format(VK_FORMAT_R32G32_SFLOAT);
            }
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(!heat).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, vertex, fragment, input,
                  VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, depth, VulkanGraphicsPipeline.premultiplied(stack));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public void drawSpray(VkCommandBuffer cmd, VulkanTarget target, float[] parameters) {
        draw(cmd, target, parameters, materials.waterSet());
    }

    public void drawHeat(VkCommandBuffer cmd, VulkanTarget target, float[] parameters, int x, int y, int w, int h) {
        draw(cmd, target, parameters, target.heatColor(cmd, x, y, w, h));
    }

    private void draw(VkCommandBuffer cmd, VulkanTarget target, float[] parameters, long source) {
        try (var stack = MemoryStack.stackPush()) {
            target.beginLines(cmd);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                  stack.longs(source, volumes.descriptors(target, stack)), null);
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
