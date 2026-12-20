/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Single-precision angles and interpolation shared by board geometry and animation. */
public final class MathUtils {
    public static final float PI = (float) Math.PI;
    public static final float HALF_PI = PI / 2;
    public static final float PI2 = PI * 2;
    public static final float degreesToRadians = PI / 180;
    public static final float radiansToDegrees = 180 / PI;
    public static final float EPSILON = 1e-6f;

    private MathUtils() { }

    // A full turn in 14 bits. Keep the same bins for terrain generation and sampling. Exact cardinal
    // directions matter for snapping to the hex axes. Do not quantize camera or joint rotations this way.
    private static final int TURN = 1 << 14;
    private static final float[] SINE = new float[TURN];
    static {
        for (int i = 0; i < TURN; i++) {
            SINE[i] = (float) Math.sin((i + .5f) * (PI2 / TURN));
        }
        SINE[0] = SINE[TURN / 2] = 0;
        SINE[TURN / 4] = 1;
        SINE[TURN * 3 / 4] = -1;
    }

    public static float sin(float radians) {
        return SINE[(int) (radians * (TURN / PI2)) & (TURN - 1)];
    }

    public static float cos(float radians) { return sin(radians + HALF_PI); }

    public static float sinDeg(float degrees) {
        return SINE[(int) (degrees * (TURN / 360f)) & (TURN - 1)];
    }

    public static float cosDeg(float degrees) { return sinDeg(degrees + 90); }

    public static float atan2(float y, float x) { return (float) Math.atan2(y, x); }

    public static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }

    /** Shortest signed turn, returning the heading in [0, 360). */
    public static float lerpAngleDeg(float from, float to, float t) {
        float delta = ((to - from) % 360 + 540) % 360 - 180;
        return (from + t * delta + 360) % 360;
    }

    public static boolean isEqual(float a, float b) { return isEqual(a, b, EPSILON); }
    public static boolean isEqual(float a, float b, float tolerance) { return Math.abs(a - b) <= tolerance; }
}
