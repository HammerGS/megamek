/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class BoardLunarImpactTest {
    @Test
    void impactFloorsAndUnitSupportStayPutAcrossDetailLevels() {
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardScene.Surface.LUNAR, -1, -1, 0));
        int bowls = 0;
        for (var tile : scene.tiles()) {
            if (tile.coords().getX() < 2 || tile.coords().getX() > 6
                  || tile.coords().getY() < 2 || tile.coords().getY() > 6) { continue; }
            var full = new BoardSurface(scene, tile, TerrainLod.FULL);
            var medium = new BoardSurface(scene, tile, TerrainLod.MEDIUM);
            var floor = floors(full, tile, true);
            assertEquals(floor, floors(medium, tile, true));
            assertTrue(medium.faces.size() <= full.faces.size());
            bowls += floor.size();
        }
        assertTrue(bowls > 10);
    }

    @Test
    void impactsAtTheBoardEdgeLeaveTheEntireHexOutlineFlat() {
        var scene = BoardScenes.meshScene(BoardScene.Surface.LUNAR, 0);
        for (var at : List.of(new Coords(0, 0), new Coords(6, 3))) {
            var tile = scene.tile(at);
            for (var detail : TerrainLod.values()) {
                var surface = new BoardSurface(scene, tile, detail);
                assertEquals(detail.formations(), !floors(surface, tile, true).isEmpty(), at + " " + detail);
                if (!detail.formations()) {
                    assertEquals(6, surface.groundFaces().stream()
                          .filter(f -> f.finish() == BoardSurface.Finish.TOP).count());
                }
                for (int edge = 0; edge < 6; edge++) {
                    var a = BoardGeometry.corner(at, 0, edge);
                    var b = BoardGeometry.corner(at, 0, edge + 1);
                    for (int i = 0; i < 8; i++) {
                        var point = a.cpy().lerp(b, i / 8f);
                        assertEquals(0, surface.height(point.x, point.y), .0001f);
                    }
                }
            }
        }
    }

    @Test
    void sculptedCliffsKeepTheirImpactSites() {
        var scene = BoardScenes.reliefScene(3, BoardScene.Surface.LUNAR);
        int bowls = 0;
        for (var tile : scene.tiles()) {
            var full = floors(new BoardSurface(scene, tile, TerrainLod.FULL), tile, false);
            assertEquals(full, floors(new BoardSurface(scene, tile, TerrainLod.MEDIUM), tile, false));
            bowls += full.size();
        }
        assertTrue(bowls > 0);
    }

    private static Set<Vector3> floors(BoardSurface surface, BoardScene.Tile tile, boolean flat) {
        var center = BoardGeometry.center(tile.coords(), tile.elevation());
        Set<Vector3> result = new HashSet<>();
        double area = 0;
        boolean raised = false;
        for (var face : surface.faces) {
            if (face.finish() != BoardSurface.Finish.TOP) { continue; }
            var a = face.a();
            var b = face.b();
            var c = face.c();
            double twice = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
            assertTrue(twice > 0, "Top must face up");
            area += twice * .5;
            for (var v : List.of(a, b, c)) {
                raised |= v.z > center.z;
                var shade = surface.relief.shade(v);
                if (flat && v.z != center.z) {
                    assertTrue(shade != null && shade.impact(), "Only the impact may disturb a level plain");
                    for (int direction = 0; direction < 6; direction++) {
                        assertTrue(BoardGeometry.share(tile.coords(), direction, v.x, v.y) < 1 - .00001f,
                              "The crater must end before the shared edge");
                    }
                }
                if (v.z < center.z - BoardRelief.metres(.035f) && shade != null
                      && shade.kind() == BoardRelief.Kind.GROUND && shade.normal().z == 1) {
                    assertTrue(shade.impact());
                    assertEquals(tile.elevation(), shade.level());
                    result.add(v);
                }
            }
        }
        if (flat) {
            double hex = .75 * BoardGeometry.width() * BoardGeometry.height();
            assertEquals(hex, area, hex * .00001);
            assertEquals(!result.isEmpty(), raised);
        }
        assertEquals(center.z, surface.height(center.x, center.y), .001f);
        for (var v : result) {
            assertEquals(v.z, surface.height(v.x, v.y), .001f);
            assertTrue(Math.hypot(v.x - center.x, v.y - center.y) > BoardRelief.metres(1.25f));
        }
        return result;
    }

    @Test
    void surfaceBiomesKeepTheirGroundSupportOnALunarMap() {
        for (var biome : BoardScene.Biome.values()) {
            var scene = BoardScenes.scene(c -> BoardScenes.newTile(c, 0, -1, false, 0, BoardScene.Surface.LUNAR,
                  List.of(), List.of(), BoardLiquid.NONE, null, BoardRoad.Kind.NONE, BoardFireSmoke.NONE, biome));
            var tile = scene.tile(BoardScenes.CENTER);
            var floor = floors(new BoardSurface(scene, tile), tile, true);
            assertEquals(biome != BoardScene.Biome.NONE, floor.isEmpty(), biome.name());
        }
    }

    @Test
    void distantGroundRoadsAndOtherFamiliesKeepTheirFlatTop() {
        var lunar = BoardScenes.scene(c -> BoardScenes.tile(c, BoardScene.Surface.LUNAR, 0, -1, 0));
        var rock = BoardScenes.scene(c -> BoardScenes.tile(c, BoardScene.Surface.ROCK, 0, -1, 0));
        var road = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.DIRT, 9, 0, BoardScene.Surface.LUNAR));
        var tile = lunar.tile(BoardScenes.CENTER);
        assertFalse(floors(new BoardSurface(lunar, tile), tile, true).isEmpty());
        for (var surface : List.of(new BoardSurface(lunar, tile, TerrainLod.FAR),
              BoardSurface.columns(lunar, tile, TerrainLod.FULL),
              new BoardSurface(rock, rock.tile(BoardScenes.CENTER)),
              new BoardSurface(road, road.tile(BoardScenes.CENTER)))) {
            assertTrue(surface.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.TOP)
                  .allMatch(f -> f.a().z == 0 && f.b().z == 0 && f.c().z == 0));
        }
    }
}
