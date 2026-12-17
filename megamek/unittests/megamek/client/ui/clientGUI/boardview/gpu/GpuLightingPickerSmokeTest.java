/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.prefs.Preferences;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.ScreenUtils;
import com.badlogic.gdx.utils.viewport.ScreenViewport;
import megamek.client.ui.gdx.GdxHost;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiFileDialog;
import megamek.client.ui.gdx.UiModal;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.TextButton;
import megamek.client.ui.widgets.TextField;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Tag("on-demand")
class GpuLightingPickerSmokeTest {
    @TempDir Path directory;

    @Test void panelOpensThePickerAboveItAndSelectionSurvivesCancellation() throws Exception {
        GpuLightingControlsTest.constantPng(directory.resolve("lighting.png"), 0x804020);
        var failure = new AtomicReference<Throwable>();
        var opened = new AtomicInteger();
        // The real in-scene picker, starting in this folder, without changing the player's remembered folders.
        var folders = new ConcurrentHashMap<String, String>();
        folders.put("lighting-environments", directory.toString());
        Preferences remembered = mock(Preferences.class);
        when(remembered.get(anyString(), anyString())).thenAnswer(call ->
              folders.getOrDefault(call.getArgument(0), call.getArgument(1)));
        doAnswer(call -> { folders.put(call.getArgument(0), call.getArgument(1)); return null; })
              .when(remembered).put(anyString(), anyString());
        var configuration = GpuBoardWindow.configuration(false);
        try (var preferences = mockStatic(Preferences.class)) {
            preferences.when(() -> Preferences.userNodeForPackage(UiFileDialog.class)).thenReturn(remembered);
            new Lwjgl3Application(new ApplicationAdapter() {
                GpuBoardSkin skin;
                GpuHudKit kit;
                Stage stage;
                GpuBoardTuning tuning;
                GpuTuningPanel panel;
                GpuHud.Inputs inputs;
                GpuLightingEnvironment selected;
                int step;
                long deadline;

                @Override public void create() {
                    try {
                        skin = new GpuBoardSkin();
                        kit = new GpuHudKit(skin.skin);
                        stage = new Stage(new ScreenViewport(), GdxHost.INSTANCE);
                        stage.getViewport().update(Gdx.graphics.getWidth(), Gdx.graphics.getHeight(), true);
                        tuning = new GpuBoardTuning(skin.skin);
                        var state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
                        state.dialog = GpuHudState.Dialog.TUNING;
                        panel = new GpuTuningPanel(kit, null, state, new BoardCamera(), tuning);
                        panel.actor().setSize(stage.getWidth(), stage.getHeight());
                        stage.addActor(panel.actor());
                        inputs = new GpuHud.Inputs(null, GpuHud.HudView.EMPTY, null, null,
                              GpuHud.Metrics.of((int) stage.getWidth(), (int) stage.getHeight()), List.of());
                        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                    } catch (Throwable error) { fail(error); }
                }

                @Override public void render() {
                    try {
                        if (failure.get() != null) { Gdx.app.exit(); return; }
                        assertTrue(System.nanoTime() < deadline, "picker/load callback timed out at step " + step);
                        panel.update(inputs);
                        stage.act();
                        ScreenUtils.clear(.1f, .1f, .1f, 1);
                        stage.draw();
                        TextButton model = tuning.atmosphereRows().findActor("tuning-environment-image");
                        // The open picker has listed its folder: its accept button waits for that.
                        boolean listed = stage.getRoot().findActor("file-accept") instanceof TextButton accept
                              && !accept.isDisabled();
                        if (step == 0) {
                            click(stage, "tuning-atmosphere-tab");
                            step++;
                        } else if (step == 1) {
                            click(stage, "tuning-environment-image");
                            step++;
                        } else if (step == 2 && listed) {
                            opened.incrementAndGet();
                            assertSame(UiModal.active(stage), stage.getActors().getLast(),
                                  "the picker opens above the panel");
                            click(stage, "file-cancel");
                            assertNull(UiModal.active(stage), "Cancel closes the picker");
                            assertNull(tuning.atmosphereOptions().environmentImage(),
                                  "initial Cancel keeps generated lighting");
                            click(stage, "tuning-environment-image");
                            step++;
                        } else if (step == 3 && listed) {
                            opened.incrementAndGet();
                            ((TextField) stage.getRoot().findActor("file-name")).setText("lighting.png");
                            click(stage, "file-accept");
                            step++;
                        } else if (step == 4 && stage.getRoot().findActor("file-dialog") == null) {
                            // Closed in this frame's act; the load's result reaches the render thread in a later frame.
                            assertTrue(model.isDisabled(), "the button waits for the chosen image to load");
                            step++;
                        } else if (step == 5 && !model.isDisabled()) {
                            selected = tuning.atmosphereOptions().environmentImage();
                            assertNotNull(selected, "approved image is loaded back on the render thread");
                            assertEquals("lighting.png", selected.name);
                            assertEquals(GpuColor.linear(128 / 255f), selected.upwardIrradiance().r, .00001);
                            click(stage, "tuning-environment-image");
                            step++;
                        } else if (step == 6 && listed) {
                            opened.incrementAndGet();
                            click(stage, "file-cancel");
                            assertSame(selected, tuning.atmosphereOptions().environmentImage(),
                                  "Cancel keeps selected lighting");
                            UiButton shown = stage.getRoot().findActor("tuning-environment-image");
                            assertFalse(shown.isDisabled(), "the picker can be opened again");
                            click(stage, "tuning-environment-clear");
                            assertNull(tuning.atmosphereOptions().environmentImage());
                            Gdx.app.exit();
                        }
                    } catch (Throwable error) { fail(error); }
                }

                private void fail(Throwable error) { failure.compareAndSet(null, error); Gdx.app.exit(); }

                @Override public void dispose() {
                    if (panel != null) { panel.dispose(); }
                    if (stage != null) { stage.dispose(); }
                    if (kit != null) { kit.dispose(); }
                    if (skin != null) { skin.dispose(); }
                }
            }, configuration);
        }
        if (failure.get() != null) { throw new AssertionError(failure.get()); }
        assertEquals(3, opened.get());
    }

    /** Click the real displayed control, including scrolling it into the panel's viewport. */
    private static void click(Stage stage, String name) {
        Actor actor = stage.getRoot().findActor(name);
        assertNotNull(actor, name);
        for (Group parent = actor.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollPane page) {
                Vector2 corner = actor.localToAscendantCoordinates(page.getActor(), new Vector2());
                page.scrollTo(corner.x, corner.y, actor.getWidth(), actor.getHeight(), false, true);
                page.updateVisualScroll();
                stage.draw();
                break;
            }
        }
        Vector2 point = stage.stageToScreenCoordinates(
              actor.localToStageCoordinates(new Vector2(actor.getWidth() / 2, actor.getHeight() / 2)));
        stage.touchDown((int) point.x, (int) point.y, 0, Buttons.LEFT);
        stage.touchUp((int) point.x, (int) point.y, 0, Buttons.LEFT);
    }
}
