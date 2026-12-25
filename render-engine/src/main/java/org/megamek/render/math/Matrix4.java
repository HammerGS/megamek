/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import java.util.Arrays;

/**
 * Column-major transform, stored in the order used by shaders and glTF. Model transforms are usually
 * affine. They avoid the fourth row of the matrix product and never need a temporary matrix.
 */
public final class Matrix4 {
    public static final int M00 = 0, M01 = 4, M02 = 8, M03 = 12;
    public static final int M10 = 1, M11 = 5, M12 = 9, M13 = 13;
    public static final int M20 = 2, M21 = 6, M22 = 10, M23 = 14;
    public static final int M30 = 3, M31 = 7, M32 = 11, M33 = 15;
    public final float[] val = new float[16];

    public Matrix4() { idt(); }
    public Matrix4(Matrix4 source) { set(source); }
    public Matrix4(float[] source) { set(source); }
    public Matrix4(Quaternion rotation) { set(Vector3.Zero, rotation); }

    public Matrix4(Vector3 position, Quaternion rotation, Vector3 scale) {
        set(position, rotation, scale);
    }

    public Matrix4 cpy() { return new Matrix4(this); }
    public Matrix4 set(Matrix4 source) { return set(source.val); }

    public Matrix4 set(float[] source) {
        System.arraycopy(source, 0, val, 0, 16);
        return this;
    }

    public Matrix4 idt() { return setToScaling(1, 1, 1); }
    public Matrix4 setToScaling(Vector3 scale) { return setToScaling(scale.x, scale.y, scale.z); }

    public Matrix4 setToScaling(float x, float y, float z) {
        Arrays.fill(val, 0);
        val[M00] = x;
        val[M11] = y;
        val[M22] = z;
        val[M33] = 1;
        return this;
    }

    public Matrix4 setToTranslation(Vector3 v) { return setToTranslation(v.x, v.y, v.z); }
    public Matrix4 setToTranslation(float x, float y, float z) { return idt().setTranslation(x, y, z); }
    public Matrix4 setTranslation(Vector3 v) { return setTranslation(v.x, v.y, v.z); }

    public Matrix4 setTranslation(float x, float y, float z) {
        val[M03] = x;
        val[M13] = y;
        val[M23] = z;
        return this;
    }

    public Vector3 getTranslation(Vector3 out) { return out.set(val[M03], val[M13], val[M23]); }

    /** Absolute lengths of the three local axes, including any rotation. */
    public float getScaleX() { return Vector3.len(val[M00], val[M10], val[M20]); }
    public float getScaleY() { return Vector3.len(val[M01], val[M11], val[M21]); }
    public float getScaleZ() { return Vector3.len(val[M02], val[M12], val[M22]); }
    public Vector3 getScale(Vector3 out) { return out.set(getScaleX(), getScaleY(), getScaleZ()); }

    public Quaternion getRotation(Quaternion out) { return getRotation(out, false); }

    public Quaternion getRotation(Quaternion out, boolean normalizeAxes) {
        if (!normalizeAxes) {
            return out.setFromAxes(val[M00], val[M01], val[M02], val[M10], val[M11], val[M12],
                  val[M20], val[M21], val[M22]);
        }
        float x = 1 / getScaleX(), y = 1 / getScaleY(), z = 1 / getScaleZ();
        return out.setFromAxes(val[M00] * x, val[M01] * y, val[M02] * z, val[M10] * x, val[M11] * y, val[M12] * z,
              val[M20] * x, val[M21] * y, val[M22] * z);
    }

    public Matrix4 set(Vector3 position, Quaternion rotation) {
        return set(position, rotation, 1, 1, 1);
    }

    public Matrix4 set(Vector3 position, Quaternion rotation, Vector3 scale) {
        return set(position, rotation, scale.x, scale.y, scale.z);
    }

    private Matrix4 set(Vector3 position, Quaternion q, float sx, float sy, float sz) {
        float xx = q.x * q.x, yy = q.y * q.y, zz = q.z * q.z;
        float xy = q.x * q.y, yz = q.y * q.z, xz = q.x * q.z;
        float wx = q.w * q.x, wy = q.w * q.y, wz = q.w * q.z;
        val[M00] = (1 - 2 * (yy + zz)) * sx;
        val[M10] = 2 * (xy + wz) * sx;
        val[M20] = 2 * (xz - wy) * sx;
        val[M01] = 2 * (xy - wz) * sy;
        val[M11] = (1 - 2 * (xx + zz)) * sy;
        val[M21] = 2 * (yz + wx) * sy;
        val[M02] = 2 * (xz + wy) * sz;
        val[M12] = 2 * (yz - wx) * sz;
        val[M22] = (1 - 2 * (xx + yy)) * sz;
        val[M30] = val[M31] = val[M32] = 0;
        val[M33] = 1;
        return setTranslation(position);
    }

