/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Axis-aligned extents. Only the two corners are stored, so they can be edited directly. */
public final class BoundingBox {
    public final Vector3 min = new Vector3();
    public final Vector3 max = new Vector3();

    public BoundingBox() { }
    public BoundingBox(BoundingBox source) { set(source); }
    public BoundingBox(Vector3 a, Vector3 b) { set(a, b); }

    public BoundingBox set(BoundingBox source) {
        min.set(source.min);
        max.set(source.max);
        return this;
    }

    public BoundingBox set(Vector3 a, Vector3 b) {
        float x = Math.max(a.x, b.x), y = Math.max(a.y, b.y), z = Math.max(a.z, b.z);
        min.set(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.min(a.z, b.z));
        max.set(x, y, z);
        return this;
    }

    /** Empty accumulator for an unknown first point. */
    public BoundingBox inf() {
        min.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        max.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        return this;
    }

    public boolean isValid() { return min.x <= max.x && min.y <= max.y && min.z <= max.z; }
    public float getWidth() { return max.x - min.x; }
    public float getHeight() { return max.y - min.y; }
    public float getDepth() { return max.z - min.z; }
    public float getCenterX() { return (min.x + max.x) * .5f; }
    public float getCenterY() { return (min.y + max.y) * .5f; }
    public float getCenterZ() { return (min.z + max.z) * .5f; }
    public Vector3 getCenter(Vector3 out) { return out.set(getCenterX(), getCenterY(), getCenterZ()); }
    public Vector3 getDimensions(Vector3 out) { return out.set(getWidth(), getHeight(), getDepth()); }

    public BoundingBox ext(Vector3 point) { return ext(point.x, point.y, point.z); }

    public BoundingBox ext(float x, float y, float z) {
        min.set(Math.min(min.x, x), Math.min(min.y, y), Math.min(min.z, z));
        max.set(Math.max(max.x, x), Math.max(max.y, y), Math.max(max.z, z));
        return this;
    }

    public BoundingBox ext(Vector3 center, float radius) {
        return ext(center.x - radius, center.y - radius, center.z - radius)
              .ext(center.x + radius, center.y + radius, center.z + radius);
    }

    public BoundingBox ext(BoundingBox other) {
        return other.isValid() ? ext(other.min).ext(other.max) : this;
    }

    public boolean contains(Vector3 v) {
        return v.x >= min.x && v.x <= max.x && v.y >= min.y && v.y <= max.y && v.z >= min.z && v.z <= max.z;
    }

    public boolean intersects(BoundingBox other) {
        return min.x <= other.max.x && max.x >= other.min.x && min.y <= other.max.y && max.y >= other.min.y
              && min.z <= other.max.z && max.z >= other.min.z;
    }

    /** Replace this box with the bounds of its image under an affine transform. */
    public BoundingBox mul(Matrix4 frame) {
        return transform(this, frame, false);
    }

    /** Include another mesh in its placed frame without copying or changing the mesh bounds. */
    public BoundingBox ext(BoundingBox source, Matrix4 frame) {
        return transform(source, frame, true);
    }

    /** Each affine row selects its own two extreme corners. Read both before writing to allow in-place transforms. */
    private BoundingBox transform(BoundingBox source, Matrix4 frame, boolean extend) {
        if (!source.isValid()) { return this; }
        float[] m = frame.val;
        Vector3 low = source.min, high = source.max;
        float x0 = extreme(m, 0, low, high), y0 = extreme(m, 1, low, high), z0 = extreme(m, 2, low, high);
        float x1 = extreme(m, 0, high, low), y1 = extreme(m, 1, high, low), z1 = extreme(m, 2, high, low);
        if (extend) { return ext(x0, y0, z0).ext(x1, y1, z1); }
        min.set(x0, y0, z0);
        max.set(x1, y1, z1);
        return this;
    }

    private static float extreme(float[] m, int i, Vector3 positive, Vector3 negative) {
        float x = m[i], y = m[i + 4], z = m[i + 8];
        return x * (x < 0 ? negative.x : positive.x) + y * (y < 0 ? negative.y : positive.y)
              + z * (z < 0 ? negative.z : positive.z) + m[i + 12];
    }
}
