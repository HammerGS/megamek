/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class GpuRangeLabelTest {
    @Test
    void labelsFaceTheViewerAndStayUprightAtEveryBearingAndTilt() {
        BoardCamera camera = new BoardCamera();
        camera.resize(1200, 800);
        BoardScene.Tile tile = tile(2, -1);
        for (float tilt : new float[] { 0, 29, 31, 54.73561f, 80 }) {
            for (int bearing = 0; bearing < 360; bearing += 30) {
                camera.setIsometric(false);
                camera.orbit(bearing, tilt);
                Vector3 center = new Vector3();
                BoardFiringGeometry.rangeLabelCenter(center, camera.camera, tile);
                Vector3 right = new Vector3(camera.camera.direction).crs(camera.camera.up).nor();
                assertEquals(BoardGeometry.centerX(tile.coords()), center.x, 0.0001f);
                assertEquals(BoardGeometry.centerY(tile.coords()), center.y, 0.0001f);
                Vector3 screenCenter = new Vector3(center).prj(camera.camera.combined);
                Vector3 screenRight = new Vector3(center).mulAdd(right, 10).prj(camera.camera.combined);
                Vector3 screenUp = new Vector3(center).mulAdd(camera.camera.up, 10).prj(camera.camera.combined);
                assertTrue(screenRight.x > screenCenter.x, "Letters must not be mirrored");
                assertTrue(screenUp.y > screenCenter.y, "Letters must not turn upside down");
            }
        }
    }

    @Test
    void flatArtworkClearsTheSurfaceAtAllTiltsAndIgnoresWaterDepth() {
        BoardGeometry.Tuning original = BoardGeometry.tuning();
        try {
            for (float scale : new float[] { 0.5f, 1, 2 }) {
                BoardGeometry.tune(new BoardGeometry.Tuning(scale, 0.6f, 0.87f, 18, 0.8f));
                BoardCamera camera = new BoardCamera();
                for (int elevation : new int[] { -2, 0, 3 }) {
                    for (int tilt = 0; tilt <= 80; tilt += 10) {
                        camera.setIsometric(false);
                        camera.orbit(137, tilt);
                        Vector3 dry = new Vector3(), water = new Vector3();
                        BoardFiringGeometry.rangeLabelCenter(dry, camera.camera, tile(elevation, -1));
                        BoardFiringGeometry.rangeLabelCenter(water, camera.camera, tile(elevation, 4));
                        assertEquals(dry, water, "Water depth must not lower range labels");
                        Vector3 right = new Vector3(camera.camera.direction).crs(camera.camera.up).nor();
                        for (float x : new float[] { -0.5f, 0.5f }) {
                            for (float y : new float[] { -0.5f, 0.5f }) {
                                Vector3 corner = new Vector3(water).mulAdd(right, x * BoardGeometry.width())
                                      .mulAdd(camera.camera.up, y * BoardGeometry.height());
                                assertTrue(corner.z >= (elevation + 1f / 3) * BoardGeometry.level() - 0.001f,
                                      "The whole label must clear the surface when it tilts toward the viewer");
                            }
                        }
                    }
                }
            }
        } finally {
            BoardGeometry.tune(original);
        }
    }

    private static BoardScene.Tile tile(int elevation, int depth) {
        return BoardScenes.newTile(new Coords(2, 3), elevation, depth, false, 0, BoardScene.Surface.GRASS,
              List.of(), List.of());
    }
}
