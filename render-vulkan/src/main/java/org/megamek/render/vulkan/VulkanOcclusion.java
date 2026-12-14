/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Camera-space horizon and contact visibility. Return the depth to the scene pass, then sample the
 * half-resolution result during opaque shading. One graphics queue orders the two scratch images across frames.
 */
public final class VulkanOcclusion implements AutoCloseable {
    private static final int DEPTH_STAGES = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
          | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    private static final int DEPTH_ACCESS = VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
          | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
    private static final int COMPUTE = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
    private static final int FRAGMENT = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
    private static final int DEPTH_READ = VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL;
    private static final int PARAMETERS = 16;

    private final VulkanDevice gpu;
    private final VkDevice device;
    private long pass, sampler, descriptors, layout, horizon, blur;
    private Targets targets;
    private VkCommandBuffer recording;

    public VulkanOcclusion(VulkanDevice gpu, long cache, ByteBuffer horizon, ByteBuffer blur) {
        this.gpu = gpu;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            pass = createDepthPass(stack);
            var result = stack.mallocLong(1);
            var nearest = VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            check(vkCreateSampler(device, nearest, null, result), "Create occlusion sampler");
            sampler = result.get(0);
            var bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
            bindings.get(0).binding(0).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            bindings.get(1).binding(1).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                  .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create occlusion descriptors");
            descriptors = result.get(0);
            var push = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                  .size(PARAMETERS * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(push), null, result),
                  "Create occlusion layout");
            layout = result.get(0);
            this.horizon = VulkanDevice.computePipeline(device, cache, layout, horizon);
            this.blur = VulkanDevice.computePipeline(device, cache, layout, blur);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private long createDepthPass(MemoryStack stack) {
        var depth = VkAttachmentDescription.calloc(1, stack).format(VK_FORMAT_D32_SFLOAT).samples(VK_SAMPLE_COUNT_1_BIT)
              .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
              .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
              .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(DEPTH_READ);
        var ref = VkAttachmentReference.calloc(stack).attachment(0)
              .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
              .pDepthStencilAttachment(ref);
        // The previous frame can have tested, sampled or copied this same scene attachment.
        var deps = VkSubpassDependency.calloc(2, stack);
        deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
              .srcStageMask(DEPTH_STAGES | FRAGMENT | COMPUTE | VK_PIPELINE_STAGE_TRANSFER_BIT)
              .srcAccessMask(DEPTH_ACCESS | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_INPUT_ATTACHMENT_READ_BIT
                    | VK_ACCESS_TRANSFER_READ_BIT)
              .dstStageMask(DEPTH_STAGES).dstAccessMask(DEPTH_ACCESS);
        deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
              .srcStageMask(DEPTH_STAGES).srcAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
              .dstStageMask(COMPUTE).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
        var result = stack.mallocLong(1);
        check(vkCreateRenderPass(device, VkRenderPassCreateInfo.calloc(stack).sType$Default()
              .pAttachments(depth).pSubpasses(subpass).pDependencies(deps), null, result),
              "Create occlusion depth pass");
        return result.get(0);
    }

    public long depthPass() { return pass; }

    /** Reacquire by image identity when the scene resolution changes. The target owner retires old draws first. */
    public void begin(VkCommandBuffer cmd, VulkanTarget target) {
        if (recording != null) { throw new IllegalStateException("Occlusion depth pass already open"); }
        if (!target.hasDepth()) { throw new IllegalArgumentException("Occlusion requires scene depth"); }
        if (targets == null || targets.depth != target.depth()) {
            releaseTargets();
            targets = new Targets(target);
        }
        try (var stack = MemoryStack.stackPush()) {
            var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().renderPass(pass)
                  .framebuffer(targets.frame).pClearValues(VkClearValue.calloc(1, stack));
            info.renderArea().extent().set(target.width(), target.height());
            vkCmdBeginRenderPass(cmd, info, VK_SUBPASS_CONTENTS_INLINE);
            recording = cmd;
        }
    }

