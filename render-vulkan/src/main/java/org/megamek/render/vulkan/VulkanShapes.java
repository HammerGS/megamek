/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Retained world-space lines or tinted triangles. Compare against reversed depth, leaving geometry and object IDs untouched. */
public final class VulkanShapes implements AutoCloseable {
    private static final int STRIDE = 4 * Float.BYTES;
    private final VulkanDevice gpu;
    private final boolean triangles;
    private final boolean ownsPipelines;
    private final List<VulkanShapes> retained = new ArrayList<>();
    private int firstVisible;
    private final IdentityHashMap<VkCommandBuffer, VulkanBuffer.Vertices> slots = new IdentityHashMap<>();
    private ByteBuffer points = ByteBuffer.allocateDirect(64 * STRIDE).order(ByteOrder.nativeOrder());
    private long layout, hidden, visible, revision;

    /** Retain segments with individual alpha and a common draw color. */
    public VulkanShapes(VulkanDevice gpu, long cache, VulkanTarget target) throws IOException {
        this(gpu, cache, target, false);
    }

    /** Retain filled triangles with individual linear colors. */
    public static VulkanShapes triangles(VulkanDevice gpu, long cache, VulkanTarget target) throws IOException {
        return new VulkanShapes(gpu, cache, target, true);
    }

