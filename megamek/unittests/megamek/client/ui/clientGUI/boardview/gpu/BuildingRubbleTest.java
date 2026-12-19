/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BuildingInteriors;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.TilesetScenery;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BuildingRubbleTest {
    private static final Coords AT = new Coords(11, 5);

    @BeforeAll
    static void natives() { GdxNativesLoader.load(); }

    private static List<BoardScene.Feature> capture(Hex hex) {
        var structures = TilesetScenery.structureModels(hex);
        return BoardFeatures.capture(hex, AT, structures, ignored -> null,
              TilesetScenery.resolve(hex, structures, false).scenery());
    }

    private static BoardScene.Feature ruin(Hex hex) {
        var rubble = capture(hex).stream().filter(BoardScene.Feature::rubble).toList();
        assertEquals(1, rubble.size(), "The ordinary rounded pile must not remain under the building debris");
        assertTrue(rubble.getFirst().buildingRubble());
        return rubble.getFirst();
    }

    @Test
    void urbanRuins1206RetainsItsLinkUntilCleared() {
        var board = new Board();
        board.load("""
              size 1 2
              hex 0101 0 "bldg_elev:3;bldg_basement_type:1;rubble:2;building:2:8;bldg_cf:25;pavement:1" ""
              hex 0102 0 "building:2:1;bldg_cf:25;bldg_elev:3" ""
              end
              """, null);
        var at = new Coords(0, 0);
        var hex = board.getHex(at);
        var roof = ruin(hex);
        assertEquals(8, roof.connections());
        assertEquals(1, roof.height());
        assertEquals(3, roof.elevation());
        assertTrue(capture(hex).stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.BUILDING && f.ruined()));
        board.collapseBuilding(at);
        var rubble = ruin(hex);
        assertEquals(8, rubble.connections());
        assertEquals(4, rubble.height());
        assertEquals(0, rubble.elevation());
        assertFalse(capture(hex).stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.BUILDING));
        hex.removeTerrain(Terrains.RUBBLE);
        assertFalse(capture(hex).stream().anyMatch(BoardScene.Feature::rubble));
    }

    @Test
    void aPileWithoutBuildingHistoryKeepsItsOwnModel() {
        var hex = new Hex(0, "rubble:2", "");
        assertTrue(capture(hex).stream().anyMatch(f -> f.rubble() && !f.buildingRubble()));
    }

    @Test
    void isolatedBuildingKeepsTheSameInsetRotationAndFootprintAcrossBothCollapses() {
        var hex = new Hex(0, "building:2:0;bldg_elev:5;bldg_cf:30", "");
        var design = new HexAppearance(null, null, null, null, BoardDecoration.Colours.NONE, 13, null, null, null);
        hex.setAppearance(Map.of("building", HexAppearance.withPadding(design, 14), "footprint", HexAppearance.SQUARE));
        var original = capture(hex).stream().filter(f -> f.kind() == BoardScene.FeatureKind.BUILDING)
              .findFirst().orElseThrow();
        hex.setStandingFloors(2);
        var partial = ruin(hex);
        assertEquals(2, partial.elevation());
        assertEquals(3, partial.height());
        assertTrue(capture(hex).stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.BUILDING
              && f.ruined() && f.height() == 2));
        hex.destroyStructure(2);
        var full = ruin(hex);
        assertEquals(0, full.elevation());
        assertEquals(5, full.height());
        for (var rubble : List.of(partial, full)) {
            assertEquals(original.asset(), rubble.asset());
            assertEquals(original.rotation(), rubble.rotation());
            assertEquals(original.footprintScale(), rubble.footprintScale());
            assertTrue(rubble.footprintScale() < 1);
        }
    }

    @Test
    void aBrokenRoofReplacesFixturesAndReusesTheActualLostStorey() {
        var hex = new Hex(0, "building:2:0;bldg_elev:5;bldg_cf:30", "");
        hex.setStandingFloors(2);
        var feature = ruin(hex);
        var layout = BuildingRubble.layout(feature, AT);
        var kit = GpuBuilding.kit(layout.kit(), layout.scale());
        var recipe = GpuBuilding.recipe(kit, false, 2, new int[6], 0, BuildingInteriors.NO, false, null,
              KitDoors.Layout.NONE, feature.ruin());
        var parts = GpuBuilding.placements(kit, recipe, 0);
        assertFalse(parts.isEmpty());
        assertTrue(parts.stream().allMatch(p -> p.level() < 2));
        assertEquals(GpuBuilding.select(kit.roles(), 5, GpuBuilding.seed(AT, feature.asset())).get(2), layout.storey());
        int previous = Integer.MAX_VALUE;
        for (int lod = 0; lod < BuildingRubble.LODS; lod++) {
            var model = layout.model(lod);
            var materials = new HashSet<String>();
            for (var node : model.nodes) {
                for (var part : node.parts) { materials.add(part.materialId); }
            }
            assertTrue(materials.stream().anyMatch(m -> m.startsWith("structures/")),
                  "Lost the original cladding at " + lod + " in " + materials);
            assertFalse(materials.stream().anyMatch(m -> m.contains("glass")));
            assertTrue(materials.stream().filter(m -> m.startsWith("structures/"))
                  .allMatch(m -> model.emissions.get(m) == RigidGlb.Emission.OFF));
            int vertices = 0;
            for (var mesh : model.meshes) {
                for (float v : mesh.vertices) { assertTrue(Float.isFinite(v)); }
                vertices += mesh.vertices.length / RigidGlb.STRIDE;
            }
            assertTrue(vertices > 0 && vertices < previous, "Distant piles must simplify");
            previous = vertices;
        }
    }

    @Test
    void damagedBaysKeepTheRoomsAndShutOffEveryStoreyWithoutChangingTheSharedKit() {
        for (int type = 1; type <= 4; type++) {
            var hex = new Hex(0, "building:" + type + ":0;bldg_elev:5;bldg_cf:40", "");
            if (type % 2 == 0) { hex.setAppearance(Map.of("footprint", HexAppearance.SQUARE)); }
            hex.setStandingFloors(3);
            var feature = capture(hex).stream().filter(f -> f.kind() == BoardScene.FeatureKind.BUILDING)
                  .findFirst().orElseThrow();
            assertEquals(ruin(hex).ruin(), feature.ruin());
            var kit = GpuBuilding.kit(feature.asset(), feature.footprintScale());
            long seed = GpuBuilding.seed(AT, feature.asset());
            var intact = GpuBuilding.recipe(kit, false, 3, new int[6], seed, BuildingInteriors.YES, false, null,
                  KitDoors.Layout.NONE, BoardScene.Ruin.NONE);
            var broken = GpuBuilding.recipe(kit, false, 3, new int[6], seed, BuildingInteriors.YES, false, null,
                  KitDoors.Layout.NONE, feature.ruin());
            assertTrue(intact.doors().isEmpty());
            var geometry = new BoardKitGeometry(kit);
            assertEquals(geometry.volumes(intact, GpuBuilding.placements(kit, intact, 0)),
                  geometry.volumes(broken, GpuBuilding.placements(kit, broken, 0)));
            for (int lod = 0; lod < kit.lods().size(); lod++) {
                var source = kit.lods().get(lod);
                var original = Map.copyOf(source.emissions);
                assertTrue(original.containsValue(RigidGlb.Emission.NIGHT));
                var model = KitDoors.model(kit, lod, GpuBuilding.placements(kit, broken, lod), broken.doors(), "partial");
                assertEquals(3, model.nodes.size);
                var core = BuildingRubble.debris(feature.ruin());
                for (int level = 0; level < 3; level++) {
                    var node = ConnectedKit.node(model, "partial-storey" + level);
                    for (var part : node.parts) {
                        assertEquals(RigidGlb.Emission.OFF, model.emissions.get(part.materialId), part.materialId);
                    }
                    if (level == 1) { continue; }
                    assertEquals(level == 2, Arrays.stream(node.parts).anyMatch(p -> core.equals(p.materialId)),
                          "Break the exposed facade, keep the ground floor intact at LOD " + lod);
                }
                assertEquals(original, source.emissions);
            }
        }
    }

    @Test
    void collapsedFloorsKeepTheConstructionMaterialAtEveryDistance() {
        var materials = List.of("timber", "masonry", "concrete", "concrete");
        for (int type = 1; type <= 4; type++) {
            var hex = new Hex(0, "building:" + type + ":0;bldg_elev:4;bldg_cf:30", "");
            hex.setStandingFloors(1);
            var roof = ruin(hex);
            hex.destroyStructure(type);
            var ground = ruin(hex);
            assertEquals(roof.ruin(), ground.ruin());
            for (var feature : List.of(roof, ground)) {
                var layout = BuildingRubble.layout(feature, AT);
                for (int lod = 0; lod < BuildingRubble.LODS; lod++) {
                    var model = layout.model(lod);
                    var finishes = model.surfaces.keySet();
                    assertTrue(finishes.contains("scenery/rubble-debris-" + materials.get(type - 1)), finishes.toString());
                    assertEquals(type == 1, finishes.contains("scenery/rubble-timber"));
                    assertEquals(type != 1, finishes.contains("scenery/rubble-steel"));
                    assertEquals(type != 1, finishes.contains("scenery/rubble-slab"));
                    for (var node : model.nodes) {
                        for (var part : node.parts) { assertTrue(finishes.contains(part.materialId)); }
                    }
                }
            }
        }
    }

    @Test
    void squareBuildingsAcrossTheSameStreetLeaveDifferentRemains() {
        var hex = new Hex(0, "building:2:0;bldg_elev:4;bldg_cf:30", "");
        hex.setAppearance(Map.of("footprint", HexAppearance.SQUARE));
        hex.destroyStructure(2);
        var feature = ruin(hex);
        var heights = new HashSet<Integer>();
        var directions = new HashSet<Integer>();
        for (int x = 1; x <= 7; x += 2) {
            var at = new Coords(x, 5);
            var layout = BuildingRubble.layout(feature, at);
            assertEquals(layout, BuildingRubble.layout(feature, at));
            var data = layout.model(0);
            float tallest = 0;
            int side = -1;
            for (var part : data.meshes) {
                var v = part.vertices;
                for (int i = 0; i < v.length; i += RigidGlb.STRIDE) {
                    if (v[i + 2] > tallest) {
                        tallest = v[i + 2];
                        side = (int) Math.round(Math.atan2(v[i + 1], v[i]) * 2 / Math.PI);
                    }
                }
            }
            heights.add(Math.round(tallest));
            directions.add(Math.floorMod(side, 4));
        }
        assertTrue(heights.size() >= 3, "The same stump height repeated along the street " + heights);
        assertTrue(directions.size() >= 2, "Every high point faced the same direction");
    }

    @Test
    void everyLinkPatternKeepsTheKitsFloorPolygons() {
        var hex = new Hex(0, "building:2:0;bldg_elev:3;bldg_cf:30", "");
        var asset = TilesetScenery.structureModels(hex).get(Terrains.BUILDING);
        for (var shape : HexAppearance.Footprint.values()) {
            for (int mask = 0; mask < 64; mask++) {
                var plan = GpuBuilding.footprint(TilesetScenery.footprint(asset, shape), 1, mask);
                assertNotNull(plan);
                assertFalse(plan.floors().isEmpty());
                assertTrue(plan.floors().stream().flatMap(List::stream).allMatch(plan.outline()::contains));
            }
        }
    }
}