    /** Finish depth, find the horizon, then filter across rows and columns. The last two parameters give pixel size. */
    public void finish(VkCommandBuffer cmd, float[] parameters) {
        if (recording == null || recording != cmd) {
            throw new IllegalStateException("No matching occlusion depth pass");
        }
        if (parameters.length != PARAMETERS) { throw new IllegalArgumentException("Expected four occlusion vectors"); }
        vkCmdEndRenderPass(cmd);
        recording = null;
        try (var stack = MemoryStack.stackPush()) {
            // Both images are completely overwritten. Wait for their previous readers before discarding either.
            var images = VkImageMemoryBarrier.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                images.get(i).sType$Default().image(i == 0 ? targets.visibility.handle() : targets.scratch.handle())
                      .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                      .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                      .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT)
                      .dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                      .subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            }
            vkCmdPipelineBarrier(cmd, COMPUTE | FRAGMENT, COMPUTE, 0, null, null, images);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, horizon);
            dispatch(cmd, stack, targets.find, stack.floats(parameters));

            // Only the horizon reads depth. Return it to the scene while the two blur dispatches run.
            var depth = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(targets.depth.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(DEPTH_READ).newLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                  .dstAccessMask(DEPTH_ACCESS);
            depth.subresourceRange().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).levelCount(1).layerCount(1);
            var memory = VkMemoryBarrier.calloc(1, stack).sType$Default()
                  .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, COMPUTE | DEPTH_STAGES, COMPUTE | DEPTH_STAGES, 0, memory, null, depth);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, blur);
            var axis = stack.floats(parameters[14], parameters[15], 1, 0);
            dispatch(cmd, stack, targets.horizontal, axis);
            vkCmdPipelineBarrier(cmd, COMPUTE, COMPUTE, 0, memory, null, null);
            dispatch(cmd, stack, targets.vertical, axis.put(2, 0).put(3, 1));

            images.limit(1);
            images.oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, COMPUTE, FRAGMENT, 0, null, null, images);
        }
    }

    private void dispatch(VkCommandBuffer cmd, MemoryStack stack, long set, FloatBuffer constants) {
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(set), null);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, constants);
        vkCmdDispatch(cmd, targets.groupsX, targets.groupsY, 1);
    }

    /** Borrow the current half-resolution view for the opaque materials. */
    VulkanImage result() { return targets.visibility; }

    private final class Targets implements AutoCloseable {
        private final VulkanImage depth;
        private final int groupsX, groupsY;
        private VulkanImage visibility, scratch;
        private long frame, pool, find, horizontal, vertical;

        Targets(VulkanTarget target) {
            depth = target.depth();
            int width = (target.width() + 1) / 2, height = (target.height() + 1) / 2;
            groupsX = (width + 7) / 8;
            groupsY = (height + 7) / 8;
            try (var stack = MemoryStack.stackPush()) {
                int usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
                visibility = new VulkanImage(gpu, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, usage,
                      VK_IMAGE_ASPECT_COLOR_BIT);
                scratch = new VulkanImage(gpu, width, height, VK_FORMAT_R16G16B16A16_SFLOAT, usage,
                      VK_IMAGE_ASPECT_COLOR_BIT);
                var result = stack.mallocLong(1);
                check(vkCreateFramebuffer(device, VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(pass)
                      .pAttachments(stack.longs(depth.view())).width(target.width()).height(target.height()).layers(1),
                      null, result), "Create occlusion framebuffer");
                frame = result.get(0);
                var sizes = VkDescriptorPoolSize.calloc(2, stack);
                sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(3);
                sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(3);
                check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                      .maxSets(3).pPoolSizes(sizes), null, result), "Create occlusion pool");
                pool = result.get(0);
                var sets = stack.mallocLong(3);
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(stack.longs(descriptors, descriptors, descriptors)), sets),
                      "Allocate occlusion descriptors");
                find = bind(stack, sets.get(0), depth, visibility);
                horizontal = bind(stack, sets.get(1), visibility, scratch);
                vertical = bind(stack, sets.get(2), scratch, visibility);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private long bind(MemoryStack stack, long set, VulkanImage input, VulkanImage output) {
            var writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(input.view()).sampler(sampler)
                        .imageLayout(input == depth ? DEPTH_READ : VK_IMAGE_LAYOUT_GENERAL));
            writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(output.view())
                        .imageLayout(VK_IMAGE_LAYOUT_GENERAL));
            vkUpdateDescriptorSets(device, writes, null);
            return set;
        }

        @Override
        public void close() {
            vkDestroyDescriptorPool(device, pool, null);
            vkDestroyFramebuffer(device, frame, null);
            if (scratch != null) { scratch.close(); }
            if (visibility != null) { visibility.close(); }
        }
    }

    /** Retire submissions using these images before changing scene targets or releasing the effect. */
    public void releaseTargets() {
        if (targets != null) { targets.close(); targets = null; }
    }

    @Override
    public void close() {
        releaseTargets();
        vkDestroyPipeline(device, blur, null);
        vkDestroyPipeline(device, horizon, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
        vkDestroySampler(device, sampler, null);
        vkDestroyRenderPass(device, pass, null);
        blur = horizon = layout = descriptors = sampler = pass = 0;
    }
}
