/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Convex footprint, kept in local coordinates until its placement changes. */
public final class Polygon {
    private final float[] local;
    private final float[] world;
    private float x, y, rotation;
    private boolean dirty = true;

    public Polygon(float[] vertices) {
        local = vertices;
        world = new float[vertices.length];
    }

    public float[] getVertices() { return local; }
    public float getRotation() { return rotation; }

    public void setRotation(float degrees) {
        if (rotation != degrees) {
            rotation = degrees;
            dirty = true;
        }
    }

    public void setPosition(float x, float y) {
        if (this.x != x || this.y != y) {
            this.x = x;
            this.y = y;
            dirty = true;
        }
    }

    public float[] getTransformedVertices() {
        if (dirty) {
            float c = MathUtils.cosDeg(rotation), s = MathUtils.sinDeg(rotation);
            for (int i = 0; i < local.length; i += 2) {
                float u = local[i], v = local[i + 1];
                world[i] = x + (c * u - s * v);
                world[i + 1] = y + (s * u + c * v);
            }
            dirty = false;
        }
        return world;
    }

    /** Signed area is invariant under the footprint's rigid transform. */
    public float area() {
        float sum = 0;
        for (int i = 0, j = local.length - 2; i < local.length; j = i, i += 2) {
            sum += local[j] * local[i + 1] - local[j + 1] * local[i];
        }
        return sum * .5f;
    }
}
