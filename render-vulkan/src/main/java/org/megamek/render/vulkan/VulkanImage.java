/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/** One device-local image, its dedicated memory and its full views. */
final class VulkanImage implements AutoCloseable {
    private final VkDevice device;
    private final int width, height, levels, layers, format;
    private boolean uploaded;
    private long handle, view, alternateView;
    private VulkanDevice.Allocation memory;

    VulkanImage(VulkanDevice gpu, int width, int height, int format, int usage, int aspect) {
        this(gpu, width, height, format, usage, aspect, VK_FORMAT_UNDEFINED);
    }

    VulkanImage(VulkanDevice gpu, int width, int height, int format, int usage, int aspect, int alternateFormat) {
        this(gpu, width, height, format, usage, aspect, VK_IMAGE_VIEW_TYPE_2D, 1, 1, alternateFormat);
    }

    static VulkanImage materialArray(VulkanDevice gpu, int width, int height, int levels, int layers, int format) {
        // A sampler2DArray needs an array view even when only one layer was uploaded.
        return new VulkanImage(gpu, width, height, format, VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
              VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_VIEW_TYPE_2D_ARRAY, levels, layers, VK_FORMAT_UNDEFINED);
    }

    static VulkanImage liquidHistory(VulkanDevice gpu, int width, int height) {
        return new VulkanImage(gpu, width, height, VK_FORMAT_R8G8B8A8_UNORM,
              VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
              VK_IMAGE_VIEW_TYPE_2D_ARRAY, 1, 2, VK_FORMAT_UNDEFINED);
    }

    static VulkanImage layerAtlas(VulkanDevice gpu, int side, int levels, int layers, int format) {
        int usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        return new VulkanImage(gpu, side, side, format, usage, VK_IMAGE_ASPECT_COLOR_BIT,
              VK_IMAGE_VIEW_TYPE_2D_ARRAY, levels, layers, VK_FORMAT_UNDEFINED);
    }

    static VulkanImage colorAtlas(VulkanDevice gpu, int side, int levels, int format) {
        int usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
              | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        return new VulkanImage(gpu, side, side, format, usage, VK_IMAGE_ASPECT_COLOR_BIT,
              VK_IMAGE_VIEW_TYPE_2D_ARRAY, levels, 1, VK_FORMAT_UNDEFINED);
    }

    static VulkanImage field(VulkanDevice gpu, int side) {
        return field(gpu, side, VK_FORMAT_R8G8B8A8_UNORM, 1);
    }

    static VulkanImage field(VulkanDevice gpu, int side, int format, int layers) {
        int usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
              | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        return new VulkanImage(gpu, side, side, format, usage, VK_IMAGE_ASPECT_COLOR_BIT,
              layers == 1 ? VK_IMAGE_VIEW_TYPE_2D : VK_IMAGE_VIEW_TYPE_2D_ARRAY,
              Integer.SIZE - Integer.numberOfLeadingZeros(side), layers, VK_FORMAT_UNDEFINED);
    }

    static VulkanImage volume(VulkanDevice gpu, int width, int height, int depth) {
        int usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
              | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        return new VulkanImage(gpu, width, height, VK_FORMAT_R8G8B8A8_UNORM, usage, VK_IMAGE_ASPECT_COLOR_BIT,
              VK_IMAGE_VIEW_TYPE_3D, 1, depth, VK_FORMAT_UNDEFINED);
    }

    /** A shader table populated by a single transfer, optionally followed by a full mip chain. */
    static VulkanImage table(VulkanDevice gpu, int width, int height, int levels, int slices, int format,
          boolean volume) {
        int usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (levels > 1) { usage |= VK_IMAGE_USAGE_TRANSFER_SRC_BIT; }
        return new VulkanImage(gpu, width, height, format, usage, VK_IMAGE_ASPECT_COLOR_BIT,
              volume ? VK_IMAGE_VIEW_TYPE_3D : VK_IMAGE_VIEW_TYPE_2D_ARRAY, levels, slices, VK_FORMAT_UNDEFINED);
    }

    static VulkanImage sprite(VulkanDevice gpu, int width, int height, int levels, int format) {
        int usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (levels > 1) { usage |= VK_IMAGE_USAGE_TRANSFER_SRC_BIT; }
        return new VulkanImage(gpu, width, height, format, usage, VK_IMAGE_ASPECT_COLOR_BIT,
              VK_IMAGE_VIEW_TYPE_2D, levels, 1, VK_FORMAT_UNDEFINED);
    }

