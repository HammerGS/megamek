/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.board.Coords;

/** Borrowed near geometry, independent of camera LOD. Distinguish authored roof helpers from the visible shell. */
record VulkanBuildingPick(Coords owner, Matrix4 transform, String receiver, BoundingBox bounds, Faces shell,
      List<Vector3> roof, Faces floors) {
    enum Query { IMPACT, SELECTION, FLOOR, PLACEMENT }

    /** The editor also needs the individual piece under the pointer, even in a group with a shared owner. */
    static final class Struck {
        VulkanBuildingPick part;
    }

    VulkanBuildingPick(Coords owner, Matrix4 transform, String receiver, BoundingBox box, Faces shell) {
        this(owner, new Matrix4(transform), receiver, VulkanModel.transformBounds(new BoundingBox(box), transform), shell, null, null);
    }

    VulkanBuildingPick(Coords owner, Matrix4 transform, VulkanModel shell, List<Vector3> roof, VulkanModel floors) {
        this(owner, new Matrix4(transform), roof == null ? "ground" : "building",
              new BoundingBox(shell.box()), Faces.of(shell), roof, floors == null ? null : Faces.of(floors));
        if (floors != null) { bounds.ext(floors.box()); }
        if (roof != null) { roof.forEach(bounds::ext); }
        VulkanModel.transformBounds(bounds, transform);
    }

    /** Parts of one hex are emitted consecutively. Reject a whole plant or kit before testing its individual pieces. */
    static List<Group> groups(List<VulkanBuildingPick> parts) {
        var result = new ArrayList<Group>();
        for (int first = 0; first < parts.size(); ) {
            var part = parts.get(first);
            var box = new BoundingBox(part.bounds);
            int end = first + 1;
            while (end < parts.size()) {
                var next = parts.get(end);
                if (!part.owner.equals(next.owner) || !part.receiver.equals(next.receiver)) { break; }
                box.ext(next.bounds);
                end++;
            }
            result.add(new Group(first, end, box, part.receiver));
            first = end;
        }
        return List.copyOf(result);
    }

    record Group(int first, int end, BoundingBox bounds, String receiver) {
        BoardGeometry.Hit pick(List<VulkanBuildingPick> parts, Ray ray, Query query, BoardGeometry.Hit nearest,
              Struck struck) {
            // Units walk under machinery, but a prop can sit on a tank or industrial platform.
            // Another free-standing decoration never supplies a support plane.
            if (query == Query.SELECTION && "industrial".equals(receiver)
                  || query == Query.FLOOR && !"building".equals(receiver)
                  || query == Query.PLACEMENT && "ground".equals(receiver)
                  || !Intersector.intersectRayBoundsFast(ray, bounds)) { return nearest; }
            var inverse = new Matrix4();
            var local = new Ray();
            var hit = new Vector3();
            float distance = nearest == null ? Float.POSITIVE_INFINITY : nearest.distance();
            for (int i = first; i < end; i++) {
                var part = parts.get(i);
                if (!Intersector.intersectRayBoundsFast(ray, part.bounds)) { continue; }
                inverse.set(part.transform).inv();
                local.origin.set(ray.origin).mul(inverse);
                local.direction.set(ray.direction).rot(inverse).nor();
                float t = part.distance(local, query);
                if (Float.isFinite(t)) {
                    float d = ray.origin.dst2(local.getEndPoint(hit, t).mul(part.transform));
                    if (d < distance) {
                        distance = d;
                        if (struck != null) { struck.part = part; }
                    }
                }
            }
            if (!Float.isFinite(distance) || nearest != null && distance >= nearest.distance()) { return nearest; }
            return new BoardGeometry.Hit(parts.get(first).owner, distance, false, receiver);
        }
    }

    /** Cast only against the requested receiver, including its authored roof helper. */
    float support(float x, float y) {
        if (x < bounds.min.x || x > bounds.max.x || y < bounds.min.y || y > bounds.max.y) {
            return Float.NEGATIVE_INFINITY;
        }
        var inverse = new Matrix4(transform).inv();
        var local = new Ray();
        local.origin.set(x, y, bounds.max.z + 1).mul(inverse);
        local.direction.set(0, 0, -1).rot(inverse).nor();
        float t = distance(local, Query.FLOOR);
        return Float.isFinite(t) ? local.getEndPoint(new Vector3(), t).mul(transform).z : Float.NEGATIVE_INFINITY;
    }

    private float distance(Ray local, Query query) {
        // Placement and live picking can overlap. Avoid Intersector's shared triangle scratch vectors.
        boolean support = query == Query.FLOOR || query == Query.PLACEMENT;
        float t = support && roof != null ? Faces.distance(local, null, roof) : shell.distance(local);
        if (floors != null) { t = Math.min(t, floors.distance(local)); }
        return t;
    }

    /** Retain the welded indices and positions alone after upload. */
    record Faces(float[] xyz, int[] indices) {
        static Faces of(VulkanModel model) {
            var positions = new float[model.vertices().length / RigidGlb.STRIDE * 3];
            for (int at = 0, src = 0; at < positions.length; at += 3, src += RigidGlb.STRIDE) {
                System.arraycopy(model.vertices(), src, positions, at, 3);
            }
            return new Faces(positions, model.indices());
        }

        Vector3 vertex(int index, Vector3 target) {
            int at = 3 * indices[index];
            return target.set(xyz[at], xyz[at + 1], xyz[at + 2]);
        }

        /** Two-sided Möller–Trumbore. A vertical ray coplanar with a thin slab edge must pass through it.
         * Intersector's coplanar fallback can otherwise return the ray origin far above the building. */
        float distance(Ray ray) { return distance(ray, this, null); }

        private static float distance(Ray ray, Faces mesh, List<Vector3> roof) {
            int count = roof == null ? mesh.indices.length : roof.size();
            var a = new Vector3();
            var ab = new Vector3();
            var ac = new Vector3();
            var p = new Vector3();
            float nearest = Float.POSITIVE_INFINITY;
            for (int i = 0; i < count; i += 3) {
                if (roof == null) {
                    mesh.vertex(i, a);
                    mesh.vertex(i + 1, ab).sub(a);
                    mesh.vertex(i + 2, ac).sub(a);
                } else {
                    a.set(roof.get(i));
                    ab.set(roof.get(i + 1)).sub(a);
                    ac.set(roof.get(i + 2)).sub(a);
                }
                p.set(ray.direction).crs(ac);
                float det = ab.dot(p);
                if (Math.abs(det) < 1e-6f) { continue; }
                a.scl(-1).add(ray.origin);
                float u = a.dot(p) / det;
                if (u < 0 || u > 1) { continue; }
                p.set(a).crs(ab);
                float v = ray.direction.dot(p) / det;
                if (v < 0 || u + v > 1) { continue; }
                float t = ac.dot(p) / det;
                if (t >= 0 && t < nearest) { nearest = t; }
            }
            return nearest;
        }
    }
}
