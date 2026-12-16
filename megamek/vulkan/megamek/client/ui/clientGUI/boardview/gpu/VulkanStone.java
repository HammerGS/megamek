/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.Configuration;
import megamek.common.board.BoardModelBounds;

/** Chipped rock clusters with a shared footprint and two instanced detail levels. */
record VulkanStone(BoardScene.Surface family, String shape) {
    static BoardRelief.Stone scatter(BoardSurface surface, List<BoardSurface.Face> terrain,
          BoardScene.Feature feature) {
        var tile = surface.tile;
        if (!BoardScatter.allowed(tile)) { return null; }
        boolean slab = feature.asset().equals("scatter-slab");
        float scale = BoardGeometry.hexScale();
        float radius = 3.25f * feature.scale() * scale;
        float height = feature.height() * BoardGeometry.level() * (slab ? .4f : 1);
        var spot = surface.relief.settle(BoardGeometry.centerX(tile.coords()) + feature.x() * scale,
              BoardGeometry.centerY(tile.coords()) + feature.y() * scale, radius);
        // Sink the rounded underside into the top. The highest point keeps the feature's authored elevation.
        float burial = .56f * height;
        // Sample the terrain beneath the whole cluster. The top of another stone is not a foundation.
        float ground = BoardSurface.sampleHeight(terrain, spot[0], spot[1], Float.NaN);
        if (!Float.isFinite(ground)) { return null; }
        if (Math.abs(ground - BoardGeometry.groundZ(tile)) > burial * .5f) {
            float bottom = ground - burial;
            for (int i = 0; i < 4; i++) {
                float x = spot[0] + (i == 0 ? radius : i == 1 ? -radius : 0);
                float y = spot[1] + (i == 2 ? radius : i == 3 ? -radius : 0);
                if (!(BoardSurface.sampleHeight(terrain, x, y, Float.NaN) >= bottom)) { return null; }
            }
        }
        var base = new Vector3(spot[0], spot[1], ground - burial);
        height += burial;
        if (!surface.relief.visibleScatter(base, height) || surface.relief.obstructed(base, radius, height)) {
            return null;
        }
        return new BoardRelief.Stone(base.x, base.y, base.z, (float) Math.toRadians(feature.rotation()),
              radius, height, Math.round(feature.rotation()), slab);
    }

    static VulkanStone key(BoardScene.Surface family, BoardRelief.Stone stone) {
        return new VulkanStone(family, BoardScatter.stoneName(family, stone.variant(), stone.slab()));
    }

    private static final BoardKit<Map<String, Geometry>> KIT = new BoardKit<>(VulkanStone::load);

    private record Geometry(float[] corners, int[] triangles, BoundingBox box) { }

    private static Map<String, Geometry> load() {
        var root = new File(Configuration.dataDir(), "models/board");
        var path = BoardModelBounds.file(root, "rocks/loose");
        var mesh = RigidGlb.load(new FileHandle(path), root.toPath()).meshes.first();
        var kit = new HashMap<String, Geometry>();
        int[] remap = new int[mesh.vertices.length / RigidGlb.STRIDE];
        for (var part : mesh.parts) {
            var box = new BoundingBox().inf();
            var data = new FloatArray();
            var triangles = new int[part.indices.length];
            Arrays.fill(remap, -1);
            for (int i = 0; i < triangles.length; i++) {
                int src = Short.toUnsignedInt(part.indices[i]);
                if (remap[src] < 0) {
                    remap[src] = data.size / RigidGlb.STRIDE;
                    int at = src * RigidGlb.STRIDE;
                    data.addAll(mesh.vertices, at, RigidGlb.STRIDE);
                    box.ext(mesh.vertices[at], mesh.vertices[at + 1], mesh.vertices[at + 2]);
                }
                triangles[i] = remap[src];
            }
            kit.put(part.id, new Geometry(data.shrink(), triangles, box));
        }
        return Map.copyOf(kit);
    }

    private static final String SANDSTONE = "arid-stone";

    static boolean arid(int family) {
        return family == BoardScene.Surface.DESERT.ordinal() || family == BoardScene.Surface.SAND.ordinal();
    }

    /** A loose fragment shows mineral grain, without the ledges and ground cover of a whole cliff. */
    static String material(BoardScene.Surface family) {
        if (arid(family.ordinal())) { return "terrain/surfaces/" + SANDSTONE; }
        return switch (family) {
            case LUNAR, FUNGUS, MARS, VOLCANO -> "terrain/surfaces/" + GpuTerrain.wallMaterial(family);
            default -> GpuScatter.GRANITE;
        };
    }

    VulkanModel model(VulkanModel.Material surface, GpuAssets assets, int level) {
        var rock = KIT.get().get("loose-" + shape + "-lod" + level);
        int variant = shape.hashCode();
        var data = rock.corners().clone();
        boolean arid = arid(family.ordinal());
        float span = arid ? assets.sculptTile(SANDSTONE) : surface.id().equals(GpuScatter.GRANITE) ? 2.8f : 3.7f;
        float repeat = 1 / BoardRelief.metres(span * (.72f + .69f * BoardRelief.hash(variant, 17)));
        float pigment = arid ? .66f + .43f * BoardRelief.hash(variant, 93) : 1;
        float warm = BoardRelief.hash(variant, 63);
        float green = arid ? pigment * (.87f + .12f * warm) : 1;
        float blue = arid ? pigment * (.79f + .21f * warm) : 1;
        for (int i = 0; i < data.length; i += RigidGlb.STRIDE) {
            data[i + 6] *= pigment;
            data[i + 7] *= green;
            data[i + 8] *= blue;
            data[i + 9] = family.ordinal();
            data[i + 10] = repeat;
            data[i + 11] = -data[i + 11]; // Same signed occlusion as VulkanScene.terrainPoint.
        }
        var range = new VulkanModel.Range(0, data.length / RigidGlb.STRIDE, surface, null);
        // Both meshes share the footprint used for placement, frustum and shadow culling.
        var sphere = new float[] { 0, 0, .5f, (float) Math.sqrt(1.25) };
        return new VulkanModel(data, rock.triangles(), sphere, rock.box(), List.of(range));
    }
}
