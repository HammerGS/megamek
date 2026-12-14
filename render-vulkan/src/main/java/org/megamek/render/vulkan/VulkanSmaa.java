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
    private static final int RGBA = VK_FORMAT_R8G8B8A8_UNORM;
    private static final int RG = VK_FORMAT_R8G8_UNORM;

    private final VulkanDevice gpu;
    private final VkDevice device;
    private final long cache;
    private final long[] passes = new long[3], pipelines = new long[3];
    private VulkanScreenFilter filter;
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
            filter = new VulkanScreenFilter(gpu, 5, VK_FILTER_LINEAR);
            createPass(0, RG, vertex, edges);
            createPass(1, RGBA, vertex, weights);
            createPass(2, RGBA, vertex, blend);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private void createPass(int index, int format, ByteBuffer vertex, ByteBuffer fragment) {
        // Only edge detection discards fragments. The other passes cover every pixel.
        passes[index] = filter.colorPass(format, index == 0, index == 2);
        pipelines[index] = filter.pipeline(cache, passes[index], vertex, fragment, false);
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
            filter.bind(stack, cmd, width, height);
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
                filter.inputs(scene, edges, area, search, weights);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        @Override
        public void close() {
            for (long frame : frames) { vkDestroyFramebuffer(device, frame, null); }
            if (weights != null) { weights.close(); }
            if (edges != null) { edges.close(); }
        }
    }

    /** Retire commands that use the old attachments before releasing them. */
    public void releaseTargets() {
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
        if (filter != null) { filter.close(); filter = null; }
        uploaded = lastDraw = null;
    }
}
