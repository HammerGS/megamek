/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Offscreen color, object ID and depth for one frame slot. All recording and submission use the same graphics
 * queue. The caller owns the command buffer, readback buffer and completion fence. Retire only after completion.
 */
public final class VulkanTarget implements AutoCloseable {
    private static final int DEPTH = 2;
    private static final int[] FORMATS = { VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R32_UINT, VK_FORMAT_D32_SFLOAT };
    private static final int DRAW_STAGES = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
          | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int WRITES = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;

    private final VkDevice device;
    private final int width, height;
    private final VulkanImage[] images = new VulkanImage[FORMATS.length];
    private long pass, framebuffer;

    public VulkanTarget(VulkanDevice gpu, int width, int height) {
        if (width <= 0 || height <= 0) { throw new IllegalArgumentException("Empty Vulkan target"); }
        this.device = gpu.handle();
        this.width = width;
        this.height = height;
        try (var stack = MemoryStack.stackPush()) {
            var views = stack.mallocLong(images.length);
            for (int i = 0; i < images.length; i++) {
                int usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                      | (i == DEPTH ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
                images[i] = new VulkanImage(gpu, width, height, FORMATS[i], usage, aspect(i));
                views.put(i, images[i].view());
            }
            pass = createRenderPass();
            var result = stack.mallocLong(1);
            var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
                  .pAttachments(views).width(width).height(height).layers(1);
            check(vkCreateFramebuffer(device, info, null, result), "Create offscreen framebuffer");
            framebuffer = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public long renderPass() { return pass; }
    public long colorImage() { return images[0].handle(); }
    public int width() { return width; }
    public int height() { return height; }

    private static int aspect(int i) { return i == DEPTH ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT; }

    private long createRenderPass() {
        try (var stack = MemoryStack.stackPush()) {
            var attachments = VkAttachmentDescription.calloc(FORMATS.length, stack);
            for (int i = 0; i < FORMATS.length; i++) {
                attachments.get(i).format(FORMATS[i]).samples(VK_SAMPLE_COUNT_1_BIT)
                      .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                      .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                      .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            }
            var colors = VkAttachmentReference.calloc(2, stack);
            colors.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            colors.get(1).attachment(1).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            var depth = VkAttachmentReference.calloc(stack).attachment(DEPTH)
                  .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .colorAttachmentCount(colors.remaining()).pColorAttachments(colors).pDepthStencilAttachment(depth);

            // Discard old contents only after previous draws and copies. The final layout transitions make
            // stored attachment data available to the subsequent copies without per-image barriers.
            var deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(DRAW_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT).srcAccessMask(WRITES)
                  .dstStageMask(DRAW_STAGES).dstAccessMask(WRITES | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                        | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL).srcStageMask(DRAW_STAGES).srcAccessMask(WRITES)
                  .dstStageMask(VK_PIPELINE_STAGE_TRANSFER_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            var result = stack.mallocLong(1);
            var info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments)
                  .pSubpasses(subpass).pDependencies(deps);
            check(vkCreateRenderPass(device, info, null, result), "Create offscreen render pass");
            return result.get(0);
        }
    }

    public void begin(VkCommandBuffer cmd) {
        try (var stack = MemoryStack.stackPush()) {
            var clear = VkClearValue.calloc(FORMATS.length, stack);
            clear.get(0).color().float32(0, .035f).float32(1, .055f).float32(2, .075f).float32(3, 1f);
            clear.get(1).color().uint32(0, 0);
            clear.get(DEPTH).depthStencil().depth(1f);
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass)
                  .framebuffer(framebuffer).pClearValues(clear);
            info.renderArea().extent().set(width, height);
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
        }
    }

    public void end(VkCommandBuffer cmd) { vkCmdEndRenderPass(cmd); }

    /**
     * After end(), copy three tight four-byte planes (RGBA, unsigned ID, float depth) to the supplied byte
     * offset. The caller must synchronize transfer writes before reading or reusing the destination range.
     */
    public void copyTo(VkCommandBuffer cmd, long buffer, long offset) {
        long bytes = (long) width * height * Integer.BYTES;
        if (offset < 0 || (offset & 3) != 0 || offset > Long.MAX_VALUE - images.length * bytes) {
            throw new IllegalArgumentException("Invalid readback offset");
        }
        try (var stack = MemoryStack.stackPush()) {
            var region = VkBufferImageCopy.calloc(1, stack);
            region.imageExtent().set(width, height, 1);
            region.imageSubresource().layerCount(1);
            for (int i = 0; i < images.length; i++) {
                region.bufferOffset(offset + i * bytes);
                region.imageSubresource().aspectMask(aspect(i));
                vkCmdCopyImageToBuffer(cmd, images[i].handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, region);
            }
        }
    }

    @Override
    public void close() {
        vkDestroyFramebuffer(device, framebuffer, null);
        vkDestroyRenderPass(device, pass, null);
        framebuffer = pass = 0;
        for (var image : images) { if (image != null) { image.close(); } }
    }
}
