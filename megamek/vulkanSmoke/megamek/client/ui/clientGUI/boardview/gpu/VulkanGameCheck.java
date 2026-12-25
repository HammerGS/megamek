/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.glfwSetWindowShouldClose;
import static org.lwjgl.glfw.GLFW.glfwWindowShouldClose;

import java.awt.Dialog;
import java.awt.Window;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.client.ui.widgets.CheckBox;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Slider;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardFile;
import megamek.common.board.Coords;
import megamek.common.planetaryConditions.Light;
import megamek.common.planetaryConditions.PlanetaryConditions;
import megamek.common.planetaryConditions.Weather;
import megamek.common.preference.PreferenceManager;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanPipelineCache;
import org.megamek.render.vulkan.VulkanWindow;

/** Advance the real Swing game only after the window has presented each publication. */
final class VulkanGameCheck {
    private enum Step { BOARDLESS, SAVED, LIVE, RESIZED, EDITED, PRESET, RESTORED, CLOSED }

    private final VulkanUnitFixture fixture;
    private final Coords vacated;
    private Board board;
    private BoardClientState view;
    private GpuBoardSource source;
    private BoardSwitches expected;
    private Step step = Step.BOARDLESS;
    private int originalWidth, originalHeight;
    private long resizeDeadline;
    private long generation;
    private int editFrames, presetFrames;
    private long terrainDeadline;
    private long modelDeadline;

    private VulkanGameCheck(VulkanUnitFixture fixture) {
        this.fixture = fixture;
        vacated = fixture.movement().path().getFirst().coords();
    }

    static void verify(VulkanUnitFixture fixture, String filter, VulkanWindow window, boolean offsets) throws IOException {
        var check = new VulkanGameCheck(fixture);
        var opening = new FutureTask<>(check::open);
        var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
        loop.onPresented(check::presented);
        SwingUtilities.invokeLater(opening);
        try {
            int installed = loop.run(filter, offsets, opening, UnitDisplayMode.MODELS);
            if (check.step != Step.CLOSED || installed != 3 || check.editFrames == 0 || check.presetFrames == 0
                  || !check.source.isClosed() || !window.pollEvents()) {
                throw new AssertionError("Unexpected game exit at " + check.step + " with " + installed + " installations");
            }
            System.out.println("Verified late board, declined close, saved and live resolution, SMAA and normal maps,"
                  + " native HUD, resize, model and settings retention across edits and presets, and Swing shutdown");
        } finally {
            VulkanUiCheck.onSwing(() -> {
                if (check.source != null) { check.source.close(); }
                if (check.view != null) { check.view.close(); }
            });
        }
        MapWindows.verify(fixture, filter, window, offsets);
    }

    private GpuBoardSource open() throws IOException {
        if (System.getProperty(PreferenceManager.CFG_FILE_OPTION_NAME, "").isBlank()) {
            throw new IOException("Game check requires an isolated preferences file");
        }
        var preferences = GUIPreferences.getInstance();
        preferences.setBoardQuality("MEDIUM");
        preferences.setBoardRenderResolution(.8f);
        preferences.setBoardAntiAliasing("Off");
        preferences.setBoardNormalMaps(false);
        preferences.setBoardDepthCues(true);
        preferences.setBoardVignette(false);
        expected = BoardSwitches.saved(preferences);
        var game = fixture.input().game();
        board = game.getBoard();
        game.receiveBoards(Map.of());
        view = new BoardClientState(game, null, null, 0, null);
        view.setLocalPlayer(game.getEntity(fixture.id()).getOwner());
        var panel = new JPanel();
        source = new GpuBoardSource(view, () -> panel);
        return source;
    }

