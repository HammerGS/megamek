/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import javax.imageio.ImageIO;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.MegaMek;
import megamek.client.ui.util.ScreenFit;
import megamek.common.Configuration;
import megamek.logging.MMLogger;
import org.lwjgl.glfw.GLFWImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanPipelineCache;
import org.megamek.render.vulkan.VulkanWindow;

/** Desktop launcher. The ordinary client owns game startup, networking, phases and shutdown. */
public final class VulkanClient implements GpuHost.DesktopRenderer {
    private static final MMLogger LOGGER = MMLogger.create(VulkanClient.class);
    private VulkanWindow window;
    private VulkanDevice gpu;
    private VulkanPipelineCache cache;

    public VulkanClient() {
        System.getProperties().putIfAbsent("org.lwjgl.system.stackSize", "256");
        // A direct connection can skip the lobby. Select the same Cocoa main-thread dispatch before GLFW loads.
        Lwjgl3ApplicationConfiguration.useGlfwAsync();
    }

    public static void main(String[] args) {
        if (args.length > 0 && ("--opengl".equalsIgnoreCase(args[0]) || "--vulkan".equalsIgnoreCase(args[0]))) {
            System.setProperty(GpuHost.RENDERER_PROPERTY, args[0].substring(2));
            args = Arrays.copyOfRange(args, 1, args.length);
        }
        MegaMek.main(args);
    }

    @Override public void render(GpuHost.Root root) {
        open("MegaMek");
        VulkanDesktop.run(root, window, gpu, cache);
    }

    @Override public void play(GpuBoardWindow game) {
        if (!game.gameRequested()) { return; }
        long start = System.nanoTime();
        try {
            open(game.title());
            new VulkanBoardLoop(window, 0, start).play(game, gpu, cache, false,
                  game.map() ? null : UnitDisplayMode.DEFAULT);
            // The shared desktop survives the board and the EDT can exit the JVM before close().
            if (GpuHost.keepsOpen()) { cache.save(); }
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not open the Vulkan board", failure);
        }
    }

    private void open(String title) {
        if (window != null) {
            glfwSetWindowTitle(window.handle(), title);
            glfwSetWindowShouldClose(window.handle(), false);
            return;
        }
        GpuHost.requestGraphicsCard();
        GdxNativesLoader.load();
        var bounds = GpuHost.loadBounds();
        window = VulkanWindow.standalone(title, bounds.width(), bounds.height(), false);
        try {
            long handle = window.handle();
            icons(handle);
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
            String filter = System.getProperty(GpuGraphicsCard.VULKAN_DEVICE, "").strip();
            var card = GpuGraphicsCard.applied();
            gpu = window.openDevice(filter, filter.isEmpty() && card != null && !GpuGraphicsCard.cards().isEmpty()
                  ? card::matches : null);
            LOGGER.info("3D board: Vulkan {} on {}, driver {}", gpu.apiVersion(), gpu.name(), gpu.driverVersion());
            cache = new VulkanPipelineCache(gpu, Configuration.configDir().toPath().resolve("gpu-pipeline-cache"));
        } catch (RuntimeException | Error failure) {
            try {
                close();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** GLFW copies the program's icons. The Windows taskbar also reads the shared window class. */
    private static void icons(long handle) {
        if (glfwGetPlatform() != GLFW_PLATFORM_WIN32 && glfwGetPlatform() != GLFW_PLATFORM_X11) { return; }
        var files = GpuBoardWindow.windowIcons();
        if (files.length == 0) { return; }
        var pixels = new ByteBuffer[files.length];
        try (var stack = MemoryStack.stackPush()) {
            var icons = GLFWImage.malloc(files.length, stack);
            int count = 0;
            for (String path : files) {
                var image = ImageIO.read(new File(path));
                if (image == null) { continue; }
                int w = image.getWidth(), h = image.getHeight();
                var rgba = MemoryUtil.memAlloc(w * h * 4).order(ByteOrder.BIG_ENDIAN);
                pixels[count] = rgba;
                for (int argb : image.getRGB(0, 0, w, h, null, 0, w)) {
                    rgba.putInt(Integer.rotateLeft(argb, 8));
                }
                icons.get(count++).set(w, h, rgba.flip());
            }
            if (count != 0) {
                glfwSetWindowIcon(handle, icons.limit(count));
                GpuNativeDialogOwner.Win32.useWindowIconsForClass(handle);
            }
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn(failure, "Could not set the Vulkan window icon");
        } finally {
            for (var buffer : pixels) { MemoryUtil.memFree(buffer); }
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
