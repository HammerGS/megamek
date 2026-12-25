/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.megamek.render.math.Vector3;

class TerrainLodTest {
    @ParameterizedTest
    @EnumSource(TerrainLod.class)
    void cliffTopsDoNotFoldAtBrokenRims(TerrainLod detail) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 11; x++) {
            for (int y = 0; y < 7; y++) {
                var family = x % 2 == 0 ? BoardScene.Surface.SAND : BoardScene.Surface.ROCK;
                tiles.add(BoardScenes.newTile(new Coords(x, y), (3 * x + 2 * y) % 8, -1, false, 0, family,
                      List.of(), List.of(), BoardLiquid.NONE, null));
            }
        }
        var scene = new BoardScene(0, 11, 7, tiles, List.of(), List.of(), -1, "", List.of());
        int compared = 0;
        for (var tile : tiles) {
            var surface = new BoardSurface(scene, tile, detail);
            for (var face : surface.faces) {
                if (face.finish() != BoardSurface.Finish.TOP) { continue; }
                float projected = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).z;
                assertTrue(projected >= -.001f, "Broken cliff rims must not fold over at " + tile.coords() + ": " + face);
                compared++;
            }
        }
        assertTrue(compared > 100, "Exercise varied cliff rims and chunk boundaries");
    }

    @Test
    void distantGroundKeepsCoverageAndFullDetailChunkSeams() {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 10; x++) {
            for (int y = 0; y < 7; y++) {
                tiles.add(BoardScenes.newTile(new Coords(x, y), 1, -1, false, 0, BoardScene.Surface.GRASS,
                      List.of(), List.of(), BoardLiquid.NONE, null));
            }
        }
        var scene = new BoardScene(0, 10, 7, tiles, List.of(), List.of(), -1, "", List.of());
        Coords at = new Coords(7, 3);
        var distant = new BoardSurface(scene, scene.tile(at), TerrainLod.DISTANT);
        var full = new BoardSurface(scene, scene.tile(at), TerrainLod.FULL);
        double[] area = new double[2];
        for (int i = 0; i < 2; i++) {
            for (var face : (i == 0 ? distant : full).faces) {
                if (face.finish() != BoardSurface.Finish.TOP) { continue; }
                float projected = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).z;
                assertTrue(projected > 0, "Ground triangles must face up");
                area[i] += projected;
            }
        }
        assertEquals(area[1], area[0], .01, "Simplification must retain the entire ground footprint");
        assertEquals(6, distant.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.TOP).count());
        assertEquals(6, full.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.TOP).count(),
              "Full detail must not add geometry to a flat top");
        Vector3 center = BoardGeometry.center(at, 1);
        for (int direction = 0; direction < 6; direction++) {
            Coords other = at.translated(direction);
            if (TerrainLod.sameChunk(at, other)) { continue; }
            var neighbor = new BoardSurface(scene, scene.tile(other), TerrainLod.FULL);
            int edge = Math.floorMod(1 - direction, 6);
            for (int step = 1; step < TerrainLod.FULL.steps; step++) {
                Vector3 p = BoardGeometry.corner(at, 1, edge)
                      .lerp(BoardGeometry.corner(at, 1, edge + 1), step / (float) TerrainLod.FULL.steps);
                Vector3 inside = new Vector3(p).lerp(center, .002f);
                Vector3 outside = new Vector3(p).lerp(BoardGeometry.center(other, 1), .002f);
                assertEquals(distant.height(inside.x, inside.y), neighbor.height(outside.x, outside.y), .05f,
                      "Distant ground must meet its full-detail neighbor");
                for (float radius : new float[] { .25f, .5f, .75f }) {
                    Vector3 sample = new Vector3(center).lerp(p, radius);
                    assertEquals(full.height(sample.x, sample.y), distant.height(sample.x, sample.y),
                          BoardGeometry.width() / 24, "Height error stays below a quarter pixel at a six-pixel hex width");
                }
            }
        }
    }

    @Test
    void waterCliffsMeetAcrossMixedDetailChunkBoundaries() {
        var previous = BoardRelief.tuning();
        try {
            BoardScenes.tune(true);
            Coords land = new Coords(7, 3);
            var scene = waterScene(land);
            // The sculpted levels share their walls' vertices across a chunk's edge; the far level meets them with
            // its skirts (BoardSurface#farWalls) instead.
            for (TerrainLod lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM, TerrainLod.COARSE, TerrainLod.DISTANT)) {
                var upper = new BoardSurface(scene, scene.tile(land), lod);
                var walls = upper.walls(scene, BoardGeometry.floor(scene));
                for (int direction = 0; direction < 6; direction++) {
                    Coords at = land.translated(direction);
                    var water = new BoardSurface(scene, scene.tile(at), at.getX() < 8 ? lod : TerrainLod.FULL);
                    int edge = Math.floorMod(1 - direction, 6);
                    var submerged = water.faces.stream().filter(face -> face.landEdge() == (edge + 3) % 6
                          && face.finish() == BoardSurface.Finish.WALL)
                          .flatMap(face -> List.of(face.a(), face.b(), face.c()).stream()).toList();
                    for (var face : walls) {
                        if (face.landEdge() != edge) { continue; }
                        for (var p : List.of(face.a(), face.b(), face.c())) {
                            if (Math.abs(p.z) > .001f) { continue; }
                            assertTrue(submerged.stream().anyMatch(q -> q.epsilonEquals(p, .001f)),
                                  lod + ": submerged cliff must meet every upper-cliff vertex at " + p);
                        }
                    }
                }
            }
        } finally { BoardRelief.tune(previous); }
    }

    private static BoardScene waterScene(Coords land) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 10; x++) {
            for (int y = 0; y < 7; y++) {
                var at = new Coords(x, y);
                boolean dry = at.equals(land);
                tiles.add(BoardScenes.newTile(at, dry ? 5 : 0, dry ? -1 : 1, false, 0, BoardScene.Surface.SAND,
                      List.of(), List.of(), dry ? BoardLiquid.NONE : BoardLiquid.WATER, null));
            }
        }
        return new BoardScene(0, 10, 7, tiles, List.of(), List.of(), -1, "", List.of());
    }

    @Test
    void screenSizeSelectsDetailWithHysteresis() {
        TerrainLod.Tuning installed = TerrainLod.tuning();
        TerrainLod.tune(TerrainLod.DEFAULTS);
        try {
            assertEquals(TerrainLod.FULL, TerrainLod.select(200, null, 1));
            assertEquals(TerrainLod.MEDIUM, TerrainLod.select(40, null, 1));
            // MEDIUM down to 8 px a hex: at the scale of 1 the far level follows it; COARSE at Medium's scale of 3,
            // from 18 to 24 px a hex.
            assertEquals(TerrainLod.MEDIUM, TerrainLod.select(10, null, 1));
            assertEquals(TerrainLod.MEDIUM, TerrainLod.select(30, null, 3));
            assertEquals(TerrainLod.COARSE, TerrainLod.select(20, null, 3));
            // Below the far level's size on screen a hex is FAR (farLevelBySizeOnScreenAtEveryScale).
            assertEquals(TerrainLod.FAR, TerrainLod.select(3, null, 1));
            assertEquals(TerrainLod.FULL, TerrainLod.select(60, TerrainLod.FULL, 1));
            assertEquals(TerrainLod.MEDIUM, TerrainLod.select(68, TerrainLod.MEDIUM, 1));
            assertEquals(TerrainLod.FULL, TerrainLod.select(72, TerrainLod.MEDIUM, 1));
            assertEquals(TerrainLod.MEDIUM, TerrainLod.select(55, TerrainLod.FULL, 1));
            assertEquals(TerrainLod.FULL, TerrainLod.select(200, TerrainLod.DISTANT, 1));
            assertEquals(TerrainLod.FAR, TerrainLod.select(3, TerrainLod.FULL, 1));
            assertEquals(TerrainLod.FULL, TerrainLod.select(200, TerrainLod.FAR, 1));
        } finally {
            TerrainLod.tune(installed);
        }
    }

    @Test
    void farLevelBySizeOnScreenAtEveryScale() {
        TerrainLod.Tuning installed = TerrainLod.tuning();
        TerrainLod.tune(TerrainLod.DEFAULTS);
        try {
            float far = TerrainLod.DEFAULTS.farPixels();
            // Below the far size on screen, whatever the detail scale (a preset's DETAIL_SCALE).
            assertEquals(TerrainLod.FAR, TerrainLod.select(far - 1, null, 1));
            assertEquals(TerrainLod.FAR, TerrainLod.select(far - 1, null, 3));
            // Above it the detail scale chooses as before: DISTANT at Medium's scale.
            assertEquals(TerrainLod.DISTANT, TerrainLod.select(far + 2, null, 3));
            // The other levels' hysteresis: kept up to 1.1 times its size, entered below .9 times.
            assertEquals(TerrainLod.FAR, TerrainLod.select(far * 1.05f, TerrainLod.FAR, 3));
            assertEquals(TerrainLod.DISTANT, TerrainLod.select(far * 1.15f, TerrainLod.FAR, 3));
            assertEquals(TerrainLod.DISTANT, TerrainLod.select(far * .95f, TerrainLod.DISTANT, 3));
            assertEquals(TerrainLod.FAR, TerrainLod.select(far * .85f, TerrainLod.DISTANT, 3));
        } finally {
            TerrainLod.tune(installed);
        }
    }
}
