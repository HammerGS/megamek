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

/** One ordered batch of rectangles, lines and glyphs on projected and screen layers. */
public final class VulkanUi implements AutoCloseable {
    private static final int STRIDE = 10 * Integer.BYTES;
    private static final float[] PIXELS = { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -1, -1, 0, 1 };
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final GlyphAtlas atlas;
    private final boolean depth;
    private final IdentityHashMap<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private final List<Layer> layers = new ArrayList<>();
    private VulkanImage masks;
    private long sampler, setLayout, pool, set, layout, pipeline;
    private long uploaded = -1;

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
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(STRIDE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var attributes = VkVertexInputAttributeDescription.calloc(4, stack);
            attributes.get(0).location(0).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            attributes.get(1).location(1).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(4 * Float.BYTES);
            attributes.get(2).location(2).format(VK_FORMAT_R32_UINT).offset(8 * Float.BYTES);
            attributes.get(3).location(3).format(VK_FORMAT_R32_SFLOAT).offset(9 * Float.BYTES);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            var blend = VulkanGraphicsPipeline.premultiplied(stack);
            // One pipeline handles both world labels and foreground UI. The latter uses the near plane.
            var test = depth ? VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(true).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL) : null;
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, depth ? target.linePass() : target.uiPass(),
                  layout, vertex, fragment, input, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, test, blend);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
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
    public static final class Layer implements GlyphAtlas.Sink {
        private ByteBuffer instances = allocate(STRIDE * 128);
        private long revision;
        private float[] projection;
        private boolean world, sceneDepth;
        private float z = 1;

        private Layer() { }

        /** Borrow a column-major clip transform through draw(). Null restores top-left framebuffer pixels. */
        public void projection(float[] matrix) {
            if (matrix != null && matrix.length != 16) { throw new IllegalArgumentException("Expected a 4x4 matrix"); }
            projection = matrix;
            world = sceneDepth = false;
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
        public boolean empty() { return instances.position() == 0; }

        private static ByteBuffer allocate(int bytes) {
            return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        }

        public void clear() {
            instances.clear();
            z = 1;
            revision++;
        }

        public void rectangle(float x, float y, float width, float height, int argb) {
            quad(x, y, width, height, WHITE, WHITE, WHITE, WHITE, argb);
        }

        /** A solid segment in layer coordinates. Reuse the UV slot for its perpendicular and white texel. */
        public void line(float x, float y, float endX, float endY, float width, int argb) {
            float dx = endX - x, dy = endY - y;
            float length = (float) Math.hypot(dx, dy);
            if (!(length > 0 && width > 0)) { return; }
            float scale = width / length;
            quad(x, y, dx, dy, -1, -dy * scale, dx * scale, WHITE, argb);
        }

        @Override
        public void quad(float x, float y, float width, float height, float u0, float v0, float u1, float v1, int argb) {
            if (instances.remaining() < STRIDE) {
                instances = allocate(Math.multiplyExact(instances.capacity(), 2)).put(instances.flip());
            }
            instances.putFloat(x).putFloat(y).putFloat(width).putFloat(height)
                  .putFloat(u0).putFloat(v0).putFloat(u1).putFloat(v1).putInt(argb).putFloat(z);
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
        int first = 0;
        while (first < layers.size() && layers.get(first).empty()) { first++; }
        if (first == layers.size()) { return; }
        var slot = slots.computeIfAbsent(cmd, ignored -> new Slot());
        try (var stack = MemoryStack.stackPush()) {
            if (uploaded != atlas.revision()) {
                slot.upload(cmd, stack);
                uploaded = atlas.revision();
            }
            if (depth) { target.beginLines(cmd); }
            else { target.beginUi(cmd); }
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, stack.longs(set), null);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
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
                    matrix.put(0, PIXELS).put(0, 2f / target.width()).put(5, 2f / target.height());
                }
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, matrix);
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

        void upload(VkCommandBuffer cmd, MemoryStack stack) {
            int bytes = 0;
            var regions = VkBufferImageCopy.calloc(LEVELS, stack);
            for (int level = 0; level < LEVELS; level++) {
                var region = regions.get(level).bufferOffset(bytes);
                region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level).layerCount(1);
                region.imageExtent().set(SIZE >> level, atlas.rows(level), 1);
                bytes += (SIZE >> level) * atlas.rows(level);
            }
            staging = VulkanBuffer.fit(gpu, staging, bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            for (int level = 0; level < LEVELS; level++) {
                var mip = atlas.mask(level);
                staging.mapped().put((int) regions.get(level).bufferOffset(), mip, 0, mip.remaining());
            }
            var barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(masks.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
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
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, setLayout, null);
        vkDestroySampler(device, sampler, null);
        if (masks != null) { masks.close(); }
        pipeline = layout = pool = setLayout = sampler = 0;
    }
}
