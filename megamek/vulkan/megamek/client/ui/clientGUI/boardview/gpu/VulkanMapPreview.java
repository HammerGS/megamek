/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.Configuration;
import megamek.common.planetaryConditions.PlanetaryConditions;
import org.megamek.render.vulkan.VulkanWindow;

/** Standalone Vulkan map viewer. Its main thread owns GLFW for the lifetime of the process. */
public final class VulkanMapPreview {
    static final int WIDTH = Integer.getInteger("megamek.vulkan.width", 1440);
    static final int HEIGHT = Integer.getInteger("megamek.vulkan.height", 960);

    private VulkanMapPreview() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) { throw new IllegalArgumentException("Expected a board file"); }
        // This process uses AWT for capture only. Keep the native window on GLFW's main thread.
        System.setProperty("java.awt.headless", "true");
        System.getProperties().putIfAbsent("org.lwjgl.system.stackSize", "256");
        long start = System.nanoTime();
        Path input = board(args[0]);
        var capture = CompletableFuture.supplyAsync(() -> open(input.toFile()), SwingUtilities::invokeLater);
        int limit = Integer.getInteger("megamek.vulkan.previewFrames", 0);
        String filter = System.getProperty("megamek.vulkan.device", "");
        try (var window = VulkanWindow.standalone("MegaMek - " + input.getFileName(), WIDTH, HEIGHT, false)) {
            var loop = new VulkanBoardLoop(window, limit, start);
            loop.run(filter, false, capture, false);
        } finally {
            // Closing during map capture still retires the source and its Swing timer when capture finishes.
            capture.thenAcceptAsync(GpuMapSource::close, SwingUtilities::invokeLater);
        }
    }

    static Path board(String name) throws IOException {
        GdxNativesLoader.load();
        String data = System.getProperty("megamek.vulkan.data");
        if (data != null) { Configuration.setDataDir(new File(data)); }
        Path input = Configuration.dataDir().toPath().resolve("boards").resolve(name);
        if (!Files.isRegularFile(input)) { throw new IOException("Missing board " + input); }
        return input;
    }

    static GpuMapSource open(File file) {
        var game = GpuBoardWindow.previewGame(GpuBoardWindow.loadPreview(file), new PlanetaryConditions());
        return new GpuMapSource(game, null, null);
    }

    static BoardCamera camera(BoardScene scene, VulkanWindow window, float preference) {
        var camera = new BoardCamera();
        if (window == null) {
            camera.resize(WIDTH, HEIGHT);
        } else {
            var metrics = window.metrics();
            camera.resize(window.width(), window.height(), scene, metrics.drawable() ? metrics.framebufferScale(preference) : 1);
        }
        return camera;
    }
}
