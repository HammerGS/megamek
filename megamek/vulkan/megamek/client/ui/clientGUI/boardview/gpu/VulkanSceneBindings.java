/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanSprites;

/**
 * One submission slot's materials. An unchanged draw only moves the dynamic uniform offset. The set itself is
 * rewritten only when its buffer or sample views change, and only after this slot's previous fence has retired.
 */
final class VulkanSceneBindings implements AutoCloseable {
    private static final int PAGE = 32;
    private static final int UNIFORM = VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC;
    private static final int IMAGE = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    private static final int STORAGE = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    private final VkDevice device;
    private final VulkanSprites sprites;
    private final List<Group> groups = new ArrayList<>();

    VulkanSceneBindings(VkDevice device, VulkanSprites sprites) {
        this.device = device;
        this.sprites = sprites;
    }

    void reset() {
        for (int i = 0; i < groups.size(); i++) { groups.get(i).used = 0; }
    }

    long bind(VulkanScenePipelines.Layout layout, VulkanBuffer buffer, int size, int[] images, VulkanBuffer result) {
        for (int i = 0; i < groups.size(); i++) {
            var group = groups.get(i);
            if (group.layout == layout) { return group.bind(buffer, size, images, result); }
        }
        var group = new Group(layout);
        groups.add(group);
        return group.bind(buffer, size, images, result);
    }

    private final class Group {
        final VulkanScenePipelines.Layout layout;
        final List<Long> pools = new ArrayList<>();
        final List<Material> materials = new ArrayList<>();
        int used;

        Group(VulkanScenePipelines.Layout layout) { this.layout = layout; }

        long bind(VulkanBuffer buffer, int size, int[] images, VulkanBuffer result) {
            // Consecutive draws of one material (including all untextured geometry) share one set.
            if (used > 0 && materials.get(used - 1).same(buffer, size, images, result)) {
                return materials.get(used - 1).set;
            }
            if (used == materials.size()) { allocate(); }
            var material = materials.get(used++);
            if (!material.same(buffer, size, images, result)) { material.update(buffer, size, images, result); }
            return material.set;
        }

        private void allocate() {
            try (var stack = MemoryStack.stackPush()) {
                int images = layout.images();
                var sizes = VkDescriptorPoolSize.calloc(1 + (images == 0 ? 0 : 1) + (layout.compute() ? 1 : 0), stack);
                sizes.get(0).type(UNIFORM).descriptorCount(PAGE);
                if (images > 0) { sizes.get(1).type(IMAGE).descriptorCount(PAGE * images); }
                if (layout.compute()) { sizes.get(sizes.capacity() - 1).type(STORAGE).descriptorCount(PAGE); }
                var out = stack.mallocLong(1);
                check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                      .maxSets(PAGE).pPoolSizes(sizes), null, out), "Create scene descriptor pool");
                long pool = out.get(0);
                pools.add(pool);
                var layouts = stack.mallocLong(PAGE);
                for (int i = 0; i < PAGE; i++) { layouts.put(i, layout.set()); }
                var sets = stack.mallocLong(PAGE);
                check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                      .descriptorPool(pool).pSetLayouts(layouts), sets), "Allocate scene descriptors");
                for (int i = 0; i < PAGE; i++) { materials.add(new Material(sets.get(i), images)); }
            }
        }
    }

    private final class Material {
        final long set;
        final long[] versions;
        VulkanBuffer uniform, output;
        int range;

        Material(long set, int pages) {
            this.set = set;
            versions = new long[pages];
        }

        boolean same(VulkanBuffer buffer, int size, int[] images, VulkanBuffer result) {
            if (uniform != buffer || range != size || output != result) { return false; }
            for (int i = 0; i < versions.length; i++) {
                if (versions[i] != sprites.version(images[i])) { return false; }
            }
            return true;
        }

        void update(VulkanBuffer buffer, int size, int[] images, VulkanBuffer result) {
            try (var stack = MemoryStack.stackPush()) {
                uniform = buffer;
                range = size;
                output = result;
                int count = 1 + versions.length + (result == null ? 0 : 1);
                var writes = VkWriteDescriptorSet.calloc(count, stack);
                writes.get(0).sType$Default().dstSet(set).descriptorType(UNIFORM).descriptorCount(1)
                      .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(buffer.handle()).range(size));
                for (int i = 0; i < versions.length; i++) {
                    versions[i] = sprites.version(images[i]);
                    var image = VkDescriptorImageInfo.calloc(1, stack).imageView(sprites.view(images[i]))
                          .sampler(sprites.sampler(images[i]))
                          .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    writes.get(i + 1).sType$Default().dstSet(set).dstBinding(i + 1)
                          .descriptorType(IMAGE).descriptorCount(1).pImageInfo(image);
                }
                if (result != null) {
                    writes.get(count - 1).sType$Default().dstSet(set).dstBinding(count - 1)
                          .descriptorType(STORAGE).descriptorCount(1)
                          .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(result.handle()).range(VK_WHOLE_SIZE));
                }
                vkUpdateDescriptorSets(device, writes, null);
            }
        }
    }

    @Override
    public void close() {
        for (var group : groups) {
            for (long pool : group.pools) { vkDestroyDescriptorPool(device, pool, null); }
        }
        groups.clear();
    }
}
