/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Immutable, linearly sampled sky shares for four azimuth quadrants. Retire the last draw before closing. */
public final class VulkanSkyVisibility implements AutoCloseable {
    private static final int DIRECTIONS = 16;
    private static final int PARAMETERS = 3 * Float.BYTES + Integer.BYTES;
    private final VkDevice device;
    private final VulkanImage volume;
    private final int width, height, layers;
    private long sampler;
    private Search pending;

    /** Fully exposed sky for scenes without a height field. */
    public VulkanSkyVisibility(VulkanDevice gpu) {
        this(gpu, 0, null, 1, 1, 1, 0, 1, new float[1], new float[1], new float[0]);
    }

    /**
     * Search once on the graphics queue. Input planes are row-major, with non-finite cells outside the board.
     * Each of 16 azimuths supplies the same number of increasing steps as triples of XY offset in cells and
     * distance in world units. The first receiver is at z, with successive receivers spaced by layer.
     */
    public VulkanSkyVisibility(VulkanDevice gpu, long cache, ByteBuffer shader, int width, int height, int layers,
          float z, float layer, float[] heights, float[] floors, float[] rays) {
        if (width < 1 || height < 1 || layers < 1 || heights.length != (long) width * height
              || floors.length != heights.length || rays.length % (3 * DIRECTIONS) != 0) {
            throw new IllegalArgumentException("Invalid sky field or ray count");
        }
        float peak = -Float.MAX_VALUE, low = Float.MAX_VALUE;
        for (int i = 0; i < heights.length; i++) {
            if (Float.isFinite(heights[i])) { peak = Math.max(peak, heights[i]); }
            if (Float.isFinite(floors[i])) { low = Math.min(low, floors[i]); }
        }
        boolean flat = peak <= low || rays.length == 0;
        if (!flat && (!Float.isFinite(z) || !Float.isFinite(layer) || layer <= 0 || shader == null)) {
            throw new IllegalArgumentException("Invalid sky search parameters");
        }
        device = gpu.handle();
        this.width = flat ? 1 : width;
        this.height = flat ? 1 : height;
        this.layers = flat ? 1 : layers;
        volume = VulkanImage.volume(gpu, this.width, this.height, this.layers);
        try (var stack = MemoryStack.stackPush()) {
            if (flat) {
                try (var commands = new VulkanCommands(gpu)) {
                    clear(stack, commands.begin());
                    commands.submit();
                }
            } else {
                pending = new Search();
                pending.start(stack, gpu, cache, shader, z, layer, peak, heights, floors, rays);
            }
            int clamp = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            var result = stack.mallocLong(1);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR)
                  .addressModeU(clamp).addressModeV(clamp).addressModeW(clamp), null, result), "Create sky sampler");
            sampler = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    // Let terrain texture preparation and pipeline creation run while the GPU traces the horizon.
    // Retire the temporary resources before the first binding, readback or abandoned installation.
    private void finishSearch() {
        if (pending != null) {
            var search = pending;
            pending = null;
            search.close();
        }
    }

    long view() {
        finishSearch();
        return volume.view();
    }
    long sampler() { return sampler; }

    private VkImageMemoryBarrier.Buffer barrier(MemoryStack stack) {
        var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(volume.handle())
              .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
        image.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
        return image;
    }

    private static void readable(VkCommandBuffer cmd, VkImageMemoryBarrier.Buffer image, int source) {
        image.oldLayout(image.newLayout()).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
              .srcAccessMask(image.dstAccessMask()).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
        vkCmdPipelineBarrier(cmd, source, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, image);
    }

    private void clear(MemoryStack stack, VkCommandBuffer cmd) {
        var image = barrier(stack).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
              .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
              0, null, null, image);
        var white = VkClearColorValue.calloc(stack).float32(stack.floats(1, 1, 1, 1));
        vkCmdClearColorImage(cmd, volume.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, white,
              image.subresourceRange());
        readable(cmd, image, VK_PIPELINE_STAGE_TRANSFER_BIT);
    }

    private final class Search implements AutoCloseable {
        private long descriptors, pool, set, layout, pipeline;
        private VulkanCommands commands;
        private VulkanBuffer input;
        private VulkanUploads uploads;

        void start(MemoryStack stack, VulkanDevice gpu, long cache, ByteBuffer shader, float z, float layer, float peak,
              float[] heights, float[] floors, float[] rays) {
            int words = Math.addExact(Math.multiplyExact(2, heights.length), rays.length);
            int bytes = Math.multiplyExact(words, Float.BYTES);
            int usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
            // The input is small but repeatedly read. Stage one contiguous block in device-local memory.
            commands = new VulkanCommands(gpu);
            input = new VulkanBuffer(gpu, bytes, usage, false);
            uploads = new VulkanUploads(gpu, commands, bytes);
            prepare(stack, cache, shader);
            uploads.begin();
            uploads.copyTo(input, 0, words, (target, start, count) -> {
                var values = target.asFloatBuffer();
                // Missing tops can never raise a horizon. Missing floors can never lower a neighbour.
                for (float top : heights) { values.put(Float.isFinite(top) ? top : -Float.MAX_VALUE); }
                for (float floor : floors) { values.put(Float.isFinite(floor) ? floor : Float.MAX_VALUE); }
                values.put(rays);
            });
            var cmd = uploads.finish();
            var image = barrier(stack).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                  .dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                  0, null, null, image);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(set), null);
            var parameters = stack.malloc(PARAMETERS).putFloat(z).putFloat(layer).putFloat(peak)
                  .putInt(rays.length / (3 * DIRECTIONS)).flip();
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, parameters);
            vkCmdDispatch(cmd, (width + 7) / 8, (height + 7) / 8, (layers + 3) / 4);
            readable(cmd, image, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
            uploads.submit();
        }

        private void prepare(MemoryStack stack, long cache, ByteBuffer shader) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
            var sizes = VkDescriptorPoolSize.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                int type = i == 0 ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
                bindings.get(i).binding(i).descriptorType(type).descriptorCount(1)
                      .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                sizes.get(i).type(type).descriptorCount(1);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create sky descriptors");
            descriptors = result.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .maxSets(1).pPoolSizes(sizes), null, result), "Create sky pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result), "Allocate sky descriptors");
            set = result.get(0);
            var writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                  .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(input.handle()).range(input.size()));
            writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(volume.view())
                        .imageLayout(VK_IMAGE_LAYOUT_GENERAL));
            vkUpdateDescriptorSets(device, writes, null);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(PARAMETERS);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result),
                  "Create sky layout");
            layout = result.get(0);
            pipeline = VulkanDevice.computePipeline(device, cache, layout, shader);
        }

        @Override
        public void close() {
            // Retire the submission before releasing either the compute pass or its buffers.
            try (var buffer = input; var slot = commands) {
                if (uploads != null) { uploads.close(); }
            } finally {
                vkDestroyPipeline(device, pipeline, null);
                vkDestroyPipelineLayout(device, layout, null);
                vkDestroyDescriptorPool(device, pool, null);
                vkDestroyDescriptorSetLayout(device, descriptors, null);
            }
        }
    }

    /** Copy tightly packed RGBA8 slices. The caller synchronizes the destination before host access. */
    public void readback(VkCommandBuffer cmd, VulkanBuffer destination) {
        finishSearch();
        if (destination.size() < 4L * width * height * layers) {
            throw new IllegalArgumentException("Sky readback buffer too small");
        }
        try (var stack = MemoryStack.stackPush()) {
            var image = barrier(stack).oldLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            int source = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                  | VK_PIPELINE_STAGE_TRANSFER_BIT;
            vkCmdPipelineBarrier(cmd, source, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, image);
            var region = VkBufferImageCopy.calloc(1, stack);
            region.imageExtent().set(width, height, layers);
            region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            vkCmdCopyImageToBuffer(cmd, volume.handle(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                  destination.handle(), region);
            readable(cmd, image, VK_PIPELINE_STAGE_TRANSFER_BIT);
        }
    }

    @Override
    public void close() {
        try {
            finishSearch();
        } finally {
            vkDestroySampler(device, sampler, null);
            sampler = 0;
            volume.close();
        }
    }
}
