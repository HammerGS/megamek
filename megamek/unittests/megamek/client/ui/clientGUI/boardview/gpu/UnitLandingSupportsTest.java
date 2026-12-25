/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class UnitLandingSupportsTest {
    private final Coords center = new Coords(1, 1);

    @Test
    void indexedSupportPrefersExactHitsAndRecoversRoundingGapsAcrossCells() {
        // A high slab ends just before the x=4 cell boundary. Only the low slab reaches x=4 exactly.
        float gap = .0005f * BoardGeometry.hexScale();
        var high = new BoardSurface.Face(new Vector3(0, 0, 9), new Vector3(4 - gap, 0, 9),
              new Vector3(4 - gap, 4, 9), BoardSurface.Finish.TOP);
        var low = new BoardSurface.Face(new Vector3(4, 0, 2), new Vector3(8, 0, 2),
              new Vector3(4, 1, 2), BoardSurface.Finish.TOP);
        var triangles = new ArrayList<BoardSurface.Face>();
        triangles.add(high);
        triangles.add(low);
        for (int i = 0; i < 8; i++) {
            triangles.add(new BoardSurface.Face(new Vector3(i, 0, 12), new Vector3(i + 1, 0, 12),
                  new Vector3(i, 4, 12), BoardSurface.Finish.DRESSING));
        }
        var indexed = BoardTacticalGeometry.Faces.copyOf(triangles);
        assertTrue(indexed instanceof BoardTacticalGeometry.Faces);
        assertEquals(2, BoardSurface.sampleHeight(indexed, 4, .25f, -1));
        assertEquals(9, BoardSurface.sampleHeight(indexed, 4, 2, -1));
        assertEquals(9, BoardSurface.sampleHeight(indexed, -gap, 0, -1));
        assertEquals(-1, BoardSurface.sampleHeight(indexed, 8, 2, -1));
        assertTrue(Float.isNaN(BoardSurface.sampleHeight(indexed, 1, 2, 4, 2)), "A restricted range must stay restricted");
    }

    @Test
    void contactsUseSolidSurfacesAndRejectLiquidOrMissingGround() {
        Vector3 point = BoardGeometry.center(center, 0);
        assertEquals(-2 * BoardGeometry.LEVEL, UnitLandingSupports.ground(scene(-2, -1, false), point.x, point.y));
        assertTrue(Float.isNaN(UnitLandingSupports.ground(scene(0, 2, false), point.x, point.y)));
        assertEquals(BoardGeometry.LEVEL, UnitLandingSupports.ground(scene(1, 2, true), point.x, point.y));
        var scene = scene(0, -1, false);
        assertTrue(Float.isNaN(UnitLandingSupports.ground(scene, -1000, 1000)));
        assertTrue(Float.isNaN(UnitLandingSupports.ground(scene, Float.NaN, 0)));
        assertTrue(Float.isNaN(UnitLandingSupports.ground(scene, Float.MAX_VALUE, 0)));
    }

    @Test
    void flatIconsRestOnTheVisibleWaterOrIceWithoutCreatingLandingSupport() {
        Vector3 point = BoardGeometry.center(center, 0);
        var water = scene(1, 2, false);
        var ice = scene(1, 2, true);
        var cache = new BoardSurface.Cache();
        assertEquals(BoardGeometry.waterZ(water.tile(center)), UnitLandingSupports.surface(water, point.x, point.y, cache));
        assertTrue(Float.isNaN(UnitLandingSupports.ground(water, point.x, point.y, cache)));
        assertEquals(BoardGeometry.LEVEL, UnitLandingSupports.surface(ice, point.x, point.y, cache));
        assertTrue(Float.isNaN(UnitLandingSupports.surface(ice, -1000, 1000, cache)));
    }

    @Test
    void padsFollowTheExistingRoadRampInsteadOfTheFlatHexLevelOrAFeatureRoof() {
        var neighbor = center.translated(2);
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                var coords = new Coords(x, y);
                int exits = coords.equals(center) ? 1 << 2 : coords.equals(neighbor) ? 1 << 5 : 0;
                // Road exits make a road only with a kind of road (BoardRoad.rendered); a road's clearance reads the
                // building's actual model (BoardObstacles).
                tiles.add(BoardScenes.newTile(coords, coords.equals(center) ? 2 : 0, -1, false, exits,
                      BoardScene.Surface.GRASS, List.of(new BoardScene.Feature(GpuBuildingTest.ASSET, 0, 0, 0,
                      1, 4, 0, BoardScene.FeatureKind.BUILDING)), List.of(), BoardLiquid.NONE, null,
                      exits == 0 ? BoardRoad.Kind.NONE : BoardRoad.Kind.PAVED));
            }
        }
        var scene = new BoardScene(0, 3, 3, tiles, List.of(), List.of(), -1, "", List.of());
        var point = BoardGeometry.center(center, 0).lerp(BoardGeometry.center(neighbor, 0), .5f);
        assertEquals(BoardGeometry.LEVEL, UnitLandingSupports.ground(scene, point.x, point.y), .002f);
    }

    private BoardScene scene(int level, int waterDepth, boolean frozen) {
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                tiles.add(BoardScenes.newTile(new Coords(x, y), level, waterDepth, frozen, 0, BoardScene.Surface.GRASS, List.of(), List.of()));
            }
        }
        return new BoardScene(0, 3, 3, tiles, List.of(), List.of(), -1, "", List.of());
    }
}
