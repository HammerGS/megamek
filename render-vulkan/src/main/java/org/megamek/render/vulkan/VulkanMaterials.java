/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Albedo and material parameters in mipmapped arrays. Compatible draws share one descriptor set. */
public final class VulkanMaterials implements AutoCloseable {
    private static final int[] FORMATS = { VK_FORMAT_R8G8B8A8_SRGB, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8_UNORM };
    private static final int TERRAIN_FLOATS = 64 * 4; // std140 vec4[64] at binding 5
    private final VkDevice device;
    private final VulkanBuffer terrainParams;
    private final int size, levels, layers, texels;
    private final VulkanImage[] images = new VulkanImage[FORMATS.length];
    private final int maskWidth, maskHeight, maskLayers, maskBytes;
    private VulkanImage mask;
    private long layout, pool, set, sampler, shadowSampler, maskSampler;

    /** Upload once before first draw. Each level contains all layers, starting with the largest level. */
    public VulkanMaterials(VulkanDevice gpu, int size, int levels, int layers, VulkanShadow shadow) {
        this(gpu, size, levels, layers, shadow, 0, 0, 0);
    }

    /** Optional single-level R8 array. The shader samples inside each packed rectangle's border. */
    public VulkanMaterials(VulkanDevice gpu, int size, int levels, int layers, VulkanShadow shadow,
          int maskWidth, int maskHeight, int maskLayers) {
        if ((maskWidth != 0 || maskHeight != 0 || maskLayers != 0)
              && (maskWidth <= 0 || maskHeight <= 0 || maskLayers <= 0)) {
            throw new IllegalArgumentException("Invalid mask array dimensions");
        }
        this.maskWidth = maskWidth;
        this.maskHeight = maskHeight;
        this.maskLayers = maskLayers;
        maskBytes = Math.multiplyExact(Math.multiplyExact(maskWidth, maskHeight), maskLayers);
        this.size = size;
        this.levels = levels;
        this.layers = layers;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            for (int i = 0; i < images.length; i++) {
                images[i] = VulkanImage.materialArray(gpu, size, size, levels, layers, FORMATS[i]);
            }
            if (maskBytes != 0) {
                mask = VulkanImage.materialArray(gpu, maskWidth, maskHeight, 1, maskLayers, VK_FORMAT_R8_UNORM);
            }
            int countTexels = 0;
            for (int mip = 0; mip < levels; mip++) {
                int dim = size >> mip;
                countTexels = Math.toIntExact(countTexels + (long) dim * dim * layers);
            }
            texels = countTexels;
            var result = stack.mallocLong(1);
            var info = VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR)
                  .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR).maxLod(levels - 1);
            check(vkCreateSampler(device, info, null, result), "Create kit sampler");
            sampler = result.get(0);
            var clamped = VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            check(vkCreateSampler(device, clamped, null, result), "Create shadow sampler");
            shadowSampler = result.get(0);
            if (mask != null) {
                clamped.minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR);
                check(vkCreateSampler(device, clamped, null, result), "Create mask sampler");
                maskSampler = result.get(0);
            }
            terrainParams = new VulkanBuffer(gpu, TERRAIN_FLOATS * Float.BYTES, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, true);
            terrain(new float[0]);
            int imageCount = images.length + 2;
            var bindings = VkDescriptorSetLayoutBinding.calloc(imageCount + 1, stack);
            for (int i = 0; i < imageCount; i++) {
                bindings.get(i).binding(i).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                      .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            bindings.get(imageCount).binding(imageCount).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                  .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create material layout");
            layout = result.get(0);
            var sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(imageCount);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1)
                  .pPoolSizes(sizes), null, result), "Create material pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(layout)), result), "Allocate materials");
            set = result.get(0);
            var writes = VkWriteDescriptorSet.calloc(imageCount + 1, stack);
            for (int i = 0; i < imageCount; i++) {
                var image = VkDescriptorImageInfo.calloc(1, stack);
                if (i < images.length) {
                    image.imageView(images[i].view()).sampler(sampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                } else if (i == images.length) {
                    image.imageView(shadow.view()).sampler(shadowSampler)
                          .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
                } else {
                    // Binding 4 stays valid for unmasked draws without another image or sampler.
                    image.imageView(mask == null ? images[0].view() : mask.view())
                          .sampler(mask == null ? sampler : maskSampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                }
                writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1).pImageInfo(image)
                      .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            }
            writes.get(imageCount).sType$Default().dstSet(set).dstBinding(imageCount).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                  .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(terrainParams.handle()).range(terrainParams.size()));
            vkUpdateDescriptorSets(device, writes, null);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long layout() { return layout; }
    long set() { return set; }

    /** Set the terrain table before the first submission. Unused entries and kits default to zero. */
    public void terrain(float[] entries) {
        if (entries.length > TERRAIN_FLOATS) { throw new IllegalArgumentException("Too many terrain parameters"); }
        var target = terrainParams.mapped().asFloatBuffer();
        target.put(entries);
        while (target.hasRemaining()) { target.put(0); }
    }

    private int maskOffset() { return VulkanUploads.alignedBytes(Math.multiplyExact(10, texels)); }

    /** Staging bytes for the complete array set, including padding for the next upload. */
    public int uploadBytes() { return Math.addExact(maskOffset(), VulkanUploads.alignedBytes(maskBytes)); }

    /** Record once before sampling. The caller retains the material arrays through their last use. */
    public void upload(VulkanUploads uploads, ByteBuffer albedo, ByteBuffer finish, ByteBuffer normal) {
        upload(uploads, albedo, finish, normal, null);
    }

    /** Masks are tightly packed, one byte per texel, with all layers in order. */
    public void upload(VulkanUploads uploads, ByteBuffer albedo, ByteBuffer finish, ByteBuffer normal, ByteBuffer masks) {
        if ((masks == null ? 0 : masks.remaining()) != maskBytes) {
            throw new IllegalArgumentException("Expected " + maskBytes + " mask bytes");
        }
        try (var stack = MemoryStack.stackPush()) {
            var regions = VkBufferImageCopy.calloc(levels, stack);
            for (int mip = 0; mip < levels; mip++) {
                int dim = size >> mip;
                var region = regions.get(mip);
                region.imageExtent().set(dim, dim, 1);
                region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(mip).layerCount(layers);
            }
            if (albedo.remaining() != 4L * texels || finish.remaining() != 4L * texels
                  || normal.remaining() != 2L * texels) {
                throw new IllegalArgumentException("Expected RGBA8 albedo and finish, RG8 normal with " + texels + " texels");
            }
            var staging = uploads.reserve(uploadBytes());
            var cmd = staging.cmd();
            var mapped = staging.mapped();
            mapped.put(0, albedo, albedo.position(), albedo.remaining());
            mapped.put(texels * 4, finish, finish.position(), finish.remaining());
            mapped.put(texels * 8, normal, normal.position(), normal.remaining());
            if (mask != null) { mapped.put(maskOffset(), masks, masks.position(), maskBytes); }

            var transitions = VkImageMemoryBarrier.calloc(images.length + (mask == null ? 0 : 1), stack);
            for (int i = 0; i < transitions.capacity(); i++) {
                boolean isMask = i == images.length;
                transitions.get(i).sType$Default().image(isMask ? mask.handle() : images[i].handle())
                      .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                      .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                      .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).subresourceRange()
                      .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(isMask ? 1 : levels)
                      .layerCount(isMask ? maskLayers : layers);
            }
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                  0, null, null, transitions);
            int offset = staging.offset();
            for (int i = 0; i < images.length; i++) {
                int stride = FORMATS[i] == VK_FORMAT_R8G8_UNORM ? 2 : 4;
                for (int mip = 0; mip < levels; mip++) {
                    int dim = size >> mip;
                    regions.get(mip).bufferOffset(offset);
                    offset += stride * dim * dim * layers;
                }
                vkCmdCopyBufferToImage(cmd, staging.buffer(), images[i].handle(),
                      VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
            }
            if (mask != null) {
                regions.limit(1);
                regions.get(0).bufferOffset(staging.offset() + maskOffset()).imageExtent().set(maskWidth, maskHeight, 1);
                regions.get(0).imageSubresource().layerCount(maskLayers);
                vkCmdCopyBufferToImage(cmd, staging.buffer(), mask.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
            }
            for (int i = 0; i < transitions.capacity(); i++) {
                transitions.get(i).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                      .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                      .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            }
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                  0, null, null, transitions);
        }
    }

    @Override
    public void close() {
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, layout, null);
        vkDestroySampler(device, sampler, null);
        vkDestroySampler(device, shadowSampler, null);
        vkDestroySampler(device, maskSampler, null);
        pool = layout = sampler = shadowSampler = maskSampler = set = 0;
        if (terrainParams != null) { terrainParams.close(); }
        if (mask != null) { mask.close(); }
        for (var image : images) { if (image != null) { image.close(); } }
    }
}
