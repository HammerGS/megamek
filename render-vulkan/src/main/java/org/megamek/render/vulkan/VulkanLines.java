/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Retained world-space segments. Compare against reversed depth, leaving geometry and object IDs untouched. */
public final class VulkanLines implements AutoCloseable {
    private static final int STRIDE = 4 * Float.BYTES;
    private final VulkanDevice gpu;
    private final IdentityHashMap<VkCommandBuffer, VulkanBuffer.Vertices> slots = new IdentityHashMap<>();
    private ByteBuffer points = ByteBuffer.allocateDirect(64 * STRIDE).order(ByteOrder.nativeOrder());
    private long layout, hidden, visible, revision;

    public VulkanLines(VulkanDevice gpu, long cache, VulkanTarget target) throws IOException {
        this.gpu = gpu;
        long pass = target.linePass();
        var vertex = VulkanDevice.readShader(VulkanLines.class, "lines.vert");
        var fragment = VulkanDevice.readShader(VulkanLines.class, "lines.frag");
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(20 * Float.BYTES);
            check(vkCreatePipelineLayout(gpu.handle(), VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pPushConstantRanges(range), null, result), "Create line layout");
            layout = result.get(0);
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(STRIDE);
            var attribute = VkVertexInputAttributeDescription.calloc(1, stack).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attribute);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true);
            var blend = VulkanGraphicsPipeline.premultiplied(stack);
            hidden = VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, fragment, input,
                  VK_PRIMITIVE_TOPOLOGY_LINE_LIST, depth.depthCompareOp(VK_COMPARE_OP_LESS), blend);
            visible = VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, fragment, input,
                  VK_PRIMITIVE_TOPOLOGY_LINE_LIST, depth.depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL), blend);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public void clear() {
        points.clear();
        revision++;
    }

    public void line(float x, float y, float z, float endX, float endY, float endZ, float alpha) {
        if (points.remaining() < 2 * STRIDE) {
            points = ByteBuffer.allocateDirect(Math.multiplyExact(2, points.capacity())).order(ByteOrder.nativeOrder())
                  .put(points.flip());
        }
        points.putFloat(x).putFloat(y).putFloat(z).putFloat(alpha);
        points.putFloat(endX).putFloat(endY).putFloat(endZ).putFloat(alpha);
        revision++;
    }

    /** Call after the scene's final pass. The matrix uses positive Y up and reversed 0..1 depth. Colors are linear. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] view, float r, float g, float b, float occluded) {
        int count = points.position() / STRIDE;
        if (count == 0) { return; }
        var slot = slots.computeIfAbsent(cmd, ignored -> new VulkanBuffer.Vertices());
        try (var stack = MemoryStack.stackPush()) {
            long vertices = slot.update(gpu, points, revision);
            target.beginLines(cmd);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(vertices), stack.longs(0));
            var constants = stack.mallocFloat(20);
            constants.put(0, view, 0, 16).put(16, r).put(17, g).put(18, b).put(19, occluded);
            if (occluded > 0) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, hidden);
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, constants);
                vkCmdDraw(cmd, count, 1, 0, 0);
            }
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, visible);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, constants.put(19, 1));
            vkCmdDraw(cmd, count, 1, 0, 0);
            target.end(cmd);
        }
    }

    @Override
    public void close() {
        slots.values().forEach(VulkanBuffer.Vertices::close);
        slots.clear();
        vkDestroyPipeline(gpu.handle(), visible, null);
        vkDestroyPipeline(gpu.handle(), hidden, null);
        vkDestroyPipelineLayout(gpu.handle(), layout, null);
        visible = hidden = layout = 0;
    }
}
