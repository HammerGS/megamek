/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

/** No ground cover grows through paint: every planter of {@link BoardPlants} honours {@link BoardDecals.Opacity}. */
class BoardPaintCoverTest {
    private static final Coords AT = new Coords(4, 4);

    private static BoardTacticalGeometry.Surface support(BoardScene scene) {
        return BoardTacticalGeometry.Surface.of(new BoardSurface(scene, scene.tile(AT)), scene, BoardGeometry.floor(scene));
    }

    /** An opaque car park stretched over the whole hex and a little beyond. */
    private static final BoardDecoration COVER = new BoardDecoration("lot", "decal", "decal/car-park/straight-12", null, 0, 0, 0,
          false, 1, BoardDecoration.Placement.ground(), 0, false).withStretch(new BoardDecoration.Stretch(1.6, 10, 1));

    @Test
    void reedsLoseTheirRootsUnderOpaquePaint() {
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardScene.Biome.MARSH, 0));
        var biome = scene.tile(AT);
        var ground = support(scene);
        assertTrue(BoardPlants.plant(scene, biome, ground, List.of()).reeds().size > 0, "The marsh grows reeds");
        assertTrue(BoardPlants.plant(scene, biome, ground, List.of(new BoardDecals.Stamp(AT, COVER))).reeds().isEmpty());
    }

    @Test
    void neighbouringPaintKeepsStonesAndBushesOffTheLotAcrossDetailLevels() {
        var plain = BoardScenes.scene(c -> BoardScenes.tile(c, BoardScene.Surface.GRASS, 0, -1, 0));
        var bush = new BoardScene.Feature("scatter-plant", 18, 0, 0, 1, .2f, 0, BoardScene.FeatureKind.SCATTER);
        var rock = new BoardScene.Feature("scatter-rock", -18, 0, 0, 1, .2f, 0, BoardScene.FeatureKind.SCATTER);
        var field = BoardScenes.replace(plain, plain.tile(AT).withFeatures(List.of(bush, rock)));
        var tile = field.tile(AT);
        var bare = new BoardSurface(field, tile);
        assertNotNull(GpuScatter.bush(tile, bare, bush));
        assertNotNull(GpuScatter.stone(bare, bare.foundation(), rock));

        var owner = AT.translated(0);
        var lot = new BoardDecoration("lot", "decal", COVER.asset(), null, 0, -1, 35, false, 1,
              BoardDecoration.Placement.ground(), 0, false).withStretch(COVER.stretch());
        var feature = new BoardScene.Feature(lot.asset(), 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.PROP, 0, false, lot);
        var scene = BoardScenes.replace(field, field.tile(owner).withFeatures(List.of(feature)));
        var paint = BoardDecals.index(scene);
        assertTrue(paint.containsKey(AT), "The rotated lot reaches the next hex to the south");
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM, TerrainLod.DISTANT)) {
            var prepared = PreparedTerrain.preparePersistent(scene, 4, 4, 5, 5, BoardGeometry.floor(scene), lod,
                  Map.of(), TerrainSettings.capture(), paint, () -> { }, new TerrainLoadProgress(),
                  new GpuRoads.Masks(), new BoardPlanting(scene), Set.of(), ignored -> scene);
            var ground = prepared.surfaces().get(AT);
            assertNull(GpuScatter.bush(tile, prepared.plantSupports().get(AT), bush));
            assertNull(GpuScatter.stone(ground, ground.foundation(), rock));
        }
    }

    @Test
    void reedsAvoidPlacedObjects() {
        var fountain = new BoardDecoration("fountain", "prop", "scenery/parks/fountain", null, 0, 0, 0, false, 1,
              BoardDecoration.Placement.ground(), 0);
        var feature = new BoardScene.Feature(fountain.asset(), 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.PROP, 0, false, fountain);
        var plain = BoardScenes.scene(c -> BoardScenes.tile(c, BoardScene.Biome.MARSH, 0));
        var placed = BoardScenes.replace(plain, plain.tile(AT).withFeatures(List.of(feature)));
        var obstacles = new BoardObstacles(placed, placed.tile(AT));
        var bare = BoardPlants.plant(plain, plain.tile(AT), support(plain), List.of()).reeds();
        var around = BoardPlants.plant(placed, placed.tile(AT), support(placed), List.of()).reeds();
        var all = new HashSet<List<Float>>();
        for (int i = 0; i < bare.size; i += GpuBiomeVegetation.STRIDE) { all.add(List.of(bare.get(i), bare.get(i + 1))); }
        assertTrue(around.size > 0 && around.size < bare.size, "The fountain clears only some of the marsh");
        for (int i = 0; i < around.size; i += GpuBiomeVegetation.STRIDE) {
            float x = around.get(i), y = around.get(i + 1);
            assertTrue(all.contains(List.of(x, y)), "Remaining reeds stay in place");
            assertFalse(obstacles.obstructs(new Vector3(x, y, around.get(i + 2)), .01f, .01f));
        }
    }
}
