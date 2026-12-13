/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.IOException;
import java.io.UncheckedIOException;

import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.MegaMek;
import megamek.client.ui.util.ScreenFit;
import org.lwjgl.system.Platform;
import org.megamek.render.vulkan.VulkanWindow;

/** Development launcher. The ordinary client still owns game startup, networking, phases and shutdown. */
public final class VulkanClient {
    private VulkanClient() { }

    public static void main(String[] args) {
        System.getProperties().putIfAbsent("org.lwjgl.system.stackSize", "256");
        // Cocoa requires a main-thread window owner. The desktop host currently switches scenes on its GPU thread.
        if (Platform.get() == Platform.MACOSX) {
            System.err.println("Vulkan game window needs a main-thread host on macOS. Starting with OpenGL.");
        } else {
            // The next battle uses baked SPIR-V. Avoid compiling an unused OpenGL board behind the lobby.
            System.getProperties().putIfAbsent(GpuShaderWarmup.PROPERTY, "false");
            GpuBoardWindow.gameRenderer = VulkanClient::play;
        }
        MegaMek.main(args);
    }

    static void play(GpuBoardWindow game) {
        long start = System.nanoTime();
        // A direct connection can enter a turn before any other screen has initialized the shared camera math.
        GdxNativesLoader.load();
        var bounds = GpuHost.loadBounds();
        if (!game.gameRequested()) { return; }
        try (var window = VulkanWindow.standalone(game.title(), bounds.width(), bounds.height(), false)) {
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
                new VulkanBoardLoop(window, 0, start).play(game, System.getProperty("megamek.vulkan.device", ""),
                      false, game.preview() ? null : UnitDisplayMode.DEFAULT);
            } finally {
                GpuHost.endStandaloneWindow();
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not open the Vulkan board", failure);
        }
    }
}
