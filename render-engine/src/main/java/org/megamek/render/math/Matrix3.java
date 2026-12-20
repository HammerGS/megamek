/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Column-major linear transform used for the inverse transpose of model normals. */
public final class Matrix3 {
    public final float[] val = { 1, 0, 0, 0, 1, 0, 0, 0, 1 };

    public Matrix3() { }
    public Matrix3(Matrix3 other) { System.arraycopy(other.val, 0, val, 0, 9); }

    public Matrix3 set(Matrix4 frame) {
        for (int i = 0; i < 3; i++) { System.arraycopy(frame.val, 4 * i, val, 3 * i, 3); }
        return this;
    }

    public Matrix3 transpose() {
        float upper = val[1];
        val[1] = val[3];
        val[3] = upper;
        upper = val[2];
        val[2] = val[6];
        val[6] = upper;
        upper = val[5];
        val[5] = val[7];
        val[7] = upper;
        return this;
    }

    public Matrix3 inv() {
        float a = val[0], b = val[3], c = val[6];
        float d = val[1], e = val[4], f = val[7];
        float g = val[2], h = val[5], i = val[8];
        float x = e * i - f * h, y = f * g - d * i, z = d * h - e * g;
        float det = a * x + b * y + c * z;
        if (det == 0) { throw new ArithmeticException("Singular normal transform"); }
        float r = 1 / det;
        val[0] = x * r;
        val[1] = y * r;
        val[2] = z * r;
        val[3] = (c * h - b * i) * r;
        val[4] = (a * i - c * g) * r;
        val[5] = (b * g - a * h) * r;
        val[6] = (b * f - c * e) * r;
        val[7] = (c * d - a * f) * r;
        val[8] = (a * e - b * d) * r;
        return this;
    }
}
