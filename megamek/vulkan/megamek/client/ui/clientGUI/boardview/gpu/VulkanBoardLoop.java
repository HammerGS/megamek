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
    private VulkanProps.Planting pendingPlants;
    private boolean classic;
    private boolean reloadAssets;
    private VulkanScene.EditCache edits;
    private VulkanScene.Revision prepared;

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
        view.input().drainEvents();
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
        if (prepared != null) {
            // Already checked against the current checkpoint in the presentation loop.
            var revision = prepared;
            prepared = null;
            return revision;
        }
        if (source.isEditor()) { view.input().clearPick(); }
        if (timeline.replaced()) { edits = null; }
        while (!source.isClosed() && timeline.scene() != null) {
            var scene = timeline.scene();
            var sky = timeline.atmosphere();
            if (timeline.replaced()) { time = null; }
            long began = System.nanoTime();
            var state = boardState();
            if ((source.isEditor() || source.isGameplay()) && (edits == null || timeline.replaced())) {
                edits = new VulkanScene.EditCache();
            }
            var preferences = source.uiPreferences();
            classic = preferences.graphics() == BoardGraphics.CLASSIC;
            var request = new VulkanScene.Load(timeline.landscape(), camera, lighting.apply(sky), state,
                  timeline.playback.reviewing() || timeline.history.replaying(), view.ui().switches(preferences), classic);
            if (edits != null) { request.palette = view.assets().palette; }
            var revision = load(view, request);
            if (revision == null) { return null; }
            // A terrain edit during preparation supersedes this work before it reaches the device.
            timeline.take(source, 0);
            if (source.isClosed() || !events(view)) { return null; }
            if (!geometryCurrent(revision.picking(), state, view.ui().switches(source.uiPreferences()))
                  || !sameTerrain(scene)) {
                continue;
            }
            installedDetail = request.lod;
            pendingPlants = request.planting;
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
     * One writer to the terrain cache. Keep the installed board live while an edit or an incoming shot builds
     * its replacement. A travel preview may finish early but must never be installed before the impact.
     */
    private final class TerrainLoad implements AutoCloseable {
        private final VulkanScene.Palettes palette;
        private final ExecutorService loader =
              Executors.newSingleThreadExecutor(Thread.ofPlatform().name("Vulkan terrain loader").factory());
        private VulkanScene.Load request;
        private Future<VulkanScene.Revision> pending;
        private VulkanEditorStroke stroke;
        private BoardScene target;
        private boolean forecast;

        TerrainLoad(VulkanScene.Palettes palette) { this.palette = palette; }

        int percent() { return pending == null ? -1 : request.progress.percent(); }

        private boolean matches(BoardScene wanted, BoardSwitches switches, VulkanEditorStroke active) {
            return pending != null && request.current(switches)
                  && request.scene.environment() == timeline.scene().environment()
                  && (target.tiles() == wanted.tiles() || stroke != null && stroke == active);
        }

        private void start(BoardScene.Landscape terrain, BoardSwitches switches, VulkanEditorStroke active,
              boolean ahead) {
            discard();
            stroke = active;
            target = terrain.source();
            forecast = ahead;
            var state = boardState();
            if (ahead && state != null) { state = state.forecast(); }
            request = new VulkanScene.Load(terrain, camera, lighting.apply(timeline.atmosphere()), state,
                  timeline.playback.reviewing() || timeline.history.replaying(), switches, classic);
            if (edits != null) { request.palette = palette; }
            if (source.isGameplay() || timeline.collapsing()) { request.fallSource = timeline.fallSource(); }
            var job = request;
            boolean printable = source instanceof GpuMapSource;
            pending = loader.submit(() -> job.build(edits, printable));
        }

        void anticipate(BoardSwitches switches) {
            var next = source.isGameplay() && !timeline.playback.reviewing() && !timeline.history.replaying()
                  ? timeline.preparingTerrain() : null;
            if (next == null || next.tiles() == timeline.landscape().source().tiles()) {
                discard();
            } else if (!matches(next, switches, null)) {
                start(BoardScene.Landscape.of(next, timeline.atmosphere(), timeline.landscape()), switches, null, true);
            }
        }

        boolean ready(BoardSwitches switches, VulkanEditorStroke active) throws IOException {
            var desired = timeline.landscape();
            // A held brush can show intermediate progress. On release or undo only the latest image wins.
            if (!matches(desired.source(), switches, active)) {
                start(desired, switches, active, false);
            }
            if (!pending.isDone()) { return false; }
            try {
                prepared = pending.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted loading terrain", interrupted);
            } catch (ExecutionException failed) {
                throw loadFailure(failed);
            }
            if (forecast && boardState() != null) { boardState().update(desired.source(), prepared.picking().settings()); }
            pending = null;
            installedDetail = request.lod;
            pendingPlants = request.planting;
            return true;
        }

        void discard() {
            if (pending != null) {
                request.cancel();
                pending.cancel(false);
                pending = null;
                request = null;
                stroke = null;
                target = null;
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

    private boolean geometryCurrent(VulkanScene.Picking picking, GpuBoardState state, BoardSwitches switches) {
        var settings = picking.settings();
        return classic == (source.uiPreferences().graphics() == BoardGraphics.CLASSIC)
              && !timeline.replaced() && state == boardState() && settings.geometryCurrent(picking.hasLimbs())
              && VulkanScene.sameLayers(settings.switches(), switches);
    }

    private boolean sameTerrain(BoardScene installed) {
        var next = timeline.scene();
        // A changed label, CF or turn number alone needs no geometry. Compare each publication just once.
        return next != null && (next.tiles() == installed.tiles() || (source.isGameplay() || host != null && host.preview())
              && TerrainEdits.sameTerrain(installed.tiles(), next.tiles(), classic)
              && BoardPlumes.sameSources(installed.tiles(), next.tiles()));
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
        try (var update = new TerrainLoad(view.assets().palette)) {
            return draw(view, update);
        }
    }

    private boolean draw(VulkanBoardSession view, TerrainLoad update) throws IOException {
        var board = view.board();
        view.ui().prepareOutline();
        timeline.installed(view);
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
        var displayed = timeline.frame().withScene(installed);
        var state = boardState();
        if (state != null && !timeline.playback.reviewing() && !timeline.history.replaying()) {
            pendingPlants.install(state.planting());
        }
        pendingPlants = null;
        BoardAtmosphere.Settings sky = null;
        var settings = TerrainSettings.current();
        float detailScale = settings.switches().get(BoardSwitch.DETAIL_SCALE);
        board.eid(eid && !camera.tactical());
        if (time != null) { board.resume(time); }
        boolean first = true;
        boolean held = false;
        long visibleRevision = Long.MIN_VALUE;
        while (poll(view)) {
            var preferences = source.uiPreferences();
            float preference = preferences.scale();
            double animationRate = !held && timeline.playback.clockRunning() ? timeline.history.speed().rate : 0;
            float elapsed = view.update(preference, animationRate);
            if (host != null && shown == 0 && first) { camera.enter(installed); }
            boolean checkArtwork = host != null && host.droppedArtDue();
            // A late terrain job holds only the impact checkpoint. Camera controls and presentation continue.
            // Apply the held impact on its new meshes before taking another playback event.
            if (!held && !(first && timeline.busy())) { timeline.take(source, first ? 0 : elapsed); }
            if (source.isClosed()) { return false; }
            var battle = withHud ? view.ui().battle(view, source, timeline.history, host) : null;
            var reload = view.ui().reload;
            if (battle != null) {
                reloadAssets = reload.poll(source, battle);
                if (reload.running()) { update.discard(); }
            }
            var switches = view.ui().switches(preferences);
            // A slider drag immediately thins the cover. Rebuild the static mesh only at a new level on release.
            float scale = switches.get(BoardSwitch.DETAIL_SCALE);
            boolean rebuild = scale != detailScale && !view.ui().draggingDetail()
                  && (installedDetail != VulkanScene.Load.detail(camera, scale)
                  || installedDetail == TerrainLod.COARSE && (detailScale > 1) != (scale > 1));
            if (!rebuild && !view.ui().draggingDetail()) { detailScale = scale; }
            boolean sameSettings = !rebuild && geometryCurrent(board.picking(), state, switches);
            boolean upToDate = sameSettings && sameTerrain(installed);
            boolean changing = !upToDate && !timeline.replaced() && !reload.running() && state == boardState()
                  && classic == (preferences.graphics() == BoardGraphics.CLASSIC)
                  && timeline.scene() != null;
            held = changing && (source.isGameplay() && timeline.busy() || source.isEditor() && timeline.collapsing());
            // The installed shell and its pick triangles follow the published transform in editor() below.
            // Keep 'installed' at the last completed build so even a release with no further motion reslices it.
            boolean moving = changing && sameSettings && !held && !classic && update.pending == null
                  && source.editorAuthoredGesture() && installed.environment() == timeline.scene().environment()
                  && board.picking().objects() != null && board.picking().objects().canMove(source.editorState().selection());
            if (upToDate && !reload.running()) { update.anticipate(switches); }
            boolean replace = reloadAssets || (changing ? !moving && update.ready(switches, view.input().stroke())
                  : upToDate ? !updateUnits(view, first) : !reload.running() || timeline.scene() == null);
            if (replace) {
                if (prepared == null) { source.setHover(null); }
                eid = board.eid();
                time = board.time();
                return true;
            }
            // Keep the installed light with its ground while preparing its replacement.
            if (upToDate && !Objects.equals(sky, timeline.atmosphere())) {
                sky = timeline.atmosphere();
                board.atmosphere(lighting.apply(sky));
            }
            board.switches(switches);
            if (source.isEditor()) { view.ui().editor(board, timeline.scene()); }
            if (upToDate) {
                installed = timeline.scene();
                displayed = timeline.frame().withScene(installed);
            }
            if (visibleRevision != camera.revision()) {
                source.setVisibleArea(camera.visibleArea(installed));
                visibleRevision = camera.revision();
            }
            var size = window.metrics();
            var overlays = preferences.overlays();
            board.unitLinks(overlays.unitLinks());
            boolean map = !source.isGameplay() && !source.isEditor();
            // The raw packet can already contain a crater while the shot is still in flight. Keep labels,
            // pointer hits and callbacks on the same released terrain as the installed meshes.
            var frame = source.isGameplay() ? displayed : timeline.frame().withScene(installed);
            float factor = size.framebufferScale(preference);
            var pick = view.input().hovered();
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
                    battle.print(printer.current());
                    mapHud.editing(changing && !moving);
                }
                battle.prepare(frame, view.units(), pick, timeline.hudBusy(), elapsed, factor);
                battle.tuning.syncCamera();
                board.eid(battle.tuning.wireframe());
            }
            view.ui().update(board, withHud ? frame.scene() : null, overlays.hexTypes(),
                  overlays.hexLabelOutline(), map ? frame.tooltip() : "", factor, frame.panels().los());
            if (battle != null) {
                var tuning = battle.tuning;
                tuning.terrainProgress(changing ? update.percent() : -1);
                board.setGrass(tuning.grass(), tuning.grassHeight());
                board.tuneWeather(tuning.atmosphereOptions());
                view.resolution(tuning.renderResolution());
                board.antiAliasing(tuning.antiAliasing());
                board.normalMaps(tuning.normalMaps());
                board.depthCues(tuning.depthCues());
                board.vignette(tuning.vignette());
                if (source instanceof GpuBoardSource game) {
                    view.display(tuning.unitDisplayMode());
                    var hud = battle.hud.state;
                    var current = timeline.presented().withScene(installed);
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
