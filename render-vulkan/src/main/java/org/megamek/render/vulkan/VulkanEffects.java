/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.IdentityHashMap;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** World-space effects. One mapped upload per frame slot, read-only scene depth, no picking writes. */
public final class VulkanEffects implements AutoCloseable {
    public enum Style {
        /** FLARE blends premultiplied colour: alpha 0 adds light, alpha 1 covers. */
        SMOKE, GLOW, PROJECTILE, BEAM, SPRAY, MIST, FLARE, SPLASH;

        private boolean additive() { return this == GLOW || this == PROJECTILE || this == BEAM; }
    }

    // Each quad has four perimeter vertices: position, UV, two effect parameters and packed RGBA8.
    private static final int STRIDE = 8 * Float.BYTES;
    private static final int QUAD = 4 * STRIDE;
    private static final int POSE = 12 * Float.BYTES;
    private final VulkanDevice gpu;
    private final long[] pipelines = new long[Style.values().length];
    private final IdentityHashMap<VkCommandBuffer, VulkanBuffer> slots = new IdentityHashMap<>();
    private final VulkanVolumes volumes;
    private long layout, models, volumePipeline, terrainPipeline;

    public VulkanEffects(VulkanDevice gpu, VulkanVolumes volumes) {
        this.gpu = gpu;
        this.volumes = volumes;
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var ranges = VkPushConstantRange.calloc(2, stack);
            ranges.get(0).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(64);
            ranges.get(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).offset(64).size(64);
            check(vkCreatePipelineLayout(gpu.handle(), VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(volumes.layout())).pPushConstantRanges(ranges), null, result), "Create effects layout");
            layout = result.get(0);
        }
    }

    public boolean ready(Style style) { return pipelines[style.ordinal()] != 0; }

    /** All quad types share one stream. Build a style only when the scene first needs it. */
    public void prepareQuad(Style style, long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment) {
        if (ready(style)) { return; }
        try (var stack = MemoryStack.stackPush()) {
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(QUAD)
                  .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var attributes = VkVertexInputAttributeDescription.calloc(7, stack);
            for (int i = 0; i < 4; i++) {
                attributes.get(i).location(i).offset(i * STRIDE).format(VK_FORMAT_R32G32B32_SFLOAT);
            }
            attributes.get(4).location(4).offset(16).format(VK_FORMAT_R32_SFLOAT);
            attributes.get(5).location(5).offset(20).format(VK_FORMAT_R32G32_SFLOAT);
            attributes.get(6).location(6).offset(28).format(VK_FORMAT_R8G8B8A8_UNORM);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true)
                  .depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
            var blend = VulkanGraphicsPipeline.premultiplied(stack);
            if (style != Style.FLARE) { blend.srcColorBlendFactor(VK_BLEND_FACTOR_SRC_ALPHA); }
            if (style.additive()) {
                blend.dstColorBlendFactor(VK_BLEND_FACTOR_ONE).srcAlphaBlendFactor(VK_BLEND_FACTOR_ZERO)
                      .dstAlphaBlendFactor(VK_BLEND_FACTOR_ONE);
            }
            pipelines[style.ordinal()] = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout,
                  vertex, fragment, input, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, depth, blend);
        }
    }

    public boolean modelsReady() { return models != 0; }

    public void prepareModels(long cache, VulkanTarget target, ByteBuffer modelVertex, ByteBuffer modelFragment,
          ByteBuffer volumeVertex, ByteBuffer volumeFragment) {
        if (modelsReady()) { return; }
        if (volumePipeline == 0) {
            volumePipeline = createVolumePipeline(cache, target.linePass(), volumeVertex, volumeFragment, 8, 1);
        }
        try (var stack = MemoryStack.stackPush()) {
            var bindings = VkVertexInputBindingDescription.calloc(2, stack);
            bindings.get(0).stride(7 * Float.BYTES);
            bindings.get(1).binding(1).stride(POSE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var body = VkVertexInputAttributeDescription.calloc(5, stack);
            body.get(0).format(VK_FORMAT_R32G32B32_SFLOAT);
            body.get(1).location(1).offset(12).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            for (int i = 0; i < 3; i++) {
                body.get(2 + i).location(2 + i).binding(1).offset(16 * i).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            }
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(bindings).pVertexAttributeDescriptions(body);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true)
                  .depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
            models = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, modelVertex, modelFragment,
                  input, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, depth,
                  VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(15));
        }
    }

    public boolean terrainReady() { return terrainPipeline != 0; }

    /** Only fire and hex smoke contribute to the second output, which the unit outline shader samples. */
    public void prepareTerrain(long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment) {
        if (!terrainReady()) {
            terrainPipeline = createVolumePipeline(cache, target.plumePass(), vertex, fragment, 7, 2);
        }
    }

    private long createVolumePipeline(long cache, long pass, ByteBuffer vertex, ByteBuffer fragment,
          int vectors, int outputs) {
        // Both volume types occupy one quad slot. Terrain leaves the final vec4 unbound.
        try (var stack = MemoryStack.stackPush()) {
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(QUAD)
                  .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var attributes = VulkanVolumes.attributes(stack, vectors);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            return VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, fragment, input,
                  VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default(),
                  VulkanGraphicsPipeline.premultiplied(stack, outputs), VK_CULL_MODE_FRONT_BIT);
        }
    }

    /** Static triangles in local coordinates, shared by all instances and frame slots. */
    public final class Model implements AutoCloseable {
        private final VulkanBuffer buffer;
        private final int points;

        public Model(float[] xyzRgba) {
            if (xyzRgba.length % (3 * 7) != 0) { throw new IllegalArgumentException("Expected triangle list"); }
            points = xyzRgba.length / 7;
            buffer = new VulkanBuffer(gpu, Math.multiplyExact(xyzRgba.length, Float.BYTES),
                  VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true);
            buffer.mapped().asFloatBuffer().put(xyzRgba);
        }

        @Override
        public void close() { buffer.close(); }
    }

    /** Groups borrow consecutive ranges in this slot. The caller has waited for the slot's previous use. */
    public Pass begin(VkCommandBuffer cmd, VulkanTarget target, int instances, int models, float[] view) {
        int bytes = Math.addExact(Math.multiplyExact(instances, QUAD), Math.multiplyExact(models, POSE));
        var buffer = VulkanBuffer.fit(gpu, slots.get(cmd), bytes, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        slots.put(cmd, buffer);
        try (var stack = MemoryStack.stackPush()) {
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, stack.mallocFloat(16).put(0, view, 0, 16));
        }
        return new Pass(cmd, target, buffer);
    }

    public final class Pass implements AutoCloseable {
        private final VkCommandBuffer cmd;
        private final VulkanTarget target;
        private final FloatBuffer vertices;
        private final long stream;
        private int offset;
        private boolean volumesBound, begun, plumes;

        private Pass(VkCommandBuffer cmd, VulkanTarget target, VulkanBuffer buffer) {
            this.cmd = cmd;
            this.target = target;
            stream = buffer.handle();
            vertices = buffer.mapped().asFloatBuffer();
        }

        /** Start lazily so a smoke-only scene still records one pass. The instance stream spans both passes. */
        private void begin(boolean terrain) {
            if (begun && plumes == terrain) { return; }
            if (begun) { target.end(cmd); }
            if (terrain) { target.beginPlumes(cmd); }
            else { target.beginLines(cmd); }
            plumes = terrain;
            begun = true;
        }

        /** Opaque instances precede the blended streams. Poses are the first three rows of affine matrices. */
        public int draw(Model model, float[] transforms, int count) {
            if (count == 0) { return 0; }
            if (offset > 0) { throw new IllegalStateException("Opaque effects must precede quads"); }
            begin(false);
            try (var stack = MemoryStack.stackPush()) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, models);
                vkCmdBindVertexBuffers(cmd, 0, stack.longs(model.buffer.handle(), stream),
                      stack.longs(0, vertices.position() * (long) Float.BYTES));
                vertices.put(transforms, 0, count * (POSE / Float.BYTES));
                vkCmdDraw(cmd, model.points, count, 0, 0);
            }
            return 1;
        }

        private void append(float[] source, int first, int count) {
            if (offset == 0) {
                try (var stack = MemoryStack.stackPush()) {
                    vkCmdBindVertexBuffers(cmd, 0, stack.longs(stream),
                          stack.longs(vertices.position() * (long) Float.BYTES));
                }
            }
            vertices.put(source, first * (QUAD / Float.BYTES), count * (QUAD / Float.BYTES));
        }

        public void light(float r, float g, float b) {
            try (var stack = MemoryStack.stackPush()) {
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 64, stack.floats(r, g, b));
            }
        }

        public int drawVolumes(float[] source, int count, float[] pixelToWorld) {
            return drawVolumes(volumePipeline, source, count, pixelToWorld);
        }

        /** Back-to-front terrain volumes, 32 floats per instance. The transform replaces the particle light. */
        public int drawTerrain(float[] source, int count, float[] pixelToWorld) {
            return drawVolumes(terrainPipeline, source, count, pixelToWorld);
        }

        private int drawVolumes(long pipeline, float[] source, int count, float[] pixelToWorld) {
            if (count == 0) { return 0; }
            if (pipeline == 0) { throw new IllegalStateException("Volume pipeline not prepared"); }
            begin(pipeline == terrainPipeline);
            append(source, 0, count);
            try (var stack = MemoryStack.stackPush()) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                if (!volumesBound) {
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                          stack.longs(volumes.descriptors(target, stack)), null);
                    volumesBound = true;
                }
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 64, stack.floats(pixelToWorld));
                vkCmdDraw(cmd, 14, count, 0, offset);
            }
            offset += count;
            return 1;
        }

        public int draw(Style style, float[] source, int first, int count) {
            if (count == 0) { return 0; }
            if (!ready(style)) { throw new IllegalStateException("Unprepared quad style " + style); }
            begin(false);
            append(source, first, count);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines[style.ordinal()]);
            vkCmdDraw(cmd, 4, count, 0, offset);
            offset += count;
            return 1;
        }

        @Override
        public void close() { if (begun) { target.end(cmd); } }
    }

    @Override
    public void close() {
        slots.values().forEach(VulkanBuffer::close);
        slots.clear();
        for (int i = 0; i < pipelines.length; i++) {
            vkDestroyPipeline(gpu.handle(), pipelines[i], null);
            pipelines[i] = 0;
        }
        vkDestroyPipeline(gpu.handle(), terrainPipeline, null);
        terrainPipeline = 0;
        vkDestroyPipeline(gpu.handle(), volumePipeline, null);
        volumePipeline = 0;
        vkDestroyPipeline(gpu.handle(), models, null);
        models = 0;
        vkDestroyPipelineLayout(gpu.handle(), layout, null);
        layout = 0;
    }
}
