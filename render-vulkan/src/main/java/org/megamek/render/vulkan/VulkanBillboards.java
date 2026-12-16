/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Instanced strips sharing one immutable XYZ stream. Shaders expand each point to four corners. */
public final class VulkanBillboards implements AutoCloseable {
    private final VkDevice device;
    private final VulkanVolumes volumes;
    private final long[] pipelines;
    private final int capacity, floats;
    private VulkanBuffer points;
    private long layout;

    public VulkanBillboards(VulkanDevice gpu, long cache, VulkanTarget target, VulkanVolumes volumes,
          float[] xyz, int floats, ByteBuffer[] vertices, ByteBuffer[] fragments) {
        if (floats < 1 || floats > 32 || xyz.length == 0 || xyz.length % 3 != 0
              || vertices.length == 0 || vertices.length != fragments.length) {
            throw new IllegalArgumentException("Invalid billboard layout");
        }
        this.floats = floats;
        this.volumes = volumes;
        capacity = xyz.length / 3;
        device = gpu.handle();
        pipelines = new long[vertices.length];
        try (var stack = MemoryStack.stackPush()) {
            points = new VulkanBuffer(gpu, xyz.length * Float.BYTES, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true);
            points.mapped().asFloatBuffer().put(xyz);
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT)
                  .size(floats * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(volumes.layout())).pPushConstantRanges(range), null, result),
                  "Create billboard layout");
            layout = result.get(0);
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(3 * Float.BYTES)
                  .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var attribute = VkVertexInputAttributeDescription.calloc(1, stack).format(VK_FORMAT_R32G32B32_SFLOAT);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attribute);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(true).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
            var blend = VulkanGraphicsPipeline.premultiplied(stack).srcColorBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA);
            for (int i = 0; i < pipelines.length; i++) {
                pipelines[i] = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, vertices[i],
                      fragments[i], input, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, depth, blend);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Each pipeline draws its own prefix against the same read-only depth. Never attach the picking plane. */
    public int draw(VkCommandBuffer cmd, VulkanTarget target, float[] parameters, int[] counts) {
        if (parameters.length != floats || counts.length != pipelines.length) {
            throw new IllegalArgumentException("Invalid billboard parameters");
        }
        int draws = 0;
        for (int count : counts) {
            if (count < 0 || count > capacity) { throw new IllegalArgumentException("Invalid billboard count"); }
            if (count > 0) { draws++; }
        }
        if (draws == 0) { return 0; }
        try (var stack = MemoryStack.stackPush()) {
            long descriptor = volumes.descriptors(target, stack);
            target.beginLines(cmd);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, stack.longs(descriptor), null);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, stack.floats(parameters));
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(points.handle()), stack.longs(0));
            for (int i = 0; i < counts.length; i++) {
                if (counts[i] == 0) { continue; }
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines[i]);
                vkCmdDraw(cmd, 4, counts[i], 0, 0);
            }
            target.end(cmd);
        }
        return draws;
    }

    @Override
    public void close() {
        for (int i = 0; i < pipelines.length; i++) {
            if (pipelines[i] != 0) { vkDestroyPipeline(device, pipelines[i], null); pipelines[i] = 0; }
        }
        if (layout != 0) { vkDestroyPipelineLayout(device, layout, null); layout = 0; }
        if (points != null) { points.close(); points = null; }
    }
}
