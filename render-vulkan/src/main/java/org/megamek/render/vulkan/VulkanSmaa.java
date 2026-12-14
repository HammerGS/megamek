/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * SMAA 1x over display-encoded colour. The three passes share one immutable descriptor set per
 * target size. They never bind depth or IDs. The caller draws text and selection overlays afterwards.
 */
public final class VulkanSmaa implements AutoCloseable {
    private static final int AREA_BYTES = 160 * 560 * 2;
    private static final int SEARCH_BYTES = 64 * 16;
    private static final int SAMPLE = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    private static final int BINDINGS = 5;
    private static final int RGBA = VK_FORMAT_R8G8B8A8_UNORM;
    private static final int RG = VK_FORMAT_R8G8_UNORM;

    private final VulkanDevice gpu;
    private final VkDevice device;
    private final long cache;
    private final long[] passes = new long[3], pipelines = new long[3];
    private long descriptors, layout, sampler;
    private VulkanImage area, search;
    private VulkanBuffer staging;
    private VkCommandBuffer uploaded, lastDraw;
    private Targets targets;

    public VulkanSmaa(VulkanDevice gpu, long cache) {
        this.gpu = gpu;
        device = gpu.handle();
        this.cache = cache;
    }

    public boolean ready() { return pipelines[2] != 0; }

