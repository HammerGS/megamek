/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.widgets.CheckBox;
import megamek.client.ui.widgets.Slider;
import megamek.client.ui.widgets.Table;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The Quality presets through the real view: Medium's programs link and draw a real board, Low shares them, a preset sets
 * the switches, a switch changed makes the choice Custom and picking Custom brings that set back, and neither touches the
 * render resolution.
 */
@Tag("on-demand")
class GpuQualitySmokeTest {
    @Test
    void displayCheckboxesEnableDetailAndRestoreCustomOnBothRenderers() throws Exception {
        GUIPreferences preferences = GUIPreferences.getInstance();
        String quality = preferences.getBoardQuality(), custom = preferences.getBoardQualitySwitches();
        float resolution = preferences.getBoardRenderResolution(), scale = BoardCamera.renderScale;
        boolean grass = preferences.getBoardGrass();
        try {
            preferences.setBoardGrass(true);
            GpuHudTestStage.run(hud -> {
                checkDisplay(new GpuBoardTuning(hud.theme.skin, null, new BoardCamera(), true), false);
                var vulkan = new GpuBoardTuning(hud.theme.skin, null, new BoardCamera(), true, "1.1", "GPU", null);
                checkDisplay(vulkan, true);
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                preferences.setBoardQuality(quality);
                preferences.setBoardQualitySwitches(custom);
                preferences.setBoardRenderResolution(resolution);
                preferences.setBoardGrass(grass);
            });
            BoardCamera.renderScale = scale;
        }
    }

    private static void checkDisplay(GpuBoardTuning tuning, boolean vulkan) {
        Table rows = tuning.displayRows();
        assertNull(tuning.terrainRows().findActor("tuning-water-effects"));
        assertNull(rows.findActor("tuning-detailed-finishes"));
        assertNull(rows.findActor("tuning-ground-tone-patches"));
        assertNull(rows.findActor("tuning-ground-two-scale-patches"));
        TuningChoice<BoardSwitches.Preset> quality = rows.findActor("tuning-quality");
        BoardSwitches high = BoardSwitches.of(BoardSwitches.Preset.HIGH);
        for (BoardSwitch s : BoardSwitch.values()) {
            if (!s.toggle() || s == BoardSwitch.RELIEF_PREPASS) { continue; }
            CheckBox box = rows.findActor("tuning-" + s.name().toLowerCase(Locale.ROOT).replace('_', '-'));
            if (!s.available(vulkan)) {
                assertNull(box, s.name());
                continue;
            }
            assertNotNull(box, s.name());
            quality.setSelected(BoardSwitches.Preset.HIGH);
            if (s == BoardSwitch.TESSELLATION) { continue; } // Opt-in on every preset.
            assertTrue(box.isChecked(), s.name());
            assertFalse(box.isDisabled(), s.name());
            box.setChecked(false);
            BoardSwitches changed = high.with(s, false);
            assertEquals(changed, tuning.displaySettings().switches(), s.name());
            assertEquals(BoardSwitches.Preset.CUSTOM, quality.getSelected());
            quality.setSelected(BoardSwitches.Preset.LOW);
            quality.setSelected(BoardSwitches.Preset.CUSTOM);
            assertFalse(box.isChecked(), s.name());
            assertEquals(changed, tuning.switches(), s.name());
            box.setChecked(true);
            assertEquals(BoardSwitches.Preset.HIGH, quality.getSelected(), s.name());
        }

        CheckBox shake = rows.findActor("tuning-impact-shake");
        assertNotNull(shake);
        boolean original = shake.isChecked();
        try {
            shake.setChecked(!original);
            assertEquals(!original, tuning.impactShake());
        } finally {
            shake.setChecked(original);
        }
        assertEquals(original, tuning.impactShake());

        TuningChoice<String> depth = rows.findActor("tuning-relief-prepass");
        if (vulkan) {
            assertNull(depth);
            CheckBox water = rows.findActor("tuning-water-effects");
            CheckBox reflections = rows.findActor("tuning-water-reflections");
            water.setChecked(false);
            assertTrue(reflections.isDisabled());
            assertTrue(reflections.isChecked());
            water.setChecked(true);
            assertFalse(reflections.isDisabled());
            assertTrue(reflections.isChecked());
            CheckBox second = rows.findActor("tuning-ground-second-layer");
            CheckBox wear = rows.findActor("tuning-ground-wear-through");
            second.setChecked(false);
            assertTrue(wear.isDisabled());
            second.setChecked(true);
            assertFalse(wear.isDisabled());
        } else {
            assertTrue(depth.isDisabled());
            quality.setSelected(BoardSwitches.Preset.MEDIUM);
            assertFalse(depth.isDisabled());
            assertEquals(1, depth.getSelectedIndex());
            depth.setSelectedIndex(0);
            assertFalse(tuning.switches().on(BoardSwitch.RELIEF_PREPASS));
            assertEquals(BoardSwitches.Preset.CUSTOM, quality.getSelected());
        }
    }

