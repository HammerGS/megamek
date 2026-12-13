/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.board.Coords;

/** A clipped cell selects its visible shell. Only the authored roof and exposed floors can support a unit. */
final class VulkanBuildingPick {
    private final Coords owner;
    private final Matrix4 transform, inverse;
    private final BoundingBox bounds;
    private final Faces shell, floors;
    private final List<Vector3> roof;

    VulkanBuildingPick(Coords owner, Matrix4 transform, VulkanModel shell, List<Vector3> roof, VulkanModel floors) {
        this.owner = owner;
        this.transform = new Matrix4(transform);
        inverse = new Matrix4(transform).inv();
        this.shell = Faces.of(shell);
        this.floors = floors == null ? null : Faces.of(floors);
        this.roof = roof;
        bounds = new BoundingBox(shell.box());
        if (floors != null) { bounds.ext(floors.box()); }
        // Support helpers can extend past the visible shell.
        if (roof != null) { roof.forEach(bounds::ext); }
        bounds.mul(transform);
    }

    /** Retain the welded indices and positions alone after upload. */
    private record Faces(float[] xyz, int[] indices) {
        static Faces of(VulkanModel model) {
            var positions = new float[model.vertices().length / RigidGlb.STRIDE * 3];
            for (int at = 0, src = 0; at < positions.length; at += 3, src += RigidGlb.STRIDE) {
                System.arraycopy(model.vertices(), src, positions, at, 3);
            }
            return new Faces(positions, model.indices());
        }

        private Vector3 vertex(int index, Vector3 target) {
            int at = 3 * indices[index];
            return target.set(xyz[at], xyz[at + 1], xyz[at + 2]);
        }

        /** Two-sided Möller–Trumbore. A vertical ray coplanar with a thin slab edge must pass through it.
         * Intersector's coplanar fallback can otherwise return the ray origin far above the building. */
        float distance(Ray ray) {
            var a = new Vector3();
            var ab = new Vector3();
            var ac = new Vector3();
            var p = new Vector3();
            float nearest = Float.POSITIVE_INFINITY;
            for (int i = 0; i < indices.length; i += 3) {
                vertex(i, a);
                vertex(i + 1, ab).sub(a);
                vertex(i + 2, ac).sub(a);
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

    BoardGeometry.Hit pick(Ray ray, boolean visible, BoardGeometry.Hit nearest) {
        if ((!visible && roof == null) || !Intersector.intersectRayBoundsFast(ray, bounds)) { return nearest; }
        var local = new Ray();
        local.origin.set(ray.origin).mul(inverse);
        local.direction.set(ray.direction).rot(inverse).nor();
        var hit = new Vector3();
        float t = visible ? shell.distance(local) : Float.POSITIVE_INFINITY;
        if (!visible && !roof.isEmpty() && Intersector.intersectRayTriangles(local, roof, hit)) {
            t = local.origin.dst(hit);
        }
        if (floors != null) { t = Math.min(t, floors.distance(local)); }
        if (!Float.isFinite(t)) { return nearest; }
        float distance = ray.origin.dst2(local.getEndPoint(hit, t).mul(transform));
        if (nearest != null && distance >= nearest.distance()) { return nearest; }
        return new BoardGeometry.Hit(owner, distance, false, roof == null ? "ground" : "building");
    }
}
