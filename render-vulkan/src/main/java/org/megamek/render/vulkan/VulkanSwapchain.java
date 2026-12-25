/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.megamek.render.vulkan.VulkanDevice.check;

import java.util.function.BiConsumer;
import java.util.function.IntPredicate;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

/**
 * Presents offscreen color on the same graphics queue that produced it. Acquire semaphores follow frame
 * slots. Present semaphores follow acquired images, since a submission fence does not cover presentation.
 * One window thread owns the device, targets and swapchain.
 */
public final class VulkanSwapchain implements AutoCloseable {
    private static final int SLOTS = 2;
    private static final int SOURCE = VK_FORMAT_R8G8B8A8_UNORM;
    private final VulkanDevice gpu;
    private final VkDevice device;
    private final VulkanCommands[] frames = new VulkanCommands[SLOTS];
    private final VulkanTimings[] timings = new VulkanTimings[SLOTS];
    private boolean measure;
    private long gpuNanos;
    private final long[] acquired = new long[SLOTS];
    private final long[] fences = new long[SLOTS];
    private final boolean[] presenting = new boolean[SLOTS];
    private final int filter;
    private int slot, width, height, requestedWidth, requestedHeight;
    private long swapchain;
    private long[] images, ready;
    private boolean dirty = true;
    private boolean suboptimal;
    private boolean sync = true;
    private int alternative, activeMode = VK_PRESENT_MODE_FIFO_KHR;

