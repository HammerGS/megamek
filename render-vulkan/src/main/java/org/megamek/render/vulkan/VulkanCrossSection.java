/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.megamek.render.InstancePass;

/**
 * A horizontal slice of posed solids per tile. Count back faces minus front faces below the plane in
 * stencil, then fill only nonzero winding. A mirrored solid reverses the sign but keeps its interior.
 * The last mip is one texel per tile. A single graphics queue owns both drawing and sampling.
 */
public final class VulkanCrossSection implements AutoCloseable {
    // The solid shadow vertex stage reads only the three projection rows after the view and eye vectors.
    private static final int ROWS = 20 * Float.BYTES;
    private static final int TESTS = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
          | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int DRAW = TESTS | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    private static final int WRITES = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
          | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
    private static final int READERS = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
    private static final int PRIOR = VK_ACCESS_SHADER_READ_BIT
          | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;

    private final VkDevice device;
    private final int tileSide, columns, size;
    private final VulkanImage atlas;
    private VulkanImage stencil;
    private long pass, framebuffer, layout, count, fill;

    public VulkanCrossSection(VulkanDevice gpu, long cache, ByteBuffer unitShadowVertex, ByteBuffer fullscreenVertex,
          ByteBuffer whiteFragment, int tileSide, int columns) {
        if (columns < 1 || tileSide < 2 || Integer.bitCount(tileSide) != 1) {
            throw new IllegalArgumentException("Expected a square atlas of power-of-two tiles");
        }
        device = gpu.handle();
        this.tileSide = tileSide;
        this.columns = columns;
        size = Math.multiplyExact(tileSide, columns);
        try (var stack = MemoryStack.stackPush()) {
            int color = format(gpu, stack, VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT | VK_FORMAT_FEATURE_BLIT_SRC_BIT
                  | VK_FORMAT_FEATURE_BLIT_DST_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT
                  | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT, VK_FORMAT_R8_UNORM, VK_FORMAT_R8G8B8A8_UNORM);
            int mask = format(gpu, stack, VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT,
                  VK_FORMAT_S8_UINT, VK_FORMAT_D24_UNORM_S8_UINT, VK_FORMAT_D32_SFLOAT_S8_UINT);
            int levels = Integer.SIZE - Integer.numberOfLeadingZeros(tileSide);
            atlas = VulkanImage.colorAtlas(gpu, size, levels, color);
            int aspects = VK_IMAGE_ASPECT_STENCIL_BIT | (mask == VK_FORMAT_S8_UINT ? 0 : VK_IMAGE_ASPECT_DEPTH_BIT);
            stencil = new VulkanImage(gpu, size, size, mask, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, aspects);
            target(stack, color, mask);
            pipelines(gpu, cache, stack, unitShadowVertex, fullscreenVertex, whiteFragment);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private static int format(VulkanDevice gpu, MemoryStack stack, int required, int... choices) {
        var properties = VkFormatProperties.malloc(stack);
        for (int format : choices) {
            vkGetPhysicalDeviceFormatProperties(gpu.physical(), format, properties);
            if ((properties.optimalTilingFeatures() & required) == required) { return format; }
        }
        throw new IllegalStateException("Missing cross-section image format for features " + required);
    }

    private void target(MemoryStack stack, int color, int mask) {
        var attachments = VkAttachmentDescription.calloc(2, stack);
        attachments.get(0).format(color).samples(VK_SAMPLE_COUNT_1_BIT)
              .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
              .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
              .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        attachments.get(1).format(mask).samples(VK_SAMPLE_COUNT_1_BIT)
              .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
              .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
              .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        var output = VkAttachmentReference.calloc(1, stack).attachment(0)
              .layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        var test = VkAttachmentReference.calloc(stack).attachment(1)
              .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
              .colorAttachmentCount(1).pColorAttachments(output).pDepthStencilAttachment(test);
        // The other frame slot may still be testing stencil, building mips or sampling the previous slice.
        var dependency = VkSubpassDependency.calloc(1, stack).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
              .srcStageMask(READERS | DRAW).srcAccessMask(PRIOR | WRITES | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT)
              .dstStageMask(DRAW).dstAccessMask(WRITES | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
        var result = stack.mallocLong(1);
        var info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments)
              .pSubpasses(subpass).pDependencies(dependency);
        check(vkCreateRenderPass(device, info, null, result), "Create cross-section render pass");
        pass = result.get(0);
        var frame = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
              .pAttachments(stack.longs(atlas.alternateView(), stencil.view())).width(size).height(size).layers(1);
        check(vkCreateFramebuffer(device, frame, null, result), "Create cross-section framebuffer");
        framebuffer = result.get(0);
    }

    private void pipelines(VulkanDevice gpu, long cache, MemoryStack stack, ByteBuffer vertex, ByteBuffer fullscreen,
          ByteBuffer white) {
        var result = stack.mallocLong(1);
        var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_VERTEX_BIT).size(32 * Float.BYTES);
        check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
              .pPushConstantRanges(range), null, result), "Create cross-section pipeline layout");
        layout = result.get(0);
        var streams = VkVertexInputBindingDescription.calloc(2, stack);
        streams.get(0).binding(0).stride(16 * Float.BYTES).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
        streams.get(1).binding(1).stride(InstancePass.INSTANCE_FLOATS * Float.BYTES)
              .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
        var attributes = VkVertexInputAttributeDescription.calloc(5, stack);
        attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SFLOAT);
        // Match the unit shadow pass's origin and three basis columns.
        int[] locations = { 14, 15, 13, 12 };
        for (int i = 0; i < locations.length; i++) {
            attributes.get(i + 1).location(locations[i]).binding(1).offset(i * 4 * Float.BYTES)
                  .format(VK_FORMAT_R32G32B32A32_SFLOAT);
        }
        var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
              .pVertexBindingDescriptions(streams).pVertexAttributeDescriptions(attributes);
        var winding = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().stencilTestEnable(true);
        winding.front().compareOp(VK_COMPARE_OP_ALWAYS).passOp(VK_STENCIL_OP_DECREMENT_AND_WRAP).writeMask(255);
        winding.back().set(winding.front()).passOp(VK_STENCIL_OP_INCREMENT_AND_WRAP);
        var output = VkPipelineColorBlendAttachmentState.calloc(1, stack);
        count = VulkanGraphicsPipeline.create(gpu, cache, pass, layout, vertex, null, input,
              VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, winding, output);
        var inside = VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default().stencilTestEnable(true);
        inside.front().compareOp(VK_COMPARE_OP_NOT_EQUAL).compareMask(255);
        inside.back().set(inside.front());
        fill = VulkanGraphicsPipeline.create(gpu, cache, pass, layout, fullscreen, white,
              VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default(), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
              inside, output.colorWriteMask(VK_COLOR_COMPONENT_R_BIT));
    }

    long view() { return atlas.view(); }

    /** Clear the entire atlas. Retain the previous result without recording this pass if no pose changed. */
    public void begin(VkCommandBuffer cmd) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass).framebuffer(framebuffer)
                  .pClearValues(VkClearValue.calloc(2, stack));
            info.renderArea().extent().set(size, size);
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, count);
        }
    }

    /** Draw the posed source instances overlapping this tile after setting its projection. */
    public void tile(VkCommandBuffer cmd, int index, float cx, float cy, float half, float level, float depth) {
        Objects.checkIndex(index, columns * columns);
        if (!(half > 0 && depth > 0)) { throw new IllegalArgumentException("Empty cross-section volume"); }
        try (var stack = MemoryStack.stackPush()) {
            int x = index % columns * tileSide, y = index / columns * tileSide;
            var viewport = VkViewport.calloc(1, stack).x(x).y(y).width(tileSide).height(tileSide).maxDepth(1);
            vkCmdSetViewport(cmd, 0, viewport);
            var scissor = VkRect2D.calloc(1, stack);
            scissor.offset().set(x, y);
            scissor.extent().set(tileSide, tileSide);
            vkCmdSetScissor(cmd, 0, scissor);
            // The shadow stage flips Y and remaps clip Z from [-1,1] to [0,1]. Atlas UV increases with world XY.
            float scale = 1 / half, z = 2 / depth;
            var rows = stack.mallocFloat(12);
            rows.put(scale).put(0).put(0).put(-cx * scale);
            rows.put(0).put(-scale).put(0).put(cy * scale);
            rows.put(0).put(0).put(-z).put(level * z - 1);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, ROWS, rows.flip());
        }
    }

    /** Resolve the winding test in the same subpass, then filter to one texel per tile. */
    public void end(VkCommandBuffer cmd) {
        try (var stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, fill);
            VulkanGraphicsPipeline.viewport(cmd, size, size, stack);
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
            var images = VkImageMemoryBarrier.calloc(2, stack);
            var base = images.get(0).sType$Default().image(atlas.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
            base.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            // Only level zero was an attachment. Discard all coarser levels once their readers have finished.
            images.get(1).set(base).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).srcAccessMask(PRIOR)
                  .subresourceRange().baseMipLevel(1).levelCount(VK_REMAINING_MIP_LEVELS);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | READERS,
                  VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, images);
            atlas.mipmaps(stack, cmd, images.limit(1));
        }
    }

    @Override
    public void close() {
        vkDestroyPipeline(device, fill, null);
        vkDestroyPipeline(device, count, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyFramebuffer(device, framebuffer, null);
        vkDestroyRenderPass(device, pass, null);
        fill = count = layout = framebuffer = pass = 0;
        if (stencil != null) { stencil.close(); }
        if (atlas != null) { atlas.close(); }
    }
}
