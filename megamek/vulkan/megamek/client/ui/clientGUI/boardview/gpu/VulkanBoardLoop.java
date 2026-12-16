/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.glfwSetWindowShouldClose;
import static org.lwjgl.glfw.GLFW.glfwSetWindowTitle;
import static org.lwjgl.glfw.GLFW.glfwWaitEventsTimeout;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

import megamek.client.ui.boardeditor.BoardEditorSession.Tool;
import megamek.client.ui.clientGUI.BoardGraphics;
import megamek.logging.MMLogger;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanPipelineCache;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanWindow;

/** The source publishes on Swing. Only the window thread advances the timeline and installs revisions. */
final class VulkanBoardLoop {
    private static final MMLogger LOGGER = MMLogger.create(VulkanBoardLoop.class);
    private BoardSource source;
    private GpuBoardWindow host;
    private String title;
    private final VulkanWindow window;
    private final VulkanPlayback timeline;
    private final BoardCamera camera;
    private final int limit;
    private final long start;
    private int shown, installations;
    private boolean loadingShown;
    private boolean openingGame, closeRequested;
    private BiConsumer<VulkanBoardSession, BoardSource.Frame> presented = (view, frame) -> { };
    private UnaryOperator<BoardAtmosphere.Settings> lighting = UnaryOperator.identity();
    private boolean eid;
    private VulkanBoardRenderer.Time time;
    private TerrainLod installedDetail;
    private boolean classic;
    private boolean reloadAssets;
    private VulkanScene.EditCache edits;
    private VulkanScene.Revision preparedEdit;

    VulkanBoardLoop(VulkanWindow window, int limit, long start) {
        this.window = window;
        this.limit = limit;
        this.start = start;
        camera = VulkanMapPreview.camera(null, window, 1);
        camera.setIsometric(true);
        timeline = new VulkanPlayback(camera);
    }

    int play(GpuBoardWindow game, VulkanDevice gpu, VulkanPipelineCache cache, boolean offsets, UnitDisplayMode mode)
          throws IOException {
        host = game;
        try {
            var opening = host.startStandalone(window.handle());
            VulkanBoardSession.run(gpu, cache, window, VulkanTarget.Mode.DISPLAY, camera, prepare(opening, mode),
                  true, offsets, mode, this::frames);
            return installations;
        } finally {
            host.endStandalone();
        }
    }

    /** A comparison host can fix the sun angle without changing the client's scenario. */
    void lighting(UnaryOperator<BoardAtmosphere.Settings> override) { lighting = Objects.requireNonNull(override); }

    /** Notify the owning host only after a successful swap, including frames waiting for the first board. */
    void onPresented(BiConsumer<VulkanBoardSession, BoardSource.Frame> listener) { presented = Objects.requireNonNull(listener); }

    int run(String filter, boolean offsets, Future<? extends BoardSource> opening, UnitDisplayMode gameplay)
          throws IOException {
        VulkanBoardSession.run(filter, window, VulkanTarget.Mode.DISPLAY, camera, prepare(opening, gameplay),
              true, offsets, gameplay, this::frames);
        if (shown < limit) { throw new IOException("Preview closed after " + shown + " frames"); }
        System.out.printf("Presented %d preview frames across %d board installation%s%n", shown, installations,
              installations == 1 ? "" : "s");
        return installations;
    }

    private VulkanBoardSession.Prepare prepare(Future<? extends BoardSource> opening, UnitDisplayMode gameplay) {
        openingGame = gameplay != null;
        return view -> {
            view.input().standalone(host == null && gameplay == null);
            if (source == null) {
                source = await(view, opening, null);
                openingGame = false;
                if (source == null) { return null; }
                if (source instanceof GpuBoardSource game) {
                    if (host == null) { game.attachDialogs(); }
                    if (closeRequested) { game.quitGame(); }
                }
                var size = window.metrics();
                camera.resize(window.width(), window.height(), null,
                      size.drawable() ? size.framebufferScale(source.uiPreferences().scale()) : 1);
                timeline.take(source, 0);
            }
            view.resolution(source.uiPreferences().display().resolution());
            return prepare(view);
        };
    }

