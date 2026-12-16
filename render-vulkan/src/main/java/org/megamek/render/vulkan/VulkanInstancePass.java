/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import org.megamek.render.InstancePass;

/**
 * Records the instance compute passes into a caller-owned command buffer. Borrowed storage slices must remain
 * alive and unchanged through completion. Create sets when storage changes, never per dispatch. The pass owns
 * its pool, layouts and pipelines. Retire it only after all submissions using it have completed.
 */
public final class VulkanInstancePass implements AutoCloseable {
    private static final int[] SLOTS = { InstancePass.SOURCE, InstancePass.TARGET, InstancePass.JOBS,
          InstancePass.COMMANDS, InstancePass.PARTS, InstancePass.BOUNDS };
    static final int STORAGE_COUNT = SLOTS.length;
    private final VkDevice device;
    private final long alignment, maxRange;
    private long setLayout, pool, layout, compact, cull;

    /** Offset and range are in bytes. Use device-aligned offsets into a larger allocation. */
    public record Slice(long buffer, long offset, long bytes) {
        public Slice {
            if (buffer == 0 || offset < 0 || bytes <= 0) { throw new IllegalArgumentException("Invalid storage slice"); }
        }
    }

    /** The two SPIR-V buffers are needed only during creation. A cache handle of zero disables pipeline caching. */
    public VulkanInstancePass(VkDevice device, long cache, int sets, ByteBuffer compactCode, ByteBuffer cullCode) {
        if (sets <= 0) { throw new IllegalArgumentException("Empty descriptor pool"); }
        this.device = device;
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            var properties = VkPhysicalDeviceProperties.malloc(stack);
            vkGetPhysicalDeviceProperties(device.getPhysicalDevice(), properties);
            alignment = properties.limits().minStorageBufferOffsetAlignment();
            maxRange = Integer.toUnsignedLong(properties.limits().maxStorageBufferRange());
            var bindings = VkDescriptorSetLayoutBinding.calloc(STORAGE_COUNT, stack);
            for (int i = 0; i < STORAGE_COUNT; i++) {
                bindings.get(i).binding(SLOTS[i]).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                      .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT
                            | (SLOTS[i] == InstancePass.SOURCE ? VK_SHADER_STAGE_VERTEX_BIT : 0));
            }
            check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                  .pBindings(bindings), null, result), "Create instance descriptor layout");
            setLayout = result.get(0);

            var sizes = VkDescriptorPoolSize.calloc(1, stack).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                  .descriptorCount(Math.multiplyExact(STORAGE_COUNT, sets));
            check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                  .flags(VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                  .maxSets(sets).pPoolSizes(sizes), null, result), "Create instance descriptor pool");
            pool = result.get(0);

            var range = VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                  .size(InstancePass.CULL_BYTES);
            check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                  .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(range), null, result), "Create instance layout");
            layout = result.get(0);
            compact = VulkanDevice.computePipeline(device, cache, layout, compactCode);
            cull = VulkanDevice.computePipeline(device, cache, layout, cullCode);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** The wireframe vertex shader reads just the source binding, pointing at the current vertex page. */
    public long vertexLayout() { return setLayout; }

    long vertices(Slice page) { return allocate(page); }

    public long bindings(Slice source, Slice target, Slice jobs, Slice commands, Slice parts, Slice bounds) {
        return allocate(source, target, jobs, commands, parts, bounds);
    }

    private long allocate(Slice... slices) {
        for (int i = 0; i < slices.length; i++) {
            var slice = slices[i];
            if (slice.offset() % alignment != 0 || slice.bytes() > maxRange) {
                throw new IllegalArgumentException("Invalid storage binding " + SLOTS[i] + ": " + slice
                      + ", required alignment " + alignment + ", maximum range " + maxRange);
            }
        }
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                  .descriptorPool(pool).pSetLayouts(stack.longs(setLayout)), result), "Allocate instance descriptors");
            long set = result.get(0);
            var writes = VkWriteDescriptorSet.calloc(slices.length, stack);
            for (int i = 0; i < slices.length; i++) {
                Slice slice = slices[i];
                writes.get(i).sType$Default().dstSet(set).dstBinding(SLOTS[i]).descriptorCount(1)
                      .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                      .pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(slice.buffer())
                            .offset(slice.offset()).range(slice.bytes()));
            }
            vkUpdateDescriptorSets(device, writes, null);
            return set;
        }
    }

    /** Recycle only after the final submission using this binding completes. */
    void release(long set) {
        check(vkFreeDescriptorSets(device, pool, set), "Free batch descriptors");
    }

    public void compact(VkCommandBuffer cmd, long set, int runs) {
        if (runs == 0) { return; }
        try (var stack = MemoryStack.stackPush()) {
            dispatch(cmd, set, compact, stack.malloc(Integer.BYTES).putInt(0, runs), runs);
        }
    }

    /** One command buffer slice per group. firstPart indexes the common parts table. */
    public void cull(VkCommandBuffer cmd, long set, float[] planes, float minRadius, int firstPart, int count) {
        cull(cmd, set, planes, minRadius, firstPart, count, 0, 0, 0);
    }

    /** Select the union of two levels, stamping only runs exclusive to one side of an active transition. */
    public void cull(VkCommandBuffer cmd, long set, float[] planes, float minRadius, int firstPart, int count,
          int currentMask, int previousMask, float began) {
        cull(cmd, set, planes, minRadius, firstPart, count, currentMask, previousMask, began, null);
    }

    /** An optional wind field supplies phase and four coefficients. Null keeps the source poses. */
    public void cull(VkCommandBuffer cmd, long set, float[] planes, float minRadius, int firstPart, int count,
          int currentMask, int previousMask, float began, float[] wind) {
        cull(cmd, set, planes, minRadius, firstPart, count, currentMask, previousMask, began, -1, wind, 0, 0);
    }

    /**
     * For a masked run, instance float 15 indexes the level table starting at firstLevel in the bounds buffer.
     * Each vec4 holds the current mask, previous mask and dissolve start. Use exactly representable floats.
     */
    public void cullGroups(VkCommandBuffer cmd, long set, float[] planes, float minRadius, int firstPart, int count,
          int firstLevel) {
        cullGroups(cmd, set, planes, minRadius, firstPart, count, firstLevel, null);
    }

    public void cullGroups(VkCommandBuffer cmd, long set, float[] planes, float minRadius, int firstPart, int count,
          int firstLevel, float[] wind) {
        if (firstLevel < 0) { throw new IllegalArgumentException("Missing level table"); }
        cull(cmd, set, planes, minRadius, firstPart, count, -1, 0, 0, firstLevel, wind, 0, 0);
    }

    /**
     * Dispatch a part range into a command slice. Each of the first singles parts must always point to
     * exactly one job with capacity at most one, including after any in-place instance updates.
     */
    public void cull(VkCommandBuffer cmd, long set, float[] planes, float minRadius, int firstPart, int count,
          int currentMask, int previousMask, float began, int firstLevel, float[] wind, int firstCommand, int singles) {
        if (singles < 0 || singles > count) { throw new IllegalArgumentException("Invalid single-instance prefix"); }
        if (count == 0) { return; }
        try (var stack = MemoryStack.stackPush()) {
            var parameters = stack.malloc(InstancePass.CULL_BYTES);
            parameters.asFloatBuffer().put(planes, 0, InstancePass.PLANE_FLOATS);
            parameters.position(InstancePass.PLANE_FLOATS * Float.BYTES)
                  .putFloat(minRadius).putInt(firstPart).putInt(count)
                  .putInt(currentMask).putInt(previousMask).putFloat(began).putInt(firstLevel);
            for (int i = 0; i < InstancePass.WIND_FLOATS; i++) { parameters.putFloat(wind == null ? 0 : wind[i]); }
            parameters.putInt(firstCommand).putInt(singles);
            dispatch(cmd, set, cull, parameters.flip(), count - singles + Math.ceilDiv(singles, 64));
        }
    }

    private void dispatch(VkCommandBuffer cmd, long set, long pipeline, ByteBuffer parameters, int count) {
        try (var stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(set), null);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, parameters);
            vkCmdDispatch(cmd, InstancePass.width(count), InstancePass.height(count), 1);
        }
    }

    /** Reuse visibility and command ranges after a previous draw, without waiting for its fragment work. */
    public static void beforeRewrite(VkCommandBuffer cmd) {
        try (var stack = MemoryStack.stackPush()) {
            var barrier = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT
                  | VK_PIPELINE_STAGE_VERTEX_INPUT_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, barrier, null, null);
        }
    }

    /** After the last independent group, before consuming the resulting vertices and indirect counts. */
    public static void beforeDraw(VkCommandBuffer cmd) {
        try (var stack = MemoryStack.stackPush()) {
            var barrier = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                  .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDEX_READ_BIT
                        | VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                  VK_PIPELINE_STAGE_VERTEX_INPUT_BIT | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, 0, barrier, null, null);
        }
    }

    @Override
    public void close() {
        vkDestroyPipeline(device, cull, null);
        vkDestroyPipeline(device, compact, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorPool(device, pool, null);
        vkDestroyDescriptorSetLayout(device, setLayout, null);
        cull = compact = layout = pool = setLayout = 0;
    }
}
