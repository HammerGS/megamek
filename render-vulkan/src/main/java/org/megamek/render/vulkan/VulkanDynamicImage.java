/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;

import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** Persistent linear RGBA8 map. Each retired command slot stages its own tightly packed changed rectangle. */
public final class VulkanDynamicImage implements AutoCloseable {
    private final VulkanDevice gpu;
    private final int width, height;
    private final VulkanImage image;
    private final IdentityHashMap<VkCommandBuffer, VulkanBuffer> staging = new IdentityHashMap<>();
    private boolean initialized;

    public VulkanDynamicImage(VulkanDevice gpu, int width, int height) {
        this.gpu = gpu;
        this.width = width;
        this.height = height;
        image = VulkanImage.materialArray(gpu, width, height, 1, 1, VK_FORMAT_R8G8B8A8_UNORM);
    }

    long view() { return image.view(); }

    /** Call at most once in a frame, outside a render pass and before sampling from the fragment stage. */
    public void upload(VkCommandBuffer cmd, Rectangle area, ByteBuffer rgba) {
        Objects.checkFromIndexSize(area.x, area.width, width);
        Objects.checkFromIndexSize(area.y, area.height, height);
        if (area.isEmpty()) { throw new IllegalArgumentException("Empty image region"); }
        int bytes = Math.multiplyExact(4, Math.multiplyExact(area.width, area.height));
        var buffer = VulkanBuffer.fit(gpu, staging.get(cmd), bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        staging.put(cmd, buffer);
        buffer.mapped().put(0, rgba, rgba.position(), bytes);
        try (var stack = MemoryStack.stackPush()) {
            var barriers = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(image.handle())
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(initialized ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED)
                  .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).srcAccessMask(initialized ? VK_ACCESS_SHADER_READ_BIT : 0)
                  .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            barriers.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1).levelCount(1);
            int prior = initialized ? VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            vkCmdPipelineBarrier(cmd, prior, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barriers);
            if (!initialized && (area.width != width || area.height != height)) {
                // The first update need not touch most of the map. No full-size staging allocation.
                var all = VkImageSubresourceRange.calloc(1, stack).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                      .layerCount(1).levelCount(1);
                vkCmdClearColorImage(cmd, image.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                      VkClearColorValue.calloc(stack), all);
                barriers.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                      0, null, null, barriers);
            }
            var region = VkBufferImageCopy.calloc(1, stack);
            region.imageOffset().set(area.x, area.y, 0);
            region.imageExtent().set(area.width, area.height, 1);
            region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            vkCmdCopyBufferToImage(cmd, buffer.handle(), image.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
            barriers.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                  0, null, null, barriers);
            initialized = true;
        }
    }

    @Override
    public void close() {
        staging.values().forEach(VulkanBuffer::close);
        staging.clear();
        image.close();
    }
}
