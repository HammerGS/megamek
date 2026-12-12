/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.glfw.GLFWVulkan.*;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanSwapchain;
import org.megamek.render.vulkan.VulkanTarget;

/** Standalone GLFW host on the main thread. Close the presentation device and its surface before this window. */
final class KitWindow implements AutoCloseable {
    private final int[] pixelWidth = new int[1], pixelHeight = new int[1];
    private long window;

    KitWindow(int width, int height, boolean visible) {
        // GLFW must resolve instance functions through the same loader as LWJGL, including bundled MoltenVK.
        long loader = VK.getFunctionProvider().getFunctionAddress("vkGetInstanceProcAddr");
        if (loader == 0) { throw new IllegalStateException("Missing vkGetInstanceProcAddr"); }
        glfwInitVulkanLoader(loader);
        if (!glfwInit()) { throw failure("Initialize GLFW"); }
        try {
            if (!glfwVulkanSupported()) { throw failure("No Vulkan driver found by GLFW"); }
            glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
            glfwWindowHint(GLFW_VISIBLE, visible ? GLFW_TRUE : GLFW_FALSE);
            window = glfwCreateWindow(width, height, "MegaMek Vulkan kit", 0, 0);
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

    int width() { return pixelWidth[0]; }
    int height() { return pixelHeight[0]; }

    private boolean drawable() {
        return width() > 0 && height() > 0 && glfwGetWindowAttrib(window, GLFW_ICONIFIED) == GLFW_FALSE;
    }

    /** Borrow the initial target and own at most one replacement. Close before the swapchain and device. */
    final class Targets implements AutoCloseable {
        private final VulkanDevice gpu;
        private final VulkanTarget initial;
        private final VulkanCommands commands;
        private final VulkanSwapchain swapchain;
        private VulkanTarget replacement;

        Targets(VulkanDevice gpu, VulkanTarget initial, VulkanCommands commands, VulkanSwapchain swapchain) {
            this.gpu = gpu;
            this.initial = initial;
            this.commands = commands;
            this.swapchain = swapchain;
        }

        VulkanTarget current() {
            if (!drawable()) { return null; }
            if (replacement != null) {
                if (replacement.width() == width() && replacement.height() == height()) { return replacement; }
                retire();
            }
            if (initial.width() == width() && initial.height() == height()) { return initial; }
            replacement = new VulkanTarget(gpu, width(), height());
            return replacement;
        }

        private void retire() {
            try {
                commands.await();
                swapchain.await();
            } finally {
                replacement.close();
                replacement = null;
            }
        }

        @Override
        public void close() {
            if (replacement != null) { retire(); }
        }
    }

    /** Wait for a drawable framebuffer when minimized. A close event ends the wait. */
    boolean poll() {
        glfwPollEvents();
        while (!glfwWindowShouldClose(window)) {
            glfwGetFramebufferSize(window, pixelWidth, pixelHeight);
            if (drawable()) { return true; }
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