    private VulkanImage(VulkanDevice gpu, int width, int height, int format, int usage, int aspect,
          int viewType, int levels, int slices, int alternateFormat) {
        int type = viewType == VK_IMAGE_VIEW_TYPE_3D ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D;
        int depth = type == VK_IMAGE_TYPE_3D ? slices : 1;
        layers = type == VK_IMAGE_TYPE_3D ? 1 : slices;
        device = gpu.handle();
        this.width = width;
        this.height = height;
        this.levels = levels;
        this.format = format;
        if (width < 1 || height < 1 || slices < 1 || levels < 1
              || levels > Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(width, height))) {
            throw new IllegalArgumentException("Invalid image dimensions or mip count");
        }
        try (var stack = MemoryStack.stackPush()) {
            int flags = alternateFormat == VK_FORMAT_UNDEFINED ? 0 : VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT;
            var limits = VkImageFormatProperties.malloc(stack);
            check(vkGetPhysicalDeviceImageFormatProperties(gpu.physical(), format, type,
                  VK_IMAGE_TILING_OPTIMAL, usage, flags, limits), "Check Vulkan image format " + format);
            if (width > limits.maxExtent().width() || height > limits.maxExtent().height()
                  || depth > limits.maxExtent().depth() || levels > limits.maxMipLevels()
                  || layers > limits.maxArrayLayers()) {
                throw new IllegalArgumentException("Image exceeds device limits for format " + format
                      + " (" + width + "x" + height + "x" + depth + ", " + layers + " layers, " + levels + " mips)");
            }
            var info = VkImageCreateInfo.calloc(stack).sType$Default().imageType(type)
                  .flags(flags).format(format).mipLevels(levels).arrayLayers(layers).samples(VK_SAMPLE_COUNT_1_BIT)
                  .tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().set(width, height, depth);
            var result = stack.mallocLong(1);
            check(vkCreateImage(device, info, null, result), "Create image");
            handle = result.get(0);

            var requirements = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, handle, requirements);
            var allocation = VkMemoryAllocateInfo.calloc(stack).sType$Default().allocationSize(requirements.size())
                  .memoryTypeIndex(gpu.memoryType(requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT))
                  .pNext(VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().image(handle));
            memory = gpu.new Allocation(allocation, true, stack);
            check(vkBindImageMemory(device, handle, memory.handle(), 0), "Bind image");

