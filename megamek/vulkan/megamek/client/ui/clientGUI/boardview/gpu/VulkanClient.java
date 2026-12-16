/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.MegaMek;
import megamek.client.ui.util.ScreenFit;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanPipelineCache;
import org.megamek.render.vulkan.VulkanWindow;

/** Desktop launcher. The ordinary client owns game startup, networking, phases and shutdown. */
public final class VulkanClient implements GpuHost.DesktopRenderer {
    private VulkanWindow window;
    private VulkanDevice gpu;
    private VulkanPipelineCache cache;

    VulkanClient() { }

    public static void main(String[] args) {
        System.getProperties().putIfAbsent("org.lwjgl.system.stackSize", "256");
        // A direct connection can skip the lobby. Select the same Cocoa main-thread dispatch before GLFW loads.
        Lwjgl3ApplicationConfiguration.useGlfwAsync();
        System.getProperties().putIfAbsent(GpuShaderWarmup.PROPERTY, "false");
        var client = new VulkanClient();
        GpuHost.desktopRenderer = client;
        GpuBoardWindow.gameRenderer = client::play;
        MegaMek.main(args);
    }

    @Override public void render(GpuHost.Root root) {
        open("MegaMek");
        VulkanDesktop.run(root, window, gpu, cache);
    }

    void play(GpuBoardWindow game) {
        if (!game.gameRequested()) { return; }
        long start = System.nanoTime();
        try {
            open(game.title());
            new VulkanBoardLoop(window, 0, start).play(game, gpu, cache, false,
                  game.map() ? null : UnitDisplayMode.DEFAULT);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not open the Vulkan board", failure);
        } finally {
            if (GpuHost.desktopRenderer != this) { close(); }
        }
    }

    private void open(String title) {
        if (window != null) {
            glfwSetWindowTitle(window.handle(), title);
            glfwSetWindowShouldClose(window.handle(), false);
            return;
        }
        GdxNativesLoader.load();
        var bounds = GpuHost.loadBounds();
        window = VulkanWindow.standalone(title, bounds.width(), bounds.height(), false);
        try {
            long handle = window.handle();
            glfwSetWindowSizeLimits(handle, GpuWindowBounds.MINIMUM_WIDTH, GpuWindowBounds.MINIMUM_HEIGHT,
                  GLFW_DONT_CARE, GLFW_DONT_CARE);
            if (!bounds.centred() && glfwGetPlatform() != GLFW_PLATFORM_WAYLAND) {
                var fitted = ScreenFit.fit(bounds.rectangle(), GpuWindowBounds.workAreas());
                glfwSetWindowPos(handle, fitted.x, fitted.y);
                if (fitted.width != bounds.width() || fitted.height != bounds.height()) {
                    window.resize(fitted.width, fitted.height);
                }
            }
            if (bounds.maximized()) { glfwMaximizeWindow(handle); }
            GpuHost.beginStandaloneWindow(handle, bounds);
            gpu = window.openDevice(System.getProperty("megamek.vulkan.device", ""));
            cache = new VulkanPipelineCache(gpu, Path.of("cache"));
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    @Override public void close() {
        if (window == null) { return; }
        try (var nativeWindow = window; var device = gpu; var programs = cache) {
            GpuHost.endStandaloneWindow();
            if (programs != null) { programs.save(); }
        } finally {
            window = null;
            gpu = null;
            cache = null;
        }
    }
}