    private VulkanShapes(VulkanDevice gpu, long cache, VulkanTarget target, boolean triangles) throws IOException {
        this.triangles = triangles;
        ownsPipelines = true;
        this.gpu = gpu;
        long pass = target.linePass();
        var vertex = VulkanDevice.readShader(VulkanShapes.class, "lines.vert");
        var fragment = VulkanDevice.readShader(VulkanShapes.class, "lines.frag");
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(20 * Float.BYTES);
            check(vkCreatePipelineLayout(gpu.handle(), VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pPushConstantRanges(range), null, result), "Create shape layout");
            layout = result.get(0);
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(STRIDE);
            var attribute = VkVertexInputAttributeDescription.calloc(2, stack);
            attribute.get(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT);
            attribute.get(1).location(1).offset(3 * Float.BYTES)
                  .format(triangles ? VK_FORMAT_R8G8B8A8_UNORM : VK_FORMAT_R32_SFLOAT);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attribute);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true);
            var blend = VulkanGraphicsPipeline.premultiplied(stack);
            int topology = triangles ? VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST : VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
            hidden = VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, fragment, input,
                  topology, depth.depthCompareOp(VK_COMPARE_OP_LESS), blend);
            visible = VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, fragment, input,
                  topology, depth.depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL), blend);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private VulkanShapes(VulkanShapes parent) {
        gpu = parent.gpu;
        triangles = true;
        ownsPipelines = false;
        layout = parent.layout;
        visible = parent.visible;
        hidden = parent.hidden;
    }

    /** Independent streams share both pipelines and survive board changes. The owning batch closes them. */
    public VulkanShapes retainedTriangles(int index) {
        if (!triangles || !ownsPipelines) { throw new IllegalStateException("Expected the owning triangle batch"); }
        while (retained.size() <= index) { retained.add(new VulkanShapes(this)); }
        return retained.get(index);
    }

    public void clear() {
        points.clear();
        firstVisible = 0;
        revision++;
    }

    private void reserve(int vertices) {
        if (points.remaining() < vertices * STRIDE) {
            points = ByteBuffer.allocateDirect(Math.multiplyExact(2, points.capacity())).order(ByteOrder.nativeOrder())
                  .put(points.flip());
        }
        revision++;
    }

    public void line(float x, float y, float z, float endX, float endY, float endZ, float alpha) {
        if (triangles) { throw new IllegalStateException("Expected a line batch"); }
        reserve(2);
        points.putFloat(x).putFloat(y).putFloat(z).putFloat(alpha);
        points.putFloat(endX).putFloat(endY).putFloat(endZ).putFloat(alpha);
    }

    /** Straight linear RGBA in [0, 1]. Hidden triangles carry their final, reduced alpha. */
    public void triangle(float ax, float ay, float az, float bx, float by, float bz, float cx, float cy, float cz,
          float r, float g, float b, float a) {
        if (!triangles) { throw new IllegalStateException("Expected a triangle batch"); }
        reserve(3);
        byte red = channel(r), green = channel(g), blue = channel(b), alpha = channel(a);
        points.putFloat(ax).putFloat(ay).putFloat(az).put(red).put(green).put(blue).put(alpha);
        points.putFloat(bx).putFloat(by).putFloat(bz).put(red).put(green).put(blue).put(alpha);
        points.putFloat(cx).putFloat(cy).putFloat(cz).put(red).put(green).put(blue).put(alpha);
    }

    private static byte channel(float value) { return (byte) Math.clamp(Math.round(value * 255), 0, 255); }

    /** Mark all triangles so far as hidden-only. By default all triangles draw on visible surfaces only. */
    public void endHidden() {
        if (!triangles) { throw new IllegalStateException("Expected a triangle batch"); }
        firstVisible = points.position() / STRIDE;
    }

    /** Call after the scene's final pass. The matrix uses positive Y up and reversed 0..1 depth. Colors are linear. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] view, float r, float g, float b, float occluded) {
        if (triangles) { throw new IllegalStateException("Expected a line batch"); }
        render(cmd, target, view, r, g, b, occluded, 0, points.position() / STRIDE);
    }

    /** Draw both triangle ranges in one pass with the same projection as the scene. */
    public int draw(VkCommandBuffer cmd, VulkanTarget target, float[] view) {
        if (!triangles) { throw new IllegalStateException("Expected a triangle batch"); }
        return render(cmd, target, view, 0, 0, 0, 0, 0, points.position() / STRIDE);
    }

    public int triangleCount() {
        if (!triangles) { throw new IllegalStateException("Expected a triangle batch"); }
        return points.position() / (3 * STRIDE);
    }

    /** Select a visible-only subrange without touching the retained stream or its upload revision. */
    public int drawRange(VkCommandBuffer cmd, VulkanTarget target, float[] view, int first, int count) {
        if (firstVisible != 0) { throw new IllegalStateException("Range contains hidden triangles"); }
        java.util.Objects.checkFromIndexSize(first, count, triangleCount());
        return render(cmd, target, view, 0, 0, 0, 0, 3 * first, 3 * count);
    }

    private int render(VkCommandBuffer cmd, VulkanTarget target, float[] view, float r, float g, float b,
          float occluded, int first, int count) {
        if (count == 0) { return 0; }
        var slot = slots.computeIfAbsent(cmd, ignored -> new VulkanBuffer.Vertices());
        try (var stack = MemoryStack.stackPush()) {
            long vertices = slot.update(gpu, points, revision);
            target.beginLines(cmd);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(vertices), stack.longs(0));
            // A negative alpha selects vertex colors. Both pipelines share the push constant layout.
            int hiddenCount = triangles ? firstVisible : occluded > 0 ? count : 0;
            var constants = stack.mallocFloat(20);
            constants.put(0, view, 0, 16).put(16, r).put(17, g).put(18, b);
            constants.put(19, triangles ? -1 : hiddenCount > 0 ? occluded : 1);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, constants);
            if (hiddenCount > 0) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, hidden);
                vkCmdDraw(cmd, hiddenCount, 1, 0, 0);
                if (!triangles) {
                    vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, constants.put(19, 1));
                }
            }
            if (firstVisible < count) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, visible);
                vkCmdDraw(cmd, count - firstVisible, 1, first + firstVisible, 0);
            }
            target.end(cmd);
            return (hiddenCount > 0 ? 1 : 0) + (firstVisible < count ? 1 : 0);
        }
    }

    @Override
    public void close() {
        retained.forEach(VulkanShapes::close);
        retained.clear();
        slots.values().forEach(VulkanBuffer.Vertices::close);
        slots.clear();
        if (!ownsPipelines) { return; }
        vkDestroyPipeline(gpu.handle(), visible, null);
        vkDestroyPipeline(gpu.handle(), hidden, null);
        vkDestroyPipelineLayout(gpu.handle(), layout, null);
        visible = hidden = layout = 0;
    }
}