    private void checkResolution(VulkanBoardSession session, float saved) {
        var hud = session.input().battle();
        var target = session.target();
        int w = session.window().width(), h = session.window().height();
        if (target.width() != w || target.height() != h || hud.stage().screenWidth() != w
              || hud.stage().screenHeight() != h) {
            throw new AssertionError("Lost native HUD at " + step + " for " + w + "x" + h);
        }
        int percent = switch (step) {
            case SAVED -> 80;
            case RESTORED -> 100;
            default -> 70;
        };
        float scale = percent / 100f;
        int width = GpuAtmosphere.scaled(w, scale), height = GpuAtmosphere.scaled(h, scale);
        var scene = session.sceneTarget();
        var display = hud.tuning.displayRows();
        float selected = display.<Slider>findActor("tuning-render-resolution").getValue();
        String size = display.<Label>findActor("tuning-render-size").getText().toString();
        String expectedSize = "Scene " + width + " x " + height + " px (window " + w + " x " + h + ")";
        if (selected != percent || saved != scale || scene.width() != width || scene.height() != height
              || (scene == target) != (percent == 100) || !size.equals(expectedSize)) {
            throw new AssertionError("Resolution at " + step + " expected " + expectedSize + ", HUD " + size
                  + ", selected " + selected + ", saved " + saved + ", scene " + scene.width() + "x" + scene.height());
        }
    }

    private void checkDisplay(VulkanBoardSession session) throws IOException {
        var tuning = session.input().battle().tuning;
        var saved = source.uiPreferences().display();
        checkResolution(session, saved.resolution());
        boolean initial = step == Step.SAVED;
        boolean normalMaps = !initial && step != Step.RESTORED;
        if (!expected.equals(tuning.switches()) || !expected.equals(session.board().switches())) {
            throw new AssertionError("At " + step + " expected " + expected + ", HUD " + tuning.switches()
                  + ", renderer " + session.board().switches());
        }
        // Live edits and resize must not force a terrain build. The next build must include them.
        if (step != Step.LIVE && step != Step.RESIZED && !expected.equals(TerrainSettings.current().switches())) {
            throw new AssertionError("Stale terrain switches at " + step + ": " + TerrainSettings.current());
        }
        if (!saved.switches().equals(BoardSwitches.overridden() ? BoardSwitches.BASE : expected)
              || tuning.antiAliasing() == initial || saved.antiAliasing() == initial
              || session.board().antiAliasing() == initial
              || tuning.normalMaps() != normalMaps || saved.normalMaps() != normalMaps
              || session.board().normalMaps() != normalMaps
              || tuning.depthCues() != initial || saved.depthCues() != initial
              || tuning.vignette() == initial || saved.vignette() == initial) {
            throw new AssertionError("Unexpected display settings at " + step + ": " + saved);
        }
        if (!initial) { return; }

        var display = tuning.displayRows();
        float filtering = expected.get(BoardSwitch.TERRAIN_ANISOTROPY) <= 2 ? 4 : 2;
        float meadow = expected.get(BoardSwitch.MEADOW_SHARE) > .5f ? .25f : .75f;
        expected = expected.with(BoardSwitch.TERRAIN_ANISOTROPY, filtering).with(BoardSwitch.MEADOW_SHARE, meadow)
              .with(BoardSwitch.HIGH_SHADOWS, !expected.on(BoardSwitch.HIGH_SHADOWS));
        display.<Slider>findActor("tuning-terrain-anisotropy").setValue(filtering);
        display.<Slider>findActor("tuning-meadow-share").setValue(meadow);
        display.<CheckBox>findActor("tuning-high-shadows").toggle();
        display.<Slider>findActor("tuning-render-resolution").setValue(70);
        display.<TuningChoice<String>>findActor("tuning-anti-aliasing").setSelected("SMAA");
        display.<CheckBox>findActor("tuning-normal-maps").toggle();
        display.<CheckBox>findActor("tuning-depth-cues").toggle();
        display.<CheckBox>findActor("tuning-vignette").toggle();
        // Let the controls' queued preference writes reach the source before the next frame.
        VulkanUiCheck.onSwing(() -> { });
    }

