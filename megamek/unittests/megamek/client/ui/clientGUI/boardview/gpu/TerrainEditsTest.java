/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;

class TerrainEditsTest {
    private static final Coords CENTER = new Coords(11, 11);

    private static BoardScene board(int size) {
        var flat = BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.GRASS);
        var tiles = new ArrayList<BoardScene.Tile>(size * size);
        for (int x = 0; x < size; x++) {
            for (int y = 0; y < size; y++) {
                tiles.add(new BoardScene.Tile(new Coords(x, y), flat, List.of(), BoardScene.Cover.NONE, false, false,
                      List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        return new BoardScene(0, size, size, tiles, List.of(), List.of(), -1, "", List.of());
    }

    private static BoardScene replace(BoardScene scene, BoardScene.Tile... changed) {
        var tiles = new ArrayList<>(scene.tiles());
        for (var tile : changed) { tiles.set(tile.coords().getX() * scene.height() + tile.coords().getY(), tile); }
        return scene.withTiles(tiles);
    }

    private static BoardScene.Tile raised(Coords at) {
        return BoardScenes.tile(at, BoardScene.Surface.GRASS, 1, -1, 0);
    }

    private static BoardScene.Tile feature(Coords at, String asset, BoardScene.FeatureKind kind) {
        var feature = new BoardScene.Feature(asset, 0, 0, 0, 1, 1, 0, kind);
        return BoardScenes.newTile(at, 0, -1, false, 0, BoardScene.Surface.GRASS,
              List.of(feature), List.of(), BoardLiquid.NONE);
    }

    private static TerrainSettings outline(BoardRelief.StepOutline outline) {
        var settings = TerrainSettings.capture();
        return new TerrainSettings(settings.geometry(), new BoardRelief.Tuning(true, true, outline),
              settings.revision(), settings.terrainRevision(), settings.switches());
    }

    @Test
    void oneRaiseOnLargeBoardIncludesNearbyTreesAndSkipsRemoteFeatures() {
        var at = new Coords(123, 123);
        var before = replace(board(255),
              feature(at.translated(0), "vegetation/pine", BoardScene.FeatureKind.TREE),
              feature(new Coords(64, 48), "buildings/misc/heavy_industrial_a", BoardScene.FeatureKind.INDUSTRIAL),
              feature(new Coords(140, 130), "scenery/rail/locomotive", BoardScene.FeatureKind.PROP),
              BoardScenes.tile(new Coords(200, 18), BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.GRASS),
              BoardScenes.tile(new Coords(219, 9), BoardScene.Surface.GRASS, 0, 1, 0));
        var after = replace(before, raised(at));
        var expected = Set.of(new Coords(15, 15));
        outline(BoardRelief.StepOutline.HEX).run(() -> {
            assertEquals(expected, TerrainEdits.changedChunks(before, after, -1, -1));
            assertEquals(expected, TerrainEdits.changedChunks(after, before, -1, -1));
            assertEquals(Set.of(), TerrainEdits.changedChunks(before, before, -1, -1));
            assertEquals(Set.of(), TerrainEdits.changedChunks(after, replace(after, raised(at)), -1, -1));
        });
    }

    @Test
    void twoRingEditTouchesAllFourChunksAtTheirJunction() {
        var before = board(24);
        var at = new Coords(7, 7);
        var after = replace(before, raised(at));
        outline(BoardRelief.StepOutline.CORNERS).run(() -> {
            var tiles = new HashSet<Coords>();
            var ground = new HashSet<Coords>();
            TerrainEdits.dependents(before, after, at, true, tiles, ground);
            assertEquals(new HashSet<>(at.allAtDistanceOrLess(2)), tiles);
            assertEquals(tiles, ground);
            assertEquals(Set.of(new Coords(0, 0), new Coords(0, 1), new Coords(1, 0), new Coords(1, 1)),
                  TerrainEdits.changedChunks(before, after, -1, -1));
        });
    }

    @Test
    void floorChangeRebuildsOnlyPerimeterChunksIncludingPartialChunks() {
        var scene = board(26);
        var expected = new HashSet<Coords>();
        for (int i = 0; i < 4; i++) {
            expected.add(new Coords(0, i));
            expected.add(new Coords(3, i));
            expected.add(new Coords(i, 0));
            expected.add(new Coords(i, 3));
        }
        assertEquals(expected, TerrainEdits.changedChunks(scene, scene, -1, -2));
        assertNull(TerrainEdits.changedChunks(scene, board(25), -1, -1));
    }

    @Test
    void smoothSlopesReachFurtherAndIndustrialLayoutsIncludeTheirOwnDependencyArea() {
        var before = board(24);
        var after = replace(before, raised(CENTER));
        outline(BoardRelief.StepOutline.SMOOTH).run(() -> {
            assertEquals(BoardSurface.SHORE_RINGS, TerrainEdits.editReach(before, after, CENTER));
            assertTrue(TerrainEdits.changedChunks(before, after, -1, -1).contains(new Coords(0, 1)));
        });
        var plant = replace(before, feature(CENTER.translated(1), "buildings/misc/heavy_industrial_a",
              BoardScene.FeatureKind.INDUSTRIAL));
        var tiles = new HashSet<Coords>();
        var ground = new HashSet<Coords>();
        TerrainEdits.dependents(plant, before, CENTER, false, tiles, ground);
        assertEquals(new HashSet<>(CENTER.allAtDistanceOrLess(BoardIndustrial.REACH)), tiles);
        assertTrue(ground.isEmpty());
    }

    @Test
    void gameKeepsRemoteCityBlocksAndInvalidatesOnlyTheRimForALowerFloor() {
        var avenue = BoardScenes.tile(new Coords(3, 4), BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.CONCRETE);
        var next = CENTER.translated(2);
        var street = BoardScenes.tile(CENTER.translated(4), BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.CONCRETE);
        var flat = replace(board(24), avenue, street,
              feature(next, "buildings/standard/building-medium", BoardScene.FeatureKind.BUILDING));
        var before = replace(flat, feature(CENTER, "buildings/standard/building-medium", BoardScene.FeatureKind.BUILDING));
        var after = replace(before, flat.tile(CENTER).since(before.tile(CENTER))).withGround(before.ground());
        var changed = TerrainEdits.gameTiles(before, after, -1, -1);
        assertEquals(Set.of(CENTER, next), changed);
        var crater = replace(before, raised(CENTER));
        assertTrue(TerrainEdits.gameTiles(before, crater, -1, -1).contains(street.coords()));
        assertTrue(TerrainEdits.gameTiles(after, after, -1, -1).isEmpty());
        var lower = TerrainEdits.gameTiles(before, after, -1, -3);
        assertTrue(lower.removeAll(changed));
        assertEquals(4 * (24 - 1), lower.size());
        assertTrue(lower.stream().allMatch(at -> TerrainEdits.boundary(after, at)));
        assertNull(TerrainEdits.gameTiles(before, board(23), -1, -1));
    }

    @Test
    void gameplayOutletChangeReachesTheRemoteCurrent() {
        var mouth = new Coords(0, 3);
        var upstream = new Coords(22, 3);
        var before = replace(board(24), BoardScenes.tile(mouth, BoardScene.Surface.GRASS, 0, 1, 0),
              BoardScenes.tile(upstream, BoardScene.Surface.GRASS, 0, 1, 0));
        var after = replace(before, raised(mouth.translated(2)));
        var affected = TerrainEdits.gameTiles(before, after, -1, -1);
        assertTrue(affected.contains(upstream));
        assertTrue(affected.contains(mouth));
    }

    @Test
    void shoreUsesExactReachAndLocalPlannerDefersComplexEdits() {
        var dry = board(24);
        var wet = replace(dry, BoardScenes.tile(CENTER, BoardScene.Surface.GRASS, 0, 1, 0));
        var deeper = replace(wet, BoardScenes.tile(CENTER, BoardScene.Surface.GRASS, 0, 2, 0));
        var nearby = replace(wet, raised(CENTER.translated(0)));
        outline(BoardRelief.StepOutline.HEX).run(() -> {
            assertEquals(BoardSurface.SHORE_RINGS, TerrainEdits.editReach(dry, wet, CENTER));
            assertEquals(3, TerrainEdits.editReach(wet, deeper, CENTER));
            assertEquals(3, TerrainEdits.editReach(wet, nearby, CENTER.translated(0)));
            assertNull(TerrainEdits.changedChunks(wet, nearby, -1, -1));
            // Flow can change upstream when a dry outlet changes two rings away.
            var outlet = CENTER.translated(0).translated(0);
            assertNull(TerrainEdits.changedChunks(wet, replace(wet, raised(outlet)), -1, -1));
            var distant = replace(wet, raised(new Coords(19, 19)));
            assertEquals(Set.of(new Coords(2, 2)), TerrainEdits.changedChunks(wet, distant, -1, -1));
            assertNull(TerrainEdits.changedChunks(wet, dry, -1, -1));
            var road = replace(dry, BoardScenes.tile(CENTER, BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.GRASS));
            assertNull(TerrainEdits.changedChunks(road, replace(road, raised(CENTER.translated(0))), -1, -1));
        });
    }
}