            var viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default().image(handle).format(format)
                  .viewType(viewType);
            viewInfo.subresourceRange().aspectMask(aspect).levelCount(levels).layerCount(layers);
            check(vkCreateImageView(device, viewInfo, null, result), "Create image view");
            view = result.get(0);
            if (alternateFormat != VK_FORMAT_UNDEFINED) {
                check(vkCreateImageView(device, viewInfo.format(alternateFormat), null, result),
                      "Create alternate view");
                alternateView = result.get(0);
            } else if (levels > 1 && (usage & (VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)) != 0) {
                // Draws and compute write the base level. Sampling uses the complete mip chain.
                viewInfo.subresourceRange().levelCount(1);
                check(vkCreateImageView(device, viewInfo, null, result), "Create base level view");
                alternateView = result.get(0);
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    long handle() { return handle; }
    int layers() { return layers; }
    long view() { return view; }
    boolean uploaded() { return uploaded; }
    long alternateView() { return alternateView; }

    /** Record a single immutable RG8 texture in the caller's upload batch. */
    void upload(VulkanUploads uploads, int width, int height, byte[] pixels) {
        if (uploaded) { throw new IllegalStateException("Texture already uploaded"); }
        if (format != VK_FORMAT_R8G8_UNORM || levels != 1 || this.width != width || this.height != height
              || pixels.length != 2L * width * height) {
            throw new IllegalArgumentException("Expected a matching single-level RG8 texture");
        }
        var range = uploads.reserve(pixels.length);
        range.mapped().put(pixels);
        try (var stack = MemoryStack.stackPush()) {
            copy(stack, range.cmd(), range.buffer(), range.offset());
        }
    }

    /** Replace a sampled 2D texture from staging and generate any lower mip levels. */
    void copy(MemoryStack stack, VkCommandBuffer cmd, long staging, int stagingOffset) {
        copy(stack, cmd, staging, stagingOffset, 0, height);
    }

    /**
     * Replace whole rows of a sampled 2D texture from staging and generate any lower mip levels. The other rows
     * keep what an earlier copy gave them.
     */
    void copy(MemoryStack stack, VkCommandBuffer cmd, long staging, int stagingOffset, int top, int rows) {
        copy(stack, cmd, staging, stagingOffset, top, rows, 1);
    }

    void copy(MemoryStack stack, VkCommandBuffer cmd, long staging, int stagingOffset, int top, int rows, int depth) {
        var barrier = beginCopy(stack, cmd, rows < height);
        var copy = VkBufferImageCopy.calloc(1, stack).bufferOffset(stagingOffset);
        copy.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(layers);
        copy.imageOffset().set(0, top, 0);
        copy.imageExtent().set(width, rows, depth);
        vkCmdCopyBufferToImage(cmd, staging, handle, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
        mipmaps(stack, cmd, barrier);
    }

    /** A rendered view can populate a sprite directly on the graphics queue. */
    void copy(MemoryStack stack, VkCommandBuffer cmd, VulkanTarget source) {
        var barrier = beginCopy(stack, cmd, false);
        if (width == source.width() && height == source.height()) {
            var copy = VkImageCopy.calloc(1, stack);
            copy.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            copy.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            copy.extent().set(width, height, 1);
            vkCmdCopyImage(cmd, source.colorImage(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, handle,
                  VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
        } else {
            var blit = VkImageBlit.calloc(1, stack);
            blit.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            blit.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            blit.srcOffsets(1).set(source.width(), source.height(), 1);
            blit.dstOffsets(1).set(width, height, 1);
            vkCmdBlitImage(cmd, source.colorImage(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, handle,
                  VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);
        }
        mipmaps(stack, cmd, barrier);
    }

    /** A copy that keeps part of the image starts from the layout every earlier copy left it in. */
    private VkImageMemoryBarrier.Buffer beginCopy(MemoryStack stack, VkCommandBuffer cmd, boolean keep) {
        if (keep && !uploaded) { throw new IllegalStateException("No earlier image to keep"); }
        var barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(handle)
              .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
              .oldLayout(keep ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED)
              .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
        barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
              .layerCount(layers).levelCount(levels);
        int source = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
        if (uploaded) {
            // A replacement waits for sampling and mip transfers on the same queue.
            source = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT;
            barrier.srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
        }
        vkCmdPipelineBarrier(cmd, source, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
        uploaded = true;
        return barrier;
    }

    /** The base level is ready and the entire image is in transfer destination layout. */
    void mipmaps(MemoryStack stack, VkCommandBuffer cmd, VkImageMemoryBarrier.Buffer barrier) {
        var range = barrier.subresourceRange();
        if (levels > 1) {
            barrier.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                  .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                  .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            range.levelCount(1);
            var blit = VkImageBlit.calloc(1, stack);
            blit.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(range.layerCount());
            blit.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(range.layerCount());
            for (int i = 1; i < levels; i++) {
                range.baseMipLevel(i - 1);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                      0, null, null, barrier);
                blit.srcSubresource().mipLevel(i - 1);
                blit.dstSubresource().mipLevel(i);
                blit.srcOffsets(1).set(Math.max(1, width >> (i - 1)), Math.max(1, height >> (i - 1)), 1);
                blit.dstOffsets(1).set(Math.max(1, width >> i), Math.max(1, height >> i), 1);
                vkCmdBlitImage(cmd, handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, handle,
                      VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);
            }
            range.baseMipLevel(0).levelCount(levels - 1);
            readable(cmd, barrier, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        }
        range.baseMipLevel(levels - 1).levelCount(1);
        readable(cmd, barrier, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    }

    private void readable(VkCommandBuffer cmd, VkImageMemoryBarrier.Buffer barrier, int oldLayout) {
        barrier.oldLayout(oldLayout).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
              .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
              .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
        int consumers = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        if (format == VK_FORMAT_R16G16B16A16_SFLOAT) { consumers |= VK_PIPELINE_STAGE_VERTEX_SHADER_BIT; }
        if (format == VK_FORMAT_R8G8_UNORM || format == VK_FORMAT_R16_SFLOAT) {
            consumers |= VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        }
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, consumers, 0, null, null, barrier);
    }

    @Override
    public void close() {
        if (handle == 0) { return; }
        if (alternateView != 0) { vkDestroyImageView(device, alternateView, null); }
        vkDestroyImageView(device, view, null);
        vkDestroyImage(device, handle, null);
        if (memory != null) { memory.close(); }
        alternateView = view = handle = 0;
    }
}
