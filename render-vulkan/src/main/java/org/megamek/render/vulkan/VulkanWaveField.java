/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** A separable inverse FFT on the graphics queue. Retire the field after its last sampling draw completes. */
public final class VulkanWaveField implements AutoCloseable {
    private static final int[] TYPES = { VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
          VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
          VK_DESCRIPTOR_TYPE_STORAGE_BUFFER };
    private static final int FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int STEP_BYTES = 2 * Float.BYTES + Integer.BYTES;
    private static final int CASCADES = 3, LAYERS = 4, SEED_FLOATS = 12;

    private final VkDevice device;
    private final int size;
    private final VulkanBuffer seed, rows, deviates, spatial;
    private final VulkanImage field;
    private long descriptors, sampler, pool, set, pipelineLayout, pipeline, seedPipeline, finishPipeline;
    private boolean seeded;
    private float previousGravity = Float.NaN, previousSeconds, previousBlend, previousWind;

    /** A single fixed spectrum contains one vec4 per texel. Columns write directly to the sampled image. */
    public VulkanWaveField(VulkanDevice gpu, long cache, ByteBuffer shader, int size, float[] spectrum) {
        this(gpu, cache, null, shader, null, size, spectrum);
    }

    /** Ocean cascades share one set and transform together. Supply a pair of fixed deviates per cell per cascade. */
    public VulkanWaveField(VulkanDevice gpu, long cache, ByteBuffer seedShader, ByteBuffer fftShader,
          ByteBuffer finishShader, int size, float[] source) {
        boolean ocean = seedShader != null;
        if (ocean != (finishShader != null) || size < (ocean ? 8 : 1) || Integer.bitCount(size) != 1
              || source.length != (ocean ? 2L * CASCADES : 4L) * size * size) {
            throw new IllegalArgumentException("Expected a square power-of-two wave spectrum or three ocean cascades");
        }
        device = gpu.handle();
        this.size = size;
        try (var stack = MemoryStack.stackPush()) {
            var properties = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(gpu.physical(), FORMAT, properties);
            int required = VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
            if (ocean) { required |= VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT; }
            if ((properties.optimalTilingFeatures() & required) != required) {
                throw new IllegalStateException("Missing RGBA16F wave field features: " + required);
            }
            int bytes = Math.multiplyExact(source.length, Float.BYTES);
            int transformBytes = ocean ? Math.multiplyExact(bytes, 2) : bytes;
            // A changing sea retains the current and target spectra. Only the immutable inputs need host access.
            seed = new VulkanBuffer(gpu, ocean ? Math.multiplyExact(transformBytes, 2) : bytes,
                  VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, !ocean);
            deviates = ocean ? new VulkanBuffer(gpu, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true) : null;
            (ocean ? deviates : seed).mapped().asFloatBuffer().put(source);
            rows = new VulkanBuffer(gpu, transformBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false);
            spatial = ocean ? new VulkanBuffer(gpu, transformBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false) : null;
            field = ocean ? VulkanImage.field(gpu, size, FORMAT, LAYERS)
                  : new VulkanImage(gpu, size, size, FORMAT, VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT);
            bindings(stack);

            var result = stack.mallocLong(1);
            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                  .size(ocean ? SEED_FLOATS * Float.BYTES : STEP_BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(descriptors)).pPushConstantRanges(range), null, result), "Create wave layout");
            pipelineLayout = result.get(0);
            pipeline = pipeline(stack, cache, fftShader);
            if (ocean) {
                seedPipeline = pipeline(stack, cache, seedShader);
                finishPipeline = pipeline(stack, cache, finishShader);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private long pipeline(MemoryStack stack, long cache, ByteBuffer shader) {
        long module = VulkanDevice.shaderModule(device, shader);
        try {
            var result = stack.mallocLong(1);
            var stage = VkPipelineShaderStageCreateInfo.calloc(stack).sType$Default()
                  .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
            check(vkCreateComputePipelines(device, cache, VkComputePipelineCreateInfo.calloc(1, stack)
                  .sType$Default().stage(stage).layout(pipelineLayout), null, result), "Create wave pipeline");
            return result.get(0);
        } finally {
            vkDestroyShaderModule(device, module, null);
        }
    }

    private void bindings(MemoryStack stack) {
        // Ocean sampling borrows the material pass's repeat sampler. Only the single spectrum needs binding zero.
        boolean ocean = deviates != null;
        int first = ocean ? 1 : 0;
        int count = ocean ? TYPES.length - first : 4;
        var result = stack.mallocLong(1);
        var bindings = VkDescriptorSetLayoutBinding.calloc(count, stack);
        for (int i = first; i < first + count; i++) {
            bindings.get(i - first).binding(i).descriptorType(TYPES[i]).descriptorCount(1)
                  .stageFlags(i == 0 ? VK_SHADER_STAGE_FRAGMENT_BIT : VK_SHADER_STAGE_COMPUTE_BIT);
        }
        check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
              .pBindings(bindings), null, result), "Create wave descriptor layout");
        descriptors = result.get(0);
        var sizes = VkDescriptorPoolSize.calloc(ocean ? 2 : 3, stack);
        sizes.get(0).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(ocean ? 4 : 2);
        sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1);
        if (!ocean) {
            sizes.get(2).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR), null, result), "Create wave sampler");
            sampler = result.get(0);
        }
        check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
              .maxSets(1).pPoolSizes(sizes), null, result), "Create wave pool");
        pool = result.get(0);
        check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
              .descriptorPool(pool).pSetLayouts(stack.longs(descriptors)), result), "Allocate wave descriptors");
        set = result.get(0);
        var writes = VkWriteDescriptorSet.calloc(count, stack);
        for (int i = first; i < first + count; i++) {
            var write = writes.get(i - first).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1)
                  .descriptorType(TYPES[i]);
            if (i == 0) {
                write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(field.view()).sampler(sampler)
                      .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            } else if (i == 3) {
                write.pImageInfo(VkDescriptorImageInfo.calloc(1, stack)
                      .imageView(ocean ? field.alternateView() : field.view()).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
            } else {
                var buffer = switch (i) {
                    case 1 -> seed;
                    case 2 -> rows;
                    case 4 -> deviates;
                    case 5 -> spatial;
                    default -> throw new IllegalStateException("Unknown wave binding " + i);
                };
                write.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.handle()).range(buffer.size()));
            }
        }
        vkUpdateDescriptorSets(device, writes, null);
    }

    /** For a single spectrum, use as the second descriptor layout of a mesh pass. Binding zero samples the field. */
    public long layout() { return descriptors; }
    public long set() { return set; }
    long view() { return field.view(); }

    private static VkMemoryBarrier.Buffer computeBarrier(MemoryStack stack) {
        return VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
              .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
    }

    /** Initialize or retarget the sea in place. The first dispatch must fully initialize both spectra. */
    public void seed(VkCommandBuffer cmd, float[] parameters) {
        if (deviates == null || parameters.length != SEED_FLOATS) {
            throw new IllegalArgumentException("Expected three ocean seed vectors");
        }
        try (var stack = MemoryStack.stackPush()) {
            if (seeded || previousGravity == 0) {
                // Read the old transition only after earlier updates and FFT reads have finished with the spectra.
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                      0, computeBarrier(stack), null, null);
            }
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, seedPipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, stack.floats(parameters));
            vkCmdDispatch(cmd, size / 8, size / 8, CASCADES);
            seeded = true;
            previousGravity = Float.NaN;
        }
    }

    /** Record outside a render pass, before sampling. Gravity is in metres per second squared. */
    public void update(VkCommandBuffer cmd, float seconds, float gravity) {
        update(cmd, seconds, gravity, 0, 0);
    }

    /** Dispatch all cascades together, then resolve the spatial fields to the filtered ocean layers. */
    public void update(VkCommandBuffer cmd, float seconds, float gravity, float blend, float wind) {
        boolean ocean = deviates != null;
        // With no gravity the transform emits a flat field without reading the spectrum or advancing its phase.
        if (ocean && gravity > 0 && !seeded) { throw new IllegalStateException("Missing ocean seed"); }
        if (gravity == previousGravity && (gravity == 0
              || seconds == previousSeconds && blend == previousBlend && wind == previousWind)) {
            return;
        }
        try (var stack = MemoryStack.stackPush()) {
            int compute = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
            int fragment = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            int transfer = VK_PIPELINE_STAGE_TRANSFER_BIT;
            int readWrite = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
            int cascades = ocean ? CASCADES : 1;
            var memory = computeBarrier(stack);
            var image = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(field.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                  .srcAccessMask(readWrite).dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
            image.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(VK_REMAINING_MIP_LEVELS)
                  .layerCount(ocean ? LAYERS : 1);
            // Publish a fresh seed and wait for the previous transforms to release the scratch buffers.
            // Ocean FFTs use only buffers, so they can overlap the previous frame's image reads.
            if (ocean) {
                vkCmdPipelineBarrier(cmd, compute, compute, 0, memory, null, null);
            } else {
                vkCmdPipelineBarrier(cmd, compute | fragment, compute, 0, memory, null, image);
            }
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
            var push = stack.malloc(ocean ? STEP_BYTES + 2 * Float.BYTES : STEP_BYTES)
                  .putFloat(seconds).putFloat(gravity).putInt(0);
            if (ocean) { push.putFloat(blend).putFloat(wind); }
            push.flip();
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            vkCmdDispatch(cmd, size, 1, cascades);
            vkCmdPipelineBarrier(cmd, compute, compute, 0, memory, null, null);
            push.putInt(2 * Float.BYTES, 1);
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            vkCmdDispatch(cmd, size, 1, cascades);

            if (ocean) {
                image.srcAccessMask(readWrite | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
                vkCmdPipelineBarrier(cmd, compute | fragment | transfer, compute, 0, memory, null, image);
                // The finish stage shares the FFT's layout, descriptor set and step constants.
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, finishPipeline);
                vkCmdDispatch(cmd, size / 8, size / 8, 1);
                image.oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                      .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                      .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
                vkCmdPipelineBarrier(cmd, compute, transfer, 0, null, null, image);
                field.mipmaps(stack, cmd, image);
            } else {
                image.oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                      .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                vkCmdPipelineBarrier(cmd, compute, fragment, 0, null, null, image);
            }
            previousSeconds = seconds;
            previousGravity = gravity;
            previousBlend = blend;
            previousWind = wind;
        }
    }

    @Override
    public void close() {
        vkDestroyPipeline(device, finishPipeline, null);
        vkDestroyPipeline(device, seedPipeline, null);
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, pipelineLayout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, descriptors, null);
        vkDestroySampler(device, sampler, null);
        pipeline = seedPipeline = finishPipeline = pipelineLayout = pool = descriptors = sampler = set = 0;
        if (field != null) { field.close(); }
        if (spatial != null) { spatial.close(); }
        if (rows != null) { rows.close(); }
        if (deviates != null) { deviates.close(); }
        if (seed != null) { seed.close(); }
    }
}
