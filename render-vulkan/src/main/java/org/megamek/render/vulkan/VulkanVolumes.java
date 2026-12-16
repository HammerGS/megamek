/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** One immutable noise field and the current read-only scene depth for volume ray marching. */
public final class VulkanVolumes implements AutoCloseable {
    private static final int FLOATS = 60;
    private static final int LENS_FLOATS = 16;
    private static final int STAGES = VK_SHADER_STAGE_FRAGMENT_BIT | VK_SHADER_STAGE_COMPUTE_BIT;
    private final VulkanDevice gpu;
    private final IdentityHashMap<VkCommandBuffer, VulkanBuffer> slots = new IdentityHashMap<>();
    private long pipelineLayout, pipeline;
    private static final int SIDE = 256;
    private final VkDevice device;
    private final VulkanImage noise;
    private VulkanImage depth;
    private long layout, pool, set, sampler, nearest, focusPipeline;
    private long shadowLayout, shadowSet;
    private VulkanBuffer focus;

    /** The board uploads this field once. Offscreen sessions only sample it. */
    public static final class Noise implements AutoCloseable {
        private final VulkanImage image;

        public Noise(VulkanDevice gpu) {
            image = VulkanImage.sprite(gpu, SIDE, SIDE, 1, VK_FORMAT_R8G8_UNORM);
        }

        @Override public void close() { image.close(); }
    }

