/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.common.Configuration;
import megamek.common.board.BoardModelBounds;
import org.megamek.render.FloatArray;
import org.megamek.render.math.BoundingBox;

/** Chipped rock clusters with a shared footprint and two instanced detail levels. */
record VulkanStone(BoardScene.Surface family, String shape) {
    static VulkanStone key(BoardScene.Surface family, BoardRelief.Stone stone) {
        return new VulkanStone(family, BoardScatter.stoneName(family, stone.variant(), stone.slab()));
    }

    private static final BoardKit<Map<String, Geometry>> KIT = new BoardKit<>(VulkanStone::load);

    private record Geometry(float[] corners, int[] triangles, BoundingBox box) { }

    private static Map<String, Geometry> load() {
        var root = new File(Configuration.dataDir(), "models/board");
        var path = BoardModelBounds.file(root, "rocks/loose");
        var mesh = RigidGlb.load(path, root.toPath()).meshes.getFirst();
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

    VulkanModel model(VulkanModel.Material surface, GpuAssets assets, int level) {
        var rock = KIT.get().get("loose-" + shape + "-lod" + level);
        int variant = shape.hashCode();
        var data = rock.corners().clone();
        boolean arid = GpuScatter.arid(family.ordinal());
        float span = arid ? assets.sculptTile(GpuScatter.SANDSTONE)
              : surface.id().equals(GpuScatter.GRANITE) ? 2.8f : 3.7f;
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
