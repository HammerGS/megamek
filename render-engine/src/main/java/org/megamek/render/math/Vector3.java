/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Mutable point or direction. Transforms update the receiver and use no shared scratch objects. */
public final class Vector3 {
    public static final Vector3 X = new Vector3(1, 0, 0);
    public static final Vector3 Y = new Vector3(0, 1, 0);
    public static final Vector3 Z = new Vector3(0, 0, 1);
    public static final Vector3 Zero = new Vector3();

    public float x, y, z;

    public Vector3() { }
    public Vector3(float x, float y, float z) { set(x, y, z); }
    public Vector3(Vector3 v) { set(v); }
    public Vector3(float[] v) { set(v[0], v[1], v[2]); }

    public Vector3 cpy() { return new Vector3(this); }
    public Vector3 setZero() { return set(0, 0, 0); }
    public Vector3 set(Vector3 v) { return set(v.x, v.y, v.z); }

    public Vector3 set(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
        return this;
    }

    public Vector3 add(Vector3 v) { return add(v.x, v.y, v.z); }
    public Vector3 add(float x, float y, float z) { return set(this.x + x, this.y + y, this.z + z); }
    public Vector3 sub(Vector3 v) { return sub(v.x, v.y, v.z); }
    public Vector3 sub(float x, float y, float z) { return set(this.x - x, this.y - y, this.z - z); }
    public Vector3 scl(float scale) { return scl(scale, scale, scale); }
    public Vector3 scl(Vector3 v) { return scl(v.x, v.y, v.z); }
    public Vector3 scl(float x, float y, float z) { return set(this.x * x, this.y * y, this.z * z); }

    public Vector3 mulAdd(Vector3 direction, float amount) {
        return add(direction.x * amount, direction.y * amount, direction.z * amount);
    }

    public Vector3 lerp(Vector3 to, float t) {
        return add(t * (to.x - x), t * (to.y - y), t * (to.z - z));
    }

    public float dot(Vector3 v) { return dot(v.x, v.y, v.z); }
    public float dot(float x, float y, float z) { return this.x * x + this.y * y + this.z * z; }
    public Vector3 crs(Vector3 v) { return crs(v.x, v.y, v.z); }

    public Vector3 crs(float x, float y, float z) {
        return set(this.y * z - this.z * y, this.z * x - this.x * z, this.x * y - this.y * x);
    }

    public static float len2(float x, float y, float z) { return x * x + y * y + z * z; }
    public static float len(float x, float y, float z) { return (float) Math.sqrt(len2(x, y, z)); }
    public float len2() { return len2(x, y, z); }
    public float len() { return len(x, y, z); }
    public boolean isZero() { return x == 0 && y == 0 && z == 0; }
    public boolean isZero(float squaredTolerance) { return len2() < squaredTolerance; }

    public Vector3 nor() {
        float d = len2();
        return d == 1 || d == 0 ? this : scl(1 / (float) Math.sqrt(d));
    }

    public Vector3 limit(float length) {
        float d = len2();
        return d <= length * length ? this : scl((float) Math.sqrt(length * length / d));
    }

    public static float dst2(float x, float y, float z, float u, float v, float w) {
        return len2(x - u, y - v, z - w);
    }

    public static float dst(float x, float y, float z, float u, float v, float w) {
        return len(x - u, y - v, z - w);
    }

    public float dst2(float x, float y, float z) { return dst2(this.x, this.y, this.z, x, y, z); }
    public float dst2(Vector3 v) { return dst2(v.x, v.y, v.z); }
    public float dst(float x, float y, float z) { return dst(this.x, this.y, this.z, x, y, z); }
    public float dst(Vector3 v) { return dst(v.x, v.y, v.z); }

    /** Point transform with an implicit fourth component of one. */
    public Vector3 mul(Matrix4 matrix) {
        float[] m = matrix.val;
        return set(x * m[0] + y * m[4] + z * m[8] + m[12],
              x * m[1] + y * m[5] + z * m[9] + m[13],
              x * m[2] + y * m[6] + z * m[10] + m[14]);
    }

    public Vector3 prj(Matrix4 matrix) {
        float[] m = matrix.val;
        float inverseW = 1f / (x * m[3] + y * m[7] + z * m[11] + m[15]);
        return mul(matrix).scl(inverseW);
    }

    /** Direction transform without translation. */
    public Vector3 rot(Matrix4 matrix) {
        float[] m = matrix.val;
        return set(x * m[0] + y * m[4] + z * m[8],
              x * m[1] + y * m[5] + z * m[9],
              x * m[2] + y * m[6] + z * m[10]);
    }

    /** Inverse direction transform for an orthonormal frame. */
    public Vector3 unrotate(Matrix4 matrix) {
        float[] m = matrix.val;
        return set(x * m[0] + y * m[1] + z * m[2],
              x * m[4] + y * m[5] + z * m[6],
              x * m[8] + y * m[9] + z * m[10]);
    }

    public Vector3 mul(Matrix3 matrix) {
        float[] m = matrix.val;
        return set(x * m[0] + y * m[3] + z * m[6],
              x * m[1] + y * m[4] + z * m[7],
              x * m[2] + y * m[5] + z * m[8]);
    }

    public Vector3 mul(Quaternion rotation) { return rotation.transform(this); }

    public Vector3 rotate(Vector3 axis, float degrees) {
        return rotateRad(axis, degrees * MathUtils.degreesToRadians);
    }

    public Vector3 rotateRad(Vector3 axis, float radians) {
        return new Quaternion().setFromAxisRad(axis, radians).transform(this);
    }

    public boolean epsilonEquals(Vector3 v, float tolerance) {
        return epsilonEquals(v.x, v.y, v.z, tolerance);
    }

    public boolean epsilonEquals(float x, float y, float z, float tolerance) {
        return Math.abs(this.x - x) <= tolerance && Math.abs(this.y - y) <= tolerance
              && Math.abs(this.z - z) <= tolerance;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Vector3 v && Float.compare(x, v.x) == 0 && Float.compare(y, v.y) == 0
              && Float.compare(z, v.z) == 0;
    }

    @Override
    public int hashCode() { return (31 * Float.hashCode(x) + Float.hashCode(y)) * 31 + Float.hashCode(z); }

    @Override
    public String toString() { return "(" + x + "," + y + "," + z + ")"; }
}
