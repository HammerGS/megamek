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
    void aVerticalPickInTheWallPlaneReachesTheRoof() {
        var ray = new Ray(new Vector3(971, -423, 250), new Vector3(0, 0, -1));
        var wall = List.of(new Vector3(971, -426, 0), new Vector3(971, -420, 0), new Vector3(971, -423, 20));
        assertEquals(Float.POSITIVE_INFINITY, BoardGeometry.meshDistance(ray, wall));
        var a = new Vector3(970, -424, 19.2f);
        var b = new Vector3(972, -424, 19.2f);
        var c = new Vector3(971, -422, 19.2f);
        var surfaces = List.of(wall.get(0), wall.get(1), wall.get(2), a, b, c);
        assertEquals(230.8f, BoardGeometry.meshDistance(ray, surfaces), .001f);
        assertEquals(230.8f, BoardGeometry.triangleDistance(ray, c, b, a), .001f);
        ray.origin.z = 0;
        assertEquals(Float.POSITIVE_INFINITY, BoardGeometry.meshDistance(ray, surfaces));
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
    void verticalPicksKeepFlatWaterAtItsExactHeightAndFollowSlopes() {
        // City Districts hex 4108 at 1279 x 719. The skinny triangle used to return z = -0.78515625.
        var at = new Coords(40, 7);
        var scene = BoardScenes.sandScene(41, 0, Map.of(), Map.of(at, 1), false);
        var ray = new Ray(new Vector3(2536.8613f, -538.25757f, 9981), new Vector3(0, 0, -1));
        var flat = new BoardSurface.Face(new Vector3(2582.3188f, -549.4277f, -1),
              new Vector3(2493.5017f, -527.57184f, -1), new Vector3(2493.3574f, -527.65515f, -1),
              BoardSurface.Finish.TOP);
        assertWaterHeight(scene, at, ray, flat, -1);

        // Same ray halfway down a slope. Two vertices at the same height do not make a level surface.
        float x = ray.origin.x, y = ray.origin.y;
        var slope = new BoardSurface.Face(new Vector3(x - 8, y - 8, -1), new Vector3(x + 8, y - 8, -1),
              new Vector3(x, y + 8, -3), BoardSurface.Finish.TOP);
        assertWaterHeight(scene, at, ray, slope, -2);
    }

    private static void assertWaterHeight(BoardScene scene, Coords at, Ray ray, BoardSurface.Face water, float height) {
        var surface = new BoardTacticalGeometry.Surface(List.of(water), List.of(), List.of(), List.of(water),
              List.of(), List.of());
        var hit = BoardGeometry.hit(scene, ray, List.of(scene.tile(at)), BoardGeometry.floor(scene), ignored -> surface);
        assertNotNull(hit);
        assertEquals(at, hit.coords());
        float distance = ray.origin.z - height;
        assertEquals(distance * distance, hit.distance());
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
