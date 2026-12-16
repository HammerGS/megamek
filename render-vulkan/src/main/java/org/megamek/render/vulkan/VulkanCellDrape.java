/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * World triangles over the finished scene, each vertex tagged with the cell whose pattern its triangle carries. The
 * caller's shaders draw the pattern from a table of one 32-bit word per cell (set 0, binding 0, fragment stage) and
 * {@link #CONSTANTS} push-constant floats shared by both stages. Tested against the scene's reversed depth, never
 * writing it; the fragment stage outputs premultiplied linear colour. Vertices are x, y, z, cell x, cell y.
 */
public final class VulkanCellDrape implements AutoCloseable {
    public static final int VERTEX_FLOATS = 5;
    public static final int CONSTANTS = 32;
    private static final int STRIDE = VERTEX_FLOATS * Float.BYTES;
    private static final int STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;

    private final VulkanDevice gpu;
    private final VkDevice device;
    private final IdentityHashMap<VkCommandBuffer, Slot> slots = new IdentityHashMap<>();
    private ByteBuffer vertices = ByteBuffer.allocateDirect(64 * STRIDE).order(ByteOrder.nativeOrder());
    private int[] cells = new int[0];
    private long descriptors, layout, pipeline, geometryRevision, cellRevision;

    public VulkanCellDrape(VulkanDevice gpu, long cache, VulkanTarget target, ByteBuffer vertex, ByteBuffer fragment) {
        this.gpu = gpu;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var binding = VkDescriptorSetLayoutBinding.calloc(1, stack).binding(0)
                  .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)
                  .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(binding), null, result), "Create drape descriptors");
            descriptors = result.get(0);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(STAGES).size(CONSTANTS * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result),
                  "Create drape layout");
            layout = result.get(0);
            var stream = VkVertexInputBindingDescription.calloc(1, stack).stride(STRIDE);
            var attributes = VkVertexInputAttributeDescription.calloc(2, stack);
            attributes.get(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT);
            attributes.get(1).location(1).offset(3 * Float.BYTES).format(VK_FORMAT_R32G32_SFLOAT);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(stream).pVertexAttributeDescriptions(attributes);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(true).depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), layout, vertex, fragment, input,
                  VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, depth, VulkanGraphicsPipeline.premultiplied(stack));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Replaces the triangles: {@code floats} values of {@code source}, {@link #VERTEX_FLOATS} per vertex. */
    public void geometry(float[] source, int floats) {
        if (floats < 0 || floats > source.length || floats % (3 * VERTEX_FLOATS) != 0) {
            throw new IllegalArgumentException("Invalid drape triangles");
        }
        int bytes = Math.multiplyExact(floats, Float.BYTES);
        if (vertices.capacity() < bytes) {
            vertices = ByteBuffer.allocateDirect(Math.max(bytes, 2 * vertices.capacity())).order(ByteOrder.nativeOrder());
        }
        vertices.clear();
        vertices.asFloatBuffer().put(source, 0, floats);
        vertices.position(bytes);
        geometryRevision++;
    }

    /** Replaces the table of one word per cell; the array is copied. */
    public void cells(int[] words) {
        cells = words.clone();
        cellRevision++;
    }

    public int triangleCount() {
        return vertices.position() / (3 * STRIDE);
    }

    /** Opens its own attachment pass; call outside any other. Returns the draw calls recorded. */
    public int draw(VkCommandBuffer cmd, VulkanTarget target, float[] constants) {
        if (constants.length != CONSTANTS) { throw new IllegalArgumentException("Invalid drape constants"); }
        if (vertices.position() == 0 || cells.length == 0) { return 0; }
        try (var stack = MemoryStack.stackPush()) {
            var slot = slots.computeIfAbsent(cmd, ignored -> new Slot());
            long buffer = slot.update(stack);
            target.beginLines(cmd);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, stack.longs(slot.set), null);
            vkCmdPushConstants(cmd, layout, STAGES, 0, stack.floats(constants));
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(buffer), stack.longs(0));
            vkCmdDraw(cmd, vertices.position() / STRIDE, 1, 0, 0);
            target.end(cmd);
        }
        return 1;
    }

    /** One per command buffer: its fence has retired before the buffers or the descriptor set change. */
    private final class Slot implements AutoCloseable {
        private final VulkanBuffer.Vertices geometry = new VulkanBuffer.Vertices();
        private VulkanBuffer table, bound;
        private long pool, set, version = -1;

        Slot() {
            try (var stack = MemoryStack.stackPush()) {
                var result = stack.mallocLong(1);
                var sizes = VkDescriptorPoolSize.calloc(1, stack).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                      .descriptorCount(1);
                check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                      .maxSets(1).pPoolSizes(sizes), null, result), "Create drape descriptor pool");
                pool = result.get(0);
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result),
                      "Allocate drape descriptors");
                set = result.get(0);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        long update(MemoryStack stack) {
            if (version != cellRevision) {
                int bytes = Math.multiplyExact(cells.length, Integer.BYTES);
                table = VulkanBuffer.fit(gpu, table, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
                table.mapped().asIntBuffer().put(cells);
                version = cellRevision;
                if (bound != table) {
                    var write = VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(set).dstBinding(0)
                          .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                          .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(table.handle())
                                .range(VK_WHOLE_SIZE));
                    vkUpdateDescriptorSets(device, write, null);
                    bound = table;
                }
            }
            return geometry.update(gpu, vertices, geometryRevision);
        }

        @Override
        public void close() {
            geometry.close();
            if (table != null) { table.close(); }
            if (pool != 0) { vkDestroyDescriptorPool(device, pool, null); }
        }
    }

    @Override
    public void close() {
        slots.values().forEach(Slot::close);
        slots.clear();
        if (pipeline != 0) { vkDestroyPipeline(device, pipeline, null); }
        if (layout != 0) { vkDestroyPipelineLayout(device, layout, null); }
        if (descriptors != 0) { vkDestroyDescriptorSetLayout(device, descriptors, null); }
        pipeline = layout = descriptors = 0;
    }
}
