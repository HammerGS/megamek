/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** A point lies on the plane when dot(normal, point) + d is zero. */
public final class Plane {
    public final Vector3 normal = new Vector3();
    public float d;

    Plane() { }

    public Plane(Vector3 normal, float d) {
        this.normal.set(normal).nor();
        this.d = d;
    }

    public void set(Vector3 a, Vector3 b, Vector3 c) {
        normal.set(a).sub(b).crs(b.x - c.x, b.y - c.y, b.z - c.z).nor();
        d = -normal.dot(a);
    }

    public float distance(Vector3 point) { return normal.dot(point) + d; }
}