    @Test
    void presetsSetTheSwitchesAndASwitchMakesItCustom() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        GUIPreferences preferences = GUIPreferences.getInstance();
        String savedQuality = preferences.getBoardQuality(), savedSwitches = preferences.getBoardQualitySwitches();
        float savedResolution = preferences.getBoardRenderResolution();
        boolean savedGrass = preferences.getBoardGrass();
        // What a new player starts with, whatever this machine has saved.
        preferences.setBoardQuality(preferences.getDefaultString(GUIPreferences.BOARD_QUALITY));
        preferences.setBoardQualitySwitches(BoardSwitches.of(BoardSwitches.Preset.MEDIUM).format());
        preferences.setBoardRenderResolution(preferences.getDefaultFloat(GUIPreferences.BOARD_RENDER_RESOLUTION));
        preferences.setBoardGrass(preferences.getDefaultBoolean(GUIPreferences.BOARD_GRASS));
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            var config = GpuBoardWindow.configuration(false);
            config.setWindowedMode(1280, 800);
            new Lwjgl3Application(new ApplicationAdapter() {
                @Override
                public void create() {
                    var view = new GpuBattleView(fixture.source);
                    try {
                        view.create();
                        GpuBoardTestUi.present(view);
                        view.boardCamera.setIsometric(true);
                        view.boardCamera.center(BoardGeometry.center(new Coords(5, 5), 0));
                        view.boardCamera.zoom(.3f);
                        TuningChoice<BoardSwitches.Preset> quality = GpuBoardTestUi.tuning(view, "tuning-quality");
                        Slider resolution = GpuBoardTestUi.tuning(view, "tuning-render-resolution");
                        CheckBox occlusion = GpuBoardTestUi.tuning(view, "tuning-ambient-occlusion");
                        CheckBox grass = GpuBoardTestUi.tuning(view, "tuning-grass");
                        var tuning = GpuBoardTestUi.tuning(view);
                        assertEquals(BoardSwitches.Preset.MEDIUM, quality.getSelected(), "A new player starts in Medium");
                        assertEquals(BoardSwitches.of(BoardSwitches.Preset.MEDIUM), tuning.switches());
                        assertEquals(100, resolution.getValue(), "at the full render resolution");
                        assertEquals(1, BoardCamera.renderScale);
                        assertFalse(occlusion.isChecked() || occlusion.isDisabled(), "Medium's switches show, enabled");
                        assertFalse(grass.isDisabled());
                        GpuCamouflageReview.renderReady(view);

                        // Low keeps Medium's programs: its switch links nothing and needs no loading stage.
                        int links = GpuGlsl.compilesAfterLoading() + GpuGlsl.deferredAfterLoading();
                        quality.setSelected(BoardSwitches.Preset.LOW);
                        for (int frame = 0; frame < 30; frame++) {
                            GpuBoardTestUi.present(view);
                            view.render();
                            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError(), "Low draws the board");
                            assertFalse(GpuBoardTestUi.loading(view), "Low shares Medium's programs");
                        }
                        assertEquals(BoardSwitches.of(BoardSwitches.Preset.LOW), tuning.switches());
                        assertFalse(occlusion.isChecked(), "Low leaves ambient occlusion off");
                        assertEquals(links, GpuGlsl.compilesAfterLoading() + GpuGlsl.deferredAfterLoading());
                        assertTrue(grass.isChecked() && grass.isDisabled(), "Low draws no meadow, keeping the choice");

                        quality.setSelected(BoardSwitches.Preset.HIGH);
                        assertFalse(grass.isDisabled());
                        assertTrue(occlusion.isChecked(), "High enables ambient occlusion");
                        occlusion.setChecked(false);
                        resolution.setValue(70);
                        view.render();
                        assertEquals(BoardSwitches.Preset.CUSTOM, quality.getSelected(), "A changed switch is Custom");
                        assertEquals(BoardSwitches.of(BoardSwitches.Preset.HIGH)
                              .with(BoardSwitch.AMBIENT_OCCLUSION, false), tuning.displaySettings().switches());

                        quality.setSelected(BoardSwitches.Preset.MEDIUM);
                        for (int frame = 0; frame < 30; frame++) {
                            GpuBoardTestUi.present(view);
                            view.render();
                            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError(), "Medium's programs draw the board");
                        }
                        assertEquals(BoardSwitches.of(BoardSwitches.Preset.MEDIUM), tuning.switches());
                        assertFalse(occlusion.isChecked(), "Medium's set has no ambient occlusion");
                        assertEquals(70, resolution.getValue(), "Quality leaves the render resolution alone");
                        assertEquals(.7f, BoardCamera.renderScale, .001f);

                        quality.setSelected(BoardSwitches.Preset.CUSTOM);
                        for (int frame = 0; frame < 30; frame++) {
                            GpuBoardTestUi.present(view);
                            view.render();
                            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
                        }
                        assertFalse(occlusion.isChecked(), "Custom brings the last Custom set back");
                        assertEquals(BoardSwitches.of(BoardSwitches.Preset.HIGH)
                              .with(BoardSwitch.AMBIENT_OCCLUSION, false), tuning.switches());
                        assertEquals(70, resolution.getValue());
                    } catch (Throwable error) {
                        failure.set(error);
                    } finally {
                        view.dispose();
                        Gdx.app.exit();
                    }
                }
            }, config);
        } finally {
            // On the Swing thread, after the panel's own queued saves.
            SwingUtilities.invokeAndWait(() -> {
                preferences.setBoardQuality(savedQuality);
                preferences.setBoardQualitySwitches(savedSwitches);
                preferences.setBoardRenderResolution(savedResolution);
                preferences.setBoardGrass(savedGrass);
            });
            BoardCamera.renderScale = 1;
        }
        if (failure.get() != null) { throw new AssertionError("Quality on the real board", failure.get()); }
    }
}
