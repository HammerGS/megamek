/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.GlyphAtlas.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.ui.Widget;

/** One ordered batch of rectangles, lines and glyphs on projected and screen layers. */
public final class VulkanUi implements AutoCloseable {
    private static final int STRIDE = 12 * Integer.BYTES;
    private static final float[] PIXELS = { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -1, -1, 0, 1 };
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final GlyphAtlas atlas;
    private final boolean depth;
    private final IdentityHashMap<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private final List<Layer> layers = new ArrayList<>();
    private VulkanImage masks;
    private long sampler, setLayout, pool, set, layout, pipeline;
    private VulkanSceneSamples scene;
    private long surfaceLayout, surfacePipeline;
    private long uploaded = -1;
    private int appendRow;

    public VulkanUi(VulkanDevice gpu, long cache, VulkanTarget target, GlyphAtlas atlas) throws IOException {
        var vertex = VulkanDevice.readShader(VulkanUi.class, "ui.vert");
        var fragment = VulkanDevice.readShader(VulkanUi.class, "ui.frag");
        this.gpu = gpu;
        this.atlas = atlas;
        device = gpu.handle();
        depth = target.hasDepth();
        try (var stack = MemoryStack.stackPush()) {
            masks = VulkanImage.materialArray(gpu, SIZE, SIZE, LEVELS, 1, VK_FORMAT_R8_UNORM);
            descriptors(stack);
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(16 * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(range), null, result), "Create UI layout");
            layout = result.get(0);
            var blend = VulkanGraphicsPipeline.premultiplied(stack);
            // One pipeline handles both world labels and foreground UI. The latter uses the near plane.
            var test = depth ? VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(true).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL) : null;
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, depth ? target.linePass() : target.uiPass(),
                  layout, vertex, fragment, input(stack, false), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, test, blend);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private static VkPipelineVertexInputStateCreateInfo input(MemoryStack stack, boolean surface) {
        var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(STRIDE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
        var attributes = VkVertexInputAttributeDescription.calloc(surface ? 6 : 4, stack);
        attributes.get(0).location(0).format(VK_FORMAT_R32G32B32A32_SFLOAT);
        attributes.get(1).location(1).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(4 * Float.BYTES);
        attributes.get(2).location(2).format(VK_FORMAT_R32_UINT).offset(8 * Float.BYTES);
        attributes.get(3).location(3).format(VK_FORMAT_R32_SFLOAT).offset(9 * Float.BYTES);
        if (surface) {
            attributes.get(4).location(4).format(VK_FORMAT_R32_SINT).offset(10 * Float.BYTES);
            attributes.get(5).location(5).format(VK_FORMAT_R32_SFLOAT).offset(11 * Float.BYTES);
        }
        return VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
              .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
    }

    /** A projected layer can borrow the sampled scene and decide visibility against the read-only depth attachment. */
    public void surface(long cache, VulkanTarget target, VulkanSceneSamples samples, ByteBuffer vertex, ByteBuffer fragment) {
        try (var stack = MemoryStack.stackPush()) {
            var ranges = VkPushConstantRange.calloc(2, stack);
            ranges.get(0).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(64);
            ranges.get(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).offset(64).size(64);
            var result = stack.mallocLong(1);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(setLayout, samples.descriptors())).pPushConstantRanges(ranges), null, result),
                  "Create UI surface layout");
            surfaceLayout = result.get(0);
            surfacePipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), surfaceLayout,
                  vertex, fragment, input(stack, true), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP,
                  VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default(),
                  VulkanGraphicsPipeline.premultiplied(stack));
            scene = samples;
        }
    }

    private void descriptors(MemoryStack stack) {
        var result = stack.mallocLong(1);
        var info = VkSamplerCreateInfo.calloc(stack).sType$Default()
              .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR)
              .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR).maxLod(LEVELS - 1)
              .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
        check(vkCreateSampler(device, info, null, result), "Create UI sampler");
        sampler = result.get(0);
        int type = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        var binding = VkDescriptorSetLayoutBinding.calloc(1, stack).descriptorType(type).descriptorCount(1)
              .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
        check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
              .pBindings(binding), null, result), "Create UI descriptors");
        setLayout = result.get(0);
        var sizes = VkDescriptorPoolSize.calloc(1, stack).type(type).descriptorCount(1);
        check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1)
              .pPoolSizes(sizes), null, result), "Create UI pool");
        pool = result.get(0);
        check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
              .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), result), "Allocate UI descriptors");
        set = result.get(0);
        var image = VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(masks.view())
              .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        vkUpdateDescriptorSets(device, VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(set)
              .descriptorCount(1).descriptorType(type).pImageInfo(image), null);
    }

    /** A retained group of quads, with either framebuffer pixels or a caller-supplied projection. */
    public static final class Layer implements Widget.Canvas {
        private ByteBuffer instances = allocate(STRIDE * 128);
        private long revision;
        private float[] projection;
        private int owner;
        private float clearance;
        private boolean world, sceneDepth;
        private float z = 1;
        private float offsetX, offsetY;

        private Layer() { }

        /** Borrow a column-major clip transform through draw(). Null restores top-left framebuffer pixels. */
        public void projection(float[] matrix) {
            if (matrix != null && matrix.length != 16) { throw new IllegalArgumentException("Expected a 4x4 matrix"); }
            projection = matrix;
            offsetX = offsetY = 0;
            world = sceneDepth = false;
        }

        /** Move a retained pixel layer without changing its vertices or atlas. */
        public void offset(float x, float y) {
            projection(null);
            offsetX = x;
            offsetY = y;
        }

        /** Borrow a Y-up world transform with reversed depth. The scene can occlude this layer without changing picks. */
        public void worldProjection(float[] matrix, boolean sceneDepth) {
            if (matrix.length < 16) { throw new IllegalArgumentException("Expected a 4x4 matrix"); }
            projection = matrix;
            world = true;
            this.sceneDepth = sceneDepth;
        }

        /** World elevation with a custom transform, otherwise reversed depth in [0,1] for a pixel layer. */
        public void elevation(float value) { z = value; }

        /** Application-defined surface sample key and vertical clearance of subsequent quads. */
        public void surface(int key, float height) {
            owner = key;
            clearance = height;
        }
        public boolean empty() { return instances.position() == 0; }

        private static ByteBuffer allocate(int bytes) {
            return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        }

        public void clear() {
            instances.clear();
            z = 1;
            owner = 0;
            clearance = 0;
            revision++;
        }

        @Override
        public void rectangle(float x, float y, float width, float height, int argb) {
            quad(x, y, width, height, WHITE, WHITE, WHITE, WHITE, argb);
        }

        /** A solid segment in layer coordinates. Reuse the UV slot for its perpendicular and white texel. */
        public void line(float x, float y, float endX, float endY, float width, int argb) {
            line(x, y, endX, endY, width, width, argb);
        }

        /** A tapered segment. A negative first UV distinguishes the end/start width ratio from a texture lookup. */
        public void line(float x, float y, float endX, float endY, float width, float endWidth, int argb) {
            float dx = endX - x, dy = endY - y;
            float length = (float) Math.hypot(dx, dy);
            if (!(length > 0 && width > 0 && endWidth > 0)) { return; }
            float scale = width / length;
            quad(x, y, dx, dy, -endWidth / width, -dy * scale, dx * scale, WHITE, argb);
        }

        @Override
        public void quad(float x, float y, float width, float height, float u0, float v0, float u1, float v1, int argb) {
            if (instances.remaining() < STRIDE) {
                instances = allocate(Math.multiplyExact(instances.capacity(), 2)).put(instances.flip());
            }
            instances.putFloat(x).putFloat(y).putFloat(width).putFloat(height)
                  .putFloat(u0).putFloat(v0).putFloat(u1).putFloat(v1).putInt(argb).putFloat(z)
                  .putInt(owner).putFloat(clearance);
            revision++;
        }
    }

    /** Layers are composited in insertion order, with independent instance uploads. */
    public Layer addLayer() {
        var layer = new Layer();
        layers.add(layer);
        return layer;
    }

    /** One call after the scene. Each VulkanCommands slot waits on its own fence before reusing mapped data. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target) {
        draw(cmd, target, null);
    }

    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] inverse) {
        int first = 0;
        while (first < layers.size() && layers.get(first).empty()) { first++; }
        if (first == layers.size()) { return; }
        var slot = slots.computeIfAbsent(cmd, ignored -> new Slot());
        try (var stack = MemoryStack.stackPush()) {
            if (uploaded != atlas.revision()) {
                slot.upload(cmd, stack, atlas.resetSince(uploaded) ? 0 : appendRow);
                uploaded = atlas.revision();
                appendRow = atlas.appendRow();
            }
            if (depth) { target.beginLines(cmd); }
            else { target.beginUi(cmd); }
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            long bound = 0;
            var matrix = stack.mallocFloat(16);
            var handle = stack.mallocLong(1);
            var offset = stack.longs(0);
            for (int i = first; i < layers.size(); i++) {
                var layer = layers.get(i);
                if (layer.empty()) { continue; }
                if (layer.projection != null) {
                    matrix.put(0, layer.projection, 0, 16);
                    if (layer.world) {
                        // Glyphs run down from a baseline. Reflect input Y and clip-space output Y.
                        for (int j = 0; j < 16; j++) {
                            if ((j / 4 == 1) != (j % 4 == 1)) { matrix.put(j, -matrix.get(j)); }
                        }
                    }
                    if (!layer.sceneDepth) {
                        for (int row = 2; row < 16; row += 4) { matrix.put(row, matrix.get(row + 1)); }
                    }
                } else {
                    float width = target.width(), height = target.height();
                    matrix.put(0, PIXELS).put(0, 2f / width).put(5, 2f / height);
                    matrix.put(12, (2 * layer.offsetX - width) / width);
                    matrix.put(13, (2 * layer.offsetY - height) / height);
                }
                boolean surface = layer.world && inverse != null;
                long next = surface ? surfaceLayout : layout;
                if (bound != next) {
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, surface ? surfacePipeline : pipeline);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, next, 0,
                          surface ? stack.longs(set, scene.set()) : stack.longs(set), null);
                    if (surface) { vkCmdPushConstants(cmd, next, VK_SHADER_STAGE_FRAGMENT_BIT, 64, stack.floats(inverse)); }
                    bound = next;
                }
                vkCmdPushConstants(cmd, next, VK_SHADER_STAGE_VERTEX_BIT, 0, matrix);
                vkCmdBindVertexBuffers(cmd, 0, handle.put(0, slot.vertices(i, layer)), offset);
                vkCmdDraw(cmd, 4, layer.instances.position() / STRIDE, 0, 0);
            }
            target.end(cmd);
        }
    }

    private final class Slot {
        private final List<VulkanBuffer.Vertices> layers = new ArrayList<>();
        private VulkanBuffer staging;

        long vertices(int index, Layer layer) {
            while (layers.size() <= index) { layers.add(new VulkanBuffer.Vertices()); }
            return layers.get(index).update(gpu, layer.instances, layer.revision);
        }

        void upload(VkCommandBuffer cmd, MemoryStack stack, int firstRow) {
            int bytes = 0;
            var regions = VkBufferImageCopy.calloc(LEVELS, stack);
            for (int level = 0; level < LEVELS; level++) {
                var region = regions.get(level).bufferOffset(bytes);
                region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(1);
                // The first edited row may share a mip texel with the last retained row.
                int top = firstRow >> level;
                int rows = atlas.rows(level) - top;
                region.imageOffset().y(top);
                region.imageExtent().set(SIZE >> level, rows, 1);
                bytes += (SIZE >> level) * rows;
            }
            staging = VulkanBuffer.fit(gpu, staging, bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            for (int level = 0; level < LEVELS; level++) {
                var mip = atlas.mask(level);
                int start = (firstRow >> level) * (SIZE >> level);
                staging.mapped().put((int) regions.get(level).bufferOffset(), mip, start, mip.remaining() - start);
            }
            var barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(masks.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(firstRow == 0 ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(LEVELS).layerCount(1);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                  VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            vkCmdCopyBufferToImage(cmd, staging.handle(), masks.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
            barrier.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                  0, null, null, barrier);
        }

        void close() {
            layers.forEach(VulkanBuffer.Vertices::close);
            if (staging != null) { staging.close(); }
        }
    }

    @Override
    public void close() {
        slots.values().forEach(Slot::close);
        slots.clear();
        vkDestroyPipeline(device, surfacePipeline, null);
        vkDestroyPipelineLayout(device, surfaceLayout, null);
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, setLayout, null);
        vkDestroySampler(device, sampler, null);
        if (masks != null) { masks.close(); }
        pipeline = layout = pool = setLayout = sampler = 0;
        surfacePipeline = surfaceLayout = 0;
    }
}
