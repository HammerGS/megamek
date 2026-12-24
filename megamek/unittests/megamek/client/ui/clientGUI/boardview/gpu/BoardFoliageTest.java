/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.Configuration;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Vector3;

class BoardFoliageTest {
    private static final float PINE_STEM = .55f; // build_trees.py, conifer U along the crease

    @ParameterizedTest
    @ValueSource(strings = { "vegetation/pine", "vegetation/pine-tall", "vegetation/pine-broad", "vegetation/pine-snow", "vegetation/pine-tall-snow", "vegetation/pine-broad-snow",
          "vegetation/pine-slender", "vegetation/pine-layered", "vegetation/pine-slender-snow", "vegetation/pine-layered-snow" })
    void upperPineBranchesStayAttachedToTheirBentTrunk(String name) {
        File root = new File(Configuration.dataDir(), "models/board");
        var near = RigidGlb.loadLods(RigidGlb.source(root, name), root.toPath()).getFirst();
        Map<String, String> materials = new HashMap<>();
        partMaterials(near.nodes, materials);
        var mesh = near.meshes.getFirst();
        float[] v = mesh.vertices;
        List<Integer> bark = new ArrayList<>();
        var roots = new HashSet<Vector3>();
        var forks = new HashMap<Vector3, List<Vector3>>();
        for (var part : mesh.parts) {
            if (materials.get(part.id).startsWith("bark")) {
                for (short index : part.indices) { bark.add(Short.toUnsignedInt(index) * RigidGlb.STRIDE); }
            } else if (materials.get(part.id).endsWith("-cutout")) {
                collectStems(v, part.indices, roots, forks);
            }
        }
        assertFalse(forks.isEmpty(), "Expected forked boughs on " + name);
        forks.forEach((joint, ends) -> {
            var shoots = roots.stream().filter(p -> ends.stream().anyMatch(b -> onStem(p, joint, b))).toList();
            assertEquals(1, shoots.size(), name + " needs one attached shoot at " + joint);
            roots.remove(shoots.getFirst());
        });
        int checked = 0;
        for (Vector3 branch : roots) {
            var section = new BoundingBox().inf();
            for (int i = 0; i < bark.size(); i += 3) {
                for (int edge = 0; edge < 3; edge++) {
                    int a = bark.get(i + edge), b = bark.get(i + (edge + 1) % 3);
                    float rise = v[b + 2] - v[a + 2];
                    if (Math.abs(rise) < .0001f) { continue; }
                    float t = (branch.z - v[a + 2]) / rise;
                    if (t >= 0 && t <= 1) {
                        section.ext(v[a] + t * (v[b] - v[a]), v[a + 1] + t * (v[b + 1] - v[a + 1]), branch.z);
                    }
                }
            }
            assertTrue(section.isValid(), name + " must have a trunk at the branch root");
            assertTrue(section.getCenter(new Vector3()).dst(branch) < 1.25f,
                  name + " branch must follow the trunk at " + branch);
            if (branch.z >= 20 && branch.z <= 26) { checked++; }
        }
        assertTrue(checked > 8, "Check several branches around the upper trunk: " + name);
    }

    @ParameterizedTest
    @CsvSource({ "'', 0, temperate", "'', 2, highland", "rock, 0, rocky", "volcano, 0, volcano",
          "dirt, 0, wetland", "lunar, 0, barren", "Desert, 0, desert",
          "sand, 0, desert", "snow, 0, snow" })
    void lowWoodsUseBiomeShrubsAtEveryDensity(String theme, int elevation, String family) {
        Hex hex = new Hex(elevation);
        hex.setTheme(theme);
        hex.addTerrain(new Terrain(Terrains.FOLIAGE_ELEV, 1));
        Coords coords = new Coords(3, 2);
        for (int density = 1; density <= 3; density++) {
            hex.addTerrain(new Terrain(Terrains.WOODS, density));
            var features = BoardFeatures.capture(hex, coords, Map.of());
            assertTrue(!features.isEmpty() && features.size() <= BoardTreeCoverage.canopyLimit(density));
            assertTrue(features.stream().allMatch(feature -> shrub(feature, family)
                  && feature.kind() == BoardScene.FeatureKind.TREE));
            BoardFeaturesTest.assertWoodsHeights(features, 1, density);
            assertEquals(features, BoardFeatures.capture(hex, coords, Map.of()), "Roots remain deterministic");
            hex.addTerrain(new Terrain(Terrains.FOLIAGE_ELEV, density == 3 ? 3 : 2));
            assertFalse(BoardFeatures.capture(hex, coords, Map.of()).stream()
                  .anyMatch(feature -> feature.asset().startsWith("vegetation/foliage-")), "Tall woods retain their tree models");
            hex.addTerrain(new Terrain(Terrains.FOLIAGE_ELEV, 1));
        }
    }

