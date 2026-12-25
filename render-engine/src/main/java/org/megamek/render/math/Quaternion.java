/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** A rotation stored in XYZW order, as in glTF. Products compose from right to left. */
public final class Quaternion {
    public float x, y, z, w = 1;

    public Quaternion() { }
    public Quaternion(float x, float y, float z, float w) { set(x, y, z, w); }
    public Quaternion(Vector3 axis, float degrees) { set(axis, degrees); }
    public Quaternion(Quaternion other) { set(other); }

    public Quaternion idt() { return set(0, 0, 0, 1); }
    public Quaternion cpy() { return new Quaternion(this); }
    public Quaternion set(Quaternion q) { return set(q.x, q.y, q.z, q.w); }
    public Quaternion conjugate() { return set(-x, -y, -z, w); }

    public Quaternion set(float x, float y, float z, float w) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.w = w;
        return this;
    }

    public float dot(Quaternion q) { return x * q.x + y * q.y + z * q.z + w * q.w; }

    public Quaternion nor() {
        float d = dot(this);
        if (d != 0 && !MathUtils.isEqual(d, 1)) {
            float length = (float) Math.sqrt(d);
            set(x / length, y / length, z / length, w / length);
        }
        return this;
    }

    public boolean isIdentity() { return isIdentity(MathUtils.EPSILON); }

    public boolean isIdentity(float tolerance) {
        return Math.abs(x) <= tolerance && Math.abs(y) <= tolerance && Math.abs(z) <= tolerance
              && Math.abs(1 - w) <= tolerance;
    }

    public Quaternion set(Vector3 axis, float degrees) {
        return setFromAxisRad(axis, degrees * MathUtils.degreesToRadians);
    }

    public Quaternion setFromAxisRad(Vector3 axis, float radians) {
        return setFromAxisRad(axis.x, axis.y, axis.z, radians);
    }

    /** Keep headings on a full turn so that getAngleAround can recover a joint's authored turn. */
    public Quaternion setFromAxisRad(float x, float y, float z, float radians) {
        float length = Vector3.len(x, y, z);
        if (length == 0) { return idt(); }
        float half = (radians < 0 ? MathUtils.PI2 + radians % MathUtils.PI2 : radians % MathUtils.PI2) * .5f;
        float inv = 1 / length;
        float sin = (float) Math.sin(half);
        return set(x * inv * sin, y * inv * sin, z * inv * sin, (float) Math.cos(half)).nor();
    }

    /** Shortest rotation between two unit directions. Choose a stable perpendicular for opposite vectors. */
    public Quaternion setFromCross(Vector3 from, Vector3 to) {
        float dot = Math.clamp(from.dot(to), -1f, 1f);
        float ax = from.y * to.z - from.z * to.y;
        float ay = from.z * to.x - from.x * to.z;
        float az = from.x * to.y - from.y * to.x;
        if (dot < 0 && ax == 0 && ay == 0 && az == 0) {
            return Math.abs(from.x) < Math.abs(from.z)
                  ? setFromAxisRad(0, from.z, -from.y, MathUtils.PI)
                  : setFromAxisRad(-from.y, from.x, 0, MathUtils.PI);
        }
        return setFromAxisRad(ax, ay, az, (float) Math.acos(dot));
    }

    /** The three orthonormal axes in row order. Use the largest component near a half turn. */
    public Quaternion setFromAxes(float xx, float xy, float xz, float yx, float yy, float yz,
          float zx, float zy, float zz) {
        float trace = xx + yy + zz;
        if (trace >= 0) {
            float root = (float) Math.sqrt(trace + 1);
            float k = .5f / root;
            return set((zy - yz) * k, (xz - zx) * k, (yx - xy) * k, root * .5f);
        }
        if (xx > yy && xx > zz) {
            float root = (float) Math.sqrt(1 + xx - yy - zz);
            float k = .5f / root;
            return set(root * .5f, (xy + yx) * k, (xz + zx) * k, (zy - yz) * k);
        }
        if (yy > zz) {
            float root = (float) Math.sqrt(1 + yy - xx - zz);
            float k = .5f / root;
            return set((xy + yx) * k, root * .5f, (yz + zy) * k, (xz - zx) * k);
        }
        float root = (float) Math.sqrt(1 + zz - xx - yy);
        float k = .5f / root;
        return set((xz + zx) * k, (yz + zy) * k, root * .5f, (yx - xy) * k);
    }

    public float getAngle() {
        float cosine = Math.abs(w) > 1 ? w / (float) Math.sqrt(dot(this)) : w;
        return 2 * (float) Math.acos(Math.clamp(cosine, -1f, 1f)) * MathUtils.radiansToDegrees;
    }

    /** Decompose the twist about a unit axis, in degrees. */
    public float getAngleAround(Vector3 axis) {
        float projected = axis.dot(x, y, z);
        float length2 = projected * projected + w * w;
        if (length2 <= MathUtils.EPSILON || projected == 0) { return 0; }
        float cosine = (projected < 0 ? -w : w) / (float) Math.sqrt(length2);
        return 2 * (float) Math.acos(Math.clamp(cosine, -1f, 1f)) * MathUtils.radiansToDegrees;
    }

    public Quaternion mul(Quaternion q) { return mul(q.x, q.y, q.z, q.w); }
    public Quaternion mulLeft(Quaternion q) { return mulLeft(q.x, q.y, q.z, q.w); }

    public Quaternion mul(float x, float y, float z, float w) {
        return product(this.x, this.y, this.z, this.w, x, y, z, w);
    }

    public Quaternion mulLeft(float x, float y, float z, float w) {
        return product(x, y, z, w, this.x, this.y, this.z, this.w);
    }

    private Quaternion product(float x, float y, float z, float w, float a, float b, float c, float d) {
        return set(w * a + x * d + y * c - z * b, w * b + y * d + z * a - x * c,
              w * c + z * d + x * b - y * a, w * d - x * a - y * b - z * c);
    }

    /** Rotate in place, using the vector part of q v q*. */
    public Vector3 transform(Vector3 v) {
        float vx = v.x, vy = v.y, vz = v.z;
        float tx = 2 * (y * vz - z * vy), ty = 2 * (z * vx - x * vz), tz = 2 * (x * vy - y * vx);
        return v.set(vx + w * tx + (y * tz - z * ty), vy + w * ty + (z * tx - x * tz),
              vz + w * tz + (x * ty - y * tx));
    }

    public Quaternion slerp(Quaternion target, float t) {
        float dot = dot(target), cosine = Math.abs(dot);
        float a = 1 - t, b = t;
        if (cosine < .9995f) {
            double angle = Math.acos(cosine);
            double scale = 1 / Math.sin(angle);
            a = (float) (Math.sin(a * angle) * scale);
            b = (float) (Math.sin(b * angle) * scale);
        }
        if (dot < 0) { b = -b; }
        return set(a * x + b * target.x, a * y + b * target.y, a * z + b * target.z, a * w + b * target.w).nor();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Quaternion q && Float.compare(x, q.x) == 0 && Float.compare(y, q.y) == 0
              && Float.compare(z, q.z) == 0 && Float.compare(w, q.w) == 0;
    }

    @Override
    public int hashCode() {
        return ((31 * Float.hashCode(x) + Float.hashCode(y)) * 31 + Float.hashCode(z)) * 31 + Float.hashCode(w);
    }
}
