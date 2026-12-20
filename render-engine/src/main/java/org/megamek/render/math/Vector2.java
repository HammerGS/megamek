/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** A point or an offset its holder may change in place, as the coordinate conversions of actors and stages do. */
public final class Vector2 {
    public static final Vector2 Zero = new Vector2();
    public float x;
    public float y;

    public Vector2() {
    }

    public Vector2(float x, float y) {
        this.x = x;
        this.y = y;
    }

    public Vector2(Vector2 other) {
        this(other.x, other.y);
    }

    public Vector2 set(float x, float y) {
        this.x = x;
        this.y = y;
        return this;
    }

    public Vector2 set(Vector2 other) {
        return set(other.x, other.y);
    }

    public Vector2 cpy() {
        return new Vector2(this);
    }

    public Vector2 setZero() { return set(0, 0); }

    public Vector2 limit(float length) {
        float d = len2();
        return d <= length * length ? this : scl((float) Math.sqrt(length * length / d));
    }

    public Vector2 add(float x, float y) {
        this.x += x;
        this.y += y;
        return this;
    }

    public Vector2 add(Vector2 other) {
        return add(other.x, other.y);
    }

    public Vector2 sub(float x, float y) {
        this.x -= x;
        this.y -= y;
        return this;
    }

    public Vector2 sub(Vector2 other) {
        return sub(other.x, other.y);
    }

    public Vector2 scl(float x, float y) {
        this.x *= x;
        this.y *= y;
        return this;
    }

    public Vector2 scl(float both) {
        return scl(both, both);
    }

    /** Turns the offset counterclockwise about the origin. */
    public Vector2 rotateDeg(float degrees) {
        float radians = degrees * ((float) Math.PI / 180);
        float cos = (float) Math.cos(radians);
        float sin = (float) Math.sin(radians);
        return set(x * cos - y * sin, x * sin + y * cos);
    }

    /** Moves this point {@code part} of the way to another. */
    public Vector2 lerp(Vector2 to, float part) {
        return set(x * (1 - part) + to.x * part, y * (1 - part) + to.y * part);
    }

    /** Adds another offset, scaled. */
    public Vector2 mulAdd(Vector2 other, float scale) {
        return add(other.x * scale, other.y * scale);
    }

    /** Keeps the direction at length one; an offset of no length stays as it is. */
    public Vector2 nor() {
        float length = len();
        return length == 0 ? this : set(x / length, y / length);
    }

    /** A quarter turn, counterclockwise for a turn that is not negative. */
    public Vector2 rotate90(int turn) {
        return turn >= 0 ? set(-y, x) : set(y, -x);
    }

    public float dot(Vector2 other) {
        return dot(other.x, other.y);
    }

    public float dot(float x, float y) { return this.x * x + this.y * y; }
    public float crs(Vector2 other) { return x * other.y - y * other.x; }

    public boolean epsilonEquals(Vector2 other, float tolerance) {
        return Math.abs(x - other.x) <= tolerance && Math.abs(y - other.y) <= tolerance;
    }

    /** The direction counterclockwise from the x axis, from 0 up to 360. */
    public float angleDeg() {
        float angle = (float) Math.atan2(y, x) * (180 / (float) Math.PI);
        return angle < 0 ? angle + 360 : angle;
    }

    public boolean isZero() {
        return x == 0 && y == 0;
    }

    /** Whether the squared length is below {@code margin}. */
    public boolean isZero(float margin) {
        return len2() < margin;
    }

    public static float len(float x, float y) { return (float) Math.sqrt(x * x + y * y); }
    public float len() { return len(x, y); }

    /** The squared length. */
    public float len2() {
        return x * x + y * y;
    }

    public static float dst2(float x, float y, float u, float v) {
        float dx = x - u, dy = y - v;
        return dx * dx + dy * dy;
    }

    public static float dst(float x, float y, float u, float v) { return len(x - u, y - v); }
    public float dst2(float x, float y) { return dst2(this.x, this.y, x, y); }
    public float dst(float x, float y) { return dst(this.x, this.y, x, y); }

    public float dst(Vector2 other) {
        return dst(other.x, other.y);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Vector2 point && x == point.x && y == point.y;
    }

    @Override
    public int hashCode() {
        return 31 * Float.hashCode(x + 0f) + Float.hashCode(y + 0f);
    }

    @Override
    public String toString() {
        return "(" + x + "," + y + ")";
    }
}