    @Test
    void terrainOverridesAndJungleChooseUnderstoryWithoutInventingCover() {
        Hex hex = new Hex(0);
        hex.addTerrain(new Terrain(Terrains.FOLIAGE_ELEV, 1));
        Coords coords = new Coords(1, 1);
        assertTrue(BoardFeatures.capture(hex, coords, Map.of()).isEmpty());
        hex.addTerrain(new Terrain(Terrains.WOODS, 2));
        for (var entry : Map.of(Terrains.SWAMP, "wetland", Terrains.MUD, "wetland", Terrains.WATER, "wetland",
              Terrains.SAND, "temperate", Terrains.TUNDRA, "highland", Terrains.PAVEMENT, "temperate",
              Terrains.SNOW, "snow").entrySet()) {
            hex.addTerrain(new Terrain(entry.getKey(), 1));
            assertTrue(BoardFeatures.capture(hex, coords, Map.of()).stream()
                  .allMatch(feature -> shrub(feature, entry.getValue())));
            hex.removeTerrain(entry.getKey());
        }
        hex.removeTerrain(Terrains.WOODS);
        hex.addTerrain(new Terrain(Terrains.JUNGLE, 2));
        hex.setTheme("desert");
        assertTrue(BoardFeatures.capture(hex, coords, Map.of()).stream()
              .allMatch(feature -> shrub(feature, "jungle")));
        hex.addTerrain(new Terrain(Terrains.SNOW, 1));
        assertTrue(BoardFeatures.capture(hex, coords, Map.of()).stream()
              .allMatch(feature -> shrub(feature, "snow")));
        hex.removeTerrain(Terrains.JUNGLE);
        assertTrue(BoardFeatures.capture(hex, coords, Map.of()).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = { "temperate", "highland", "rocky", "wetland", "desert", "jungle", "barren", "snow" })
    void glbContainsThreeTexturedMeshesAndAnImpostorInTheSameRootCoordinates(String family) {
        File root = new File(Configuration.dataDir(), "models/board");
        var levels = RigidGlb.loadLods(RigidGlb.source(root, "vegetation/foliage-" + family), root.toPath());
        assertEquals(4, levels.size());
        assertNotSame(levels.get(0), levels.get(1));
        assertNotSame(levels.get(1), levels.get(2));
        assertNotSame(levels.get(2), levels.get(3));
        int previous = Integer.MAX_VALUE;
        for (int lod = 0; lod < levels.size(); lod++) {
            var data = levels.get(lod);
            int triangles = 0;
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
            for (var mesh : data.meshes) {
                for (var part : mesh.parts) { triangles += part.indices.length / 3; }
                for (int vertex = 0; vertex < mesh.vertices.length; vertex += RigidGlb.STRIDE) {
                    low = Math.min(low, mesh.vertices[vertex + 2]);
                    high = Math.max(high, mesh.vertices[vertex + 2]);
                }
            }
            assertTrue(triangles > 0 && triangles < previous);
            boolean authored = !family.equals("jungle");
            assertTrue(triangles <= (authored ? List.of(24000, 8000, 2200, 12) : List.of(480, 240, 96, 12)).get(lod));
            // The impostor's quad lies flat about the crown's middle until the game turns it toward the camera.
            if (lod < 3) {
                assertEquals(0, low, .001f, "All mesh levels remain grounded");
                assertTrue(high > 14 && high <= 19, "LOD changes must preserve the authored low silhouette");
            }
            if (lod == 0) { assertEquals(18, high - low, .001f); }
            // Meshes bind their PBR maps. The camera-facing quad gets its data from the last mesh during loading.
            for (var material : data.materials) {
                assertEquals(material.id.equals("impostor") ? 0 : 3, material.textures.size());
                for (var texture : material.textures) {
                    String file = texture.fileName.replace('\\', '/');
                    assertTrue(file.contains("/textures/vegetation/"), file);
                    var image = ((RigidGlb.Data) data).images.get(texture.fileName);
                    assertTrue(image != null && image.file() != null && Files.isRegularFile(Path.of(image.file())), file);
                }
                if (material.id.endsWith("-cutout")) {
                    assertEquals(authored ? .3f : .5f, ((RigidGlb.Data) data).alphaTests.get(material.id));
                }
            }
            previous = triangles;
        }
    }

    /** Distant pigment comes from the installed far mesh. No leaf colours are stored in the visibility data. */
    @Test
    void distantTreesReferenceOnlyTheirGeometryAndLiveMaterials() {
        File root = new File(Configuration.dataDir(), "models/board");
        var plants = new HashSet<String>();
        for (String folder : List.of("vegetation", "fungus", "mars")) {
            File[] files = new File(root, folder).listFiles((directory, name) -> name.endsWith(".glb"));
            assertNotNull(files);
            for (File file : files) {
                if (RigidGlb.levels(file) != RigidGlb.LEVELS) { continue; }
                String plant = folder + "/" + file.getName().replace(".glb", "");
                plants.add(plant);
                if (folder.equals("vegetation") && !plant.endsWith("-snow")) { plants.add(plant + "-snow"); }
            }
        }
        assertFalse(plants.isEmpty());
        for (String plant : plants) {
            var levels = RigidGlb.loadLods(RigidGlb.source(root, plant), root.toPath());
            var far = (RigidGlb.Data) levels.get(TreeLod.IMPOSTOR - 1);
            var quad = (RigidGlb.Data) levels.get(TreeLod.IMPOSTOR);
            var shell = quad.materials.stream().filter(m -> "impostor".equals(m.id)).findFirst().orElseThrow();
            assertTrue(shell.textures.isEmpty(), plant);
            assertTrue(quad.alphaTests.get("impostor") > 0, plant);
            Map<String, String> parts = new HashMap<>();
            partMaterials(far.nodes, parts);
            Set<String> finishes = new HashSet<>(parts.values());
            assertTrue(!finishes.isEmpty() && finishes.size() <= 4, plant);
            for (String id : finishes) {
                var material = far.materials.stream().filter(m -> m.id.equals(id)).findFirst().orElseThrow();
                var image = far.images.get(material.textures.getFirst().fileName);
                assertTrue(image.file().endsWith("_albedo.png"), image.file());
                assertTrue(Files.isRegularFile(Path.of(image.file())), image.file());
            }
        }
    }

    /** Pines' skirts and palms' fronds lost half their outline to decimation at the far levels, and snow with it. */
    @Test
    void distantTreeLevelsKeepTheirOutline() {
        File root = new File(Configuration.dataDir(), "models/board");
        float across = (float) Math.cos(Math.toRadians(35)), up = (float) Math.sin(Math.toRadians(35));
        // The board camera's views: from 35 degrees above on four sides, and from straight above.
        float[][] views = { { across, 0, up }, { 0, across, up }, { -across, 0, up }, { 0, -across, up }, { 0, 0, 1 } };
        for (String tree : BoardTreeDistributionTest.IMPORTED_TREES) {
            var levels = RigidGlb.loadLods(RigidGlb.source(root, tree), root.toPath());
            // Summing overlapping card areas is not silhouette coverage. The native tree LOD regression measures
            // alpha-tested pixels for these crowns at the same scale and from several bearings instead.
            boolean cutout = false;
            for (var material : levels.getFirst().materials) { cutout |= material.id.endsWith("-cutout"); }
            if (cutout) { continue; }
            double near = outline(levels.get(0), views);
            for (int lod = 1; lod <= 2; lod++) {
                double kept = outline(levels.get(lod), views) / near;
                assertTrue(kept >= 2 / 3.0, tree + " LOD" + lod + " keeps " + kept + " of the near outline");
            }
        }
    }

    /** The area a mesh turns toward the views, the plant's outline as the board camera sees it. */
    /** A low-woods feature is one of its family's three shrub shapes. */
    private static boolean shrub(BoardScene.Feature feature, String family) {
        return feature.asset().matches("vegetation/foliage-" + family + "(-[23])?");
    }

    private static double outline(ModelData data, float[][] views) {
        double total = 0;
        for (var mesh : data.meshes) {
            for (var part : mesh.parts) {
                for (int i = 0; i < part.indices.length; i += 3) {
                    total += shown(face(mesh.vertices, corner(part.indices, i), corner(part.indices, i + 1),
                          corner(part.indices, i + 2)), views);
                }
            }
        }
        return total;
    }

    private static void collectStems(float[] v, short[] indices, Set<Vector3> roots,
          Map<Vector3, List<Vector3>> forks) {
        for (int i = 0; i < indices.length; i += 3) {
            // The shoot grows on the first two triangles of a long bough. Follow its textured
            // stem through the shared diagonal, on the rendered surface even where it twists.
            Vector3 diagonal = null, end = null;
            for (int edge = 0; edge < 3; edge++) {
                int a = corner(indices, i + edge), b = corner(indices, i + (edge + 1) % 3);
                if (v[a + 10] > v[b + 10]) {
                    int swap = a;
                    a = b;
                    b = swap;
                }
                float span = v[b + 10] - v[a + 10];
                if (span < .3f || v[a + 10] > PINE_STEM || v[b + 10] < PINE_STEM) { continue; }
                float t = (PINE_STEM - v[a + 10]) / span;
                var point = new Vector3(v[a], v[a + 1], v[a + 2]).lerp(new Vector3(v[b], v[b + 1], v[b + 2]), t);
                float low = Math.min(v[a + 11], v[b + 11]);
                if (low > .97f) { roots.add(point); }
                // A full-width lower half card belongs to a fork. Folded and unsplit sprays have no joint.
                if (span < .9f || low < .49f) { continue; }
                if (Math.abs(v[b + 11] - v[a + 11]) > .4f) {
                    diagonal = point;
                } else {
                    end = point;
                }
            }
            if (diagonal != null && end != null) {
                forks.computeIfAbsent(diagonal, ignored -> new ArrayList<>()).add(end);
            }
        }
    }

    private static boolean onStem(Vector3 root, Vector3 joint, Vector3 end) {
        var along = new Vector3(end).sub(joint);
        float t = new Vector3(root).sub(joint).dot(along) / along.len2();
        return t >= -.0001f && t < .99f && new Vector3(joint).mulAdd(along, t).epsilonEquals(root, .0001f);
    }

    private static int corner(short[] indices, int index) {
        return Short.toUnsignedInt(indices[index]) * RigidGlb.STRIDE;
    }

    /** Twice a triangle's area along its normal, from the offsets of its corners in a RigidGlb vertex array. */
    private static float[] face(float[] v, int a, int b, int c) {
        float[] ab = { v[b] - v[a], v[b + 1] - v[a + 1], v[b + 2] - v[a + 2] };
        float[] ac = { v[c] - v[a], v[c + 1] - v[a + 1], v[c + 2] - v[a + 2] };
        return new float[] { ab[1] * ac[2] - ab[2] * ac[1], ab[2] * ac[0] - ab[0] * ac[2],
              ab[0] * ac[1] - ab[1] * ac[0] };
    }

    private static double shown(float[] face, float[][] views) {
        double total = 0;
        for (float[] view : views) { total += Math.max(0, face[0] * view[0] + face[1] * view[1] + face[2] * view[2]); }
        return total;
    }

    static void partMaterials(Iterable<ModelNode> nodes, Map<String, String> result) {
        for (ModelNode node : nodes) {
            for (var part : node.parts) { result.put(part.meshPartId, part.materialId); }
            partMaterials(Arrays.asList(node.children), result);
        }
    }
}
