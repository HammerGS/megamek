/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static de.javagl.jgltf.model.GltfConstants.GL_CLAMP_TO_EDGE;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.common.Configuration;
import megamek.common.Hex;
import megamek.common.board.BuildingInteriors;
import megamek.common.board.Coords;
import megamek.common.board.TilesetScenery;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.megamek.render.FloatArray;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/** Fixed layouts and assets for the Vulkan draw checks. */
final class KitFrame {
    private KitFrame() { }

    private static void prepare() {
        String data = System.getProperty("megamek.vulkan.data");
        if (data != null) { Configuration.setDataDir(new File(data)); }
    }

    static VulkanModel load(boolean industrial, int lod) {
        prepare();
        var builder = new VulkanModel.Builder();
        if (industrial) {
            // A connected pair. Keep its coordinates for the same placement seeds.
            var a = new Coords(2, 2);
            var b = new Coords(3, 2);
            var tiles = new ArrayList<BoardScene.Tile>();
            for (int x = 0; x < 6; x++) {
                for (int y = 0; y < 5; y++) {
                    var at = new Coords(x, y);
                    List<BoardScene.Feature> features = List.of();
                    if (a.equals(at) || b.equals(at)) {
                        Hex hex = new Hex(0);
                        hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, a.equals(at) ? 4 : 5));
                        String asset = "buildings/saxarba/misc/heavy_industrial_" + (a.equals(at) ? "a" : "b");
                        features = BoardFeatures.capture(hex, at, Map.of(Terrains.INDUSTRIAL, asset));
                    }
                    tiles.add(tile(at, features));
                }
            }
            var scene = new BoardScene(0, 6, 5, tiles, List.of(), List.of(), -1, "", List.of());
            for (Coords at : List.of(a, b)) {
                var layout = BoardIndustrial.layout(scene, scene.tile(at));
                var offset = BoardGeometry.center(at, 0).sub(BoardGeometry.center(a, 0)).scl(1 / BoardGeometry.hexScale());
                builder.add(BoardIndustrial.model(layout, lod), offset);
            }
        } else {
            var feature = new BoardScene.Feature("buildings/standard/building-heavy", 0, 0, 0, 1, 4, 0,
                  BoardScene.FeatureKind.BUILDING);
            var at = tile(new Coords(5, 2), List.of(feature));
            var kit = GpuBuilding.kit(feature.asset(), feature.footprintScale());
            // Reuse the last authored mesh when a building has fewer levels than the prop rule.
            int level = Math.min(lod, kit.lods().size() - 1);
            builder.add(ConnectedKit.model(kit, level, 4, new int[6], 0, GpuBuilding.seed(at, feature), "heavy"),
                  Vector3.Zero);
        }
        return builder.build();
    }

    private static BoardScene.Tile tile(Coords coords, List<BoardScene.Feature> features) {
        var ground = BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.CONCRETE);
        return new BoardScene.Tile(coords, ground, features, BoardScene.Cover.NONE, false, false, List.of(), null,
              null, BoardFireSmoke.NONE, false, null);
    }

    private static List<ModelData> treeLevels(String species) {
        prepare();
        var root = new File(Configuration.dataDir(), "models/board");
        return RigidGlb.loadLods(RigidGlb.source(root, "vegetation/" + species), root.toPath());
    }

    static List<VulkanModel> trees(int count) {
        return treeLevels("tree").subList(0, count).stream().map(model -> VulkanModel.from((RigidGlb.Data) model)).toList();
    }

    /** Both kit renderers share the Vulkan upload. Check its leaf channels against the board material independently. */
    static void verifyCanopy(VulkanModel tree, VulkanTextures textures, float[] vertices) {
        var range = tree.ranges().stream().filter(r -> r.material().id().equals("canopy-cutout"))
              .findFirst().orElseThrow();
        var material = range.material();
        int vertex = range.first() * 16;
        int layer = textures.layer(material);
        // mesh.frag removes the clamp bit before decoding the channel selector. Zero and one are constants.
        var image = material.albedo();
        float clamp = image.wrapS() == GL_CLAMP_TO_EDGE && image.wrapT() == GL_CLAMP_TO_EDGE ? .5f : 0;
        int transmission = Math.round((vertices[vertex + 15] - clamp - layer) * 4096) - 2;
        if (vertices[vertex + 13] != -2 || transmission < 0 || transmission >= textures.metalLayers()) {
            throw new AssertionError("Missing leaf transmission layer for " + material.id());
        }
        var board = GpuMaterialMaps.boardMaterial(new File(material.albedo().file()), GpuMaterialMaps.boardTextures());
        if (board == null) { throw new AssertionError("Missing canopy material for " + material.albedo().file()); }
        var source = GpuMaterialMaps.packPixels(board, GpuMaterialMaps.Layout.OCCLUSION);
        int size = textures.size(), pixels = size * size;
        var expected = GpuLinearImage.resize(source, size, size, false, false);
        var finish = textures.finish();
        var channel = textures.metal();
        for (int p = 0; p < pixels; p++) {
            int at = 4 * (layer * pixels + p);
            if (finish.get(at) != expected[4 * p] || finish.get(at + 1) != expected[4 * p + 1]
                  || channel.get(transmission * pixels + p) != expected[4 * p + 2]) {
                throw new AssertionError("Leaf occlusion, roughness or transmission changed at texel " + p);
            }
        }
    }

    /** The same source indices can belong to several placements, including a mirrored hierarchy. */
    static void verifyIndexedPlacement() {
        for (var species : List.of("tree", "pine", "pine-tall-snow", "palm")) {
            var source = (RigidGlb.Data) treeLevels(species).getFirst();
            verifyIndexedPlacement(source, species);
        }
        // Rubble is already in kit space. Check its direct packing against the indexed kit at each detail.
        var at = new Coords(11, 5);
        var scratch = new HashMap<String, FloatArray>();
        for (int standing : List.of(0, 2)) {
            var hex = new Hex(0, "building:2:1;bldg_elev:5;bldg_cf:30", "");
            hex.setStandingFloors(standing);
            var structures = TilesetScenery.structureModels(hex);
            var features = BoardFeatures.capture(hex, at, structures, ignored -> null,
                  TilesetScenery.resolve(hex, structures, false).scenery());
            var layout = BuildingRubble.layout(features.stream().filter(BoardScene.Feature::buildingRubble)
                  .findFirst().orElseThrow(), at);
            for (int lod = 0; lod < BuildingRubble.LODS; lod++) {
                var mesh = new GeneratedMesh(lod, scratch);
                verifyPlacement(VulkanModel.baked(layout.model(lod)), VulkanModel.rubble(layout, mesh));
            }
        }
        // Check a broken wing with separate translucent panes as well as a solid one.
        for (var asset : List.of("buildings/standard/building-medium", "buildings/frontier/frontier@greenhouse")) {
            var kit = GpuBuilding.kit(asset);
            var layout = GpuBuilding.recipe(kit, GpuBuilding.hasJunctions(kit), 3, new int[6],
                  GpuBuilding.seed(at, asset), BuildingInteriors.YES, false, null, KitDoors.Layout.NONE,
                  BoardScene.Ruin.CONCRETE);
            for (int lod = 0; lod < kit.lods().size(); lod++) {
                var walls = KitDoors.assemble(kit, lod, GpuBuilding.placements(kit, layout, lod), layout.doors(), asset);
                var direct = VulkanModel.Parts.of(walls);
                var indexed = VulkanModel.Parts.of(walls.bake(), new Matrix4());
                verifyPlacement(indexed.solid(), direct.solid());
                for (var range : direct.solid().ranges()) {
                    var material = range.material();
                    if (material.buildingPaint() != walls.data().buildingPaint.contains(material.id())) {
                        throw new AssertionError("Lost the authored paint region on " + material.id());
                    }
                }
                if ((indexed.glass() == null) != (direct.glass() == null)) {
                    throw new AssertionError("Changed glass pass for " + asset);
                }
                if (indexed.glass() != null) { verifyPlacement(indexed.glass(), direct.glass()); }
            }
        }
        System.out.println("Verified repeated and mirrored model placement and collapsed building meshes");
    }

    private static void verifyIndexedPlacement(RigidGlb.Data source, String species) {
        // These four LOD0 fixtures export every canopy face twice, once in each direction.
        // Derive the expected count from the source, independently of the two paths sharing the welder.
        int[] expected = { 0 };
        for (var node : source.nodes) {
            GeneratedMesh.visit(source, node, new Matrix4(), (id, vertices, indices, frame, normals, mirror) ->
                  expected[0] += BoardFeatures.canopyCard(id) ? indices.length / 2 : indices.length);
        }
        var model = VulkanModel.from(source);
        if (model.indices().length != expected[0]) {
            throw new AssertionError("Unexpected two-sided triangle count for " + species);
        }
        if (species.equals("pine-tall-snow")) {
            var snow = model.ranges().stream().map(VulkanModel.Range::material)
                  .filter(m -> m.id().equals("canopy-snow-cutout")).findFirst().orElseThrow();
            var textures = new VulkanTextures(List.of(snow), new TerrainLoadProgress(), () -> false);
            if (textures.metalLayers() != 0 || textures.coordinate(snow) != textures.layer(snow)) {
                throw new AssertionError("Snow canopy retained an unused transmission map");
            }
        }
        // Mirroring can split a pair across a 16-bit part boundary. Both builders must keep that pair.
        var parent = new ModelNode();
        parent.children = source.nodes.toArray(ModelNode[]::new);
        parent.translation = new Vector3(10, 7, -2);
        parent.rotation = new Quaternion(Vector3.Z, 30);
        parent.scale = new Vector3(-2, 1, .65f);
        source.nodes.add(parent);
        var generated = new GeneratedMesh();
        for (var node : source.nodes) { generated.placed(source, node, new Matrix4()); }
        var reference = VulkanModel.baked(generated.data(source.id, source));
        verifyPlacement(reference, VulkanModel.from(source));
    }

    private static void verifyPlacement(VulkanModel reference, VulkanModel indexed) {
        if (!Arrays.equals(indexed.vertices(), reference.vertices()) || !Arrays.equals(indexed.indices(), reference.indices())
              || !Arrays.equals(indexed.bounds(), reference.bounds()) || indexed.ranges().size() != reference.ranges().size()) {
            throw new AssertionError("Indexed placement differs from generated triangles");
        }
        for (int i = 0; i < reference.ranges().size(); i++) {
            var a = reference.ranges().get(i);
            var b = indexed.ranges().get(i);
            if (a.first() != b.first() || a.end() != b.end() || !a.material().id().equals(b.material().id())) {
                throw new AssertionError("Changed material range " + i);
            }
        }
    }
}
