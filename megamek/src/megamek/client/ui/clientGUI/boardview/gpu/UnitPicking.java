/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/** Picks the rendered rigid parts, including their current pose. */
final class UnitPicking {
    private Probe probe;

    record SurfacePoint(UnitPose.Joint node, Vector3 local) {
        Vector3 world(UnitPose instance, Vector3 result) {
            return result.set(local).mul(node.globalTransform).mul(instance.transform);
        }
    }

    /** Unique vertices of a posed rigid subtree, in world space, for a casualty's captured contact shape. */
    List<Vector3> vertices(UnitPose.Joint root) {
        Set<Vector3> points = new LinkedHashSet<>();
        var world = new Matrix4();
        for (var node : root.subtree()) {
            node.world(world);
            for (var part : node.parts) {
                if (!part.enabled()) { continue; }
                var geometry = part.geometry();
                int end = part.first() + part.count();
                for (int index = part.first(); index < end; index++) {
                    var point = new Vector3();
                    vertex(geometry, index, point);
                    points.add(point.mul(world));
                }
            }
        }
        return List.copyOf(points);
    }

    /** Pick an area-weighted point on the posed, incoming-facing surface, not inside its bounding box. */
    SurfacePoint surface(UnitPose instance, String location, Vector3 origin, int seed) {
        var point = sampleSurface(instance, location, origin, seed, true);
        if (point == null) { point = sampleSurface(instance, location, origin, seed, false); }
        return point == null && !"*".equals(location) ? sampleSurface(instance, "*", origin, seed, true) : point;
    }

    private SurfacePoint sampleSurface(UnitPose instance, String location, Vector3 origin, int seed, boolean facing) {
        var a = new Vector3();
        var b = new Vector3();
        var c = new Vector3();
        var normal = new Vector3();
        var edge = new Vector3();
        var world = new Matrix4();
        var result = new Vector3();
        UnitPose.Joint[] selected = { null };
        float[] total = { 0 };
        int[] ordinal = { 0 };
        instance.forParts(location, (node, part) -> {
            if (!part.enabled()) { return; }
            node.world(world);
            var geometry = part.geometry();
            int end = part.first() + part.count();
            for (int index = part.first(); index + 2 < end; index += 3) {
                vertex(geometry, index, a); a.mul(world);
                vertex(geometry, index + 1, b); b.mul(world);
                vertex(geometry, index + 2, c); c.mul(world);
                normal.set(b).sub(a).crs(edge.set(c).sub(a));
                float area = normal.len();
                if (area < .000001f || facing && normal.dot(edge.set(origin).sub(a)) <= 0) { continue; }
                total[0] += area;
                if (UnitAttack.noise(seed + ++ordinal[0] * 7919) * total[0] >= area) { continue; }
                float u = (float) Math.sqrt(UnitAttack.noise(seed + 137));
                float v = UnitAttack.noise(seed + 971);
                result.set(a).scl(1 - u).mulAdd(b, u * (1 - v)).mulAdd(c, u * v);
                selected[0] = node;
            }
        });
        return selected[0] == null ? null : new SurfacePoint(selected[0],
              result.mul(selected[0].world(world).inv()));
    }

    float distance(UnitPose instance, Ray ray) {
        return distance(instance, instance.transform, ray);
    }

    /** The rendered poses already have world bounds for their shadows, labels and outlines. */
    float distance(UnitPose instance, Ray ray, UnitBounds.Frame frame) {
        return distance(instance, instance.transform, ray, frame.get(instance));
    }

    /** A route changes only the placement. Keep the posed joints and the live attachment visibility. */
    float distance(UnitPose instance, Matrix4 placement, Ray ray) {
        return distance(instance, placement, ray, null);
    }

    private float distance(UnitPose instance, Matrix4 placement, Ray ray, BoundingBox bounds) {
        if (probe == null) { probe = new Probe(); }
        if (bounds == null) { bounds = instance.local(probe.bounds, probe.a).mul(placement); }
        if (!Intersector.intersectRayBoundsFast(ray, bounds)) { return Float.POSITIVE_INFINITY; }
        float nearest = Float.POSITIVE_INFINITY;
        var joints = instance.joints();
        for (int i = 0; i < joints.size();) {
            var node = joints.get(i);
            probe.world.set(placement).mul(node.globalTransform);
            if (Math.abs(probe.world.det()) < .0000001f) {
                i = node.after();
                continue;
            }
            if (!node.parts.isEmpty()) { nearest = Math.min(nearest, probe.distance(node, ray)); }
            i++;
        }
        return nearest;
    }

