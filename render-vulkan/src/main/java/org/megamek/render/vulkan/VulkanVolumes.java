/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** One immutable noise field and the current read-only scene depth for volume ray marching. */
final class VulkanVolumes implements AutoCloseable {
    private static final int SIDE = 256;
    private final VkDevice device;
    private final VulkanImage noise;
    private VulkanImage depth;
    private long layout, pool, set, sampler;

    VulkanVolumes(VulkanDevice gpu) {
        device = gpu.handle();
        noise = VulkanImage.sprite(gpu, SIDE, SIDE, 1, VK_FORMAT_R8G8_UNORM);
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
            var sizes = VkDescriptorPoolSize.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                int type = i == 0 ? VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT : VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                bindings.get(i).binding(i).descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).descriptorType(type);
                sizes.get(i).type(type).descriptorCount(1);
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create volume descriptor layout");
            layout = result.get(0);
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .pPoolSizes(sizes).maxSets(1), null, result), "Create volume descriptor pool");
            pool = result.get(0);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(layout)), result), "Allocate volume descriptors");
            set = result.get(0);
            check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
                  .minFilter(VK_FILTER_LINEAR).magFilter(VK_FILTER_LINEAR), null, result), "Create noise sampler");
            sampler = result.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long layout() { return layout; }
    int uploadBytes() { return noise.uploaded() ? 0 : SIDE * SIDE * 2; }

    void upload(VulkanUploads uploads, byte[] rg) {
        noise.upload(uploads, SIDE, SIDE, rg);
    }

    long descriptors(VulkanTarget target, MemoryStack stack) {
        if (depth != target.depth()) {
            // Resizing retires every command using the previous attachment before changing the view.
            depth = target.depth();
            var writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(depth.view())
                        .imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL));
            writes.get(1).sType$Default().dstSet(set).dstBinding(1).descriptorCount(1)
                  .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(noise.view()).sampler(sampler)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
            vkUpdateDescriptorSets(device, writes, null);
        }
        return set;
    }

    @Override
    public void close() {
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroySampler(device, sampler, null);
        vkDestroyDescriptorSetLayout(device, layout, null);
        noise.close();
    }
}
