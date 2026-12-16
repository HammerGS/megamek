/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.glfwSetWindowShouldClose;
import static org.lwjgl.glfw.GLFW.glfwWindowShouldClose;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.FutureTask;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.scenes.scene2d.ui.CheckBox;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.SelectBox;
import com.badlogic.gdx.scenes.scene2d.ui.Slider;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.preference.PreferenceManager;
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
        var viewport = hud.stage().getViewport();
        var target = session.target();
        int w = session.window().width(), h = session.window().height();
        if (target.width() != w || target.height() != h || viewport.getScreenWidth() != w
              || viewport.getScreenHeight() != h) {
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
        display.<SelectBox<String>>findActor("tuning-anti-aliasing").setSelected("SMAA");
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
                    display.<SelectBox<BoardSwitches.Preset>>findActor("tuning-quality").setSelected(preset);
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
}
