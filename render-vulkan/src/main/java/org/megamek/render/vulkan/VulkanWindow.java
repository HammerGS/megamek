/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.*;

import java.util.function.IntPredicate;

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
    private Boolean requestedFullscreen;
    private int normalX, normalY, normalWidth, normalHeight;
    private boolean maximized;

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
        return openDevice(filter, null);
    }

    /** The name filter is mandatory. Prefer a matching hardware vendor if the host has a choice. */
    public VulkanDevice openDevice(String filter, IntPredicate preferredVendor) {
        requireOpen();
        var required = glfwGetRequiredInstanceExtensions();
        if (required == null) {
            throw failure("No Vulkan driver with window support was found for this display");
        }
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
        }, preferredVendor);
    }

    private void requireOpen() {
        if (window == 0) { throw new IllegalStateException("Closed Vulkan window"); }
    }

    public long handle() { requireOpen(); return window; }

    public void show() {
        glfwShowWindow(handle());
        needsMapping = false;
    }

    public int width() { return metrics().pixelWidth(); }
    public int height() { return metrics().pixelHeight(); }

    /** Include pending changes so repeated toggles before the next frame cancel each other. */
    public boolean fullscreen() {
        requireOpen();
        return requestedFullscreen != null ? requestedFullscreen : glfwGetWindowMonitor(window) != 0;
    }

    /** Safe from an input callback. Switch monitors only after event dispatch has returned. */
    public void fullscreen(boolean enabled) {
        requireOpen();
        requestedFullscreen = enabled;
    }

    private void applyFullscreen(boolean enabled) {
        requestedFullscreen = null;
        long monitor = glfwGetWindowMonitor(window);
        if (enabled == (monitor != 0)) { return; }
        int[] x = { 0 }, y = { 0 };
        if (enabled) {
            maximized = glfwGetWindowAttrib(window, GLFW_MAXIMIZED) == GLFW_TRUE;
            if (maximized) { glfwRestoreWindow(window); }
            // GLFW window positions and sizes are in screen coordinates, including on Retina displays.
            boolean wayland = glfwGetPlatform() == GLFW_PLATFORM_WAYLAND;
            if (!wayland) { glfwGetWindowPos(window, x, y); }
            glfwGetWindowSize(window, logicalWidth, logicalHeight);
            normalX = x[0];
            normalY = y[0];
            normalWidth = logicalWidth[0];
            normalHeight = logicalHeight[0];
            // Wayland does not expose global placement. Its compositor decides the restored position.
            monitor = wayland ? glfwGetPrimaryMonitor() : currentMonitor();
            var mode = monitor == 0 ? null : glfwGetVideoMode(monitor);
            if (mode != null) {
                glfwSetWindowMonitor(window, monitor, 0, 0, mode.width(), mode.height(), mode.refreshRate());
            }
        } else {
            if (normalWidth == 0) {
                // A borrowed window may already be fullscreen when attached.
                glfwGetMonitorWorkarea(monitor, x, y, logicalWidth, logicalHeight);
                normalX = x[0];
                normalY = y[0];
                normalWidth = logicalWidth[0];
                normalHeight = logicalHeight[0];
            }
            glfwSetWindowMonitor(window, 0, normalX, normalY, normalWidth, normalHeight, GLFW_DONT_CARE);
        }
        if (maximized && glfwGetWindowMonitor(window) == 0) { glfwMaximizeWindow(window); }
    }

    /** Prefer the monitor containing the largest part of the client area, with the primary winning ties. */
    private long currentMonitor() {
        var monitors = glfwGetMonitors();
        if (monitors == null) { return 0; }
        long best = 0, largest = -1;
        int[] x = new int[1], y = new int[1];
        for (int i = 0; i < monitors.limit(); i++) {
            long monitor = monitors.get(i);
            var mode = glfwGetVideoMode(monitor);
            if (mode == null) { continue; }
            glfwGetMonitorPos(monitor, x, y);
            int w = Math.min(normalX + normalWidth, x[0] + mode.width()) - Math.max(normalX, x[0]);
            int h = Math.min(normalY + normalHeight, y[0] + mode.height()) - Math.max(normalY, y[0]);
            long area = (long) Math.max(w, 0) * Math.max(h, 0);
            if (area > largest) {
                best = monitor;
                largest = area;
            }
        }
        return best;
    }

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
        if (requestedFullscreen != null) { applyFullscreen(requestedFullscreen); }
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