    // A game window belongs to the client. It can request a save, then resume play if the player cancels.
    private boolean events(VulkanBoardSession view) {
        if (host != null) {
            if (!host.gameRequested()) { return false; }
            if (host.map()) {
                String next = host.title();
                if (!next.equals(title)) {
                    glfwSetWindowTitle(window.handle(), next);
                    title = next;
                }
            }
            view.input().block(host.inputBlocked());
        }
        boolean open = window.pollEvents();
        if (host != null) { GpuHost.standaloneEvents(); }
        if (open) { return true; }
        if (host == null && !openingGame && !(source instanceof GpuBoardSource)) { return false; }
        glfwSetWindowShouldClose(window.handle(), false);
        if (host != null) { host.closeRequested(); }
        else if (source instanceof GpuBoardSource game) { game.quitGame(); }
        else { closeRequested = true; }
        return true;
    }

    private boolean poll(VulkanBoardSession view) {
        while (!source.isClosed() && events(view)) {
            if (window.updateTarget(view.target(), view.chain())) { return true; }
            if (view.input().battle() != null) { view.input().battle().services.frameRate.reset(); }
            // Swing can end the session while minimized, without generating a GLFW event.
            glfwWaitEventsTimeout(.1);
        }
        return false;
    }

    private VulkanScene.Revision prepare(VulkanBoardSession view) throws IOException {
        if (reloadAssets) {
            // All users of the old revision have retired, including the editor worker and in-flight draws.
            edits = null;
            view.assets().close();
            reloadAssets = false;
        }
        if (preparedEdit != null) {
            // Already checked against the current document in the presentation loop.
            var revision = preparedEdit;
            preparedEdit = null;
            return revision;
        }
        if (source.isEditor()) { view.input().clearPick(); }
        while (!source.isClosed() && timeline.scene() != null) {
            var scene = timeline.scene();
            var sky = timeline.atmosphere();
            if (timeline.replaced()) { time = null; }
            long began = System.nanoTime();
            var state = boardState();
            if (!source.isEditor()) { edits = null; }
            else if (edits == null || timeline.replaced()) { edits = new VulkanScene.EditCache(); }
            var preferences = source.uiPreferences();
            classic = preferences.graphics() == BoardGraphics.CLASSIC;
            var request = new VulkanScene.Load(timeline.landscape(), camera, lighting.apply(sky), state,
                  timeline.playback.reviewing() || timeline.history.replaying(), view.ui().switches(preferences), classic);
            var revision = load(view, request);
            if (revision == null) { return null; }
            // A terrain edit during preparation supersedes this work before it reaches the device.
            timeline.take(source, 0);
            if (source.isClosed() || !events(view)) { return null; }
            if (!matches(scene, revision.picking().settings(), state, view.ui().switches(source.uiPreferences()))) {
                continue;
            }
            installedDetail = request.lod;
            LOGGER.debug("Prepared geometry and textures in {} ms ({} cached layers)",
                  (System.nanoTime() - began) / 1e6, revision.textures().cachedLayers());
            return revision;
        }
        return null;
    }

