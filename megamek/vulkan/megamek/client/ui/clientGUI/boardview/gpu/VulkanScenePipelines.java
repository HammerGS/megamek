/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.toolkit.UiScene.Blend;
import megamek.client.ui.toolkit.UiScene.Depth;
import megamek.client.ui.toolkit.UiScene.Mesh;
import megamek.client.ui.toolkit.UiScene.Primitive;
import megamek.client.ui.toolkit.UiScene.Program;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanGraphicsPipeline;
import org.megamek.render.vulkan.VulkanTarget;

/** Immutable pipelines live with the window. Returning to a view reuses its shaders and render states. */
final class VulkanScenePipelines implements AutoCloseable {
    private static final int GRAPHICS = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    private static final int[] FORMATS = { 0, VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32G32_SFLOAT,
          VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT };
    private final VulkanDevice gpu;
    private final long cache;
    private final VulkanTarget desktop;
    private final Map<Program, Pipeline> recent = new IdentityHashMap<>();
    private final List<Pipeline> pipelines = new ArrayList<>();
    private final List<Layout> layouts = new ArrayList<>();

    record Layout(long set, long pipeline, int images, boolean compute) { }

    record Pipeline(Class<?> owner, String name, Primitive primitive, int[] attributes, Blend blend,
          Depth depth, boolean cull, Layout layout, long handle) {
        boolean matches(Program program, Mesh mesh, Blend mode, Depth test) {
            return blend == mode && depth == test && cull == program.cull()
                  && (mesh == null ? primitive == null
                        : primitive == mesh.primitive && Arrays.equals(attributes, mesh.components));
        }
    }

    VulkanScenePipelines(VulkanDevice gpu, long cache, VulkanTarget desktop) {
        this.gpu = gpu;
        this.cache = cache;
        this.desktop = desktop;
    }

    void release(Program program) { recent.remove(program); }

    Pipeline pipeline(Program program, Mesh mesh, Blend blend, Depth depth) {
        var last = recent.get(program);
        if (last != null && last.matches(program, mesh, blend, depth)) { return last; }
        for (int i = 0; i < pipelines.size(); i++) {
            var entry = pipelines.get(i);
            if (entry.owner == program.owner() && entry.name.equals(program.name())
                  && entry.matches(program, mesh, blend, depth)) {
                recent.put(program, entry);
                return entry;
            }
        }
        var layout = layout(program.images.length, mesh == null);
        long handle = mesh == null
              ? VulkanDevice.computePipeline(gpu.handle(), cache, layout.pipeline, stage(program, "comp"))
              : graphics(program, mesh, blend, depth, layout.pipeline);
        var entry = new Pipeline(program.owner(), program.name(), mesh == null ? null : mesh.primitive,
              mesh == null ? null : mesh.components, blend, depth, program.cull(), layout, handle);
        pipelines.add(entry);
        recent.put(program, entry);
        return entry;
    }

    private static ByteBuffer stage(Program program, String suffix) {
        try {
            return VulkanDevice.readShader(program.owner(), program.shader(suffix));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Layout layout(int pages, boolean compute) {
        for (var layout : layouts) {
            if (layout.images == pages && layout.compute == compute) { return layout; }
        }
        try (var stack = MemoryStack.stackPush()) {
            var vk = gpu.handle();
            var bindings = VkDescriptorSetLayoutBinding.calloc(1 + pages + (compute ? 1 : 0), stack);
            bindings.get(0).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                  .stageFlags(compute ? VK_SHADER_STAGE_COMPUTE_BIT : GRAPHICS);
            for (int i = 1; i <= pages; i++) {
                bindings.get(i).binding(i).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                      .stageFlags(compute ? VK_SHADER_STAGE_COMPUTE_BIT : VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            if (compute) {
                bindings.get(pages + 1).binding(pages + 1).descriptorCount(1)
                      .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            var out = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(vk, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, out), "Create scene bindings");
            long set = out.get(0);
            try {
                var info = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(set));
                if (!compute) {
                    info.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT)
                          .size(2 * Float.BYTES));
                }
                check(vkCreatePipelineLayout(vk, info, null, out), "Create scene pipeline layout");
            } catch (RuntimeException failure) {
                vkDestroyDescriptorSetLayout(vk, set, null);
                throw failure;
            }
            var created = new Layout(set, out.get(0), pages, compute);
            layouts.add(created);
            return created;
        }
    }

    private long graphics(Program program, Mesh mesh, Blend blend, Depth depth, long layout) {
        try (var stack = MemoryStack.stackPush()) {
            boolean points = mesh.primitive == Primitive.POINTS;
            var binding = VkVertexInputBindingDescription.calloc(1, stack).stride(mesh.stride * Float.BYTES)
                  .inputRate(points ? VK_VERTEX_INPUT_RATE_INSTANCE : VK_VERTEX_INPUT_RATE_VERTEX);
            var attributes = VkVertexInputAttributeDescription.calloc(mesh.components.length, stack);
            int offset = 0;
            for (int i = 0; i < mesh.components.length; i++) {
                int width = mesh.components[i];
                attributes.get(i).location(i).format(FORMATS[width]).offset(offset);
                offset += width * Float.BYTES;
            }
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            int topology = switch (mesh.primitive) {
                case TRIANGLES -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
                case LINES -> VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
                // One four-corner instance per star. No optional largePoints feature or per-star CPU expansion.
                case POINTS -> VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
            };
            var test = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                  .depthTestEnable(depth != Depth.OFF).depthWriteEnable(depth == Depth.WRITE)
                  .depthCompareOp(VK_COMPARE_OP_GREATER_OR_EQUAL);
            var output = VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(15);
            if (blend != Blend.OPAQUE) {
                boolean additive = blend == Blend.ADD || blend == Blend.LIGHT;
                boolean straight = blend == Blend.ALPHA || blend == Blend.LIGHT;
                output.blendEnable(true).srcColorBlendFactor(straight ? VK_BLEND_FACTOR_SRC_ALPHA : VK_BLEND_FACTOR_ONE)
                      .dstColorBlendFactor(additive ? VK_BLEND_FACTOR_ONE : VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                      .srcAlphaBlendFactor(additive ? VK_BLEND_FACTOR_ZERO : VK_BLEND_FACTOR_ONE)
                      .dstAlphaBlendFactor(additive ? VK_BLEND_FACTOR_ONE : VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
            }
            return VulkanGraphicsPipeline.create(gpu, cache, desktop.canvasPass(), layout, stage(program, "vert"),
                  stage(program, "frag"), input, topology, test, output,
                  program.cull() ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE);
        }
    }

    @Override
    public void close() {
        for (var pipeline : pipelines) { vkDestroyPipeline(gpu.handle(), pipeline.handle, null); }
        for (var layout : layouts) {
            vkDestroyPipelineLayout(gpu.handle(), layout.pipeline, null);
            vkDestroyDescriptorSetLayout(gpu.handle(), layout.set, null);
        }
        pipelines.clear();
        layouts.clear();
        recent.clear();
    }
}