    private void presented(VulkanBoardSession session, BoardSource.Frame frame) {
        var window = session.window();
        try {
            if (step == Step.BOARDLESS) {
                if (frame.scene() != null) { throw new AssertionError("Skipped the boardless game"); }
                VulkanUiCheck.onSwing(() -> {
                    view.getGame().setBoard(board);
                    source.refresh();
                });
                step = Step.SAVED;
                modelDeadline = System.nanoTime() + 30_000_000_000L;
                return;
            }
            var scene = frame.scene();
            if (scene == null || scene.units().stream().noneMatch(unit -> unit.id() == fixture.id())) {
                throw new AssertionError("Lost the deployed unit");
            }
            if (session.units().modelsDrawn() != 2) {
                // The first interactive installation streams the rigs. Once present, keep checking
                // them on every frame through the edit and preset replacement.
                if (step == Step.SAVED && System.nanoTime() < modelDeadline) { return; }
                throw new AssertionError("Expected two identified Atlas rigs, got " + session.units().modelsDrawn());
            }
            var progress = session.input().battle().tuning.terrainRows().<Label>findActor("terrain-build-progress");
            if (!progress.getText().isEmpty()) {
                // The previous ground remains visible and interactive under the progress line.
                if (System.nanoTime() > terrainDeadline
                      || !session.board().scene().tile(vacated).sameGeometry(scene.tile(vacated))) {
                    throw new AssertionError("Lost or stalled ground while preparing " + step);
                }
                if (step == Step.EDITED) { editFrames++; }
                else if (step == Step.PRESET) { presetFrames++; }
                else { throw new AssertionError("Unexpected pending terrain at " + step); }
                return;
            }
            checkDisplay(session);
            if (step == Step.SAVED) {
                generation = frame.boardGeneration();
                // No ClientGUI accepts this request. The game must keep running as after cancelling the exit dialog.
                glfwSetWindowShouldClose(window.handle(), true);
                step = Step.LIVE;
                return;
            }
            if (glfwWindowShouldClose(window.handle()) || source.isClosed() || frame.boardGeneration() != generation) {
                throw new AssertionError("Native close interrupted the game");
            }
            if (step == Step.LIVE) {
                originalWidth = window.width();
                originalHeight = window.height();
                resizeDeadline = System.nanoTime() + 5_000_000_000L;
                window.resize(window.metrics().width() == 1023 ? 1151 : 1023, 767);
                step = Step.RESIZED;
                return;
            }
            if (step == Step.RESIZED) {
                // A window manager may apply the requested logical size after the next presentation.
                if (window.width() == originalWidth && window.height() == originalHeight) {
                    if (System.nanoTime() >= resizeDeadline) { throw new AssertionError("Window never resized"); }
                    return;
                }
                VulkanUiCheck.onSwing(() -> {
                    var hex = board.getHex(vacated).duplicate();
                    hex.setLevel(hex.getLevel() + 1);
                    board.setHex(vacated.getX(), vacated.getY(), hex);
                    source.refresh();
                });
                terrainDeadline = System.nanoTime() + 120_000_000_000L;
                step = Step.EDITED;
            } else {
                if (scene.tile(vacated).elevation() != fixture.after().tile(vacated).elevation() + 1) {
                    throw new AssertionError("Presented stale terrain after the edit");
                }
                if (step == Step.EDITED) {
                    // Cross a preset boundary that changes the texture array and must retire the old installation.
                    var preset = expected.on(BoardSwitch.GROUND_SECOND_LAYER)
                          ? BoardSwitches.Preset.MEDIUM : BoardSwitches.Preset.HIGH;
                    expected = BoardSwitches.of(preset);
                    var display = session.input().battle().tuning.displayRows();
                    display.<TuningChoice<BoardSwitches.Preset>>findActor("tuning-quality").setSelected(preset);
                    VulkanUiCheck.onSwing(() -> { });
                    terrainDeadline = System.nanoTime() + 120_000_000_000L;
                    step = Step.PRESET;
                } else if (step == Step.PRESET) {
                    var display = session.input().battle().tuning.displayRows();
                    display.<Slider>findActor("tuning-render-resolution").setValue(100);
                    // Disable relief independently while SMAA and vignette remain enabled.
                    display.<CheckBox>findActor("tuning-normal-maps").toggle();
                    VulkanUiCheck.onSwing(() -> { });
                    step = Step.RESTORED;
                } else {
                    VulkanUiCheck.onSwing(source::close);
                    step = Step.CLOSED;
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * The map preview, the 3D editor and a starting game take turns in the one native window, opened from a launcher
     * frame. The window thread hands each scene to the main thread, which owns the check's window and plays it there.
     */
    private static final class MapWindows implements GpuHost.DesktopRenderer {
        private enum Phase {
            LOADING, FILE, BROWSED, MOVED, CONDITIONS, COPY, SHEET, OPENED, LOBBY, START, GAME, CLOSING
        }

        private record Request(GpuBoardWindow scene, CountDownLatch done) { }

        private static final Coords AT = new Coords(3, 4);
        private final VulkanUnitFixture fixture;
        private final String filter;
        private final VulkanWindow window;
        private final boolean offsets;
        private final Board browsed = Board.createEmptyBoard(7, 9);
        private final SynchronousQueue<Request> requests = new SynchronousQueue<>();
        private volatile boolean finished;
        private Path file;
        private JFrame launcher;
        private JPanel panel;
        private BoardClientState game;
        private Phase phase;
        private int plays, phasePlay, waited;
        private GpuBoardWindow current;
        private boolean closeSent;
        private long generation;
        private Vector3 focus;
        private float zoom;

        private MapWindows(VulkanUnitFixture fixture, String filter, VulkanWindow window, boolean offsets) {
            this.fixture = fixture;
            this.filter = filter;
            this.window = window;
            this.offsets = offsets;
        }

        static void verify(VulkanUnitFixture fixture, String filter, VulkanWindow window, boolean offsets)
              throws IOException {
            var check = new MapWindows(fixture, filter, window, offsets);
            GpuHost.desktopRenderer = check;
            try {
                check.run();
            } finally {
                check.finished = true;
                GpuHost.desktopRenderer = null;
            }
            System.out.println("Verified map preview of the asked file, browsing and new conditions in the same window"
                  + " without a board or camera reset, 3D editor of a browsed copy and of the file, close box and"
                  + " return to the launcher, close while loading, and game start closing the preview");
        }

        private void run() throws IOException {
            var directory = Files.createTempDirectory("vulkan-map-windows-");
            file = directory.resolve("preview.board2");
            try {
                var sheet = Board.createEmptyBoard(8, 8);
                sheet.setHex(AT, new Hex(2));
                BoardFile.save(sheet, file);
                byte[] saved = Files.readAllBytes(file);
                browsed.setHex(AT, new Hex(3));
                VulkanUiCheck.onSwing(() -> {
                    launcher = new JFrame("Map windows");
                    // Displayable but hidden: only a closed editor shows it.
                    launcher.pack();
                    panel = new JPanel();
                    var played = fixture.input().game();
                    try {
                        game = new BoardClientState(played, null, null, 0, null);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                    game.setLocalPlayer(played.getEntity(fixture.id()).getOwner());
                });
                chain(Phase.LOADING, 1, 1, () -> GpuBoardWindow.openEditor(launcher, file.toFile(), false));
                chain(Phase.FILE, 2, 3, () -> GpuBoardWindow.openPreview(launcher, file.toFile()));
                chain(Phase.SHEET, 4, 5, () -> GpuBoardWindow.openPreview(launcher, file.toFile()));
                if (!Arrays.equals(saved, Files.readAllBytes(file))) {
                    throw new AssertionError("Previewing and editing changed the board file");
                }
                var night = new PlanetaryConditions();
                night.setLight(Light.FULL_MOON);
                var lobby = Board.createEmptyBoard(6, 5);
                chain(Phase.LOBBY, 6, 6, () -> GpuBoardWindow.openPreview(launcher, lobby, night));
                chain(Phase.START, 7, 8, () -> GpuBoardWindow.openPreview(launcher, lobby, night));
                long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(1);
                while (GpuHost.isOpen()) {
                    if (System.nanoTime() > deadline) { throw new AssertionError("The window thread stayed open"); }
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                }
            } finally {
                VulkanUiCheck.onSwing(() -> {
                    GpuBoardWindow.closeFor((ClientGUI) null);
                    if (game != null) { game.close(); }
                    if (launcher != null) { launcher.dispose(); }
                });
                Files.deleteIfExists(file);
                Files.deleteIfExists(directory);
            }
        }

        /** Opens the first scene of a chain, plays its scenes and waits until the last has closed. */
        private void chain(Phase first, int firstPlay, int last, Runnable open) throws IOException {
            next(first, firstPlay);
            VulkanUiCheck.onSwing(open);
            long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
            while (plays < last || GpuHost.isOpen() || GpuBoardWindow.isActiveFor((ClientGUI) null)) {
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("Map windows stalled at " + phase + " after " + plays + " scenes");
                }
                Request request;
                try {
                    request = requests.poll(20, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                if (request != null) { play(request); }
            }
            if (plays != last) { throw new AssertionError("Expected " + last + " scenes, got " + plays); }
            VulkanUiCheck.onSwing(() -> {
                if (!launcher.isVisible()) { throw new AssertionError("Closing " + first + " hid the launcher"); }
                for (Window shown : Window.getWindows()) {
                    if (shown instanceof Dialog dialog && dialog.isShowing()) {
                        throw new AssertionError("Unexpected message after " + first + ": " + dialog.getTitle());
                    }
                }
            });
        }

        private void next(Phase next, int play) {
            phase = next;
            phasePlay = play;
            waited = 0;
        }

        @Override
        public void render(GpuHost.Root root) { throw new AssertionError("Unexpected desktop"); }

        @Override
        public void close() {
            // The host releases its renderer before Swing can open the next editor or game. Keep handing
            // those scenes to the check's main-thread window even when they start a fresh host thread.
            if (!finished) { GpuHost.desktopRenderer = this; }
        }

        /** The window thread: waits while the main thread plays the scene, or returns once the check has ended. */
        @Override
        public void play(GpuBoardWindow scene) {
            var request = new Request(scene, new CountDownLatch(1));
            try {
                while (!finished) {
                    if (requests.offer(request, 20, TimeUnit.MILLISECONDS)) {
                        request.done().await();
                        return;
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private void play(Request request) throws IOException {
            current = request.scene();
            plays++;
            try {
                var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
                loop.onPresented(this::presented);
                if (phase == Phase.LOADING) { loop.lighting(this::closeWhileLoading); }
                try (var gpu = window.openDevice(filter); var cache = new VulkanPipelineCache(gpu, Path.of("cache"))) {
                    var mode = current.map() ? null : UnitDisplayMode.DEFAULT;
                    int installed = loop.play(current, gpu, cache, offsets, mode);
                    if (phase == Phase.LOADING && (!closeSent || installed != 0)) {
                        throw new AssertionError("The editor did not close while loading");
                    }
                }
            } finally {
                request.done().countDown();
            }
        }

        /** The close box, answered before the editor's first terrain build can finish. */
        private BoardAtmosphere.Settings closeWhileLoading(BoardAtmosphere.Settings settings) {
            if (!closeSent) {
                closeSent = true;
                current.closeRequested();
                swing(() -> { });
            }
            return settings;
        }

        private void presented(VulkanBoardSession session, BoardSource.Frame frame) {
            if (phase == Phase.CLOSING || plays < phasePlay) { return; }
            if (plays > phasePlay) { throw new AssertionError(phase + " moved to another window"); }
            if (++waited > 300) { throw new AssertionError("Map window stalled at " + phase); }
            var battle = session.input().battle();
            var scene = frame.scene();
            switch (phase) {
                case LOADING -> throw new AssertionError("The editor finished loading after its close");
                case FILE -> {
                    // The browser's preview shows the chosen file and leaves the browser open.
                    board(scene, 8, 8, 2);
                    generation = frame.boardGeneration();
                    swing(() -> {
                        if (!launcher.isVisible()) { throw new AssertionError("The preview hid the map browser"); }
                        GpuBoardWindow.openPreview(launcher, browsed);
                    });
                    next(Phase.BROWSED, plays);
                }
                case BROWSED -> {
                    if (scene.width() != browsed.getWidth()) { return; }
                    board(scene, 7, 9, 3);
                    if (frame.boardGeneration() == generation) { throw new AssertionError("Browsing kept the board"); }
                    generation = frame.boardGeneration();
                    // Off its fit, the camera shows whether the coming conditions reset it.
                    battle.camera.zoom(.7f);
                    battle.camera.pan(20, 15);
                    next(Phase.MOVED, plays);
                }
                case MOVED -> {
                    focus = battle.camera.focus.cpy();
                    zoom = battle.camera.camera.zoom;
                    var rain = new PlanetaryConditions();
                    rain.setWeather(Weather.HEAVY_RAIN);
                    swing(() -> GpuBoardWindow.updatePreviewConditions(launcher, rain));
                    next(Phase.CONDITIONS, plays);
                }
                case CONDITIONS -> {
                    if (battle.tuning.atmosphere().effects().rain() == 0) { return; }
                    if (frame.boardGeneration() != generation || scene.width() != browsed.getWidth()
                          || !focus.epsilonEquals(battle.camera.focus, .001f) || battle.camera.camera.zoom != zoom) {
                        throw new AssertionError("New conditions replaced the preview's board or camera");
                    }
                    edit(frame);
                    next(Phase.COPY, plays + 1);
                }
                case COPY -> {
                    // A browsed map opens as an unsaved copy, never as the file shown before it.
                    String name = documentName(battle);
                    if (name.isEmpty()) { return; }
                    editor(scene, 7, 9, 3);
                    if (!name.startsWith("*") || name.contains(file.getFileName().toString())) {
                        throw new AssertionError("The browsed map opened as " + name);
                    }
                    swing(() -> GpuBoardWindow.closeFor((ClientGUI) null));
                    next(Phase.CLOSING, plays);
                }
                case SHEET -> {
                    board(scene, 8, 8, 2);
                    edit(frame);
                    next(Phase.OPENED, plays + 1);
                }
                case OPENED -> {
                    String name = documentName(battle);
                    if (name.isEmpty()) { return; }
                    editor(scene, 8, 8, 2);
                    if (!name.equals(file.getFileName().toString())) {
                        throw new AssertionError("The file's preview opened as " + name);
                    }
                    // The close box: an unchanged document closes without asking.
                    glfwSetWindowShouldClose(session.window().handle(), true);
                    next(Phase.CLOSING, plays);
                }
                case LOBBY -> {
                    float hour = battle.tuning.atmosphere().hour();
                    if (hour > 4 && hour < 20) { throw new AssertionError("The lobby's preview shows hour " + hour); }
                    glfwSetWindowShouldClose(session.window().handle(), true);
                    next(Phase.CLOSING, plays);
                }
                case START -> {
                    swing(() -> GpuBoardWindow.open(game, () -> panel));
                    next(Phase.GAME, plays + 1);
                }
                case GAME -> {
                    if (scene == null) { return; }
                    if (current.map() || scene.units().stream().noneMatch(unit -> unit.id() == fixture.id())) {
                        throw new AssertionError("The battle window does not show the game");
                    }
                    swing(() -> GpuBoardWindow.closeFor(game));
                    next(Phase.CLOSING, plays);
                }
                default -> { }
            }
        }

        private void board(BoardScene scene, int width, int height, int level) {
            if (scene == null || scene.width() != width || scene.height() != height
                  || scene.tile(AT).elevation() != level) {
                throw new AssertionError(phase + " shows " + (scene == null ? "no board"
                      : scene.width() + "x" + scene.height() + " at level " + scene.tile(AT).elevation()));
            }
        }

        /** The editor took the window from its preview and hid the launcher meanwhile. */
        private void editor(BoardScene scene, int width, int height, int level) {
            if (!current.map() || current.preview()) { throw new AssertionError(phase + " opened no 3D editor"); }
            board(scene, width, height, level);
            swing(() -> {
                if (launcher.isVisible()) { throw new AssertionError("The launcher stayed over the editor"); }
            });
        }

        /** The preview's menu entry for the 3D editor. */
        private static void edit(BoardSource.Frame frame) {
            frame.globalCommands().stream().filter(command -> command.id().equals("boardEdit3D")).findFirst()
                  .orElseThrow(() -> new AssertionError("The preview offers no 3D editor")).action().run();
        }

        private static String documentName(VulkanBattleHud battle) {
            Label name = battle.stage().getRoot().findActor("editor-document-name");
            return name == null ? "" : name.getText();
        }

        private static void swing(Runnable task) {
            try {
                VulkanUiCheck.onSwing(task);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }
}
