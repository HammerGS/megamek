/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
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
        var capture = new FutureTask<>(() -> capture(input.toFile()));
        SwingUtilities.invokeAndWait(capture);
        var frame = capture.get();
        var scene = frame.scene();
        System.out.printf("Captured %s (%dx%d) in %.1f ms%n", input.getFileName(), scene.width(), scene.height(),
              (System.nanoTime() - start) / 1e6);
        // A bounded launch stays hidden on platforms that can present to unmapped windows.
        int limit = Integer.getInteger("megamek.vulkan.previewFrames", 0);
        String filter = System.getProperty("megamek.vulkan.device", "");
        try (var window = VulkanWindow.standalone("MegaMek - " + input.getFileName(), WIDTH, HEIGHT, false)) {
            var camera = camera(scene, window);
            VulkanBoardSession.run(filter, window, camera, prepare(frame, camera), true, false, view -> {
                int shown = 0;
                if (limit <= 0) { window.show(); }
                while (view.poll()) {
                    view.update();
                    if (!view.present()) { continue; }
                    shown++;
                    if (shown == 1) {
                        System.out.printf("First Vulkan preview frame %dx%d in %.1f ms%n", window.width(), window.height(),
                              (System.nanoTime() - start) / 1e6);
                    }
                    if (shown == limit) { break; }
                }
                if (shown < limit) { throw new IOException("Preview closed after " + shown + " frames"); }
                System.out.println("Presented " + shown + " preview frames");
            });
        }
    }

    private static VulkanScene.Revision prepare(BoardSource.Frame frame, BoardCamera camera) {
        long start = System.nanoTime();
        var revision = VulkanScene.prepare(frame.scene(), camera, frame.scenarioAtmosphere());
        System.out.printf("Prepared geometry and textures in %.1f ms (%d cached layers)%n",
              (System.nanoTime() - start) / 1e6, revision.textures().cachedLayers());
        return revision;
    }

    static Path board(String name) throws IOException {
        GdxNativesLoader.load();
        String data = System.getProperty("megamek.vulkan.data");
        if (data != null) { Configuration.setDataDir(new File(data)); }
        Path input = Configuration.dataDir().toPath().resolve("boards").resolve(name);
        if (!Files.isRegularFile(input)) { throw new IOException("Missing board " + input); }
        return input;
    }

    /** Capture and detach the map on the EDT before preparing its geometry on the render thread. */
    static BoardSource.Frame capture(File file) {
        var game = GpuBoardWindow.previewGame(GpuBoardWindow.loadPreview(file), new PlanetaryConditions());
        try (var source = new GpuMapSource(game, null, null)) {
            return source.takeFrame();
        }
    }

    static BoardCamera camera(BoardScene scene, VulkanWindow window) {
        var camera = new BoardCamera();
        if (window == null) {
            camera.resize(WIDTH, HEIGHT);
        } else {
            VulkanInput.prepareCamera(window, scene, camera);
        }
        camera.reset(scene);
        return camera;
    }
}
