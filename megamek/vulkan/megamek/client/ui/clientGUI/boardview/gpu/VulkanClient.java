/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Consumer;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.MegaMek;
import megamek.client.ui.util.ScreenFit;
import org.megamek.render.vulkan.VulkanWindow;

/** Desktop launcher. The ordinary client owns game startup, networking, phases and shutdown. */
public final class VulkanClient {
    private VulkanClient() { }

    public static void main(String[] args) {
        System.getProperties().putIfAbsent("org.lwjgl.system.stackSize", "256");
        // A direct connection can skip the lobby. Select the same Cocoa main-thread dispatch before GLFW loads.
        Lwjgl3ApplicationConfiguration.useGlfwAsync();
        System.getProperties().putIfAbsent(GpuShaderWarmup.PROPERTY, "false");
        GpuHost.desktopRenderer = root -> window("MegaMek", w -> VulkanDesktop.run(root, w));
        GpuBoardWindow.gameRenderer = VulkanClient::play;
        MegaMek.main(args);
    }

    static void play(GpuBoardWindow game) {
        long start = System.nanoTime();
        if (!game.gameRequested()) { return; }
        window(game.title(), window -> {
            try {
                new VulkanBoardLoop(window, 0, start).play(game, System.getProperty("megamek.vulkan.device", ""),
                      false, game.map() ? null : UnitDisplayMode.DEFAULT);
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not open the Vulkan board", failure);
            }
        });
    }

    private static void window(String title, Consumer<VulkanWindow> run) {
        GdxNativesLoader.load();
        var bounds = GpuHost.loadBounds();
        try (var window = VulkanWindow.standalone(title, bounds.width(), bounds.height(), false)) {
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
            try {
                run.accept(window);
            } finally {
                GpuHost.endStandaloneWindow();
            }
        }
    }
}
