/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMaterial;
import com.badlogic.gdx.graphics.g3d.model.data.ModelTexture;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.GdxNativesLoader;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.Configuration;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;

/**
 * CPU geometry for offscreen checks. The owner of a frame retains its arrays unchanged until upload.
 * Vertices use position, normal and UV in model space. Colors use linear RGBA, one per vertex.
 */
record KitFrame(float[] vertices, float[] colors, int[] indices, float[] bounds, List<Range> ranges) {
    record Range(int firstIndex, int indexCount, Material material) { }

    record Material(String id, float[] baseColor, float roughness, float metallic, float alphaCutoff,
          RigidGlb.Image albedo, RigidGlb.Image normal, RigidGlb.Image finish, RigidGlb.Image occlusion,
          float boardUV, boolean blended, boolean paintMask) {
        static Material read(RigidGlb.Data source, ModelMaterial model) {
            String id = model.id;
            var surface = Objects.requireNonNull(source.surfaces.get(id), id);
            var c = model.diffuse;
            return new Material(id, new float[] { c.r, c.g, c.b, c.a }, surface.roughness(), surface.metallic(),
                  source.alphaTests.getOrDefault(id, 0f), image(source, model, ModelTexture.USAGE_DIFFUSE),
                  image(source, model, ModelTexture.USAGE_NORMAL), source.images.get(surface.map()),
                  image(source, model, ModelTexture.USAGE_AMBIENT), source.boardUVs.getOrDefault(id, 0f),
                  source.blends.containsKey(id) || model.opacity < 1, source.paintMasks.contains(id));
        }

        private static RigidGlb.Image image(RigidGlb.Data source, ModelMaterial model, int usage) {
            if (model.textures != null) {
                for (var t : model.textures) {
                    if (t.usage == usage) { return Objects.requireNonNull(source.images.get(t.fileName), t.fileName); }
                }
            }
            return null;
        }
    }

    private static void prepare() {
        GdxNativesLoader.load();
        String data = System.getProperty("megamek.vulkan.data");
        if (data != null) { Configuration.setDataDir(new File(data)); }
    }

    static KitFrame load(boolean industrial, int lod) {
        prepare();
        var builder = new Builder();
        if (industrial) {
            // The connected pair in GpuIndustrialSmokeTest. Keep its coordinates for the same placement seeds.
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
            // GpuTerrain holds the last authored mesh when a building has fewer levels than the prop rule.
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

    static List<KitFrame> trees(int count) {
        prepare();
        var root = new File(Configuration.dataDir(), "models/board");
        var source = RigidGlb.source(root, "vegetation/tree");
        var data = RigidGlb.loadLods(source, root.toPath());
        return data.subList(0, count).stream().map(model -> tree((RigidGlb.Data) model)).toList();
    }

    private static KitFrame tree(RigidGlb.Data data) {
        // Unlike the baked assemblies above, a GLB can have nested nodes and mirrored transforms.
        var mesh = new GeneratedMesh();
        var identity = new Matrix4();
        for (var node : data.nodes) { mesh.placed(data, node, identity); }
        var builder = new Builder();
        builder.add(mesh.data(data.id, data), Vector3.Zero);
        return builder.build();
    }

    /** All input nodes here have their transforms baked. Weld the full record so hard edges and UV seams survive. */
    private static final class Builder {
        private final FloatArray packed = new FloatArray();
        private final IntArray indices = new IntArray();
        private final List<Range> ranges = new ArrayList<>();

        void add(RigidGlb.Data source, Vector3 offset) {
            var materials = new HashMap<String, Material>();
            for (var model : source.materials) { materials.put(model.id, Material.read(source, model)); }
            var parts = new HashMap<String, Material>();
            for (var node : source.nodes) {
                for (var part : node.parts) {
                    parts.put(part.meshPartId, Objects.requireNonNull(materials.get(part.materialId), part.materialId));
                }
            }
            int start = packed.size;
            // Material parameters will be baked per vertex, so coincident vertices across finishes stay separate.
            var byMaterial = new HashMap<String, Map<GeneratedMesh.Weld, Integer>>();
            for (var mesh : source.meshes) {
                for (var part : mesh.parts) {
                    var material = Objects.requireNonNull(parts.get(part.id), part.id);
                    // Floor caps are metadata for the interior builder, excluded from the exterior by GpuBuilding.
                    if (material.id().endsWith(GeneratedMesh.BUILDING_FLOOR) || part.indices.length == 0) { continue; }
                    if (part.primitiveType != GL20.GL_TRIANGLES || part.indices.length % 3 != 0) {
                        throw new IllegalArgumentException("Expected indexed triangles in " + part.id);
                    }
                    ranges.add(new Range(indices.size, part.indices.length, material));
                    var welded = byMaterial.computeIfAbsent(material.id(), key -> new HashMap<>());
                    for (short index : part.indices) {
                        int at = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                        indices.add(GeneratedMesh.weld(mesh.vertices, at, RigidGlb.STRIDE, packed, welded));
                    }
                }
            }
            for (int i = start; i < packed.size; i += RigidGlb.STRIDE) {
                packed.items[i] += offset.x;
                packed.items[i + 1] += offset.y;
                packed.items[i + 2] += offset.z;
            }
        }

        KitFrame build() {
            if (indices.size == 0) { throw new IllegalStateException("The kit produced no visible geometry"); }
            int count = packed.size / RigidGlb.STRIDE;
            float[] vertices = new float[count * 8];
            float[] colors = new float[count * 4];
            var box = new BoundingBox().inf();
            for (int i = 0; i < count; i++) {
                int at = i * RigidGlb.STRIDE;
                System.arraycopy(packed.items, at, vertices, i * 8, 6);
                System.arraycopy(packed.items, at + 6, colors, i * 4, 4);
                System.arraycopy(packed.items, at + 10, vertices, i * 8 + 6, 2);
                box.ext(packed.items[at], packed.items[at + 1], packed.items[at + 2]);
            }
            Vector3 center = box.getCenter(new Vector3());
            float radius = center.dst(box.max);
            if (!(radius > 0 && Float.isFinite(radius))) { throw new IllegalStateException("Invalid kit bounds"); }
            return new KitFrame(vertices, colors, indices.toArray(),
                  new float[] { center.x, center.y, center.z, radius }, List.copyOf(ranges));
        }
    }
}
