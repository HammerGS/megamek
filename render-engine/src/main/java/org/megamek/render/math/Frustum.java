/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Six inward facing planes ordered near, far, left, right, top and bottom. */
public final class Frustum {
    public final Plane[] planes = new Plane[6];
    public final Vector3[] planePoints = new Vector3[8];

    public Frustum() {
        for (int i = 0; i < planes.length; i++) { planes[i] = new Plane(); }
        for (int i = 0; i < planePoints.length; i++) { planePoints[i] = new Vector3(); }
    }

    public boolean pointInFrustum(Vector3 point) { return sphereInFrustum(point, 0); }

    public boolean sphereInFrustum(Vector3 center, float radius) {
        for (Plane plane : planes) {
            if (plane.distance(center) < -radius) { return false; }
        }
        return true;
    }

    /** The most positive corner must reach each plane. No corner array or intermediate box is needed. */
    public boolean boundsInFrustum(BoundingBox bounds) {
        var min = bounds.min;
        var max = bounds.max;
        for (Plane plane : planes) {
            var n = plane.normal;
            if (n.dot(n.x < 0 ? min.x : max.x, n.y < 0 ? min.y : max.y, n.z < 0 ? min.z : max.z) + plane.d < 0) {
                return false;
            }
        }
        return true;
    }
}
