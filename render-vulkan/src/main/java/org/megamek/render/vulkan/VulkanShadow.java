/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Single-sample depth map written and sampled on one graphics queue. Retire it after the last reader finishes. */
public final class VulkanShadow implements AutoCloseable {
    private static final int FORMAT = VK_FORMAT_D32_SFLOAT;
    private static final int READ_ONLY = VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL;
    private static final int DEPTH_STAGES = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
          | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;

    private static final int MAP_STAGES = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | DEPTH_STAGES;
    private static final int MAP_ACCESS = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
          | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;

    private final VulkanDevice gpu;
    private final int size;
    private final VulkanImage depth;
    private VulkanBuffer cache;
    private boolean cached;
    private long pass, overlay, framebuffer;

    public VulkanShadow(VulkanDevice gpu, int size) {
        this(gpu, size, false);
    }

    public VulkanShadow(VulkanDevice gpu, int size, boolean dynamic) {
        this.gpu = gpu;
        var device = gpu.handle();
        this.size = size;
        int usage = VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (dynamic) { usage |= VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT; }
        depth = new VulkanImage(gpu, size, size, FORMAT, usage, VK_IMAGE_ASPECT_DEPTH_BIT);
        try (var stack = MemoryStack.stackPush()) {
            var attachment = VkAttachmentDescription.calloc(1, stack).format(FORMAT).samples(VK_SAMPLE_COUNT_1_BIT)
                  .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                  .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                  .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(READ_ONLY);
            var ref = VkAttachmentReference.calloc(stack).attachment(0)
                  .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .pDepthStencilAttachment(ref);

            // Any receiver can sample any texel. Keep both dependencies framebuffer-global.
            var deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(MAP_STAGES).srcAccessMask(MAP_ACCESS)
                  .dstStageMask(DEPTH_STAGES)
                  .dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                  .srcStageMask(DEPTH_STAGES).srcAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                  .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);

            var result = stack.mallocLong(1);
            var info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachment)
                  .pSubpasses(subpass).pDependencies(deps);
            check(vkCreateRenderPass(device, info, null, result), "Create shadow render pass");
            pass = result.get(0);
            if (dynamic) {
                // The framebuffer and depth pipelines remain compatible. Change only how the pass starts.
                attachment.loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).initialLayout(READ_ONLY);
                check(vkCreateRenderPass(device, info, null, result), "Create unit shadow pass");
                overlay = result.get(0);
            }
            var frame = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
                  .pAttachments(stack.longs(depth.view())).width(size).height(size).layers(1);
            check(vkCreateFramebuffer(device, frame, null, result), "Create shadow framebuffer");
            framebuffer = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public long renderPass() { return pass; }
    public long view() { return depth.view(); }
    public int size() { return size; }

    /** Refit the static map. Its depth stays intact until the first dynamic overlay. */
    public void begin(VkCommandBuffer cmd) {
        cached = false;
        begin(cmd, pass);
    }

    /** Remove the previous casters, then draw the new poses anywhere in the map. */
    public void beginOverlay(VkCommandBuffer cmd, int x, int y, int width, int height) {
        if (overlay == 0) { throw new IllegalStateException("No dynamic shadow pass"); }
        boolean restore = width > 0 && height > 0;
        if (restore && (x < 0 || y < 0 || x > size - width || y > size - height)) {
            throw new IllegalArgumentException("Invalid shadow restore rectangle");
        }
        if (!cached) {
            // Empty rosters and sensor contacts need no backup. A refit already erased the old casters.
            if (cache == null) {
                cache = new VulkanBuffer(gpu, Math.multiplyExact(Math.multiplyExact(size, size), Float.BYTES),
                      VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
            }
            copy(cmd, true, 0, 0, size, size);
            cached = true;
        } else if (restore) {
            copy(cmd, false, x, y, width, height);
        }
        begin(cmd, overlay);
    }

    private void copy(VkCommandBuffer cmd, boolean save, int x, int y, int width, int height) {
        try (var stack = MemoryStack.stackPush()) {
            int layout = save ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
            int access = save ? VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_TRANSFER_WRITE_BIT;
            var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(depth.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(READ_ONLY).newLayout(layout).srcAccessMask(MAP_ACCESS).dstAccessMask(access);
            image.subresourceRange().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).levelCount(1).layerCount(1);
            // This map is shared across frames. Wait for both depth stores and all previous shadow samples.
            vkCmdPipelineBarrier(cmd, MAP_STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, image);

            var region = VkBufferImageCopy.calloc(1, stack).bufferOffset(((long) y * size + x) * Float.BYTES)
                  .bufferRowLength(size);
            region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
            region.imageOffset().set(x, y, 0);
            region.imageExtent().set(width, height, 1);
            VkBufferMemoryBarrier.Buffer saved = null;
            int destinations = MAP_STAGES;
            if (save) {
                vkCmdCopyImageToBuffer(cmd, depth.handle(), layout, cache.handle(), region);
                saved = VkBufferMemoryBarrier.calloc(1, stack).sType$Default().buffer(cache.handle()).size(cache.size())
                      .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                      .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                destinations |= VK_PIPELINE_STAGE_TRANSFER_BIT;
            } else {
                vkCmdCopyBufferToImage(cmd, cache.handle(), depth.handle(), layout, region);
            }
            image.oldLayout(layout).newLayout(READ_ONLY).srcAccessMask(access).dstAccessMask(MAP_ACCESS);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, destinations, 0, null, saved, image);
        }
    }

    private void begin(VkCommandBuffer cmd, long renderPass) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(renderPass).framebuffer(framebuffer);
            if (renderPass == pass) {
                var clear = VkClearValue.calloc(1, stack);
                clear.get(0).depthStencil().depth(1f);
                info.pClearValues(clear);
            }
            info.renderArea().extent().set(size, size);
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
        }
    }

    public void end(VkCommandBuffer cmd) { vkCmdEndRenderPass(cmd); }

    @Override
    public void close() {
        var device = gpu.handle();
        vkDestroyFramebuffer(device, framebuffer, null);
        vkDestroyRenderPass(device, overlay, null);
        vkDestroyRenderPass(device, pass, null);
        framebuffer = pass = overlay = 0;
        if (cache != null) {
            cache.close();
            cache = null;
        }
        depth.close();
    }
}
