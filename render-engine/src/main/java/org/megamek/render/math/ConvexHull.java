/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import java.util.Arrays;

import org.megamek.render.FloatArray;

/** Counter-clockwise boundary of interleaved XY points, with no repeated closing vertex. */
public final class ConvexHull {
    private ConvexHull() { }

    public static float[] of(float[] points) { return hull(points, points.length); }

    public static float[] of(FloatArray points) { return hull(points.items, points.size); }

    private static float[] hull(float[] points, int size) {
        if ((size & 1) != 0) { throw new IllegalArgumentException("Expected XY pairs"); }
        // Sort both coordinates in a single primitive key. A triangle soup repeats many of its vertices.
        // The high word sorts as a signed integer and the low word as an unsigned one.
        long[] keys = new long[size / 2];
        for (int i = 0; i < size; i += 2) {
            int x = ordered(points[i]), y = ordered(points[i + 1]);
            keys[i / 2] = (long) x << 32 | Integer.toUnsignedLong(y ^ Integer.MIN_VALUE);
        }
        Arrays.sort(keys);
        int count = 0;
        for (long key : keys) {
            if (count == 0 || keys[count - 1] != key) { keys[count++] = key; }
        }
        // Andrew's monotone chain. The upper and lower walks each omit their final, shared endpoint.
        var boundary = new FloatArray(Math.min(64, size + 2));
        for (int pass = 0; pass < 2; pass++) {
            int start = boundary.size;
            for (int i = 0; i < count; i++) {
                long key = keys[pass == 0 ? i : count - 1 - i];
                float x = coordinate((int) (key >> 32));
                float y = coordinate((int) key ^ Integer.MIN_VALUE);
                while (boundary.size >= start + 4 && turn(boundary.items, boundary.size - 4, x, y) <= 0) {
                    boundary.size -= 2;
                }
                boundary.add(x, y);
            }
            if (count <= 1) { break; }
            boundary.size -= 2;
        }
        return boundary.shrink();
    }

    // Invert the magnitude bits for negative floats so integer comparisons follow numeric order.
    private static int ordered(float value) {
        int bits = Float.floatToRawIntBits(value == 0 ? 0 : value);
        return bits ^ ((bits >> 31) & Integer.MAX_VALUE);
    }

    private static float coordinate(int key) {
        return Float.intBitsToFloat(key ^ ((key >> 31) & Integer.MAX_VALUE));
    }

    private static double turn(float[] points, int at, float x, float y) {
        double ax = points[at], ay = points[at + 1];
        return (points[at + 2] - ax) * (y - ay) - (points[at + 3] - ay) * (x - ax);
    }
}
