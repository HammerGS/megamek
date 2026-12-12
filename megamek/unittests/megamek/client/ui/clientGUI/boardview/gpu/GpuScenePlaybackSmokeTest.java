/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import megamek.common.Hex;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Checks the complete renderer's scene/terrain boundary and its cached footprint pose in both cameras. */
@Tag("on-demand")
class GpuScenePlaybackSmokeTest {
    @Test
    void queuedTerrainAndMovingFootprintsUseThePresentedSceneInBothCameras() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        File output = new File(System.getProperty("megamek.gpu.screenshots", "build/gpu-board-review"));
        assertTrue(output.isDirectory() || output.mkdirs());
        try (var fixture = GpuBoardFixture.create()) {
            var start = new Coords(4, 4);
            var middle = new Coords(4, 6);
            var end = new Coords(4, 8);
            var changed = new Coords(5, 5);
            SwingUtilities.invokeAndWait(() -> {
                fixture.entity.setPosition(start);
                fixture.game.getBoard().setHex(changed, new Hex(0));
                fixture.source.refresh();
            });
            new Lwjgl3Application(new GpuBattleView(fixture.source) {
                private UnitPlayback replayed;
                private boolean arrived;
                private int waiting;

                @Override
                public void render() {
                    try {
                        // A unit in water rides the swell (GpuTerrain#bob), which follows the clock: from the first
                        // arrival on the clock stands, so the settled pose and its expected height share one instant.
                        if (frames() >= 4) { GpuTestSupport.set(Gdx.graphics, "deltaTime", 0f); }
                        super.render();
                        if (frames() == 1) {
                            replayed = (UnitPlayback) GpuTestSupport.field(this, "playback");
                            replayed.togglePaused();
                            boardCamera.setIsometric(false);
                            boardCamera.center(BoardGeometry.center(changed, 0));
                            boardCamera.zoom(.35f);
                            SwingUtilities.invokeAndWait(() -> {
                                fixture.game.getBoard().setHex(changed, new Hex(1));
                                GpuSceneSourceTest.move(fixture, start, middle);
                                fixture.game.getBoard().setHex(changed, new Hex(2));
                                GpuSceneSourceTest.move(fixture, middle, end);
                            });
                        } else if (frames() == 2) {
                            replayed.togglePaused();
                            replayed.advance(0, UnitMotion.Speed.NORMAL);
                            replayed.advance(
                                  replayed.motions.get(1).remainingSeconds() / (2 * UnitMotion.Speed.NORMAL.rate),
                                  UnitMotion.Speed.NORMAL);
                            replayed.togglePaused();
                        } else if (frames() == 3 || frames() == 4) {
                            var scene = (BoardScene) GpuTestSupport.field(this, "scene");
                            assertEquals(0, scene.tile(changed).elevation());
                            var poses = (Map<?, ?>) GpuTestSupport.field(this, "unitFootprints");
                            var pose = (UnitFootprint.Pose) poses.values().iterator().next();
                            assertTrue(pose.position().epsilonEquals(replayed.motions.get(1).surfacePosition(scene),
                                  .001f));
                            assertTrue(pose.position().dst(replayed.motions.get(1).destination())
                                  > BoardGeometry.HEIGHT / 2);
                            GpuBoardTestUi.capture(new File(output, frames() == 3 ? "scene-playback-top.png" : "scene-playback-isometric.png"));
                            if (frames() == 3) {
                                boardCamera.setIsometric(true);
                            } else {
                                replayed.togglePaused();
                                replayed.advance(
                                      replayed.motions.get(1).remainingSeconds() / UnitMotion.Speed.NORMAL.rate,
                                      UnitMotion.Speed.NORMAL);
                                replayed.togglePaused();
                            }
                        } else if (frames() >= 5) {
                            // The presented terrain follows the playback once the terrain has published its rebuild
                            // (GpuTerrain#presentation), which may take frames; it never runs ahead of the playback.
                            int level = ((BoardScene) GpuTestSupport.field(this, "scene")).tile(changed).elevation();
                            int wanted = arrived ? 2 : 1;
                            assertTrue(level <= wanted, "the presented terrain runs ahead of the playback: " + level);
                            if (level < wanted || GpuBoardTestUi.busy(this)) {
                                assertTrue(++waiting < 600, "the presented terrain reaches level " + wanted);
                            } else if (!arrived) {
                                System.out.println("presented level 1 after " + waiting + " frames");
                                assertSettledPose(this, middle);
                                GpuBoardTestUi.capture(new File(output, "scene-playback-first-arrival.png"));
                                replayed.finish();
                                arrived = true;
                                waiting = 0;
                            } else {
                                System.out.println("presented level 2 after " + waiting + " frames");
                                assertSettledPose(this, end);
                                Gdx.app.exit();
                            }
                        }
                        assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
                    } catch (Throwable error) {
                        failure.set(error);
                        Gdx.app.exit();
                    }
                }
            }, GpuBoardWindow.configuration(false));
        }
        assertNull(failure.get(), () -> String.valueOf(failure.get()));
    }

    private static void assertSettledPose(GpuBattleView view, Coords coords) throws ReflectiveOperationException {
        var poses = (Map<?, ?>) GpuTestSupport.field(view, "unitFootprints");
        var pose = (UnitFootprint.Pose) poses.values().iterator().next();
        assertEquals(coords, pose.unit().location().coords());
        var center = BoardGeometry.center(coords, pose.unit().location().elevation());
        // A unit standing in water rides the swell (GpuTerrain#bob): the middle hex is water.
        GpuTerrain terrain = GpuTestSupport.field(view, "terrain");
        center.z += terrain.bob(GpuTestSupport.field(view, "scene"), center);
        assertTrue(pose.position().epsilonEquals(center, .001f), () -> pose.position() + " is not " + center);
    }
}
