/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Single-sample depth map written and sampled on one graphics queue. Retire it after the last reader finishes. */
public final class VulkanShadow implements AutoCloseable {
    private static final int FORMAT = VK_FORMAT_D32_SFLOAT;
    private static final int DEPTH_STAGES = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
          | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;

    private final VkDevice device;
    private final int size;
    private final VulkanImage depth;
    private long pass, framebuffer;

    public VulkanShadow(VulkanDevice gpu, int size) {
        this.device = gpu.handle();
        this.size = size;
        depth = new VulkanImage(gpu, size, size, FORMAT,
              VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
        try (var stack = MemoryStack.stackPush()) {
            var attachment = VkAttachmentDescription.calloc(1, stack).format(FORMAT).samples(VK_SAMPLE_COUNT_1_BIT)
                  .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                  .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                  .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
            var ref = VkAttachmentReference.calloc(stack).attachment(0)
                  .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .pDepthStencilAttachment(ref);

            // Any receiver can sample any texel. Keep both dependencies framebuffer-global.
            var deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | DEPTH_STAGES)
                  .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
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

    public void begin(VkCommandBuffer cmd) {
        try (var stack = MemoryStack.stackPush()) {
            var clear = VkClearValue.calloc(1, stack);
            clear.get(0).depthStencil().depth(1f);
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass)
                  .framebuffer(framebuffer).pClearValues(clear);
            info.renderArea().extent().set(size, size);
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
        }
    }

    public void end(VkCommandBuffer cmd) { vkCmdEndRenderPass(cmd); }

    @Override
    public void close() {
        vkDestroyFramebuffer(device, framebuffer, null);
        vkDestroyRenderPass(device, pass, null);
        framebuffer = pass = 0;
        depth.close();
    }
}
