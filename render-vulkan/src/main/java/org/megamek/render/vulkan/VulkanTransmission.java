/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Light passing through static translucent casters. Multiply their transmittances in linear colour once per sun
 * refit. The filter samples opaque depth instead of borrowing its attachment, so it can use a smaller extent.
 */
public final class VulkanTransmission implements AutoCloseable {
    private final VulkanDevice gpu;
    private final VulkanImage image;
    private final int size;
    private VulkanMeshPass filter;
    private long pass, framebuffer;

    VulkanTransmission(VulkanDevice gpu, long cache, int size, VulkanMaterials materials,
          ByteBuffer vertex, ByteBuffer fragment) {
        this.gpu = gpu;
        this.size = size;
        var device = gpu.handle();
        int format = VK_FORMAT_R8G8B8A8_UNORM;
        image = new VulkanImage(gpu, size, size, format, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
              VK_IMAGE_ASPECT_COLOR_BIT);
        try (var stack = MemoryStack.stackPush()) {
            var attachment = VkAttachmentDescription.calloc(1, stack).format(format).samples(VK_SAMPLE_COUNT_1_BIT)
                  .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                  .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                  .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            var ref = VkAttachmentReference.calloc(1, stack).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .colorAttachmentCount(1).pColorAttachments(ref);
            var deps = VkSubpassDependency.calloc(2, stack);
            int stage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            int access = VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | stage)
                  .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                  .dstStageMask(stage).dstAccessMask(access);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                  .srcStageMask(stage).srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                  .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            var result = stack.mallocLong(1);
            var info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachment)
                  .pSubpasses(subpass).pDependencies(deps);
            check(vkCreateRenderPass(device, info, null, result), "Create transmission render pass");
            pass = result.get(0);
            var frame = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
                  .pAttachments(stack.longs(image.view())).width(size).height(size).layers(1);
            check(vkCreateFramebuffer(device, frame, null, result), "Create transmission framebuffer");
            framebuffer = result.get(0);
            filter = VulkanMeshPass.transmission(gpu, cache, pass, materials, vertex, fragment);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long view() { return image.view(); }

    public VulkanMeshPass begin(VkCommandBuffer cmd, float[] light) {
        try (var stack = MemoryStack.stackPush()) {
            var clear = VkClearValue.calloc(1, stack);
            clear.get(0).color().float32(0, 1).float32(1, 1).float32(2, 1).float32(3, 1);
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass).framebuffer(framebuffer)
                  .pClearValues(clear);
            info.renderArea().extent().set(size, size);
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
        }
        filter.bind(cmd, size, size, light);
        return filter;
    }

    public void end(VkCommandBuffer cmd) { vkCmdEndRenderPass(cmd); }

    @Override
    public void close() {
        if (filter != null) { filter.close(); filter = null; }
        vkDestroyFramebuffer(gpu.handle(), framebuffer, null);
        vkDestroyRenderPass(gpu.handle(), pass, null);
        framebuffer = pass = 0;
        image.close();
    }
}
