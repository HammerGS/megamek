/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Quarter-resolution heat radiance. Extract using the composite's depth and mask, then blur in two directions. */
final class VulkanHeatGlow implements AutoCloseable {
    private static final int FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final long[] pipelines = new long[3];
    private final long[] frames = new long[2];
    private VulkanScreenFilter blur;
    private long pass;
    private VulkanImage source, work;
    private int width, height;

    VulkanHeatGlow(VulkanDevice gpu, long cache, long layout, ByteBuffer vertex, VulkanComposite.Heat heat) {
        this.gpu = gpu;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            blur = new VulkanScreenFilter(gpu, 2, VK_FILTER_LINEAR);
            pass = blur.colorPass(FORMAT, false, false);
            pipelines[0] = VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, heat.extract(),
                  VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default(),
                  VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, null,
                  VkPipelineColorBlendAttachmentState.calloc(1, stack).colorWriteMask(15));
            pipelines[1] = blur.pipeline(cache, pass, vertex, heat.horizontal(), false);
            pipelines[2] = blur.pipeline(cache, pass, vertex, heat.vertical(), false);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long sampler() { return blur.sampler(); }

    /** The owner drains submissions before changing scene resolution or retiring this board. */
    VulkanImage prepare(MemoryStack stack, VulkanTarget target) {
        int w = (target.width() + 3) / 4;
        int h = (target.height() + 3) / 4;
        if (source != null && width == w && height == h) { return source; }
        releaseTargets();
        width = w;
        height = h;
        try {
            int usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
            source = new VulkanImage(gpu, w, h, FORMAT, usage, VK_IMAGE_ASPECT_COLOR_BIT);
            work = new VulkanImage(gpu, w, h, FORMAT, usage, VK_IMAGE_ASPECT_COLOR_BIT);
            var result = stack.mallocLong(1);
            var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
                  .width(w).height(h).layers(1);
            for (int i = 0; i < frames.length; i++) {
                info.pAttachments(stack.longs((i == 0 ? source : work).view()));
                check(vkCreateFramebuffer(device, info, null, result), "Create heat glow framebuffer");
                frames[i] = result.get(0);
            }
            blur.inputs(source, work);
            return source;
        } catch (RuntimeException | Error failure) {
            releaseTargets();
            throw failure;
        }
    }

    void draw(MemoryStack stack, VkCommandBuffer cmd, VulkanTarget depth, long layout, long set, float[] field) {
        if (depth != null) { depth.filterDepth(stack, cmd, true); }
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, stack.longs(set), null);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, stack.floats(field));
        VulkanGraphicsPipeline.viewport(cmd, width, height, stack);
        var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass);
        info.renderArea().extent().set(width, height);
        for (int i = 0; i < pipelines.length; i++) {
            vkCmdBeginRenderPass(cmd, info.framebuffer(frames[i & 1]), VK_SUBPASS_CONTENTS_INLINE);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines[i]);
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
            if (i == 0) {
                if (depth != null) { depth.filterDepth(stack, cmd, false); }
                blur.bind(stack, cmd, width, height);
            }
        }
    }

    private void releaseTargets() {
        for (int i = 0; i < frames.length; i++) {
            vkDestroyFramebuffer(device, frames[i], null);
            frames[i] = 0;
        }
        if (work != null) { work.close(); work = null; }
        if (source != null) { source.close(); source = null; }
    }

    @Override
    public void close() {
        releaseTargets();
        for (long pipeline : pipelines) { vkDestroyPipeline(device, pipeline, null); }
        vkDestroyRenderPass(device, pass, null);
        if (blur != null) { blur.close(); }
    }
}