    public Matrix4 setToRotation(Vector3 axis, float degrees) {
        return set(Vector3.Zero, new Quaternion(axis, degrees));
    }

    /** Add a world-space displacement without rotating it. */
    public Matrix4 trn(float x, float y, float z) {
        val[M03] += x;
        val[M13] += y;
        val[M23] += z;
        return this;
    }

    public Matrix4 trn(Vector3 v) { return trn(v.x, v.y, v.z); }
    public Matrix4 translate(Vector3 v) { return translate(v.x, v.y, v.z); }

    /** Postmultiply by a local translation. */
    public Matrix4 translate(float x, float y, float z) {
        for (int i = 0; i < 4; i++) {
            val[i + 12] = val[i] * x + val[i + 4] * y + val[i + 8] * z + val[i + 12];
        }
        return this;
    }

    public Matrix4 scale(float x, float y, float z) {
        for (int i = 0; i < 4; i++) {
            val[i] *= x;
            val[i + 4] *= y;
            val[i + 8] *= z;
        }
        return this;
    }

    public Matrix4 rotate(Vector3 axis, float degrees) {
        return rotate(axis.x, axis.y, axis.z, degrees);
    }

    public Matrix4 rotate(float x, float y, float z, float degrees) {
        return degrees == 0 ? this : rotate(new Quaternion().setFromAxisRad(x, y, z, degrees * MathUtils.degreesToRadians));
    }

    public Matrix4 rotateRad(Vector3 axis, float radians) {
        return radians == 0 ? this : rotate(new Quaternion().setFromAxisRad(axis, radians));
    }

    public Matrix4 rotate(Quaternion q) {
        float xx = 2 * q.x * q.x, yy = 2 * q.y * q.y, zz = 2 * q.z * q.z;
        float xy = 2 * q.x * q.y, yz = 2 * q.y * q.z, xz = 2 * q.x * q.z;
        float wx = 2 * q.w * q.x, wy = 2 * q.w * q.y, wz = 2 * q.w * q.z;
        for (int i = 0; i < 4; i++) {
            float x = val[i], y = val[i + 4], z = val[i + 8];
            val[i]     = x * (1 - (yy + zz)) + y * (xy + wz) + z * (xz - wy);
            val[i + 4] = x * (xy - wz) + y * (1 - (xx + zz)) + z * (yz + wx);
            val[i + 8] = x * (xz + wy) + y * (yz - wx) + z * (1 - (xx + yy));
        }
        return this;
    }

    public Matrix4 mul(Matrix4 right) {
        mul(val, right.val);
        return this;
    }

    public Matrix4 mulLeft(Matrix4 left) {
        product(left.val, val, val);
        return this;
    }

    public static void mul(float[] left, float[] right) { product(left, right, left); }

    private static boolean affine(float[] m) {
        return m[3] == 0 && m[7] == 0 && m[11] == 0 && m[15] == 1;
    }

    /** Either operand may be the destination. Read all columns of b before writing the first row. */
    private static void product(float[] a, float[] b, float[] out) {
        float b00 = b[0], b01 = b[4], b02 = b[8], b03 = b[12];
        float b10 = b[1], b11 = b[5], b12 = b[9], b13 = b[13];
        float b20 = b[2], b21 = b[6], b22 = b[10], b23 = b[14];
        if (affine(a) && affine(b)) {
            for (int i = 0; i < 3; i++) {
                float x = a[i], y = a[i + 4], z = a[i + 8];
                out[i] = x * b00 + y * b10 + z * b20;
                out[i + 4] = x * b01 + y * b11 + z * b21;
                out[i + 8] = x * b02 + y * b12 + z * b22;
                out[i + 12] = x * b03 + y * b13 + z * b23 + a[i + 12];
            }
        } else {
            float b30 = b[3], b31 = b[7], b32 = b[11], b33 = b[15];
            for (int i = 0; i < 4; i++) {
                float x = a[i], y = a[i + 4], z = a[i + 8], w = a[i + 12];
                out[i] = x * b00 + y * b10 + z * b20 + w * b30;
                out[i + 4] = x * b01 + y * b11 + z * b21 + w * b31;
                out[i + 8] = x * b02 + y * b12 + z * b22 + w * b32;
                out[i + 12] = x * b03 + y * b13 + z * b23 + w * b33;
            }
        }
    }

    public Matrix4 tra() {
        for (int i = 0; i < 3; i++) {
            for (int j = i + 1; j < 4; j++) {
                float swap = val[i * 4 + j];
                val[i * 4 + j] = val[j * 4 + i];
                val[j * 4 + i] = swap;
            }
        }
        return this;
    }

