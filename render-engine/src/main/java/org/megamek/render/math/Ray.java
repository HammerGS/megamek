/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** A half-line with unit direction, for picking in a world or model frame. */
public final class Ray {
    public final Vector3 origin = new Vector3();
    public final Vector3 direction = new Vector3();

    public Ray() { }

    public Ray(Vector3 origin, Vector3 direction) {
        this.origin.set(origin);
        this.direction.set(direction).nor();
    }

    public Ray mul(Matrix4 transform) {
        origin.mul(transform);
        direction.rot(transform).nor();
        return this;
    }

    public Vector3 getEndPoint(Vector3 out, float distance) {
        return out.set(origin).mulAdd(direction, distance);
    }

    @Override
    public String toString() { return origin + " -> " + direction; }
}
