/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanWindow;

/** The source publishes on Swing. Only the window thread advances the timeline and installs revisions. */
final class VulkanBoardLoop {
    private final BoardSource source;
    private final VulkanWindow window;
    private final VulkanPlayback timeline = new VulkanPlayback();
    private final BoardCamera camera;
    private final GpuBoardClicks clicks;
    private final int limit;
    private final long start;
    private int shown, installations;
    private boolean loadingShown;
    private boolean eid;
    private double seconds;

    VulkanBoardLoop(BoardSource source, VulkanWindow window, int limit, long start) {
        this.source = source;
        clicks = source instanceof GpuBoardSource game
              ? new GpuBoardClicks(game, new GpuHudState(timeline.history)) : null;
        this.window = window;
        this.limit = limit;
        this.start = start;
        timeline.take(source, 0);
        camera = VulkanMapPreview.camera(timeline.scene(), window, source.uiPreferences().scale());
    }

    int run(String filter, boolean offsets) throws IOException {
        VulkanBoardSession.run(filter, window, VulkanTarget.Mode.DISPLAY, camera, this::prepare, true, offsets,
              source.isGameplay(), this::frames);
        if (shown < limit) { throw new IOException("Preview closed after " + shown + " frames"); }
        System.out.printf("Presented %d preview frames across %d board installation%s%n", shown, installations,
              installations == 1 ? "" : "s");
        return installations;
    }

    private VulkanScene.Revision prepare(VulkanBoardSession view) throws IOException {
        while (!source.isClosed() && timeline.scene() != null) {
            var scene = timeline.scene();
            var sky = timeline.atmosphere();
            if (timeline.replaced()) {
                camera.boardChanged();
                camera.reset(scene);
                seconds = 0;
            }
            long began = System.nanoTime();
            var revision = load(view, new VulkanScene.Load(scene, camera, sky));
            if (revision == null) { return null; }
            // A terrain edit during preparation supersedes this work before it reaches the device.
            timeline.take(source, 0);
            if (source.isClosed() || !window.pollEvents()) { return null; }
            if (!matches(scene, sky, revision.picking().settings())) { continue; }
            System.out.printf("Prepared geometry and textures in %.1f ms (%d cached layers)%n",
                  (System.nanoTime() - began) / 1e6, revision.textures().cachedLayers());
            return revision;
        }
        return null;
    }

    /** Keep GLFW and Vulkan on the owner thread. Consume the next publication only once the job has drained. */
    private VulkanScene.Revision load(VulkanBoardSession view, VulkanScene.Load job) throws IOException {
        try (var loader = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("Vulkan board loader").factory())) {
            var ready = loader.submit(job::build);
            try {
                while (!source.isClosed() && window.pollEvents()) {
                    if (!ready.isDone() && window.updateTarget(view.target(), view.chain())) {
                        float scale = window.metrics().framebufferScale(source.uiPreferences().scale());
                        view.ui().loading(job.progress.snapshot(), scale);
                        if (view.present() && !loadingShown) {
                            loadingShown = true;
                            if (limit <= 0) { window.show(); }
                            System.out.printf("First loading frame in %.1f ms%n", (System.nanoTime() - start) / 1e6);
                        }
                    }
                    try {
                        return ready.get(60, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException waiting) {
                        // Poll for resize, Escape or close without spinning or delaying a completed job.
                    }
                }
                return null;
            } finally {
                // Terrain uses nested fork/join tasks. Cancel cooperatively and let the executor drain them.
                job.cancel();
                view.ui().clear();
                view.input().clearPick(window);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted loading board", interrupted);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof Error error) { throw error; }
            if (failed.getCause() instanceof RuntimeException cause) { throw cause; }
            throw new IOException("Cannot load board", failed.getCause());
        }
    }

    private boolean matches(BoardScene installed, BoardAtmosphere.Settings sky, TerrainSettings settings) {
        return !timeline.replaced() && timeline.scene().tiles() == installed.tiles()
              && Objects.equals(sky, timeline.atmosphere()) && settings.equals(TerrainSettings.capture());
    }

    private boolean updateUnits(VulkanBoardSession view, boolean first) {
        if (timeline.apply(view.board(), first)) { return true; }
        if (!source.isGameplay()) { return false; }
        view.replaceUnits(timeline.scene());
        if (!timeline.apply(view.board(), true)) { throw new IllegalStateException("Unit upload did not fit"); }
        return true;
    }

    private boolean frames(VulkanBoardSession view) throws IOException {
        if (limit <= 0 && !loadingShown && shown == 0 && view.board() != null) { window.show(); }
        var board = view.board();
        if (board == null) {
            while (!source.isClosed() && view.poll()) {
                timeline.take(source, 0);
                if (timeline.scene() != null) { return true; }
                view.present();
            }
            return false;
        }
        installations++;
        var installed = board.scene();
        var sky = timeline.atmosphere();
        var settings = TerrainSettings.current();
        board.eid(eid);
        board.advance(seconds);
        boolean first = true;
        while (!source.isClosed() && view.poll()) {
            var preferences = source.uiPreferences();
            float preference = preferences.scale();
            float elapsed = view.update(preference);
            timeline.take(source, first ? 0 : elapsed);
            if (source.isClosed()) { return false; }
            if (!matches(installed, sky, settings) || !updateUnits(view, first)) {
                eid = board.eid();
                seconds = board.seconds();
                return true;
            }
            var size = window.metrics();
            var overlays = preferences.overlays();
            boolean map = !source.isGameplay() && !source.isEditor();
            if (map) { view.input().hover(source, size, board); }
            var frame = timeline.frame();
            if (clicks != null) { clicks.update(frame, timeline.running()); }
            view.ui().update(board, overlays.hexTypes(), overlays.hexLabelOutline(),
                  map ? frame.tooltip() : "", size.framebufferScale(preference), frame.panels().los());
            if (!view.present(source, frame, clicks)) { continue; }
            first = false;
            if (++shown == 1) {
                System.out.printf("First Vulkan preview frame %dx%d in %.1f ms%n", window.width(), window.height(),
                      (System.nanoTime() - start) / 1e6);
            }
            if (shown == limit) { break; }
        }
        return false;
    }
}
