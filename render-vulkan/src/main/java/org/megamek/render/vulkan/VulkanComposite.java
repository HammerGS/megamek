/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Fullscreen triangle over a completed scene. Fragment set 0 provides an optional table of 32-bit words at binding 0,
 * reversed depth at binding 1 (input attachment 0) and the encoded UNORM scene color at binding 2.
 * For a mask overlay, bindings 1 through 4 are sampled scene depth, mask IDs, mask depth and plume opacity.
 * Output linear color to the sRGB view. Depth and IDs are preserved.
 */
public final class VulkanComposite implements AutoCloseable {
    private static final int SAMPLE = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    private static final int FLOATS = 32;
    private static final int[] NO_TABLE = {};

    private final VulkanDevice gpu;
    private final VkDevice device;
    private final VulkanTarget mask;
    private final int[] types;
    private final IdentityHashMap<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private long descriptors, sampler, layout, pipeline;

    public VulkanComposite(VulkanDevice gpu, long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment) {
        this(gpu, cache, target, vertex, fragment, null);
    }

    /** A mask overlay blends premultiplied linear color directly without copying the scene color. */
    public VulkanComposite(VulkanDevice gpu, long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment,
          VulkanTarget mask) {
        this.mask = mask;
        types = mask == null
              ? new int[] { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT, SAMPLE }
              : new int[] { VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, SAMPLE, SAMPLE, SAMPLE, SAMPLE };
        this.gpu = gpu;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(types.length, stack);
            for (int i = 0; i < types.length; i++) {
                bindings.get(i).binding(i).descriptorType(types[i]).descriptorCount(1)
                      .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create composite descriptors");
            descriptors = result.get(0);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_NEAREST).magFilter(VK_FILTER_NEAREST)
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, result), "Create composite sampler");
            sampler = result.get(0);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                  .size(FLOATS * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result),
                  "Create composite layout");
            layout = result.get(0);
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, vertex, fragment,
                  VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default(),
                  VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                  VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default(),
                  mask == null ? VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(15)
                        : VulkanGraphicsPipeline.premultiplied(stack));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** A screen filter using push constants alone leaves the storage buffer unbound. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] parameters) {
        draw(cmd, target, parameters, NO_TABLE, 0);
    }

    /** Borrow the table just written by the scene sampling pass. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] parameters, VulkanSceneSamples samples) {
        draw(cmd, target, parameters, NO_TABLE, 0, 0, 0, target.width(), target.height(), samples.table(), null);
    }

    /** Call once per command recording outside a pass. Change revision whenever the table contents change. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] parameters, int[] data, long revision) {
        draw(cmd, target, parameters, data, revision, 0, 0, target.width(), target.height(), null, null);
    }

    /** The mask is at display resolution. Its plume image belongs to the scene before any upscaling. */
    public void drawMask(VkCommandBuffer cmd, VulkanTarget target, VulkanTarget scene, float[] parameters,
          int[] data, long revision, int x, int y, int width, int height) {
        draw(cmd, target, parameters, data, revision, x, y, width, height, null, scene.plumeOpacity());
    }

    private void draw(VkCommandBuffer cmd, VulkanTarget target, float[] parameters, int[] data, long revision,
          int x, int y, int width, int height, VulkanBuffer shared, VulkanImage opacity) {
        if (parameters.length != FLOATS || (mask != null && data.length == 0)) {
            throw new IllegalArgumentException("Invalid composite data");
        }
        try (var stack = MemoryStack.stackPush()) {
            var slot = slots.get(cmd);
            if (slot == null) {
                slot = new Slot(stack);
                slots.put(cmd, slot);
            }
            var color = mask == null ? target.copyColor(cmd) : mask.mask();
            slot.update(stack, target.depth(), color, data, revision, shared, opacity);
            target.beginLines(cmd);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            if (width != target.width() || height != target.height()) {
                var scissor = VkRect2D.calloc(1, stack);
                scissor.offset().set(x, y);
                scissor.extent().set(width, height);
                vkCmdSetScissor(cmd, 0, scissor);
            }
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, stack.longs(slot.set), null);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, stack.floats(parameters));
            vkCmdDraw(cmd, 3, 1, 0, 0);
            target.end(cmd);
        }
    }

    /** The slot's fence has retired before either its mapped table or its descriptor set is changed. */
    private final class Slot implements AutoCloseable {
        private long pool, set, version;
        private VulkanBuffer table, shared;
        private int words;
        private VulkanImage depth, color, opacity;

        Slot(MemoryStack stack) {
            var sizes = VkDescriptorPoolSize.calloc(types.length, stack);
            for (int i = 0; i < types.length; i++) { sizes.get(i).type(types[i]).descriptorCount(1); }
            var result = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .maxSets(1).pPoolSizes(sizes), null, result), "Create composite descriptor pool");
            pool = result.get(0);
            try {
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result),
                      "Allocate composite descriptors");
                set = result.get(0);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        void update(MemoryStack stack, VulkanImage depth, VulkanImage color, int[] data, long revision,
              VulkanBuffer shared, VulkanImage opacity) {
            int bytes = Math.multiplyExact(data.length, Integer.BYTES);
            if (data.length > 0 && (words != data.length || version != revision)) {
                table = VulkanBuffer.fit(gpu, table, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
                table.mapped().asIntBuffer().put(data);
                version = revision;
            }
            if (words == data.length && this.depth == depth && this.color == color && this.shared == shared
                  && this.opacity == opacity) { return; }
            var writes = VkWriteDescriptorSet.calloc(types.length, stack);
            for (int i = 0; i < types.length; i++) {
                writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1).descriptorType(types[i]);
            }
            if (shared != null) {
                writes.get(0).pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(shared.handle()).range(VK_WHOLE_SIZE));
            } else if (data.length == 0) {
                writes.position(1);
            } else {
                writes.get(0).pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(table.handle()).range(bytes));
            }
            writes.get(1).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(depth.view())
                  .sampler(mask == null ? VK_NULL_HANDLE : sampler)
                  .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
            writes.get(2).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(color.view()).sampler(sampler)
                  .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            if (mask != null) {
                writes.get(3).pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(mask.depth().view())
                      .sampler(sampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                // Bind the already sampled depth as a valid unused descriptor on frames without plumes.
                writes.get(4).pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                      .imageView((opacity == null ? mask.depth() : opacity).view())
                      .sampler(sampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            }
            vkUpdateDescriptorSets(device, writes, null);
            words = data.length;
            this.shared = shared;
            this.depth = depth;
            this.color = color;
            this.opacity = opacity;
        }

        @Override
        public void close() {
            vkDestroyDescriptorPool(device, pool, null);
            if (table != null) { table.close(); }
        }
    }

    @Override
    public void close() {
        slots.values().forEach(Slot::close);
        slots.clear();
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
        vkDestroySampler(device, sampler, null);
        pipeline = layout = descriptors = sampler = 0;
    }
}
