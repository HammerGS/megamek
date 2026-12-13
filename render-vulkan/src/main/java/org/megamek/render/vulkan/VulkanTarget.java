/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Offscreen color, object ID and reversed depth (near 1, far 0) for one frame slot. Use one graphics
 * queue. The caller owns the command buffer, readback buffer and completion fence. Retire only after completion.
 */
public final class VulkanTarget implements AutoCloseable {
    private static final int DEPTH = 2;
    private static final int[] FORMATS = { VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R32_UINT, VK_FORMAT_D32_SFLOAT };
    private static final int[] UI_FORMATS = { VK_FORMAT_R8G8B8A8_SRGB };
    private static final int DRAW_STAGES = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
          | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int WRITES = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;

    private final VulkanDevice gpu;
    private final VkDevice device;
    private int width, height;
    private final VulkanImage[] images = new VulkanImage[FORMATS.length];
    private long pass, framebuffer, uiPass, uiFramebuffer;
    private Snapshot snapshot;

    public VulkanTarget(VulkanDevice gpu, int width, int height) {
        this.gpu = gpu;
        this.device = gpu.handle();
        resize(width, height);
    }

    /** The caller must retire submissions using the old images first. Pipelines keep the same render pass. */
    public void resize(int width, int height) {
        if (width <= 0 || height <= 0) { throw new IllegalArgumentException("Empty Vulkan target"); }
        if (width == this.width && height == this.height) { return; }
        if (framebuffer != 0) { releaseAttachments(); }
        this.width = width;
        this.height = height;
        try (var stack = MemoryStack.stackPush()) {
            var views = stack.mallocLong(images.length);
            for (int i = 0; i < images.length; i++) {
                int usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                      | (i == DEPTH ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
                images[i] = new VulkanImage(gpu, width, height, FORMATS[i], usage, aspect(i),
                      i == 0 ? UI_FORMATS[0] : VK_FORMAT_UNDEFINED);
                views.put(i, images[i].view());
            }
            if (pass == 0) {
                pass = createRenderPass(FORMATS, false);
                uiPass = createRenderPass(UI_FORMATS, true);
            }
            var result = stack.mallocLong(1);
            var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
                  .pAttachments(views).width(width).height(height).layers(1);
            check(vkCreateFramebuffer(device, info, null, result), "Create offscreen framebuffer");
            framebuffer = result.get(0);
            info.renderPass(uiPass).pAttachments(stack.longs(images[0].alternateView()));
            check(vkCreateFramebuffer(device, info, null, result), "Create UI framebuffer");
            uiFramebuffer = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public long renderPass() { return pass; }
    public long uiPass() { return uiPass; }
    public long colorImage() { return images[0].handle(); }
    public int width() { return width; }
    public int height() { return height; }

    private static int aspect(int i) { return i == DEPTH ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT; }

    // The board and refraction passes share a framebuffer. UI binds only the sRGB view of the same color image.
    private long createRenderPass(int[] formats, boolean load) {
        boolean hasDepth = formats.length > DEPTH;
        try (var stack = MemoryStack.stackPush()) {
            var attachments = VkAttachmentDescription.calloc(formats.length, stack);
            for (int i = 0; i < formats.length; i++) {
                attachments.get(i).format(formats[i]).samples(VK_SAMPLE_COUNT_1_BIT)
                      .loadOp(load ? VK_ATTACHMENT_LOAD_OP_LOAD : VK_ATTACHMENT_LOAD_OP_CLEAR)
                      .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                      .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                      .initialLayout(load ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED)
                      .finalLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            }
            var colors = VkAttachmentReference.calloc(hasDepth ? DEPTH : formats.length, stack);
            for (int i = 0; i < colors.capacity(); i++) {
                colors.get(i).attachment(i).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            }
            var depth = hasDepth ? VkAttachmentReference.calloc(stack).attachment(DEPTH)
                  .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) : null;
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                  .colorAttachmentCount(colors.remaining()).pColorAttachments(colors).pDepthStencilAttachment(depth);

            // Load or discard only after previous draws and copies. The final layout transitions make
            // stored attachment data available to the subsequent copies without per-image barriers.
            int stages = hasDepth ? DRAW_STAGES : VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            int writes = hasDepth ? WRITES : VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            int reads = VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                  | (hasDepth ? VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT : 0);
            var deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                  .srcStageMask(stages | VK_PIPELINE_STAGE_TRANSFER_BIT)
                  .srcAccessMask(writes | VK_ACCESS_TRANSFER_READ_BIT)
                  .dstStageMask(stages).dstAccessMask(writes | reads);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL).srcStageMask(stages).srcAccessMask(writes)
                  .dstStageMask(VK_PIPELINE_STAGE_TRANSFER_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            var result = stack.mallocLong(1);
            var info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(attachments)
                  .pSubpasses(subpass).pDependencies(deps);
            check(vkCreateRenderPass(device, info, null, result), "Create offscreen render pass");
            return result.get(0);
        }
    }

    public void begin(VkCommandBuffer cmd) { begin(cmd, .035f, .055f, .075f); }

    public void begin(VkCommandBuffer cmd, float red, float green, float blue) {
        begin(cmd, pass, framebuffer, true, 0, 0, width, height, red, green, blue);
    }

    /** After the board's end(), blend linear UI colors over the encoded board. Call end() before copy or display. */
    public void beginUi(VkCommandBuffer cmd) {
        begin(cmd, uiPass, uiFramebuffer, false, 0, 0, width, height, 0, 0, 0);
    }

    private void begin(VkCommandBuffer cmd, long renderPass, long target, boolean clear, int x, int y, int w, int h,
          float red, float green, float blue) {
        try (var stack = MemoryStack.stackPush()) {
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(renderPass).framebuffer(target);
            if (clear) {
                var values = VkClearValue.calloc(FORMATS.length, stack);
                values.get(0).color().float32(0, red).float32(1, green).float32(2, blue).float32(3, 1f);
                values.get(1).color().uint32(0, 0);
                values.get(DEPTH).depthStencil().depth(0f);
                info.pClearValues(values);
            }
            info.renderArea().offset().set(x, y);
            info.renderArea().extent().set(w, h);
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

    /** Set 1 bindings 0 and 1 sample the opaque color and depth. Identical layouts work across target resizes. */
    public long snapshotLayout() { return snapshot().layout; }

    private Snapshot snapshot() {
        if (snapshot == null) { snapshot = new Snapshot(); }
        return snapshot;
    }

    /**
     * After the opaque end(), freeze color and depth for refraction, then load all three attachments.
     * Bind the returned set for this target and call end() before readback or presentation.
     */
    public long beginOverlay(VkCommandBuffer cmd, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0 || x < 0 || y < 0 || x > width - w || y > height - h) {
            throw new IllegalArgumentException("Overlay outside target");
        }
        var saved = snapshot();
        saved.copy(cmd, x, y, w, h);
        begin(cmd, saved.overlay, framebuffer, false, x, y, w, h, 0, 0, 0);
        return saved.set;
    }

    /** Only targets drawing a refractive pass need copies. Their bindings stay immutable while frames overlap. */
    private final class Snapshot implements AutoCloseable {
        private static final int[] SOURCES = { 0, DEPTH };
        private final VulkanImage[] copies = new VulkanImage[SOURCES.length];
        private long overlay, layout, depthSampler, colorSampler, pool, set;

        Snapshot() {
            try (var stack = MemoryStack.stackPush()) {
                overlay = createRenderPass(FORMATS, true);
                var bindings = VkDescriptorSetLayoutBinding.calloc(copies.length, stack);
                for (int i = 0; i < copies.length; i++) {
                    int source = SOURCES[i];
                    copies[i] = new VulkanImage(gpu, width, height, FORMATS[source],
                          VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, aspect(source));
                    bindings.get(i).binding(i).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                          .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
                }
                var result = stack.mallocLong(1);
                var info = VkSamplerCreateInfo.calloc(stack).sType$Default()
                      .minFilter(VK_FILTER_NEAREST).magFilter(VK_FILTER_NEAREST)
                      .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                      .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
                check(vkCreateSampler(device, info, null, result), "Create snapshot depth sampler");
                depthSampler = result.get(0);
                info.minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR);
                check(vkCreateSampler(device, info, null, result), "Create snapshot color sampler");
                colorSampler = result.get(0);
                check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                      .pBindings(bindings), null, result), "Create snapshot layout");
                layout = result.get(0);
                var sizes = VkDescriptorPoolSize.calloc(1, stack).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                      .descriptorCount(copies.length);
                check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1)
                      .pPoolSizes(sizes), null, result), "Create snapshot pool");
                pool = result.get(0);
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(stack.longs(layout)), result), "Allocate snapshot descriptors");
                set = result.get(0);
                var writes = VkWriteDescriptorSet.calloc(copies.length, stack);
                for (int i = 0; i < copies.length; i++) {
                    var image = VkDescriptorImageInfo.calloc(1, stack).imageView(copies[i].view())
                          .sampler(SOURCES[i] == DEPTH ? depthSampler : colorSampler)
                          .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1).pImageInfo(image)
                          .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
                }
                vkUpdateDescriptorSets(device, writes, null);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        void copy(VkCommandBuffer cmd, int x, int y, int w, int h) {
            try (var stack = MemoryStack.stackPush()) {
                // Discard the prior snapshot only after all displaced samples from earlier frames have finished.
                var barriers = VkImageMemoryBarrier.calloc(copies.length, stack);
                for (int i = 0; i < copies.length; i++) {
                    barriers.get(i).sType$Default().image(copies[i].handle())
                          .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                          .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                          .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                          .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).subresourceRange()
                          .aspectMask(aspect(SOURCES[i])).levelCount(1).layerCount(1);
                }
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                      VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barriers);
                var region = VkImageCopy.calloc(1, stack);
                region.srcOffset().set(x, y, 0);
                region.dstOffset().set(x, y, 0);
                region.extent().set(w, h, 1);
                for (int i = 0; i < copies.length; i++) {
                    int source = SOURCES[i];
                    region.srcSubresource().aspectMask(aspect(source)).layerCount(1);
                    region.dstSubresource().aspectMask(aspect(source)).layerCount(1);
                    vkCmdCopyImage(cmd, images[source].handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                          copies[i].handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
                    barriers.get(i).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                          .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                          .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                }
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                      0, null, null, barriers);
            }
        }

        @Override
        public void close() {
            vkDestroyDescriptorPool(device, pool, null);
            vkDestroyDescriptorSetLayout(device, layout, null);
            vkDestroySampler(device, colorSampler, null);
            vkDestroySampler(device, depthSampler, null);
            vkDestroyRenderPass(device, overlay, null);
            for (var copy : copies) { if (copy != null) { copy.close(); } }
        }
    }

    private void releaseAttachments() {
        if (snapshot != null) { snapshot.close(); snapshot = null; }
        vkDestroyFramebuffer(device, uiFramebuffer, null);
        vkDestroyFramebuffer(device, framebuffer, null);
        uiFramebuffer = framebuffer = 0;
        for (int i = 0; i < images.length; i++) {
            if (images[i] != null) { images[i].close(); images[i] = null; }
        }
    }

    @Override
    public void close() {
        releaseAttachments();
        vkDestroyRenderPass(device, uiPass, null);
        vkDestroyRenderPass(device, pass, null);
        uiPass = pass = 0;
    }
}