    /** Called on first use. The first frame transfers both tables without a separate submission or fence wait. */
    public void prepare(ByteBuffer vertex, ByteBuffer edges, ByteBuffer weights, ByteBuffer blend,
          byte[] areaTable, byte[] searchTable) {
        if (ready()) { return; }
        if (areaTable.length != AREA_BYTES || searchTable.length != SEARCH_BYTES) {
            throw new IllegalArgumentException("Invalid SMAA lookup table size");
        }
        try (var stack = MemoryStack.stackPush()) {
            area = VulkanImage.sprite(gpu, 160, 560, 1, RG);
            search = VulkanImage.sprite(gpu, 64, 16, 1, VK_FORMAT_R8_UNORM);
            staging = new VulkanBuffer(gpu, AREA_BYTES + SEARCH_BYTES, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
            staging.mapped().put(0, areaTable).put(AREA_BYTES, searchTable);
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(BINDINGS, stack);
            for (int i = 0; i < BINDINGS; i++) {
                bindings.get(i).binding(i).descriptorCount(1).descriptorType(SAMPLE).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create SMAA descriptors");
            descriptors = result.get(0);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR)
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, result), "Create SMAA sampler");
            sampler = result.get(0);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).size(16);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result), "Create SMAA layout");
            layout = result.get(0);
            createPass(0, RG, vertex, edges);
            createPass(1, RGBA, vertex, weights);
            createPass(2, RGBA, vertex, blend);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void createPass(int index, int format, ByteBuffer vertex, ByteBuffer fragment) {
        boolean output = index == 2;
        int stage = output ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        int access = output ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_SHADER_READ_BIT;
        int draw = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, write = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        try (var stack = MemoryStack.stackPush()) {
            // Only edge detection discards fragments. The remaining passes overwrite their entire targets.
            var color = VkAttachmentDescription.calloc(1, stack).format(format).samples(VK_SAMPLE_COUNT_1_BIT)
                  .loadOp(index == 0 ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                  .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                  .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                  .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                  .finalLayout(output ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .colorAttachmentCount(1).pColorAttachments(VkAttachmentReference.calloc(1, stack)
                        .attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL));
            var deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(stage | draw).srcAccessMask(access | write).dstStageMask(draw).dstAccessMask(write);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                  .srcStageMask(draw).srcAccessMask(write).dstStageMask(stage).dstAccessMask(access);
            var result = stack.mallocLong(1);
            check(vkCreateRenderPass(device, VkRenderPassCreateInfo.calloc(stack).sType$Default()
                  .pAttachments(color).pSubpasses(subpass).pDependencies(deps), null, result), "Create SMAA pass");
            passes[index] = result.get(0);
            pipelines[index] = VulkanGraphicsPipeline.create(gpu, cache, passes[index], layout, vertex, fragment,
                  VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default(), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                  null, VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(15));
        }
    }

    /** One render target per session. A resize or a replacement snapshot retires previous submissions first. */
    public int draw(VkCommandBuffer cmd, VulkanTarget target, boolean enabled) {
        // Re-recording this slot proves its previous submission and all earlier queue users have finished.
        if (staging != null && uploaded == cmd) {
            staging.close();
            staging = null;
        }
        if (!enabled) {
            if (targets != null && lastDraw == cmd) { releaseTargets(); }
            return 0;
        }
        if (!ready()) { throw new IllegalStateException("SMAA has not been prepared"); }
        int width = target.width(), height = target.height();
        try (var stack = MemoryStack.stackPush()) {
            if (uploaded == null) {
                area.copy(stack, cmd, staging.handle(), 0);
                search.copy(stack, cmd, staging.handle(), AREA_BYTES);
                uploaded = cmd;
            }
            var scene = target.copyColor(cmd);
            if (targets == null || targets.scene != scene || targets.output != target.color()) {
                releaseTargets();
                targets = new Targets(scene, target.color(), width, height);
            }
            lastDraw = cmd;
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, stack.longs(targets.set), null);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0,
                  stack.floats(1f / width, 1f / height, width, height));
            VulkanGraphicsPipeline.viewport(cmd, width, height, stack);
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().pClearValues(VkClearValue.calloc(1, stack));
            info.renderArea().extent().set(width, height);
            for (int i = 0; i < passes.length; i++) {
                info.renderPass(passes[i]).framebuffer(targets.frames[i]);
                vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines[i]);
                vkCmdDraw(cmd, 3, 1, 0, 0);
                vkCmdEndRenderPass(cmd);
            }
        }
        return passes.length;
    }

    private final class Targets implements AutoCloseable {
        private final VulkanImage scene, output;
        private final long[] frames = new long[3];
        private VulkanImage edges, weights;
        private long pool, set;

        Targets(VulkanImage scene, VulkanImage output, int width, int height) {
            this.scene = scene;
            this.output = output;
            try (var stack = MemoryStack.stackPush()) {
                int usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
                edges = new VulkanImage(gpu, width, height, RG, usage, VK_IMAGE_ASPECT_COLOR_BIT);
                weights = new VulkanImage(gpu, width, height, RGBA, usage, VK_IMAGE_ASPECT_COLOR_BIT);
                var result = stack.mallocLong(1);
                var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().width(width).height(height).layers(1);
                var views = stack.mallocLong(1);
                for (int i = 0; i < frames.length; i++) {
                    var image = i == 0 ? edges : i == 1 ? weights : output;
                    info.renderPass(passes[i]).pAttachments(views.put(0, image.view()));
                    check(vkCreateFramebuffer(device, info, null, result), "Create SMAA framebuffer");
                    frames[i] = result.get(0);
                }
                var sizes = VkDescriptorPoolSize.calloc(1, stack).type(SAMPLE).descriptorCount(BINDINGS);
                check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                      .maxSets(1).pPoolSizes(sizes), null, result), "Create SMAA descriptor pool");
                pool = result.get(0);
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result), "Allocate SMAA descriptors");
                set = result.get(0);
                var sources = new VulkanImage[] { scene, edges, area, search, weights };
                var writes = VkWriteDescriptorSet.calloc(BINDINGS, stack);
                for (int i = 0; i < BINDINGS; i++) {
                    var source = VkDescriptorImageInfo.calloc(1, stack).imageView(sources[i].view())
                          .sampler(sampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1)
                          .descriptorType(SAMPLE).pImageInfo(source);
                }
                vkUpdateDescriptorSets(device, writes, null);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        @Override
        public void close() {
            vkDestroyDescriptorPool(device, pool, null);
            for (long frame : frames) { vkDestroyFramebuffer(device, frame, null); }
            if (weights != null) { weights.close(); }
            if (edges != null) { edges.close(); }
        }
    }

    private void releaseTargets() {
        if (targets != null) { targets.close(); targets = null; }
    }

    @Override
    public void close() {
        releaseTargets();
        if (staging != null) { staging.close(); staging = null; }
        if (search != null) { search.close(); search = null; }
        if (area != null) { area.close(); area = null; }
        for (int i = 0; i < passes.length; i++) {
            vkDestroyPipeline(device, pipelines[i], null);
            vkDestroyRenderPass(device, passes[i], null);
            pipelines[i] = passes[i] = 0;
        }
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroySampler(device, sampler, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
        layout = sampler = descriptors = 0;
    }
}
