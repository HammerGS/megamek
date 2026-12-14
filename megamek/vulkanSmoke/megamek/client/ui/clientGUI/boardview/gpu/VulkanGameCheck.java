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
    private final VulkanUnitFixture fixture;
    private final Coords vacated;
    private Board board;
    private BoardClientState view;
    private GpuBoardSource source;
    private BoardSwitches expected;
    private int presented;
    private long generation;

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
            if (check.presented != 5 || installed != 3 || !check.source.isClosed() || !window.pollEvents()) {
                throw new AssertionError("Unexpected game exit after " + check.presented + " frames and "
                      + installed + " installations");
            }
            System.out.println("Verified late board, declined close, live display settings, model and settings retention"
                  + " on terrain revision, a preset change and Swing shutdown");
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
        preferences.setBoardAntiAliasing("Off");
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

    private void checkDisplay(VulkanBoardSession session) throws IOException {
        var tuning = session.input().battle().tuning;
        var saved = source.uiPreferences().display();
        boolean initial = presented == 2;
        if (!expected.equals(tuning.switches()) || !expected.equals(session.board().switches())) {
            throw new AssertionError("Frame " + presented + " expected " + expected + ", HUD " + tuning.switches()
                  + ", renderer " + session.board().switches());
        }
        // The live edits on frame three must not force a terrain build. The next build must include them.
        if (presented != 3 && !expected.equals(TerrainSettings.current().switches())) {
            throw new AssertionError("Stale terrain switches on frame " + presented + ": " + TerrainSettings.current());
        }
        if (!saved.switches().equals(BoardSwitches.overridden() ? BoardSwitches.BASE : expected)
              || tuning.antiAliasing() == initial || saved.antiAliasing() == initial
              || session.board().antiAliasing() == initial
              || tuning.depthCues() != initial || saved.depthCues() != initial
              || tuning.vignette() == initial || saved.vignette() == initial) {
            throw new AssertionError("Unexpected display settings on frame " + presented + ": " + saved);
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
        display.<SelectBox<String>>findActor("tuning-anti-aliasing").setSelected("SMAA");
        display.<CheckBox>findActor("tuning-depth-cues").toggle();
        display.<CheckBox>findActor("tuning-vignette").toggle();
        // Let the controls' queued preference writes reach the source before the next frame.
        VulkanUiCheck.onSwing(() -> { });
    }

    private void presented(VulkanBoardSession session, BoardSource.Frame frame) {
        var window = session.window();
        try {
            if (++presented == 1) {
                if (frame.scene() != null) { throw new AssertionError("Skipped the boardless game"); }
                VulkanUiCheck.onSwing(() -> {
                    view.getGame().setBoard(board);
                    source.refresh();
                });
                return;
            }
            var scene = frame.scene();
            if (scene == null || scene.units().stream().noneMatch(unit -> unit.id() == fixture.id())) {
                throw new AssertionError("Lost the deployed unit");
            }
            if (session.units().modelsDrawn() != 2) {
                throw new AssertionError("Expected two identified Atlas rigs, got " + session.units().modelsDrawn());
            }
            checkDisplay(session);
            if (presented == 2) {
                generation = frame.boardGeneration();
                // No ClientGUI accepts this request. The game must keep running as after cancelling the exit dialog.
                glfwSetWindowShouldClose(window.handle(), true);
                return;
            }
            if (glfwWindowShouldClose(window.handle()) || source.isClosed() || frame.boardGeneration() != generation) {
                throw new AssertionError("Native close interrupted the game");
            }
            if (presented == 3) {
                VulkanUiCheck.onSwing(() -> {
                    var hex = board.getHex(vacated).duplicate();
                    hex.setLevel(hex.getLevel() + 1);
                    board.setHex(vacated.getX(), vacated.getY(), hex);
                    source.refresh();
                });
            } else {
                if (scene.tile(vacated).elevation() != fixture.after().tile(vacated).elevation() + 1) {
                    throw new AssertionError("Presented stale terrain after the edit");
                }
                if (presented == 4) {
                    // Cross a preset boundary that changes the texture array and must retire the old installation.
                    var preset = expected.on(BoardSwitch.GROUND_SECOND_LAYER)
                          ? BoardSwitches.Preset.MEDIUM : BoardSwitches.Preset.HIGH;
                    expected = BoardSwitches.of(preset);
                    var display = session.input().battle().tuning.displayRows();
                    display.<SelectBox<BoardSwitches.Preset>>findActor("tuning-quality").setSelected(preset);
                    VulkanUiCheck.onSwing(() -> { });
                } else {
                    VulkanUiCheck.onSwing(source::close);
                }
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
