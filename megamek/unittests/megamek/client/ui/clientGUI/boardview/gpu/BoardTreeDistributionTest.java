/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;

import megamek.common.Configuration;
import megamek.common.Hex;
import megamek.common.board.BoardTreeDistribution;
import megamek.common.board.Coords;
import megamek.common.board.TilesetScenery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BoardTreeDistributionTest {
    static final List<String> BASIC_TREES = List.of("vegetation/tree", "vegetation/tree-broad", "vegetation/tree-slender",
          "vegetation/tree-forked", "vegetation/tree-layered", "vegetation/birch", "vegetation/birch-tall",
          "vegetation/birch-spreading", "vegetation/birch-young", "vegetation/birch-mature", "vegetation/birch-forked",
          "vegetation/willow", "vegetation/willow-broad", "vegetation/willow-arching",
          "vegetation/pine", "vegetation/pine-tall", "vegetation/pine-broad", "vegetation/pine-slender", "vegetation/pine-layered");
    /** The grown trees, each with its winter form, and the dead tree, palms and saguaros. */
    static final List<String> IMPORTED_TREES = java.util.stream.Stream.concat(
          BASIC_TREES.stream().flatMap(name -> java.util.stream.Stream.of(name, name + "-snow")),
          java.util.stream.Stream.of("vegetation/tree-dead", "vegetation/tree-dead-snow", "vegetation/palm", "vegetation/palm-bent",
                "vegetation/palm-compact", "vegetation/palm-arching",
                "vegetation/cactus", "vegetation/cactus-flowers", "vegetation/cactus-old", "vegetation/cactus-young",
                "vegetation/cactus-organ")).toList();

    static List<BoardScene.Feature> capture(Hex hex, Coords coords, boolean natural) {
        return BoardFeatures.capture(hex, coords, Map.of(), c -> null, TilesetScenery.Scenery.EMPTY, natural)
              .stream().filter(f -> f.kind() == BoardScene.FeatureKind.TREE).toList();
    }

    @Test
    void standsFavorNearbyFamiliesWithoutLosingCatalogVarietyOrTreeCounts() {
        int[] related = new int[2];
        var selected = new HashSet<String>();
        int[] pairs = new int[2];
        for (int x = 0; x < 24; x++) {
            for (int y = 0; y < 24; y++) {
                var coords = new Coords(x, y);
                int density = 1 + (x + y) % 3;
                for (int mode = 0; mode < 2; mode++) {
                    var hex = new Hex(0, "woods:" + density + ";foliage_elev:2", "", coords);
                    var trees = capture(hex, coords, mode == 1);
                    assertTrue(!trees.isEmpty() && trees.size() <= BoardTreeCoverage.canopyLimit(density));
                    assertEquals(trees, capture(hex, coords, mode == 1), "Capture order cannot reroll a stand");
                    if (mode == 1) { trees.forEach(t -> selected.add(t.asset())); }
                    for (int i = 1; i < trees.size(); i++) {
                        if (family(trees.getFirst().asset()).equals(family(trees.get(i).asset()))) { related[mode]++; }
                        pairs[mode]++;
                    }
                }
            }
        }
        assertEquals(BASIC_TREES.stream().filter(tree -> !tree.startsWith("vegetation/willow"))
                    .collect(java.util.stream.Collectors.toSet()), selected,
              "The three cover densities together retain every temperate crown form");
        assertTrue(related[1] / (float) pairs[1] > related[0] / (float) pairs[0] + .20f,
              "Nearby trees must form stands, not merely a different random mix: " + related[0] + " / " + related[1]);
    }

    @Test
    void standSelectionIsContinuousAcrossEveryHexEdge() {
        var random = new Random(842);
        for (int x = -4; x < 4; x++) {
            for (int direction = 0; direction < 6; direction++) {
                var a = new Coords(x, 5);
                var b = a.translated(direction);
                var delta = BoardGeometry.center(b, 0).sub(BoardGeometry.center(a, 0)).scl(.5f);
                long individual = random.nextLong();
                assertEquals(BoardTreeDistribution.species(BASIC_TREES, a, delta.x, delta.y, individual),
                      BoardTreeDistribution.species(BASIC_TREES, b, -delta.x, -delta.y, individual),
                      "The same point must not change species at a hex seam");
            }
        }
    }

    @Test
    void groupingKeepsCoverHeightsFootprintsAndClearGround() {
        var coords = new Coords(7, 4);
        for (int density = 1; density <= 3; density++) {
            var hex = new Hex(0, "woods:" + density + ";foliage_elev:2", "", coords);
            var trees = capture(hex, coords, true);
            assertTrue(!trees.isEmpty() && trees.size() <= BoardTreeCoverage.canopyLimit(density));
            BoardFeaturesTest.assertWoodsHeights(trees, 2, density);
            assertTrue(trees.stream().allMatch(t -> Math.hypot(t.x(), t.y()) <= 31.001), "Trunks stay inside the planting disc");
        }
        var clear = new Hex(0, "", "", coords);
        assertTrue(capture(clear, coords, true).isEmpty());
    }

    @Test
    void lightForestCrownsLeaveRoomWithinTheirHex() {
        File root = new File(Configuration.dataDir(), "models/board");
        var models = new java.util.HashMap<String, ModelData>();
        for (String theme : List.of("", "volcanic", "swamp")) {
            for (int x = 0; x < 8; x++) {
                var coords = new Coords(x, 3);
                for (var tree : capture(new Hex(0, "woods:1;foliage_elev:3", theme, coords), coords, true)) {
                    if (tree.asset().startsWith("vegetation/pine") || tree.asset().startsWith("vegetation/tree-dead")) { continue; }
                    var model = models.computeIfAbsent(tree.asset(), name ->
                          RigidGlb.loadLods(RigidGlb.source(root, name), root.toPath()).getFirst());
                    float left = Float.POSITIVE_INFINITY, right = Float.NEGATIVE_INFINITY;
                    float front = Float.POSITIVE_INFINITY, back = Float.NEGATIVE_INFINITY;
                    double angle = Math.toRadians(tree.rotation());
                    for (var mesh : model.meshes) {
                        for (int i = 0; i < mesh.vertices.length; i += RigidGlb.STRIDE) {
                            float px = (float) (mesh.vertices[i] * Math.cos(angle) - mesh.vertices[i + 1] * Math.sin(angle));
                            float py = (float) (mesh.vertices[i] * Math.sin(angle) + mesh.vertices[i + 1] * Math.cos(angle));
                            left = Math.min(left, px); right = Math.max(right, px);
                            front = Math.min(front, py); back = Math.max(back, py);
                        }
                    }
                    assertTrue(Math.max(right - left, back - front) * tree.scale() < BoardGeometry.TILE_WIDTH * .62f,
                          "A light-woods tree must not occupy a whole hex: " + tree.asset());
                }
            }
        }
    }

    @Test
    void ordinaryWoodsDoNotReserveShorterTrees() {
        var coords = new Coords(7, 4);
        for (String theme : List.of("", "volcanic", "desert", "snow", "lunar")) {
            for (int density = 1; density <= 3; density++) {
                for (boolean natural : new boolean[] { false, true }) {
                    for (String marker : List.of("", ";fluff:12")) {
                        var trees = capture(new Hex(0, "woods:" + density + ";foliage_elev:2" + marker, theme, coords),
                              coords, natural);
                        assertTrue(trees.stream().allMatch(tree -> tree.height() >= 2),
                              "Ordinary woods and orchards have no reserved small trees: " + theme);
                    }
                }
            }
        }
        for (String theme : List.of("fungus", "mars")) {
            var colony = capture(new Hex(0, "woods:3;foliage_elev:2", theme, coords), coords, true);
            assertTrue(colony.stream().anyMatch(tree -> tree.height() < 2), "Rigid colonies retain compact bodies: " + theme);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "desert", "tropical", "snow", "lunar", "mars", "fungus" })
    void distributionAppliesToEveryBiomeIncludingOrchardsAndLowCover(String theme) {
        var coords = new Coords(7, 4);
        for (int height : new int[] { 1, 2 }) {
            for (String marker : List.of("", ";fluff:12")) {
                var hex = new Hex(0, "woods:1;foliage_elev:" + height + marker + ";road:1:9", theme, coords);
                var natural = capture(hex, coords, true);
                var original = capture(hex, coords, false);
                assertTrue(!natural.isEmpty() && !original.isEmpty(), "Both distributions represent the existing cover");
                assertNotEquals(original, natural, "No vegetation is exempt from the distribution flag");
                assertEquals(natural, capture(hex, coords, true));
                var road = BoardRoad.clearance(coords, hex, c -> null);
                assertTrue(natural.stream().allMatch(f -> road.distance(f.x(), f.y()) >= BoardRoad.SHOULDER + 2));
            }
        }
    }

    @Test
    void singleFamilyPalettesAlsoFormStands() {
        List<String> forms = List.of("vegetation/orchard-round", "vegetation/orchard-spreading", "vegetation/orchard-upright", "vegetation/orchard-vase");
        var coords = new Coords(5, 3);
        var random = new Random(730);
        var counts = new java.util.HashMap<String, Integer>();
        for (int i = 0; i < 1000; i++) {
            counts.merge(BoardTreeDistribution.species(forms, coords, 0, 0, random.nextLong()), 1, Integer::sum);
        }
        assertEquals(4, counts.size(), "Keep occasional other forms");
        assertTrue(counts.values().stream().mapToInt(Integer::intValue).max().orElseThrow() > 700,
              "A single-family palette must still favor a local form");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void doubledCatalogHasDistinctTrunksBoundedLodsAndSharedLeafTextures(boolean snow) {
        File root = new File(Configuration.dataDir(), "models/board");
        var trunks = new HashSet<List<Float>>();
        var pigments = new HashSet<Integer>();
        for (String tree : BASIC_TREES) {
            String name = tree + (snow ? "-snow" : "");
            var levels = RigidGlb.loadLods(RigidGlb.source(root, name), root.toPath());
            assertEquals(4, levels.size(), name);
            var materials = new java.util.HashMap<String, String>();
            BoardFoliageTest.partMaterials(levels.getFirst().nodes, materials);
            var trunk = new ArrayList<Float>();
            var mesh = levels.getFirst().meshes.getFirst();
            for (var part : mesh.parts) {
                if (materials.get(part.id).startsWith("bark")) {
                    for (short index : part.indices) {
                        int v = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                        trunk.add(mesh.vertices[v]); trunk.add(mesh.vertices[v + 1]); trunk.add(mesh.vertices[v + 2]);
                    }
                } else {
                    int v = Short.toUnsignedInt(part.indices[0]) * RigidGlb.STRIDE;
                    pigments.add(Math.round(mesh.vertices[v + 6] / mesh.vertices[v + 7] * 1000));
                }
            }
            trunks.add(trunk);
            for (int lod = 0; lod < 4; lod++) {
                var model = levels.get(lod);
                int triangles = 0;
                float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
                for (var m : model.meshes) {
                    for (var part : m.parts) { triangles += part.indices.length / 3; }
                    for (int v = 0; v < m.vertices.length; v += RigidGlb.STRIDE) {
                        low = Math.min(low, m.vertices[v + 2]); high = Math.max(high, m.vertices[v + 2]);
                    }
                }
                var budgets = tree.startsWith("vegetation/pine") ? List.of(1600, 410, 96, 12)
                      : List.of(32000, 10000, 2600, 12);
                assertTrue(triangles > 0 && triangles <= budgets.get(lod), name);
                // The impostor's quad lies flat about the crown's middle until the game turns it toward the camera.
                if (lod < 3) {
                    assertEquals(0, low, .001f, name);
                    assertEquals(30, high, .001f, name);
                }
                for (var material : model.materials) {
                    if (!material.id.endsWith("-cutout")) { continue; }
                    assertEquals(tree.startsWith("vegetation/pine") ? .5f : .3f,
                          ((RigidGlb.Data) model).alphaTests.get(material.id), .0001f);
                    var texture = ((RigidGlb.Data) model).images.get(material.textures.getFirst().fileName);
                    // Willows wear their own cutout in summer and the broadleaf snow in winter.
                    String cutout = tree.startsWith("vegetation/pine") ? "conifer"
                          : tree.startsWith("vegetation/willow") && !snow ? "willow" : "broadleaf";
                    assertTrue(texture.file().endsWith(cutout + (snow ? "-snow" : "") + "-cutout_albedo.png"),
                          "Variants borrow the shared textures");
                }
            }
        }
        assertEquals(BASIC_TREES.size(), trunks.size(), "Different trunks and branching, not recolored or resized crown copies");
        assertTrue(snow || pigments.size() >= 8, "Summer variants have distinct subtle leaf pigments");
    }

    private static String family(String asset) {
        return asset.split("-")[0];
    }
}
