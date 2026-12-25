/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;

class BoardPlantingTest {
    private static final Coords AT = new Coords(4, 4);

    static BoardPlants roots(BoardPlanting planting, Coords at) {
        return planting.roots(List.of(planting.scene.tile(at)), null, TerrainSettings.capture(), () -> { }).get(at);
    }

    @Test
    void persistentMeshesNeedOriginalSupportsOnlyForPlantsAndTheirRoots() {
        var coral = new BoardScene.Feature("mars/finger-crown", 0, 0, 0, 1, 2, 0, BoardScene.FeatureKind.TREE);
        var shrub = new BoardScene.Feature("scatter-plant", 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.SCATTER);
        var bush = new Coords(6, 5);
        var fungus = new Coords(6, 6);
        var mushroom = new BoardScene.Feature(BoardFungus.SCATTER.getFirst(), 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.SCATTER);
        var board = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Biome.NONE, 0));
        board = BoardScenes.replace(board, board.tile(AT).withFeatures(List.of(coral)));
        board = BoardScenes.replace(board, board.tile(bush).withFeatures(List.of(shrub)));
        board = BoardScenes.replace(board, board.tile(fungus).withFeatures(List.of(mushroom)));
        int x = 3;
        for (var asset : List.of("scatter-rock", "scatter-slab", "scatter-dry-grass")) {
            var tile = board.tile(x++, 6);
            var scatter = new BoardScene.Feature(asset, 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.SCATTER);
            board = BoardScenes.replace(board, tile.withFeatures(List.of(scatter)));
        }
        var state = new GpuBoardState();
        var settings = TerrainSettings.capture();
        state.update(board, settings);
        var crater = BoardScenes.tile(new Coords(1, 1), BoardScene.Biome.NONE, -1);
        var changed = state.update(BoardScenes.replace(board, crater), settings);
        assertTrue(state.planting().retainsField(new Coords(6, 4)));
        // The retained neighbour needs no mesh, but the coral still needs its original ground.
        var prepared = PreparedTerrain.preparePersistent(changed, 3, 3, 7, 7, BoardGeometry.floor(changed),
              TerrainLod.MEDIUM, Map.of(), settings, Map.of(), () -> { }, new TerrainLoadProgress(),
              new GpuRoads.Masks(), state.planting(), Set.of(AT.translated(0)), ignored -> changed);
        var expected = AT.allAdjacent();
        expected.add(AT);
        expected.add(bush);
        expected.add(fungus);
        assertEquals(Set.copyOf(expected), prepared.plantSupports().keySet());
        prepared.plantSupports().values().forEach(surface -> assertEquals(TerrainLod.FULL, surface.lod()));
    }

    @Test
    void persistentMeshesKeepTheSameReedRootsAcrossDetailAndNeighbourEdits() {
        var board = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Biome.MARSH, 0));
        var state = new GpuBoardState();
        var settings = TerrainSettings.capture();
        state.update(board, settings);
        var expected = roots(state.planting(), AT);
        assertNotNull(expected);
        var lowered = BoardScenes.tile(AT.translated(0), BoardScene.Biome.NONE, -2);
        for (var current : List.of(board, BoardScenes.replace(board, lowered))) {
            var scene = state.update(current, settings);
            for (var lod : List.of(TerrainLod.MEDIUM, TerrainLod.FULL, TerrainLod.DISTANT)) {
                var retained = AT.translated(3);
                var prepared = PreparedTerrain.preparePersistent(scene, 4, 4, 5, 6, BoardGeometry.floor(scene), lod,
                      Map.of(), settings, Map.of(), () -> { }, new TerrainLoadProgress(), new GpuRoads.Masks(),
                      state.planting(), Set.of(retained), ignored -> scene);
                assertEquals(Map.of(AT, expected), prepared.plants(), "Keep all density tiers only for rebuilt tiles");
                assertFalse(prepared.surfaces().containsKey(retained));
            }
        }
    }

    @Test
    void collapseAndDetailChangesKeepTheOriginalRootsIncludingUnvisitedHexes() {
        // A marsh: its reeds are planted; every blade of grass places itself on the ground map (GpuGroundMap).
        var board = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Biome.MARSH, 0));
        var tree = new BoardScene.Feature("tree-oak", 3, 4, 30, 1, 2, 0, BoardScene.FeatureKind.TREE);
        board = BoardScenes.replace(board, board.tile(AT).withFeatures(List.of(tree)));
        var planting = new BoardPlanting(board);
        var original = roots(planting, AT);
        assertNotNull(original);
        assertTrue(original.reeds().size > 0);
        var cleared = BoardScenes.replace(board, board.tile(AT).withStanding(List.of()));
        planting.remove(cleared);
        assertEquals(original, roots(planting, AT), "A collapse leaves the original roots");
        assertFalse(planting.allows(AT, tree));
        planting.remove(board);
        assertFalse(planting.allows(AT, tree), "Destroyed plants cannot be restored by a later capture");
        assertEquals(original, roots(planting, AT));
        var unvisited = AT.translated(0);
        var later = new BoardPlanting(board);
        later.remove(cleared);
        assertEquals(roots(planting, unvisited), roots(later, unvisited), "Unvisited roots still use the original map");
        // One batch finishes the supports of all its hexes together; each hex's roots are those it gets alone.
        var batch = planting.roots(board.tiles(), null, TerrainSettings.capture(), () -> { });
        assertEquals(original, batch.get(AT), "Shared preparation must preserve the original placement");
    }

    @Test
    void destructionCannotReplantButAnExplicitNewEditorPlantingCan() {
        var board = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Biome.MARSH, 0));
        var tree = new BoardScene.Feature("tree-oak", 3, 4, 30, 1, 2, 0, BoardScene.FeatureKind.TREE);
        board = BoardScenes.replace(board, board.tile(AT).withFeatures(List.of(tree)));
        var planting = new BoardPlanting(board);
        var original = roots(planting, AT);
        assertNotNull(original);
        planting.remove(BoardScenes.replace(board, board.tile(AT).withoutGroundCover(false)));
        assertNull(roots(planting, AT));
        assertTrue(planting.allows(AT, tree), "Scorched grass must not remove surviving game trees");
        planting.remove(board);
        assertNull(roots(planting, AT));
        assertNotNull(roots(new BoardPlanting(board), AT));
    }

    @Test
    void scorchClearsEveryScatterKindWithoutRemovingGameTreesOrChangingGround() {
        var board = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Biome.NONE, 0));
        var tree = new BoardScene.Feature("tree-oak", 3, 4, 30, 1, 2, 0, BoardScene.FeatureKind.TREE);
        var scattered = new java.util.ArrayList<BoardScene.Feature>();
        for (String asset : List.of("scatter-rock", "scatter-slab", "scatter-dry-grass", "scatter-plant",
              BoardFungus.SCATTER.getFirst())) {
            scattered.add(new BoardScene.Feature(asset, 2, 3, 0, 1, 1, 0, BoardScene.FeatureKind.SCATTER));
        }
        var features = new java.util.ArrayList<>(scattered);
        features.add(tree);
        board = BoardScenes.replace(board, board.tile(AT).withFeatures(features));
        var planting = new BoardPlanting(board);
        var burned = board.tile(AT).withoutGroundCover(false);
        assertEquals(List.of(tree), burned.features());
        assertTrue(BoardGround.sameInputs(board.tile(AT), burned));
        var alreadyBurned = new BoardPlanting(BoardScenes.replace(board, burned));
        assertTrue(alreadyBurned.cleared(AT), "Loading an already scorched map must not recreate field stones");
        assertNull(roots(alreadyBurned, AT));
        planting.remove(BoardScenes.replace(board, burned));
        planting.remove(board);
        assertNull(roots(planting, AT));
        assertTrue(planting.allows(AT, tree));
        for (var scatter : scattered) { assertFalse(planting.allows(AT, scatter)); }
    }
}