    /** Length-weighted centre of the posed mesh's intersection with a horizontal water surface. */
    boolean waterline(UnitPose instance, String location, float level, Vector3 result) {
        var vertices = new Vector3[] { new Vector3(), new Vector3(), new Vector3() };
        var cuts = new Vector3[] { new Vector3(), new Vector3() };
        var world = new Matrix4();
        float[] length = { 0 };
        result.setZero();
        instance.forParts(location, (node, part) -> {
            if (!part.enabled()) { return; }
            node.world(world);
            var geometry = part.geometry();
            int end = part.first() + part.count();
            for (int index = part.first(); index + 2 < end; index += 3) {
                for (int corner = 0; corner < 3; corner++) { vertex(geometry, index + corner, vertices[corner]); vertices[corner].mul(world); }
                int crossings = 0;
                for (int edge = 0; edge < 3 && crossings < 2; edge++) {
                    Vector3 a = vertices[edge], b = vertices[(edge + 1) % 3];
                    if ((a.z < level) == (b.z < level) || Math.abs(a.z - b.z) < .00001f) { continue; }
                    cuts[crossings++].set(a).lerp(b, (level - a.z) / (b.z - a.z));
                }
                if (crossings == 2) {
                    float weight = cuts[0].dst(cuts[1]);
                    result.mulAdd(cuts[0], weight * .5f).mulAdd(cuts[1], weight * .5f);
                    length[0] += weight;
                }
            }
        });
        if (length[0] == 0) { return false; }
        result.scl(1 / length[0]);
        return true;
    }

    /** Render-thread scratch. Each node finishes its triangles before the children reuse the same transforms. */
    private final class Probe {
        final BoundingBox bounds = new BoundingBox();
        final Matrix4 world = new Matrix4(), inverse = new Matrix4();
        final Ray local = new Ray();
        final Vector3 a = new Vector3(), b = new Vector3(), c = new Vector3(), hit = new Vector3();

        float distance(UnitPose.Joint node, Ray ray) {
            // Transform the direction as a vector. Subtracting two distant transformed points loses
            // enough precision to miss narrow silhouettes with a long camera ray.
            inverse.set(world).inv();
            local.origin.set(ray.origin).mul(inverse);
            local.direction.set(ray.direction).rot(inverse).nor();
            float span = Math.abs(local.origin.x) + Math.abs(local.origin.y) + Math.abs(local.origin.z);
            float nearest = Float.POSITIVE_INFINITY;
            for (int p = 0; p < node.parts.size(); p++) {
                var part = node.parts.get(p);
                if (!part.drawn()) { continue; }
                // Slab and triangle intersections round differently at a grazing edge. Widen only the
                // rejection box by a few float steps at the scale of this local ray and part.
                var center = part.range.center;
                var half = part.range.halfExtents;
                float pad = 16 * Math.ulp(span + Math.abs(center.x) + Math.abs(center.y) + Math.abs(center.z)
                      + half.x + half.y + half.z);
                bounds.min.set(center).sub(half).sub(pad, pad, pad);
                bounds.max.set(center).add(half).add(pad, pad, pad);
                if (!Intersector.intersectRayBoundsFast(local, bounds)) { continue; }
                var geometry = part.geometry();
                int end = part.first() + part.count();
                for (int index = part.first(); index + 2 < end; index += 3) {
                    vertex(geometry, index, a);
                    vertex(geometry, index + 1, b);
                    vertex(geometry, index + 2, c);
                    if (Intersector.intersectRayTriangle(local, a, b, c, hit)) {
                        nearest = Math.min(nearest, ray.origin.dst2(hit.mul(world)));
                    }
                }
            }
            return nearest;
        }
    }

    private static void vertex(UnitGeometry geometry, int index, Vector3 point) {
        int at = geometry.offset(index) + geometry.position();
        point.set(geometry.vertices()[at], geometry.vertices()[at + 1], geometry.vertices()[at + 2]);
    }
}
