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
    private final Pass pass;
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
        pass = new Pass();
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
        triangles = parent.triangles;
        ownsPipelines = false;
        pass = parent.pass;
        layout = parent.layout;
        visible = parent.visible;
        hidden = parent.hidden;
    }

    /** Independent streams share both pipelines and survive board changes. The owning batch closes them. */
    public VulkanShapes retained(int index) {
        if (!ownsPipelines) { throw new IllegalStateException("Expected the owning shape batch"); }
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

    /** One triangle with a straight linear RGBA colour at each corner, from {@code xyzRgba}: seven floats a corner. */
    public void shaded(float[] xyzRgba, int offset) {
        if (!triangles) { throw new IllegalStateException("Expected a triangle batch"); }
        reserve(3);
        for (int corner = offset; corner < offset + 21; corner += 7) {
            points.putFloat(xyzRgba[corner]).putFloat(xyzRgba[corner + 1]).putFloat(xyzRgba[corner + 2]);
            points.put(channel(xyzRgba[corner + 3])).put(channel(xyzRgba[corner + 4])).put(channel(xyzRgba[corner + 5]))
                  .put(channel(xyzRgba[corner + 6]));
        }
    }

    private static byte channel(float value) { return (byte) Math.clamp(Math.round(value * 255), 0, 255); }

    /** Mark all triangles so far as hidden-only. By default all triangles draw on visible surfaces only. */
    public void endHidden() {
        if (!triangles) { throw new IllegalStateException("Expected a triangle batch"); }
        firstVisible = points.position() / STRIDE;
    }

    /** Open the attachment pass lazily so an empty batch costs no Vulkan commands. */
    public Pass begin(VkCommandBuffer cmd, VulkanTarget target) {
        if (pass.cmd != null) { throw new IllegalStateException("Shape pass already open"); }
        pass.cmd = cmd;
        pass.target = target;
        return pass;
    }

    /** A single pass for ordered streams sharing this batch's pipelines, each with its own upload revision. */
    public static final class Pass implements AutoCloseable {
        private VkCommandBuffer cmd;
        private VulkanTarget target;
        private long buffer, pipeline;

        private Pass() { }

        public int draw(VulkanShapes stream, float[] view) {
            if (!stream.triangles) { throw new IllegalStateException("Expected a triangle batch"); }
            return stream.render(this, view, 0, 0, 0, 0, 0, stream.points.position() / STRIDE);
        }

        /** Zero coverage in premultiplied output adds light without darkening the scene under the triangle. */
        public int light(VulkanShapes stream, float[] view) {
            if (!stream.triangles) { throw new IllegalStateException("Expected a triangle batch"); }
            return stream.render(this, view, -1, 0, 0, 0, 0, stream.points.position() / STRIDE);
        }

        /** Multiple line colours can share a single vertex upload and attachment pass. */
        public void lines(VulkanShapes stream, float[] view, int first, int count, float r, float g, float b,
              float occluded) {
            java.util.Objects.checkFromIndexSize(first, count, stream.lineCount());
            stream.render(this, view, r, g, b, occluded, first * 2, count * 2);
        }

        public int range(VulkanShapes stream, float[] view, int first, int count) {
            if (stream.firstVisible != 0) { throw new IllegalStateException("Range contains hidden triangles"); }
            java.util.Objects.checkFromIndexSize(first, count, stream.triangleCount());
            return stream.render(this, view, 0, 0, 0, 0, 3 * first, 3 * count);
        }

        private void vertices(long handle, MemoryStack stack) {
            if (buffer == 0) {
                target.beginLines(cmd);
                VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            }
            if (buffer != handle) {
                vkCmdBindVertexBuffers(cmd, 0, stack.longs(handle), stack.longs(0));
                buffer = handle;
            }
        }

        private void draw(long handle, int first, int count) {
            if (pipeline != handle) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, handle);
                pipeline = handle;
            }
            vkCmdDraw(cmd, count, 1, first, 0);
        }

        @Override
        public void close() {
            if (buffer != 0) { target.end(cmd); }
            cmd = null;
            target = null;
            pipeline = buffer = 0;
        }
    }

    /** Call after the scene's final pass. The matrix uses positive Y up and reversed 0..1 depth. Colors are linear. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] view, float r, float g, float b, float occluded) {
        if (triangles) { throw new IllegalStateException("Expected a line batch"); }
        try (var group = begin(cmd, target)) {
            render(group, view, r, g, b, occluded, 0, points.position() / STRIDE);
        }
    }

    public int draw(VkCommandBuffer cmd, VulkanTarget target, float[] view) {
        try (var group = begin(cmd, target)) { return group.draw(this, view); }
    }

    /** Draw a single triangle stream at two intensities without duplicating its vertices. */
    public void ghost(VkCommandBuffer cmd, VulkanTarget target, float[] view, float occluded) {
        if (!triangles || firstVisible != 0) { throw new IllegalStateException("Expected one triangle range"); }
        if (points.position() == 0) { return; }
        try (var group = begin(cmd, target)) {
            render(group, view, 0, 0, 0, occluded, 0, points.position() / STRIDE);
        }
    }

    public int lineCount() {
        if (triangles) { throw new IllegalStateException("Expected a line batch"); }
        return points.position() / (2 * STRIDE);
    }

    public int triangleCount() {
        if (!triangles) { throw new IllegalStateException("Expected a triangle batch"); }
        return points.position() / (3 * STRIDE);
    }

    private int render(Pass group, float[] view, float r, float g, float b, float occluded, int first, int count) {
        if (group != pass || group.cmd == null) { throw new IllegalStateException("Wrong shape pass"); }
        if (count == 0) { return 0; }
        var cmd = group.cmd;
        var slot = slots.computeIfAbsent(cmd, ignored -> new VulkanBuffer.Vertices());
        try (var stack = MemoryStack.stackPush()) {
            group.vertices(slot.update(gpu, points, revision), stack);
            // A negative alpha selects vertex colors. Both pipelines share the push constant layout.
            int hiddenCount = occluded > 0 ? count : firstVisible;
            var constants = stack.mallocFloat(20);
            constants.put(0, view, 0, 16).put(16, r).put(17, g).put(18, b);
            constants.put(19, (triangles ? -1 : 1) * (occluded > 0 ? occluded : 1));
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, constants);
            if (hiddenCount > 0) {
                group.draw(hidden, first, hiddenCount);
                if (occluded > 0) {
                    vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, constants.put(19, triangles ? -1 : 1));
                }
            }
            if (firstVisible < count) { group.draw(visible, first + firstVisible, count - firstVisible); }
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
