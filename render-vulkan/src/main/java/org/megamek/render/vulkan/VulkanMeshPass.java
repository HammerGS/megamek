/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.megamek.render.InstancePass;

/**
 * Draw compatible meshes using GPU-written visibility and instance counts. Wireframe pulls packed vertices
 * through the original index stream. Offsets are byte offsets into the arena.
 */
public final class VulkanMeshPass implements AutoCloseable {
    private static final int COMMAND_SIZE = InstancePass.COMMAND_WORDS * Integer.BYTES;
    private static final int INSTANCE_SIZE = InstancePass.INSTANCE_FLOATS * Float.BYTES;
    private static final int CAMERA_BYTES = 32 * Float.BYTES;
    private final VkDevice device;
    private final int limit;
    private final long materials;
    private enum Input { MESH, WIREFRAME, UNIT }
    private final boolean wireframe;
    private long layout, pipeline;

    public VulkanMeshPass(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials textures,
          ByteBuffer vertex, ByteBuffer fragment, boolean depthOnly) {
        this(gpu, cache, renderPass, textures, vertex, fragment, depthOnly, 0);
    }

    /** Set 1, when present, belongs to the current target and is rebound after a resize. */
    public VulkanMeshPass(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials textures,
          ByteBuffer vertex, ByteBuffer fragment, boolean depthOnly, long snapshotLayout) {
        this(gpu, cache, renderPass, textures, vertex, fragment, depthOnly, snapshotLayout, Input.MESH);
    }

    /** Treat each index as a separate triangle corner. Set 1 supplies the original vertex storage buffer. */
    public static VulkanMeshPass wireframe(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials textures,
          ByteBuffer vertex, ByteBuffer fragment, long vertexLayout) {
        if (vertexLayout == 0) { throw new IllegalArgumentException("Missing wireframe vertex layout"); }
        return new VulkanMeshPass(gpu, cache, renderPass, textures, vertex, fragment, false, vertexLayout, Input.WIREFRAME);
    }

    /** All four instance columns are needed for tilted units. Their solid shadow uses only the vertex stage. */
    public static VulkanMeshPass units(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials textures,
          ByteBuffer vertex, ByteBuffer fragment) {
        return new VulkanMeshPass(gpu, cache, renderPass, textures, vertex, fragment, fragment == null, 0, Input.UNIT);
    }

    boolean wireframe() { return wireframe; }

