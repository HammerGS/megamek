/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/**
 * A flat transform a holder may change in place: a point (x, y) goes to
 * (m00 x + m01 y + m02, m10 x + m11 y + m12).
 */
public final class Affine {
    public float m00 = 1;
    public float m01;
    public float m02;
    public float m10;
    public float m11 = 1;
    public float m12;

    /** Leaves every point where it is. */
    public Affine idt() {
        m00 = 1;
        m01 = 0;
        m02 = 0;
        m10 = 0;
        m11 = 1;
        m12 = 0;
        return this;
    }

    public Affine set(Affine other) {
        m00 = other.m00;
        m01 = other.m01;
        m02 = other.m02;
        m10 = other.m10;
        m11 = other.m11;
        m12 = other.m12;
        return this;
    }

    /** A box of this size, from its lower left corner, onto the square from -1 to 1 that a batch's surface spans. */
    public Affine setToOrtho(float width, float height) {
        m00 = 2 / width;
        m01 = 0;
        m02 = -1;
        m10 = 0;
        m11 = 2 / height;
        m12 = -1;
        return this;
    }

    /** Moves the points before the rest of this transform. */
    public Affine translate(float x, float y) {
        m02 += m00 * x + m01 * y;
        m12 += m10 * x + m11 * y;
        return this;
    }

    /** Scales the points before the rest of this transform. */
    public Affine scale(float x, float y) {
        m00 *= x;
        m01 *= y;
        m10 *= x;
        m11 *= y;
        return this;
    }

    /** Turns the points counterclockwise before the rest of this transform. */
    public Affine rotate(float degrees) {
        if (degrees == 0) {
            return this;
        }
        double radians = Math.toRadians(degrees);
        float cos = (float) Math.cos(radians);
        float sin = (float) Math.sin(radians);
        float a = m00 * cos + m01 * sin;
        float b = m01 * cos - m00 * sin;
        float c = m10 * cos + m11 * sin;
        float d = m11 * cos - m10 * sin;
        m00 = a;
        m01 = b;
        m10 = c;
        m11 = d;
        return this;
    }

    /** Applies {@code first} to the points before this transform. */
    public Affine mul(Affine first) {
        float a = m00 * first.m00 + m01 * first.m10;
        float b = m00 * first.m01 + m01 * first.m11;
        float c = m00 * first.m02 + m01 * first.m12 + m02;
        float d = m10 * first.m00 + m11 * first.m10;
        float e = m10 * first.m01 + m11 * first.m11;
        float f = m10 * first.m02 + m11 * first.m12 + m12;
        m00 = a;
        m01 = b;
        m02 = c;
        m10 = d;
        m11 = e;
        m12 = f;
        return this;
    }

    public float x(float x, float y) {
        return m00 * x + m01 * y + m02;
    }

    public float y(float x, float y) {
        return m10 * x + m11 * y + m12;
    }
}