    public VulkanVolumes(VulkanDevice gpu, long cache, VulkanTarget target, Noise field, ByteBuffer vertex,
          ByteBuffer fragment, ByteBuffer measure) {
        this.gpu = gpu;
        device = gpu.handle();
        noise = field.image;
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            focus = new VulkanBuffer(gpu, Float.BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false);
            var bindings = VkDescriptorSetLayoutBinding.calloc(5, stack);
            bindings.get(0).binding(0).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                  .descriptorType(VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT);
            bindings.get(1).binding(1).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            bindings.get(2).binding(2).descriptorCount(1).stageFlags(STAGES | VK_SHADER_STAGE_VERTEX_BIT)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            bindings.get(3).binding(3).descriptorCount(1).stageFlags(STAGES).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
            bindings.get(4).binding(4).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            var sizes = VkDescriptorPoolSize.calloc(3, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT).descriptorCount(1);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(4);
            sizes.get(2).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create volume descriptor layout");
            layout = result.get(0);
            // Only the air column samples the terrain shadow. Keep it out of the descriptor layout
            // shared with spray and particle pipelines, which also bind their own scene materials.
            var shadow = VkDescriptorSetLayoutBinding.calloc(1, stack).binding(0).descriptorCount(1)
                  .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(shadow), null, result), "Create shaft shadow layout");
            shadowLayout = result.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .pPoolSizes(sizes).maxSets(2), null, result), "Create volume descriptor pool");
            pool = result.get(0);
            var layouts = stack.longs(layout, shadowLayout);
            var sets = stack.mallocLong(2);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(layouts), sets), "Allocate volume descriptors");
            set = sets.get(0);
            shadowSet = sets.get(1);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR), null, result), "Create noise sampler");
            sampler = result.get(0);

            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_NEAREST).magFilter(VK_FILTER_NEAREST)
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, result), "Create focus sampler");
            nearest = result.get(0);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(STAGES).size((16 + LENS_FLOATS) * Float.BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(layouts).pPushConstantRanges(range), null, result), "Create layer layout");
            pipelineLayout = result.get(0);
            focusPipeline = VulkanDevice.computePipeline(device, cache, pipelineLayout, measure);
            var stream = VkVertexInputBindingDescription.calloc(1, stack).stride(FLOATS * Float.BYTES)
                  .inputRate(VK_VERTEX_INPUT_RATE_INSTANCE);
            var input = VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                  .pVertexBindingDescriptions(stream).pVertexAttributeDescriptions(attributes(stack, FLOATS / 4));
            pipeline = VulkanGraphicsPipeline.create(gpu, cache, target.linePass(), pipelineLayout, vertex, fragment,
                  input, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                        .sType$Default(), VulkanGraphicsPipeline.premultiplied(stack));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    static VkVertexInputAttributeDescription.Buffer attributes(MemoryStack stack, int vectors) {
        var attributes = VkVertexInputAttributeDescription.calloc(vectors, stack);
        for (int i = 0; i < attributes.capacity(); i++) {
            attributes.get(i).location(i).offset(16 * i).format(VK_FORMAT_R32G32B32A32_SFLOAT);
        }
        return attributes;
    }

    long layout() { return layout; }
    long noiseView() { return noise.view(); }
    long noiseSampler() { return sampler; }
    public int uploadBytes() { return noise.uploaded() ? 0 : SIDE * SIDE * 2; }

    public void upload(VulkanUploads uploads, byte[] rg) {
        noise.upload(uploads, SIDE, SIDE, rg);
    }

    long descriptors(VulkanTarget target, MemoryStack stack) {
        if (depth != target.depth()) {
            // Resizing retires every command using the previous attachment before changing the view.
            depth = target.depth();
            var writes = VkWriteDescriptorSet.calloc(4, stack);
            writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(depth.view())
                        .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
            writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(noise.view()).sampler(sampler)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            writes.get(2).sType$Default().dstSet(set).dstBinding(2).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(depth.view()).sampler(nearest)
                        .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
            writes.get(3).sType$Default().dstSet(set).dstBinding(3).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                  .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(focus.handle()).range(Float.BYTES));
            vkUpdateDescriptorSets(device, writes, null);
        }
        return set;
    }

    /** A single workgroup samples the actual visible depth. Only the eased distance survives across frames. */
    private void measure(VkCommandBuffer cmd, MemoryStack stack) {
        var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(depth.handle())
              .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
              .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL)
              .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
              .subresourceRange(range -> range.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).levelCount(1).layerCount(1));
        // Chain the render pass's external transfer dependency and finish the last frame's focus reads.
        int shaders = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        int access = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        var memory = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(access).dstAccessMask(access);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT | shaders, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
              0, memory, null, image);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, focusPipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
        vkCmdDispatch(cmd, 1, 1, 1);
        image.oldLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
              .srcAccessMask(VK_ACCESS_SHADER_READ_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
        memory.srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
              VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, memory, null, image);
    }

    /** Install the session's cloud atlas once, before recording any volume draws. */
    void cloudField(MemoryStack stack, long view) {
        var write = VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(set).dstBinding(4).descriptorCount(1)
              .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
              .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(view).sampler(sampler)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        vkUpdateDescriptorSets(device, write, null);
    }

    /** The previous installation has retired. The wide map stays resident across pans and near-crop changes. */
    public void geometryShadow(VulkanShadow shadow) {
        try (var stack = MemoryStack.stackPush()) {
            var write = VkWriteDescriptorSet.calloc(1, stack).sType$Default().dstSet(shadowSet).dstBinding(0)
                  .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(shadow.view()).sampler(nearest)
                        .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
            vkUpdateDescriptorSets(device, write, null);
        }
    }

    /** Draw once per recording. The retired slot supplies the layer and light to a screen triangle. */
    public void draw(VkCommandBuffer cmd, VulkanTarget target, float[] data, float[] pixelToWorld, float[] lens,
          boolean measureFocus, VulkanCloudField clouds) {
        if (data.length != FLOATS || pixelToWorld.length != 16 || lens.length != LENS_FLOATS) {
            throw new IllegalArgumentException("Invalid layer");
        }
        var slot = slots.get(cmd);
        if (slot == null) {
            slot = new VulkanBuffer(gpu, FLOATS * Float.BYTES, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true);
            slots.put(cmd, slot);
        }
        slot.mapped().asFloatBuffer().put(data);
        try (var stack = MemoryStack.stackPush()) {
            clouds.prepareSampling(cmd, stack);
            long descriptor = descriptors(target, stack);
            var constants = stack.mallocFloat(16 + LENS_FLOATS).put(pixelToWorld).put(lens).flip();
            vkCmdPushConstants(cmd, pipelineLayout, STAGES, 0, constants);
            if (measureFocus) { measure(cmd, stack); }
            target.beginLines(cmd);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            VulkanGraphicsPipeline.viewport(cmd, target.width(), target.height(), stack);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout, 0,
                  stack.longs(descriptor, shadowSet), null);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(slot.handle()), stack.longs(0));
            vkCmdDraw(cmd, 3, 1, 0, 0);
            target.end(cmd);
        }
    }

    @Override
    public void close() {
        slots.values().forEach(VulkanBuffer::close);
        vkDestroyPipeline(device, focusPipeline, null);
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, pipelineLayout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroySampler(device, nearest, null);
        vkDestroySampler(device, sampler, null);
        vkDestroyDescriptorSetLayout(device, layout, null);
        vkDestroyDescriptorSetLayout(device, shadowLayout, null);
        if (focus != null) { focus.close(); }
    }
}