    private VulkanScene.Revision load(VulkanBoardSession view, VulkanScene.Load job) throws IOException {
        try (var loader = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("Vulkan board loader").factory())) {
            try {
                boolean printable = source instanceof GpuMapSource;
                return await(view, loader.submit(() -> job.build(edits, printable)), job.progress);
            } finally {
                // Terrain uses nested fork/join tasks. Cancel cooperatively and let the executor drain them.
                job.cancel();
            }
        }
    }

    /** Only the window owner services input, resize and presentation while Swing or the terrain worker prepares data. */
    private <T> T await(VulkanBoardSession view, Future<T> ready, VulkanLoadProgress progress) throws IOException {
        try {
            while ((source == null || !source.isClosed()) && events(view)) {
                if (!ready.isDone() && window.updateTarget(view.target(), view.chain())) {
                    float scale = window.metrics().framebufferScale(source == null ? 1 : source.uiPreferences().scale());
                    loadingDialog(view, scale, progress);
                    if (view.present() && !loadingShown) {
                        loadingShown = true;
                        if (limit == 0) {
                            showWindow();
                            // The loading frame created the swapchain while hidden. Apply its present mode
                            // against the visible surface even when showing the window didn't resize it.
                            view.chain().invalidate();
                        }
                        LOGGER.debug("First loading frame in {} ms", (System.nanoTime() - start) / 1e6);
                    }
                }
                try {
                    return ready.get(60, TimeUnit.MILLISECONDS);
                } catch (TimeoutException waiting) {
                    // Poll for resize, Escape or close without spinning or delaying a completed job.
                }
            }
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted loading board", interrupted);
        } catch (ExecutionException failed) {
            throw loadFailure(failed);
        } finally {
            view.ui().clear();
            view.input().clearPick();
        }
    }

    private static IOException loadFailure(ExecutionException failed) {
        if (failed.getCause() instanceof Error error) { throw error; }
        if (failed.getCause() instanceof RuntimeException cause) { throw cause; }
        return new IOException("Cannot load board", failed.getCause());
    }

    /**
     * One writer to the editor cache. While that job runs, subsequent publications replace the desired
     * scene on the render thread. No queue of stale brush samples builds up behind a slow terrain build.
     */
    private final class EditLoad implements AutoCloseable {
        private final ExecutorService loader =
              Executors.newSingleThreadExecutor(Thread.ofPlatform().name("Vulkan editor loader").factory());
        private VulkanScene.Load request;
        private Future<VulkanScene.Revision> pending;
        private VulkanEditorStroke stroke;

        int percent() { return pending == null ? -1 : request.progress.percent(); }

        boolean ready(BoardSwitches switches, VulkanEditorStroke active) throws IOException {
            var desired = timeline.scene();
            if (pending != null) {
                if (!pending.isDone()) { return false; }
                VulkanScene.Revision result;
                try {
                    result = pending.get();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted loading editor terrain", interrupted);
                } catch (ExecutionException failed) {
                    throw loadFailure(failed);
                }
                pending = null;
                // A held brush can show intermediate progress. On release or undo only the latest image wins.
                if (request.scene.tiles() == desired.tiles() || stroke != null && stroke == active) {
                    installedDetail = request.lod;
                    preparedEdit = result;
                    return true;
                }
            }
            stroke = active;
            request = new VulkanScene.Load(timeline.landscape(), camera, lighting.apply(timeline.atmosphere()), null,
                  false, switches, classic);
            var job = request;
            pending = loader.submit(() -> job.build(edits));
            return false;
        }

        void discard() {
            if (pending != null) {
                request.cancel();
                pending = null;
                request = null;
                stroke = null;
            }
        }

        @Override
        public void close() {
            discard();
            // Drain nested terrain work before handing the cache to another loader or releasing the session.
            loader.close();
        }
    }

    /** HUD masking can omit the owner. Only the raw publication supplies persistent board history. */
    private GpuBoardState boardState() {
        return source.isEditor() ? null : timeline.frame().boardState();
    }

    private boolean matches(BoardScene installed, TerrainSettings settings, GpuBoardState state, BoardSwitches switches) {
        if (classic != (source.uiPreferences().graphics() == BoardGraphics.CLASSIC)
              || timeline.replaced() || state != boardState() || settings.revision() != BoardGeometry.liveRevision()
              || !VulkanScene.sameLayers(settings.switches(), switches)) { return false; }
        var next = timeline.scene();
        // A preview can recapture labels without changing the ground. Compare each new publication just once.
        return next.tiles() == installed.tiles() || host != null && host.preview()
              && GpuTerrain.sameTerrain(installed.tiles(), next.tiles(), classic)
              && BoardPlumes.sameSources(installed.tiles(), next.tiles());
    }

    private boolean updateUnits(VulkanBoardSession view, boolean first) {
        if (timeline.apply(view.board(), first)) { return true; }
        if (!source.isGameplay()) { return false; }
        view.replaceUnits(timeline.scene());
        if (!timeline.apply(view.board(), true)) { throw new IllegalStateException("Unit upload did not fit"); }
        return true;
    }

    private void loadingDialog(VulkanBoardSession view, float scale, VulkanLoadProgress progress) throws IOException {
        view.ui().loading(progress, host == null ? null : host.loadingMessage(), scale);
        if (source instanceof GpuBoardSource game && game.dialog() != null && timeline.frame() != null) {
            var battle = view.ui().battle(view, game, timeline.history, host);
            battle.prepare(timeline.frame(), null, GpuBoardClicks.Pick.NONE, timeline.hudBusy(), 0, scale);
            view.input().battle(battle);
        } else {
            if (view.input().battle() != null) { view.input().battle().clear(); }
            view.input().battle(null);
        }
    }

    private void showWindow() {
        window.show();
        if (host != null) { GpuHost.windowOpened(); }
    }

    private boolean frames(VulkanBoardSession view) throws IOException {
        if (source == null) { return false; }
        if (limit == 0 && !loadingShown && shown == 0) {
            loadingShown = true;
            showWindow();
        }
        var board = view.board();
        if (board == null) {
            while (poll(view)) {
                timeline.take(source, 0);
                if (timeline.scene() != null) { return true; }
                loadingDialog(view, window.metrics().framebufferScale(source.uiPreferences().scale()), null);
                if (view.present()) { presented.accept(view, timeline.frame()); }
            }
            return false;
        }
        try (var update = source.isEditor() ? new EditLoad() : null) {
            return draw(view, update);
        }
    }

    private boolean draw(VulkanBoardSession view, EditLoad update) throws IOException {
        var board = view.board();
        view.ui().prepareOutline();
        timeline.units(view.units());
        boolean withHud = source instanceof GpuBoardSource || host != null;
        if (withHud) {
            var battle = view.ui().battle(view, source, timeline.history, host);
            timeline.hud(battle);
            if (source.isEditor() && battle.ui instanceof GpuMapHud map) {
                var picking = board.picking();
                map.install(new GpuHexSection.Installed(picking.scene(), picking.settings(), picking.surfaces(),
                      picking.objects()::at, board.section));
            }
        }
        installations++;
        var installed = board.scene();
        var state = boardState();
        BoardAtmosphere.Settings sky = null;
        var settings = TerrainSettings.current();
        float detailScale = settings.switches().get(BoardSwitch.DETAIL_SCALE);
        board.eid(eid && !camera.tactical());
        if (time != null) { board.resume(time); }
        boolean first = true;
        long visibleRevision = Long.MIN_VALUE;
        while (poll(view)) {
            var preferences = source.uiPreferences();
            float preference = preferences.scale();
            double animationRate = timeline.playback.clockRunning() ? timeline.history.speed().rate : 0;
            float elapsed = view.update(preference, animationRate);
            if (host != null && shown == 0 && first) { camera.enter(installed); }
            boolean checkArtwork = host != null && host.droppedArtDue();
            timeline.take(source, first ? 0 : elapsed);
            if (source.isClosed()) { return false; }
            var battle = withHud ? view.ui().battle(view, source, timeline.history, host) : null;
            var reload = view.ui().reload;
            if (battle != null) {
                reloadAssets = reload.poll(source, battle);
                if (reload.running() && update != null) { update.discard(); }
            }
            var switches = view.ui().switches(preferences);
            // A slider drag immediately thins the cover. Rebuild the static mesh only at a new level on release.
            boolean rebuild = false;
            float scale = switches.get(BoardSwitch.DETAIL_SCALE);
            if (scale != detailScale && !view.ui().draggingDetail()) {
                rebuild = installedDetail != VulkanScene.Load.detail(camera, scale)
                      || installedDetail == TerrainLod.COARSE && (detailScale > 1) != (scale > 1);
                detailScale = scale;
            }
            boolean upToDate = !rebuild && matches(installed, settings, state, switches);
            boolean editing = !upToDate && update != null && !rebuild && !timeline.replaced() && !reload.running()
                  && classic == (preferences.graphics() == BoardGraphics.CLASSIC)
                  && timeline.scene() != null && !timeline.busy() && timeline.frame().timeline().isEmpty()
                  && settings.revision() == BoardGeometry.liveRevision()
                  && VulkanScene.sameLayers(settings.switches(), switches);
            // An undo can restore the installed tiles before the outstanding job completes.
            if (upToDate && update != null) { update.discard(); }
            boolean replace = reloadAssets || (editing ? update.ready(switches, view.input().stroke())
                  : upToDate ? !updateUnits(view, first) : !reload.running() || timeline.scene() == null);
            if (replace) {
                if (preparedEdit == null) { source.setHover(null); }
                eid = board.eid();
                time = board.time();
                return true;
            }
            // Keep the installed light with its ground during a pending editor conversion.
            if (upToDate && !Objects.equals(sky, timeline.atmosphere())) {
                sky = timeline.atmosphere();
                board.atmosphere(lighting.apply(sky));
            }
            board.switches(switches);
            if (source.isEditor()) { view.ui().editor(board, timeline.scene()); }
            if (upToDate) { installed = timeline.scene(); }
            if (visibleRevision != camera.revision()) {
                source.setVisibleArea(camera.visibleArea(installed));
                visibleRevision = camera.revision();
            }
            var size = window.metrics();
            var overlays = preferences.overlays();
            board.unitLinks(overlays.unitLinks());
            boolean map = !source.isGameplay() && !source.isEditor();
            // Keep labels, pointer hits and callbacks on the geometry actually visible during a rebuild.
            var frame = timeline.frame();
            if (!upToDate) { frame = frame.withScene(installed); }
            else if (timeline.landscape().airless()) {
                frame = frame.withScene(frame.scene() == timeline.landscape().source() ? installed
                      : frame.scene().withTerrain(installed.tiles(), installed.ground()));
            }
            float factor = size.framebufferScale(preference);
            view.ui().update(board, withHud ? frame.scene() : null, overlays.hexTypes(),
                  overlays.hexLabelOutline(), map && !withHud ? frame.tooltip() : "", factor, frame.panels().los());
            if (battle != null) {
                if (battle.ui instanceof GpuMapHud mapHud) {
                    var printer = view.printer();
                    if (printer.current() == null) {
                        var request = source.takePrintRequest();
                        if (request != null) {
                            printer.start(view, request, board.atmosphere(), battle.tuning.atmosphereOptions(),
                                  switches, classic, source.isEditor());
                        }
                    }
                    mapHud.print(printer.current());
                    mapHud.editing(editing);
                }
                var pick = view.input().hovered();
                battle.prepare(frame, view.units(), pick, timeline.hudBusy(), elapsed, factor);
                var tuning = battle.tuning;
                tuning.syncCamera();
                tuning.terrainProgress(editing ? update.percent() : -1);
                board.setGrass(tuning.grass(), tuning.grassHeight());
                board.tuneWeather(tuning.atmosphereOptions());
                view.resolution(tuning.renderResolution());
                board.antiAliasing(tuning.antiAliasing());
                board.normalMaps(tuning.normalMaps());
                board.depthCues(tuning.depthCues());
                board.vignette(tuning.vignette());
                board.eid(tuning.wireframe());
                if (source instanceof GpuBoardSource game) {
                    view.display(tuning.unitDisplayMode());
                    var hud = battle.hud.state;
                    var current = timeline.presented();
                    var field = battle.fieldOfView;
                    board.fieldOfView(field.prepare(current.scene().fieldOfView(), tuning, battle.hud) ? field : null);
                    view.units().marks(view.ui(), current, hud, battle.hovered(), pick.coords(), preferences.overlays());
                    view.units().route(view.ui().route(current, game.workGhosts(), preferences.movementColors()));
                } else {
                    view.ui().mapMarks(board, frame, overlays, elapsed);
                }
                view.input().battle(battle);
            } else {
                view.display(preferences.display());
            }
            if (!view.present(source, frame)) { continue; }
            if (battle != null) {
                battle.services.frameRate.presented(System.nanoTime());
                if (first) { reload.installed(battle.tuning); }
            }
            if (host != null) { host.boardDrawn(checkArtwork); }
            var pointer = view.input().hover(source, size, board, timeline.playback.movement() != null);
            var tool = source.isEditor() ? source.editorState() : null;
            if (tool != null && (tool.tool() != Tool.SELECT || view.input().control())
                  && pointer.coords() != null) {
                view.ui().brush(board, pointer.coords(), source.editorBrush(pointer.coords(), frame.boardGeneration()),
                      source.editorPreview());
            } else {
                view.ui().hover(board, pointer);
            }
            presented.accept(view, frame);
            first = false;
            if (++shown == 1) {
                LOGGER.debug("First Vulkan board frame {}x{} in {} ms", window.width(), window.height(),
                      (System.nanoTime() - start) / 1e6);
            }
            if (shown == limit) { break; }
        }
        return false;
    }
}
