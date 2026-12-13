/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.board.Coords;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BoardGeometryTest {
    @BeforeAll
    static void loadMathNatives() {
        GdxNativesLoader.load();
    }


    @Test
    void neighborsShareExactlyTheSameEdgeAtEveryScale() {
        BoardGeometry.Tuning original = BoardGeometry.tuning();
        try {
            for (float scale : new float[] { 0.5f, 1, 3 }) {
                BoardGeometry.tune(new BoardGeometry.Tuning(scale, 0.6f, 0.87f, 18, 0.8f));
                for (int column = 0; column < 2; column++) {
                    Coords here = new Coords(column, 1);
                    for (int edge = 0; edge < 6; edge++) {
                        Coords neighbor = here.translated(BoardGeometry.edgeDirection(edge));
                        Vector3 a = BoardGeometry.corner(here, 0, edge);
                        Vector3 b = BoardGeometry.corner(neighbor, 0, edge + 4);
                        assertEquals(0, a.dst(b), 0.001f);
                    }
                }
            }
        } finally {
            BoardGeometry.tune(original);
        }
    }

    @Test
    void projectedRayCandidatesKeepTheFullBoardsHitsAndSeamOrder() {
        var hill = new Coords(15, 15);
        var lake = new Coords(13, 14);
        var scene = BoardScenes.sandScene(32, 0, Map.of(hill, 4), Map.of(lake, 1), false);
        float floor = BoardGeometry.floor(scene);
        var finished = new HashMap<Coords, BoardTacticalGeometry.Surface>();
        Function<Coords, BoardTacticalGeometry.Surface> surfaces = at -> finished.computeIfAbsent(at,
              c -> BoardTacticalGeometry.Surface.of(new BoardSurface(scene, scene.tile(c)), scene, floor));
        float w = BoardGeometry.width();
        var edge = BoardGeometry.corner(new Coords(8, 8), 0, 1);
        var down = new Vector3(0, 0, -1);
        var rays = List.of(
              new Ray(BoardGeometry.center(hill, 4).add(5 * w, -3 * w, 8 * w), new Vector3(-5, 3, -8)),
              new Ray(BoardGeometry.center(lake, 8), down),
              new Ray(edge.cpy().add(0, 0, w), down),
              new Ray(edge.cpy().add(-w, -w, w), new Vector3(1, 1, -1)),
              new Ray(BoardGeometry.center(hill, 2).add(6 * w, 0, 0), new Vector3(-1, 0, .00001f)),
              new Ray(BoardGeometry.center(hill, 2).add(0, 6 * w, 0), new Vector3(0, -1, 0)),
              new Ray(BoardGeometry.center(hill, 2).add(0, -6 * w, 0), new Vector3(.00001f, 1, 0)));
        for (var ray : rays) {
            var candidates = BoardGeometry.rayCandidates(scene, ray);
            var expected = BoardGeometry.hit(scene, ray, scene.tiles(), floor, surfaces);
            assertNotNull(expected, ray.toString());
            assertEquals(expected, BoardGeometry.hit(scene, ray, candidates, floor, surfaces), ray.toString());
            assertTrue(candidates.size() < scene.tiles().size() / 4, "Excess candidates for " + ray);
        }
        var miss = new Ray(new Vector3(-w, 0, w), new Vector3(-1, 1, -1));
        var none = BoardGeometry.rayCandidates(scene, miss);
        assertTrue(none.isEmpty());
        assertEquals(BoardGeometry.hit(scene, miss, scene.tiles(), floor, surfaces),
              BoardGeometry.hit(scene, miss, none, floor, surfaces));
    }

    @Test
    void unitScaleIsIndependentOfHexScaleAndInvalidDimensionsAreRejected() {
        BoardGeometry.Tuning original = BoardGeometry.tuning();
        try {
            BoardGeometry.tune(new BoardGeometry.Tuning(2, 0.75f, 1.2f, 20, 1));
            assertEquals(40, BoardGeometry.LEVEL);
            assertEquals(0.75f, BoardGeometry.UNIT_SCALE);
            assertEquals(1.2f, BoardGeometry.UNIT_HEIGHT_SCALE);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                  () -> BoardGeometry.tune(new BoardGeometry.Tuning(Float.NaN, 1, 1, 18, 1)));
        } finally {
            BoardGeometry.tune(original);
        }
    }
}
