/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * FSR 1 on the encoded scene. EASU reconstructs the colour at display resolution. RCAS writes sharpened
 * colour and point-sampled scene depth to the native framebuffer before any display-space overlays.
 */
public final class VulkanFsr implements AutoCloseable {
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final long cache;
    private VulkanScreenFilter filter;
    private long pass, easu, rcas, frame;
    private VulkanTarget scene;
    private VulkanImage expanded;
    private int width, height;

    public VulkanFsr(VulkanDevice gpu, long cache) {
        this.gpu = gpu;
        this.device = gpu.handle();
        this.cache = cache;
    }

    public boolean enabled() { return scene != null; }

    public boolean ready() { return rcas != 0; }

    /** Pipelines persist for the window lifetime. The display does not allocate or sample object IDs. */
    public void prepare(VulkanTarget output, ByteBuffer vertex, ByteBuffer expand, ByteBuffer sharpen) {
        if (ready()) { return; }
        try {
            filter = new VulkanScreenFilter(gpu, output.hasIds() ? 4 : 3, VK_FILTER_NEAREST);
            pass = filter.colorPass(VK_FORMAT_R8G8B8A8_UNORM, false, false);
            easu = filter.pipeline(cache, pass, vertex, expand, false);
            rcas = filter.pipeline(cache, output.renderPass(), vertex, sharpen, true);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public VulkanTarget scene(VulkanTarget output) { return scene == null ? output : scene; }

    public boolean matches(VulkanTarget output, int w, int h) {
        if (w == output.width() && h == output.height()) { return scene == null; }
        return scene != null && scene.width() == w && scene.height() == h
              && width == output.width() && height == output.height();
    }

    /** Retire previous submissions first. A slider edit can reuse the full-size colour attachment. */
    public void resize(VulkanTarget output, int w, int h) {
        if (matches(output, w, h)) { return; }
        if (w == output.width() && h == output.height()) {
            releaseTargets();
            return;
        }
        if (!ready()) { throw new IllegalStateException("Missing FSR pipelines"); }
        if (width != output.width() || height != output.height()) { releaseTargets(); }
        if (scene == null) { scene = output.scaled(w, h); }
        else { scene.resize(w, h); }
        if (expanded == null) {
            width = output.width();
            height = output.height();
            int usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
            expanded = new VulkanImage(gpu, width, height, VK_FORMAT_R8G8B8A8_UNORM, usage, VK_IMAGE_ASPECT_COLOR_BIT);
            try (var stack = MemoryStack.stackPush()) {
                var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().width(width).height(height).layers(1)
                      .renderPass(pass).pAttachments(stack.longs(expanded.view()));
                var result = stack.mallocLong(1);
                check(vkCreateFramebuffer(device, info, null, result), "Create FSR framebuffer");
                frame = result.get(0);
            }
        }
        if (scene.hasIds()) { filter.inputs(scene.color(), expanded, scene.depth(), scene.ids()); }
        else { filter.inputs(scene.color(), expanded, scene.depth()); }
    }

    public int draw(VkCommandBuffer cmd, VulkanTarget output) {
        if (scene == null) { return 0; }
        try (var stack = MemoryStack.stackPush()) {
            scene.filterLayout(stack, cmd, true);
            filter.bind(stack, cmd, width, height);
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass).framebuffer(frame);
            info.renderArea().extent().set(width, height);
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, easu);
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
            output.begin(cmd);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, rcas);
            vkCmdDraw(cmd, 3, 1, 0, 0);
            output.end(cmd);
            scene.filterLayout(stack, cmd, false);
        }
        return 2;
    }

    private void releaseTargets() {
        vkDestroyFramebuffer(device, frame, null);
        frame = 0;
        if (expanded != null) { expanded.close(); expanded = null; }
        if (scene != null) { scene.close(); scene = null; }
    }

    @Override
    public void close() {
        releaseTargets();
        vkDestroyPipeline(device, easu, null);
        vkDestroyPipeline(device, rcas, null);
        vkDestroyRenderPass(device, pass, null);
        pass = easu = rcas = 0;
        if (filter != null) { filter.close(); filter = null; }
    }
}
