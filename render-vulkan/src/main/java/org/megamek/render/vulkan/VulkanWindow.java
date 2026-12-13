/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.*;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK;
import org.megamek.render.WindowMetrics;

/** Main-thread GLFW window. Close its presentation device and surface before closing this wrapper. */
public final class VulkanWindow implements AutoCloseable {
    private final int[] pixelWidth = new int[1], pixelHeight = new int[1];
    private final int[] logicalWidth = new int[1], logicalHeight = new int[1];
    private final float[] dpiX = new float[1], dpiY = new float[1];
    private WindowMetrics metrics;
    private final boolean ownsGlfw;
    private long window;
    private boolean needsMapping;

    private VulkanWindow(long window, boolean ownsGlfw) {
        this.window = window;
        this.ownsGlfw = ownsGlfw;
        measure();
    }

    /** Own GLFW for this process. A hidden Wayland window is shown on first poll to allow FIFO presentation. */
    public static VulkanWindow standalone(String title, int width, int height, boolean visible) {
        // GLFW must resolve instance functions through the same loader as LWJGL, including bundled MoltenVK.
        long loader = VK.getFunctionProvider().getFunctionAddress("vkGetInstanceProcAddr");
        if (loader == 0) { throw new IllegalStateException("Missing vkGetInstanceProcAddr"); }
        glfwInitVulkanLoader(loader);
        if (!glfwInit()) { throw failure("Initialize GLFW"); }
        try {
            if (!glfwVulkanSupported()) { throw failure("No Vulkan driver found by GLFW"); }
            glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
            glfwWindowHint(GLFW_VISIBLE, visible ? GLFW_TRUE : GLFW_FALSE);
            long handle = glfwCreateWindow(width, height, title, 0, 0);
            if (handle == 0) { throw failure("Create Vulkan window"); }
            var result = new VulkanWindow(handle, true);
            result.needsMapping = !visible && glfwGetPlatform() == GLFW_PLATFORM_WAYLAND;
            return result;
        } catch (RuntimeException | Error failure) {
            glfwTerminate();
            throw failure;
        }
    }

    /**
     * Borrow a live GLFW_NO_API window. The host initializes GLFW with the same Vulkan loader as LWJGL,
     * controls visibility (including mapping before presentation on Wayland) and retains ownership.
     */
    public static VulkanWindow attach(long handle) {
        if (handle == 0 || glfwGetWindowAttrib(handle, GLFW_CLIENT_API) != GLFW_NO_API) {
            throw new IllegalArgumentException("Expected a GLFW_NO_API window");
        }
        return new VulkanWindow(handle, false);
    }

    public VulkanDevice openDevice(String filter) {
        requireOpen();
        var required = glfwGetRequiredInstanceExtensions();
        if (required == null) { throw failure("Query Vulkan surface extensions"); }
        String[] names = new String[required.remaining()];
        for (int i = 0; i < names.length; i++) {
            names[i] = required.getStringUTF8(required.position() + i);
        }
        return VulkanDevice.open(filter, names, instance -> {
            try (var stack = MemoryStack.stackPush()) {
                var surface = stack.mallocLong(1);
                VulkanDevice.check(glfwCreateWindowSurface(instance, handle(), null, surface), "Create GLFW surface");
                return surface.get(0);
            }
        });
    }

    private void requireOpen() {
        if (window == 0) { throw new IllegalStateException("Closed Vulkan window"); }
    }

    public long handle() { requireOpen(); return window; }

    public void show() {
        glfwShowWindow(handle());
        needsMapping = false;
    }

    public void title(String name) { glfwSetWindowTitle(handle(), name); }
    public int width() { return metrics().pixelWidth(); }
    public int height() { return metrics().pixelHeight(); }

    /** Last window and framebuffer measurements. An unchanged monitor and size reuse the same snapshot. */
    public WindowMetrics metrics() { requireOpen(); return metrics; }

    private void measure() {
        glfwGetFramebufferSize(window, pixelWidth, pixelHeight);
        glfwGetWindowSize(window, logicalWidth, logicalHeight);
        glfwGetWindowContentScale(window, dpiX, dpiY);
        float dpi = Math.max(dpiX[0], dpiY[0]);
        if (metrics == null || metrics.width() != logicalWidth[0] || metrics.height() != logicalHeight[0]
              || metrics.pixelWidth() != pixelWidth[0] || metrics.pixelHeight() != pixelHeight[0]
              || metrics.contentScale() != dpi) {
            metrics = new WindowMetrics(logicalWidth[0], logicalHeight[0], pixelWidth[0], pixelHeight[0], dpi);
        }
    }

    /** Process pending input without waiting for a drawable surface, including between loading jobs. */
    public boolean pollEvents() {
        requireOpen();
        glfwPollEvents();
        return !glfwWindowShouldClose(handle());
    }

    /** Refresh after the host pumps events. A minimized window leaves the last usable target intact. */
    public boolean updateTarget(VulkanTarget target, VulkanSwapchain swapchain) {
        requireOpen();
        if (needsMapping) { show(); }
        measure();
        if (!metrics.drawable() || glfwGetWindowAttrib(window, GLFW_ICONIFIED) != GLFW_FALSE) { return false; }
        if (target.width() != width() || target.height() != height()) {
            swapchain.await();
            target.resize(width(), height());
        }
        return true;
    }

    /** Wait through minimization when there is no background work to service. */
    public boolean poll(VulkanTarget target, VulkanSwapchain swapchain) {
        if (!pollEvents()) { return false; }
        do {
            if (updateTarget(target, swapchain)) { return true; }
            glfwWaitEvents();
        } while (!glfwWindowShouldClose(handle()));
        return false;
    }

    /** Request a size in window coordinates. Framebuffer pixels can differ on high-DPI displays. */
    public void resize(int width, int height) {
        glfwSetWindowSize(handle(), width, height);
        glfwPollEvents();
        requireOpen();
        measure();
    }

    private static IllegalStateException failure(String action) {
        try (var stack = MemoryStack.stackPush()) {
            var message = stack.callocPointer(1);
            int code = glfwGetError(message);
            String detail = message.get(0) == 0 ? "" : " (GLFW " + code + ", " + message.getStringUTF8(0) + ")";
            return new IllegalStateException(action + detail);
        }
    }

    @Override
    public void close() {
        long handle = window;
        window = 0;
        if (ownsGlfw && handle != 0) {
            try {
                glfwDestroyWindow(handle);
            } finally {
                glfwTerminate();
            }
        }
    }
}