    public float det3x3() {
        return val[0] * (val[5] * val[10] - val[9] * val[6])
              - val[4] * (val[1] * val[10] - val[9] * val[2])
              + val[8] * (val[1] * val[6] - val[5] * val[2]);
    }

    public float det() { return affine(val) ? det3x3() : (float) determinant(val, false); }

    public Matrix4 inv() {
        if (!inv(val)) { throw new ArithmeticException("Singular transformation"); }
        return this;
    }

    /** On a singular matrix leave the input untouched. */
    public static boolean inv(float[] matrix) { return determinant(matrix, true) != 0; }

    // Reuse the twelve two-row minors for the adjugate. Double intermediates keep the distant plane
    // stable when a perspective camera sits thousands of world units away from the origin.
    private static double determinant(float[] m, boolean invert) {
        double a = m[0], b = m[4], c = m[8], d = m[12];
        double e = m[1], f = m[5], g = m[9], h = m[13];
        double i = m[2], j = m[6], k = m[10], l = m[14];
        double p = m[3], q = m[7], r = m[11], s = m[15];
        double ab = a * f - b * e, ac = a * g - c * e, ad = a * h - d * e;
        double bc = b * g - c * f, bd = b * h - d * f, cd = c * h - d * g;
        double ij = i * q - j * p, ik = i * r - k * p, il = i * s - l * p;
        double jk = j * r - k * q, jl = j * s - l * q, kl = k * s - l * r;
        double det = ab * kl - ac * jl + ad * jk + bc * il - bd * ik + cd * ij;
        if (!invert || det == 0) { return det; }
        double scale = 1 / det;
        m[0]  = (float) ((f * kl - g * jl + h * jk) * scale);
        m[1]  = (float) ((-e * kl + g * il - h * ik) * scale);
        m[2]  = (float) ((e * jl - f * il + h * ij) * scale);
        m[3]  = (float) ((-e * jk + f * ik - g * ij) * scale);
        m[4]  = (float) ((-b * kl + c * jl - d * jk) * scale);
        m[5]  = (float) ((a * kl - c * il + d * ik) * scale);
        m[6]  = (float) ((-a * jl + b * il - d * ij) * scale);
        m[7]  = (float) ((a * jk - b * ik + c * ij) * scale);
        m[8]  = (float) ((q * cd - r * bd + s * bc) * scale);
        m[9]  = (float) ((-p * cd + r * ad - s * ac) * scale);
        m[10] = (float) ((p * bd - q * ad + s * ab) * scale);
        m[11] = (float) ((-p * bc + q * ac - r * ab) * scale);
        m[12] = (float) ((-j * cd + k * bd - l * bc) * scale);
        m[13] = (float) ((i * cd - k * ad + l * ac) * scale);
        m[14] = (float) ((-i * bd + j * ad - l * ab) * scale);
        m[15] = (float) ((i * bc - j * ac + k * ab) * scale);
        return det;
    }

    /** Right-handed view space, camera facing negative Z. */
    public Matrix4 setToLookAt(Vector3 direction, Vector3 up) {
        var forward = direction.cpy().nor();
        var side = forward.cpy().crs(up).nor();
        var vertical = side.cpy().crs(forward).nor();
        val[0] = side.x;      val[4] = side.y;      val[8]  = side.z;
        val[1] = vertical.x;  val[5] = vertical.y;  val[9]  = vertical.z;
        val[2] = -forward.x;  val[6] = -forward.y;  val[10] = -forward.z;
        val[3] = val[7] = val[11] = 0;
        val[12] = val[13] = val[14] = 0;
        val[15] = 1;
        return this;
    }

    public Matrix4 setToLookAt(Vector3 eye, Vector3 target, Vector3 up) {
        return setToLookAt(target.cpy().sub(eye), up).translate(-eye.x, -eye.y, -eye.z);
    }

    // Picking and frustum culling operate in symmetric clip space. VulkanCamera applies the depth
    // remap and viewport orientation when uploading the view to the GPU.
    public Matrix4 setToOrtho(float left, float right, float bottom, float top, float near, float far) {
        setToScaling(2f / (right - left), 2f / (top - bottom), -2f / (far - near));
        return setTranslation(-(right + left) / (right - left), -(top + bottom) / (top - bottom),
              -(far + near) / (far - near));
    }

    public Matrix4 setToProjection(float near, float far, float verticalDegrees, float aspect) {
        float focal = (float) (1 / Math.tan(verticalDegrees * (Math.PI / 360)));
        setToScaling(focal / aspect, focal, (far + near) / (near - far));
        val[M23] = 2 * far * near / (near - far);
        val[M32] = -1;
        val[M33] = 0;
        return this;
    }
}