    public VulkanSwapchain(VulkanDevice gpu) {
        if (gpu.surface() == 0) { throw new IllegalArgumentException("No window surface"); }
        this.gpu = gpu;
        device = gpu.handle();
        try (var stack = MemoryStack.stackPush()) {
            alternative = unpacedMode(stack);
            var properties = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(gpu.physical(), SOURCE, properties);
            filter = (properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) != 0
                  ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
            var result = stack.mallocLong(1);
            for (int i = 0; i < SLOTS; i++) {
                frames[i] = new VulkanCommands(gpu);
                acquired[i] = semaphore();
                if (gpu.presentFences()) {
                    check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, result),
                          "Create presentation fence");
                    fences[i] = result.get(0);
                }
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public int width() { return width; }
    public int height() { return height; }

    /** Effective setting for the next presentation, including the FIFO-only surface fallback. */
    public boolean vsync() { return selectedMode() == VK_PRESENT_MODE_FIFO_KHR; }

    public boolean vsyncAdjustable() { return alternative != VK_PRESENT_MODE_FIFO_KHR; }

    /** Defer the change to the next acquisition. A second toggle can cancel it without a rebuild. */
    public void vsync(boolean enabled) { sync = enabled; }

    /** Re-negotiate presentation on the next acquisition, even if the framebuffer size is unchanged. */
    public void invalidate() { dirty = true; }

    private int selectedMode() { return sync ? VK_PRESENT_MODE_FIFO_KHR : alternative; }

    // IMMEDIATE allows tearing. MAILBOX keeps the compositor synchronized while letting the producer run ahead.
    private int unpacedMode(MemoryStack stack) {
        var count = stack.ints(0);
        check(vkGetPhysicalDeviceSurfacePresentModesKHR(gpu.physical(), gpu.surface(), count, null),
              "Count surface present modes");
        if (count.get(0) == 0) { return VK_PRESENT_MODE_FIFO_KHR; }
        var modes = stack.mallocInt(count.get(0));
        int status = vkGetPhysicalDeviceSurfacePresentModesKHR(gpu.physical(), gpu.surface(), count, modes);
        // If the set grew between calls, the returned subset is still valid. Refresh on the next rebuild.
        if (status != VK_INCOMPLETE) { check(status, "Read surface present modes"); }
        int fallback = VK_PRESENT_MODE_FIFO_KHR;
        for (int i = 0; i < count.get(0); i++) {
            int mode = modes.get(i);
            if (mode == VK_PRESENT_MODE_IMMEDIATE_KHR) { return mode; }
            if (mode == VK_PRESENT_MODE_MAILBOX_KHR) { fallback = mode; }
        }
        return fallback;
    }

    private long semaphore() {
        try (var stack = MemoryStack.stackPush()) {
            var result = stack.mallocLong(1);
            check(vkCreateSemaphore(device, VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null, result),
                  "Create swapchain semaphore");
            return result.get(0);
        }
    }

    static boolean supported(VkPhysicalDevice gpu, long surface) {
        try (var stack = MemoryStack.stackPush()) {
            var caps = VkSurfaceCapabilitiesKHR.malloc(stack);
            check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu, surface, caps), "Read surface capabilities");
            var properties = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(gpu, SOURCE, properties);
            return (caps.supportedUsageFlags() & VK_IMAGE_USAGE_TRANSFER_DST_BIT) != 0
                  && (properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_BLIT_SRC_BIT) != 0
                  && format(gpu, surface) != VK_FORMAT_UNDEFINED;
        }
    }

    // The target has already undergone the display transform. Blitting to an sRGB format would apply it again.
    private static int format(VkPhysicalDevice gpu, long surface) {
        try (var stack = MemoryStack.stackPush()) {
            var count = stack.ints(0);
            check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, count, null), "Count surface formats");
            if (count.get(0) == 0) { return VK_FORMAT_UNDEFINED; }
            var formats = VkSurfaceFormatKHR.malloc(count.get(0), stack);
            check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, count, formats), "Read surface formats");
            var properties = VkFormatProperties.malloc(stack);
            return chooseFormat(formats.limit(count.get(0)), format -> {
                vkGetPhysicalDeviceFormatProperties(gpu, format, properties);
                return (properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
            });
        }
    }

    /** An X11 visual with 30-bit colour can expose only packed ten-bit SDR destinations. */
    static int chooseFormat(VkSurfaceFormatKHR.Buffer formats, IntPredicate canBlit) {
        int fallback = VK_FORMAT_UNDEFINED;
        for (var candidate : formats) {
            if (candidate.colorSpace() != VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) { continue; }
            int format = candidate.format() == VK_FORMAT_UNDEFINED ? SOURCE : candidate.format();
            if (format == SOURCE || format == VK_FORMAT_B8G8R8A8_UNORM) {
                if (canBlit.test(format)) { return format; }
            } else if ((format == VK_FORMAT_A2B10G10R10_UNORM_PACK32 || format == VK_FORMAT_A2R10G10B10_UNORM_PACK32)
                  && fallback == VK_FORMAT_UNDEFINED && canBlit.test(format)) {
                fallback = format;
            }
        }
        return fallback;
    }

    private boolean resize(int framebufferWidth, int framebufferHeight) {
        dirty = true;
        try (var stack = MemoryStack.stackPush()) {
            var caps = VkSurfaceCapabilitiesKHR.malloc(stack);
            check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu.physical(), gpu.surface(), caps),
                  "Refresh surface capabilities");
            int w = caps.currentExtent().width(), h = caps.currentExtent().height();
            if (w == -1) {
                w = Math.clamp(framebufferWidth, caps.minImageExtent().width(), caps.maxImageExtent().width());
                h = Math.clamp(framebufferHeight, caps.minImageExtent().height(), caps.maxImageExtent().height());
            }
            if (w <= 0 || h <= 0) { return false; }
            int format = format(gpu.physical(), gpu.surface());
            if (format == VK_FORMAT_UNDEFINED || (caps.supportedUsageFlags() & VK_IMAGE_USAGE_TRANSFER_DST_BIT) == 0) {
                throw new IllegalStateException("Surface no longer supports an SDR blit");
            }
            alternative = unpacedMode(stack);
            int count = Math.max(caps.minImageCount(), SLOTS + 1);
            if (caps.maxImageCount() > 0) { count = Math.min(count, caps.maxImageCount()); }
            var info = VkSwapchainCreateInfoKHR.calloc(stack).sType$Default().surface(gpu.surface())
                  .minImageCount(count).imageFormat(format).imageColorSpace(VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                  .imageArrayLayers(1).imageUsage(VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                  .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE).preTransform(caps.currentTransform())
                  .compositeAlpha(Integer.lowestOneBit(caps.supportedCompositeAlpha()))
                  .presentMode(selectedMode()).clipped(true).oldSwapchain(swapchain);
            info.imageExtent().set(w, h);
            var result = stack.mallocLong(1);
            drain();
            try {
                int status = vkCreateSwapchainKHR(device, info, null, result);
                if (status == VK_ERROR_OUT_OF_DATE_KHR) { return false; }
                check(status, "Create swapchain");
            } finally {
                // Passing oldSwapchain retires the old chain even if creation fails.
                destroyChain();
            }
            swapchain = result.get(0);
            var size = stack.ints(0);
            check(vkGetSwapchainImagesKHR(device, swapchain, size, null), "Count swapchain images");
            var handles = stack.mallocLong(size.get(0));
            check(vkGetSwapchainImagesKHR(device, swapchain, size, handles), "Get swapchain images");
            images = new long[size.get(0)];
            ready = new long[images.length];
            for (int i = 0; i < images.length; i++) {
                images[i] = handles.get(i);
                ready[i] = semaphore();
            }
            activeMode = info.presentMode();
            width = w;
            height = h;
            requestedWidth = framebufferWidth;
            requestedHeight = framebufferHeight;
            dirty = false;
            return true;
        }
    }

    /** Opt in for one draw. Reuse the presentation fences, never wait for a query in the middle of a frame. */
    public long gpuNanos() {
        measure = true;
        return gpuNanos;
    }

    /**
     * Record graphics and the display blit in the acquired slot. The acquire semaphore waits at transfer,
     * so earlier graphics work may run while presentation releases the swapchain image. The callback leaves
     * the target in transfer-source layout. Keep its resources alive until the slot retires or await() returns.
     * Returns false for zero extent, acquire timeout or a surface/swapchain retry.
     */
    public boolean present(VulkanTarget target, BiConsumer<VkCommandBuffer, VulkanTarget> render) {
        int framebufferWidth = target.width(), framebufferHeight = target.height();
        if (framebufferWidth <= 0 || framebufferHeight <= 0) {
            dirty = true;
            return false;
        }
        try (var stack = MemoryStack.stackPush()) {
            if (dirty || selectedMode() != activeMode || framebufferWidth != requestedWidth
                  || framebufferHeight != requestedHeight) {
                if (!resize(framebufferWidth, framebufferHeight)) { return false; }
            }
            awaitSlot(slot);
            VulkanTimings timer = timings[slot];
            if (timer != null && timer.read()) { gpuNanos = Math.max(0, timer.elapsedNanos(0)); }
            if (measure && timer == null) {
                timings[slot] = timer = new VulkanTimings(gpu, frames[slot], 1);
            }
            var index = stack.mallocInt(1);
            int status = vkAcquireNextImageKHR(device, swapchain, 50_000_000L, acquired[slot], 0, index);
            if (status == VK_TIMEOUT || status == VK_NOT_READY) { return false; }
            if (status == VK_ERROR_OUT_OF_DATE_KHR) { dirty = true; return false; }
            boolean changed = status == VK_SUBOPTIMAL_KHR;
            if (!changed) { check(status, "Acquire swapchain image"); }

            int i = index.get(0);
            var cmd = frames[slot].begin();
            try {
                boolean timed = measure;
                measure = false;
                if (timed) { timer.begin(cmd); }
                render.accept(cmd, target);
                if (timed) { timer.mark(cmd); }
            } catch (RuntimeException failure) {
                // An embedded renderer can fail midway through recording. Discard the partial commands,
                // consume the acquire semaphore and retire the unpresented image with this swapchain.
                dirty = true;
                try {
                    frames[slot].begin();
                    frames[slot].submit(acquired[slot], 0);
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            blit(cmd, target, images[i]);
            frames[slot].submit(acquired[slot], ready[i]);

            var info = VkPresentInfoKHR.calloc(stack).sType$Default().pWaitSemaphores(stack.longs(ready[i]))
                  .swapchainCount(1).pSwapchains(stack.longs(swapchain)).pImageIndices(index);
            if (fences[slot] != 0) {
                check(vkResetFences(device, fences[slot]), "Reset presentation fence");
                info.pNext(VkSwapchainPresentFenceInfoEXT.calloc(stack).sType$Default()
                      .pFences(stack.longs(fences[slot])));
            }
            synchronized (gpu.queue()) { status = vkQueuePresentKHR(gpu.queue(), info); }
            // Out-of-date and surface-lost results still enqueue the semaphore wait.
            presenting[slot] = fences[slot] != 0 && (status == VK_SUCCESS || status == VK_SUBOPTIMAL_KHR
                  || status == VK_ERROR_OUT_OF_DATE_KHR || status == VK_ERROR_SURFACE_LOST_KHR);
            slot = (slot + 1) % SLOTS;
            if (status == VK_ERROR_OUT_OF_DATE_KHR) { dirty = true; return false; }
            if (status == VK_SUBOPTIMAL_KHR) { changed = true; }
            else { check(status, "Present swapchain image"); }
            // A compositor can keep reporting SUBOPTIMAL after a successful rebuild. Resize once per
            // transition, while still reacting unconditionally to actual framebuffer size changes.
            dirty = changed && !suboptimal;
            suboptimal = changed;
            return true;
        } catch (VulkanDevice.SurfaceLost lost) {
            drain();
            destroyChain();
            dirty = true;
            suboptimal = false;
            gpu.recreateSurface();
            return false;
        }
    }

    private void blit(VkCommandBuffer cmd, VulkanTarget target, long image) {
        try (var stack = MemoryStack.stackPush()) {
            var barrier = VkImageMemoryBarrier.calloc(1, stack).sType$Default().image(image)
                  .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                  .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                  .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                  0, null, null, barrier);
            var region = VkImageBlit.calloc(1, stack);
            region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
            region.srcOffsets(1).set(target.width(), target.height(), 1);
            region.dstOffsets(1).set(width, height, 1);
            vkCmdBlitImage(cmd, target.colorImage(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                  image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, filter);
            barrier.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                  .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(0);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                  0, null, null, barrier);
        }
    }

    private void awaitSlot(int i) {
        if (frames[i] != null) { frames[i].await(); }
        if (presenting[i]) {
            presenting[i] = false;
            check(vkWaitForFences(device, fences[i], true, -1L), "Wait for presentation");
        }
    }

    /** Once the render and blit submissions complete, their resources can be released or replaced. */
    public void await() {
        for (int i = 0; i < SLOTS; i++) { awaitSlot(i); }
    }

    private void drain() {
        if (swapchain == 0) { return; }
        await();
        // Without maintenance1 there is no direct presentation completion fence. Only on teardown or resize.
        if (!gpu.presentFences()) {
            synchronized (gpu.queue()) { check(vkQueueWaitIdle(gpu.queue()), "Drain presentation queue"); }
        }
    }

    private void destroyChain() {
        if (ready != null) {
            for (long semaphore : ready) { vkDestroySemaphore(device, semaphore, null); }
            ready = images = null;
        }
        if (swapchain != 0) {
            vkDestroySwapchainKHR(device, swapchain, null);
            swapchain = 0;
        }
    }

    @Override
    public void close() {
        try {
            drain();
        } finally {
            destroyChain();
            for (int i = 0; i < SLOTS; i++) {
                vkDestroySemaphore(device, acquired[i], null);
                vkDestroyFence(device, fences[i], null);
                acquired[i] = fences[i] = 0;
                if (timings[i] != null) { timings[i].close(); }
                if (frames[i] != null) { frames[i].close(); }
            }
        }
    }
}
