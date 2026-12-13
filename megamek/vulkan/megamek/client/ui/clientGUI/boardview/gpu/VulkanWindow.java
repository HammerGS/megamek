/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.*;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanSwapchain;
import org.megamek.render.vulkan.VulkanTarget;

/** Standalone GLFW host on the main thread. Close the presentation device and its surface before this window. */
final class VulkanWindow implements AutoCloseable {
    private final int[] pixelWidth = new int[1], pixelHeight = new int[1];
    private long window;
    private boolean needsMapping;

    VulkanWindow(int width, int height, boolean visible) {
        // GLFW must resolve instance functions through the same loader as LWJGL, including bundled MoltenVK.
        long loader = VK.getFunctionProvider().getFunctionAddress("vkGetInstanceProcAddr");
        if (loader == 0) { throw new IllegalStateException("Missing vkGetInstanceProcAddr"); }
        glfwInitVulkanLoader(loader);
        if (!glfwInit()) { throw failure("Initialize GLFW"); }
        try {
            if (!glfwVulkanSupported()) { throw failure("No Vulkan driver found by GLFW"); }
            glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
            glfwWindowHint(GLFW_VISIBLE, visible ? GLFW_TRUE : GLFW_FALSE);
            // An unmapped Wayland surface can block FIFO presentation after the first frame.
            needsMapping = !visible && glfwGetPlatform() == GLFW_PLATFORM_WAYLAND;
            window = glfwCreateWindow(width, height, "MegaMek", 0, 0);
            if (window == 0) { throw failure("Create Vulkan window"); }
            glfwGetFramebufferSize(window, pixelWidth, pixelHeight);
        } catch (RuntimeException | Error failure) {
            glfwTerminate();
            throw failure;
        }
    }

    VulkanDevice openDevice(String filter) {
        var required = glfwGetRequiredInstanceExtensions();
        if (required == null) { throw failure("Query Vulkan surface extensions"); }
        String[] names = new String[required.remaining()];
        for (int i = 0; i < names.length; i++) {
            names[i] = required.getStringUTF8(required.position() + i);
        }
        return VulkanDevice.open(filter, names, instance -> {
            try (var stack = MemoryStack.stackPush()) {
                var surface = stack.mallocLong(1);
                VulkanDevice.check(glfwCreateWindowSurface(instance, window, null, surface), "Create GLFW surface");
                return surface.get(0);
            }
        });
    }

    long handle() { return window; }
    void show() {
        glfwShowWindow(window);
        needsMapping = false;
    }
    void title(String name) { glfwSetWindowTitle(window, name); }
    int width() { return pixelWidth[0]; }
    int height() { return pixelHeight[0]; }

    private boolean drawable() {
        return width() > 0 && height() > 0 && glfwGetWindowAttrib(window, GLFW_ICONIFIED) == GLFW_FALSE;
    }

    /** Wait through minimization. Retire old target images only on an actual framebuffer size change. */
    boolean poll(VulkanTarget target, VulkanSwapchain swapchain) {
        if (needsMapping) { show(); }
        glfwPollEvents();
        while (!glfwWindowShouldClose(window)) {
            glfwGetFramebufferSize(window, pixelWidth, pixelHeight);
            if (drawable()) {
                if (target.width() != width() || target.height() != height()) {
                    swapchain.await();
                    target.resize(width(), height());
                }
                return true;
            }
            glfwWaitEvents();
        }
        return false;
    }

    /** Request a size in window coordinates. Framebuffer pixels can differ on high-DPI displays. */
    void resize(int width, int height) {
        glfwSetWindowSize(window, width, height);
        glfwPollEvents();
        glfwGetFramebufferSize(window, pixelWidth, pixelHeight);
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
        if (window != 0) {
            glfwDestroyWindow(window);
            window = 0;
            glfwTerminate();
        }
    }
}
