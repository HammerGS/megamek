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
    private final VkDevice device;
    private final int size, levels, layers, texels;
    private final VulkanImage[] images = new VulkanImage[FORMATS.length];
    private long layout, pool, set, sampler, shadowSampler;

    /** Upload once before first draw. Each level contains all layers, starting with the largest level. */
    public VulkanMaterials(VulkanDevice gpu, int size, int levels, int layers, VulkanShadow shadow) {
        this.size = size;
        this.levels = levels;
        this.layers = layers;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            for (int i = 0; i < images.length; i++) {
                images[i] = VulkanImage.materialArray(gpu, size, levels, layers, FORMATS[i]);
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
            var nearest = VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                  .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            check(vkCreateSampler(device, nearest, null, result), "Create shadow sampler");
            shadowSampler = result.get(0);
            int count = images.length + 1;
            var bindings = VkDescriptorSetLayoutBinding.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                bindings.get(i).binding(i).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                      .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create material layout");
            layout = result.get(0);
            var sizes = VkDescriptorPoolSize.calloc(1, stack).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .descriptorCount(count);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1)
                  .pPoolSizes(sizes), null, result), "Create material pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(layout)), result), "Allocate materials");
            set = result.get(0);
            var writes = VkWriteDescriptorSet.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                var image = VkDescriptorImageInfo.calloc(1, stack);
                if (i < images.length) {
                    image.imageView(images[i].view()).sampler(sampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                } else {
                    image.imageView(shadow.view()).sampler(shadowSampler)
                          .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
                }
                writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1).pImageInfo(image)
                      .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            }
            vkUpdateDescriptorSets(device, writes, null);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long layout() { return layout; }
    long set() { return set; }

    /** Staging bytes for the complete array set, including padding for the next upload. */
    public int uploadBytes() { return VulkanUploads.alignedBytes(Math.multiplyExact(10, texels)); }

    /** Record once before sampling. The caller retains the material arrays through their last use. */
    public void upload(VulkanUploads uploads, ByteBuffer albedo, ByteBuffer finish, ByteBuffer normal) {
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

            var transitions = VkImageMemoryBarrier.calloc(FORMATS.length, stack);
            for (int i = 0; i < images.length; i++) {
                transitions.get(i).sType$Default().image(images[i].handle())
                      .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                      .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                      .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).subresourceRange()
                      .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(levels).layerCount(layers);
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
            for (int i = 0; i < images.length; i++) {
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
        pool = layout = sampler = shadowSampler = set = 0;
        for (var image : images) { if (image != null) { image.close(); } }
    }
}