    private VulkanMeshPass(VulkanDevice gpu, long cache, long renderPass, VulkanMaterials textures,
          ByteBuffer vertex, ByteBuffer fragment, boolean depthOnly, long set1Layout, Input input) {
        wireframe = input == Input.WIREFRAME;
        materials = textures.set();
        device = gpu.handle();
        limit = gpu.indirectLimit();
        long vert = 0, frag = 0;
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT)
                  .size(CAMERA_BYTES);
            var sets = set1Layout == 0 ? stack.longs(textures.layout()) : stack.longs(textures.layout(), set1Layout);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(sets).pPushConstantRanges(range), null, result), "Create mesh layout");
            layout = result.get(0);

            vert = VulkanDevice.shaderModule(device, vertex);
            boolean solidDepth = depthOnly && input == Input.UNIT;
            var stages = VkPipelineShaderStageCreateInfo.calloc(solidDepth ? 1 : 2, stack);
            var main = stack.UTF8("main");
            stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vert).pName(main);
            if (!solidDepth) {
                frag = VulkanDevice.shaderModule(device, fragment);
                stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(frag).pName(main);
            }

            var bindings = VkVertexInputBindingDescription.calloc(2, stack);
            bindings.get(0).binding(0).stride(wireframe ? Integer.BYTES : 16 * Float.BYTES)
                  .inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
            bindings.get(1).binding(1).stride(INSTANCE_SIZE).inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            int instance = wireframe ? 1 : 5;
            var attributes = VkVertexInputAttributeDescription.calloc(instance + (input == Input.UNIT ? 4 : 3), stack);
            attributes.get(0).binding(0).location(0).offset(0)
                  .format(wireframe ? VK_FORMAT_R32_UINT : VK_FORMAT_R32G32B32_SFLOAT);
            if (!wireframe) {
                attributes.get(1).binding(0).location(1).offset(12).format(VK_FORMAT_R32G32B32_SFLOAT);
                attributes.get(2).binding(0).location(2).offset(24).format(VK_FORMAT_R32G32_SFLOAT);
                attributes.get(3).binding(0).location(3).offset(32).format(VK_FORMAT_R32G32B32A32_SFLOAT);
                attributes.get(4).binding(0).location(4).offset(48).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            }
            attributes.get(instance).binding(1).location(14).offset(0).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            attributes.get(instance + 1).binding(1).location(15).offset(16).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            attributes.get(instance + 2).binding(1).location(12).offset(48).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            if (input == Input.UNIT) {
                attributes.get(instance + 3).binding(1).location(13).offset(32).format(VK_FORMAT_R32G32B32A32_SFLOAT);
            }
            if (solidDepth) {
                // Just the position and the four transform records.
                for (int i = 0; i < 4; i++) { attributes.get(i + 1).set(attributes.get(instance + i)); }
                attributes.limit(5);
            } else if (depthOnly) {
                // The cutout shadow pass uses neither normal nor object ID.
                attributes.get(1).set(attributes.get(6));
                attributes.limit(6);
            }
            var inputs = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(bindings).pVertexAttributeDescriptions(attributes);
            var assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                  .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            var viewport = VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
            var dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
                  .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            var raster = VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                  .polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE)
                  .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE).lineWidth(1);
            var sampling = VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                  .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            var depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().depthTestEnable(true)
                  .depthWriteEnable(true).depthCompareOp(depthOnly ? VK_COMPARE_OP_LESS : VK_COMPARE_OP_GREATER);
            var blend = VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default();
            if (!depthOnly) {
                var outputs = VkPipelineColorBlendAttachmentState.calloc(2, stack);
                for (int i = 0; i < outputs.capacity(); i++) {
                    outputs.get(i).colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                          | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
                }
                blend.pAttachments(outputs);
            }
            var pipelineInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack).sType$Default().pStages(stages)
                  .pVertexInputState(inputs).pInputAssemblyState(assembly).pViewportState(viewport)
                  .pDynamicState(dynamic).pRasterizationState(raster).pMultisampleState(sampling)
                  .pDepthStencilState(depth).pColorBlendState(blend).layout(layout).renderPass(renderPass);
            check(vkCreateGraphicsPipelines(device, cache, pipelineInfo, null, result), "Create mesh pipeline");
            pipeline = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        } finally {
            vkDestroyShaderModule(device, frag, null);
            vkDestroyShaderModule(device, vert, null);
        }
    }

    public void bind(VkCommandBuffer cmd, int width, int height, float[] camera) {
        bind(cmd, width, height, camera, 0);
    }

    public void bind(VkCommandBuffer cmd, int width, int height, float[] camera, long set1) {
        if (wireframe && set1 == 0) { throw new IllegalArgumentException("Missing wireframe vertex set"); }
        try (var stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            var sets = set1 == 0 ? stack.longs(materials) : stack.longs(materials, set1);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, sets, null);
            var viewport = VkViewport.calloc(1, stack).width(width).height(height).maxDepth(1);
            vkCmdSetViewport(cmd, 0, viewport);
            var scissor = VkRect2D.calloc(1, stack);
            scissor.extent().set(width, height);
            vkCmdSetScissor(cmd, 0, scissor);
            var bytes = stack.malloc(CAMERA_BYTES);
            bytes.asFloatBuffer().put(camera, 0, CAMERA_BYTES / Float.BYTES);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, bytes);
        }
    }

    /**
     * Pass null for offsets when commands already carry firstInstance. Otherwise commands must carry zero and
     * each offset is the corresponding first instance in the compacted stream. No GPU counters cross to the CPU.
     */
    int draw(VkCommandBuffer cmd, long buffer, long vertices, long indices, long instances,
          long commands, int first, int end, int[] offsets) {
        try (var stack = MemoryStack.stackPush()) {
            if (!wireframe) { vkCmdBindIndexBuffer(cmd, buffer, indices, VK_INDEX_TYPE_UINT32); }
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(buffer, buffer), stack.longs(wireframe ? indices : vertices, instances));
            var binding = stack.longs(buffer);
            var offset = stack.mallocLong(1);
            int calls = 0;
            while (first < end) {
                int draws = Math.min(limit, end - first);
                if (offsets != null) {
                    offset.put(0, instances + (long) offsets[first] * INSTANCE_SIZE);
                    vkCmdBindVertexBuffers(cmd, 1, binding, offset);
                    draws = 1;
                }
                long at = commands + (long) first * COMMAND_SIZE;
                if (wireframe) {
                    // The non-indexed commands use four words with one padding word for the shared cull pass.
                    vkCmdDrawIndirect(cmd, buffer, at, draws, COMMAND_SIZE);
                } else {
                    vkCmdDrawIndexedIndirect(cmd, buffer, at, draws, COMMAND_SIZE);
                }
                first += draws;
                calls++;
            }
            return calls;
        }
    }

    @Override
    public void close() {
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
        pipeline = layout = 0;
    }
}
