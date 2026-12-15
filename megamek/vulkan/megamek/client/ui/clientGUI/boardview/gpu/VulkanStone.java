/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;

/** One closed, world-projected rock per terrain family and variant, shared by all loose stones on the board. */
record VulkanStone(BoardScene.Surface family, int variant) {
    static BoardRelief.Stone scatter(BoardScene.Tile tile, BoardSurface surface, BoardScene.Feature feature) {
        if (!BoardScatter.allowed(tile)) { return null; }
        boolean slab = feature.asset().equals("scatter-slab");
        float scale = BoardGeometry.hexScale();
        float radius = 3.25f * feature.scale() * scale;
        float height = feature.height() * BoardGeometry.level() * (slab ? .4f : 1);
        var spot = surface.relief.settle(BoardGeometry.centerX(tile.coords()) + feature.x() * scale,
              BoardGeometry.centerY(tile.coords()) + feature.y() * scale, radius);
        // Sink the rounded underside into the top. The highest point keeps the feature's authored elevation.
        float burial = .56f * height;
        var base = new Vector3(spot[0], spot[1], surface.height(spot[0], spot[1]) - burial);
        height += burial;
        if (!surface.relief.visibleScatter(base, height) || surface.relief.obstructed(base, radius, height)) {
            return null;
        }
        return new BoardRelief.Stone(base.x, base.y, base.z, (float) Math.toRadians(feature.rotation()),
              radius, height, Math.round(feature.rotation()));
    }

    static VulkanStone key(BoardScene.Surface family, BoardRelief.Stone stone) {
        return new VulkanStone(family, Math.floorMod(stone.variant(), BoardRocks.BOULDERS));
    }

    private boolean weathered() { return family == BoardScene.Surface.DESERT && variant % 3 == 0; }

    String material() {
        return "terrain/surfaces/" + (weathered() ? GpuTerrain.mantleMaterial(family) : GpuTerrain.wallMaterial(family));
    }

    VulkanModel model(VulkanModel.Material surface) {
        boolean arid = family == BoardScene.Surface.DESERT || family == BoardScene.Surface.SAND;
        var kit = new Kit(family.ordinal(), arid, weathered(), variant);
        int seed = 3 + 7 * variant;
        kit.add(BoardRocks.rock(false, variant, TerrainLod.MEDIUM), seed, 0, 0, 0, arid ? .78f : 1, 1);
        if (arid) {
            // Broken chips share the mesh, stay within one radius and meet both burial depths.
            for (int i = 0; i < 2 + (variant & 1); i++) {
                float angle = seed * 1.18f + (i == 0 ? 0 : .65f + .56f * i);
                float radius = i == 0 ? .32f : .113f + .102f * BoardRelief.hash(seed, 11 + i);
                float offset = i == 0 ? .625f : .66f + .10f * BoardRelief.hash(seed, 3 + i);
                var chip = BoardRocks.rock(false, variant + i, TerrainLod.DISTANT);
                kit.add(chip, variant + i + 15, offset * (float) Math.cos(angle), offset * (float) Math.sin(angle),
                      .295f, radius, radius * 1.64f);
            }
        }
        return kit.build(surface);
    }

    private static final class Kit {
        private final int family;
        private final Vector3 tint;
        private final float repeat;
        private final BoundingBox box = new BoundingBox().inf();
        private final FloatArray data = new FloatArray();
        private final IntArray indices = new IntArray();
        private final GeneratedMesh.Welder weld = new GeneratedMesh.Welder(data, RigidGlb.STRIDE);

        Kit(int family, boolean arid, boolean weathered, int variant) {
            this.family = family;
            tint = arid ? new Vector3(.87f, .81f, .78f) : new Vector3(1, 1, 1);
            if (weathered) { tint.scl(.88f, .84f, .80f); }
            float tile = arid ? (weathered ? .94f : 2.35f) : 5.1f;
            repeat = 1 / BoardRelief.metres(tile * (.78f + .54f * BoardRelief.hash(variant, 17)));
        }

        void add(BoardShape rock, int seed, float x, float y, float z, float radius, float height) {
            // Tumble the rock before fitting it to its tested envelope. Even thin slabs retain broken edges.
            var rotation = new Quaternion().setEulerAngles(37 + 83 * seed, 63 + 47 * seed, 5 + 29 * seed);
            var turn = new Matrix4().set(rotation);
            var local = new BoundingBox().inf();
            var q = new Vector3();
            for (var face : rock.polygons()) {
                for (var p : face.points()) { local.ext(q.set(p).mul(turn)); }
            }
            var center = local.getCenter(new Vector3());
            center.z = local.min.z;
            float r = 0;
            for (var face : rock.polygons()) {
                for (var p : face.points()) {
                    q.set(p).mul(turn).sub(center);
                    r = Math.max(r, (float) Math.hypot(q.x, q.y));
                }
            }
            float scale = radius / r;
            float rise = height / local.getDepth();
            var n = new Vector3();
            var slope = new Vector3();
            // Blend the face normal toward the fitted ellipsoid to round its edges without adding triangles.
            float vertical = 4 * radius * radius / (height * height);
            float pigment = .72f + .31f * BoardRelief.hash(seed, 91);
            for (var face : rock.polygons()) {
                n.set(face.normal()).mul(turn).scl(rise, rise, scale).nor();
                for (var p : face.points()) {
                    q.set(p).mul(turn).sub(center).scl(scale, scale, rise).add(x, y, z);
                    slope.set(q.x - x, q.y - y, (q.z - z - .5f * height) * vertical);
                    slope.nor().lerp(n, .46f).nor();
                    float exposure = Math.clamp((q.z - .25f) * 1.86f, 0, 1);
                    float shade = pigment * (.30f + .70f * exposure);
                    box.ext(q);
                    data.add(q.x, q.y, q.z);
                    data.add(slope.x, slope.y, slope.z);
                    data.add(shade * tint.x, shade * tint.y, shade * tint.z, family);
                    data.add(repeat, .35f + .65f * exposure);
                    indices.add(weld.weldLast());
                }
            }
        }

        VulkanModel build(VulkanModel.Material material) {
            var range = new VulkanModel.Range(0, data.size / RigidGlb.STRIDE, material, null);
            // Unit horizontal radius and unit height, so culling uses the original tested footprint.
            var sphere = new float[] { 0, 0, .5f, (float) Math.sqrt(1.25) };
            return new VulkanModel(data.shrink(), indices.shrink(), sphere, box, List.of(range));
        }
    }
}
