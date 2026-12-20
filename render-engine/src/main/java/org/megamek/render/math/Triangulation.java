/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Triangulates a simple XY contour. Clockwise triangles refer to the original, unmodified points. */
public final class Triangulation {
    private Triangulation() { }

    public static int[] polygon(float[] xy) { return polygon(xy, xy.length); }

    /** The live part of the input may include collinear samples shared with a neighbouring mesh. */
    public static int[] polygon(float[] xy, int length) {
        int count = length / 2;
        if (count < 3) { return new int[0]; }
        double area = 0;
        for (int i = 2; i < length - 2; i += 2) {
            area += turn(xy, 0, i, i + 2);
        }
        int[] ring = new int[count];
        for (int i = 0; i < count; i++) { ring[i] = area < 0 ? i : count - 1 - i; }
        int[] indices = new int[3 * (count - 2)];
        int written = 0;
        while (count > 3) {
            int ear = ear(xy, ring, count);
            indices[written++] = ring[ear == 0 ? count - 1 : ear - 1];
            indices[written++] = ring[ear];
            indices[written++] = ring[ear + 1 == count ? 0 : ear + 1];
            count--;
            System.arraycopy(ring, ear + 1, ring, ear, count - ear);
        }
        System.arraycopy(ring, 0, indices, written, 3);
        return indices;
    }

    private static int ear(float[] xy, int[] ring, int count) {
        int flat = -1;
        for (int i = 0; i < count; i++) {
            int a = ring[i == 0 ? count - 1 : i - 1] * 2, b = ring[i] * 2;
            int c = ring[i + 1 == count ? 0 : i + 1] * 2;
            double cross = turn(xy, a, b, c);
            if (cross > 0) { continue; }
            if (cross == 0) {
                if (flat < 0) { flat = i; }
                continue;
            }
            boolean blocked = false;
            for (int j = 0; j < count; j++) {
                int p = ring[j] * 2;
                if (p == a || p == b || p == c) { continue; }
                if (turn(xy, a, b, p) <= 0 && turn(xy, b, c, p) <= 0 && turn(xy, c, a, p) <= 0) {
                    blocked = true;
                    break;
                }
            }
            if (!blocked) { return i; }
        }
        // Clipping sometimes collapses a segment to a point. Keep the sample in the output so the
        // surface builder can exchange the diagonal with its neighbour or discard a coincident pair.
        return Math.max(0, flat);
    }

    private static double turn(float[] xy, int a, int b, int c) {
        double x = xy[a], y = xy[a + 1];
        return (xy[b] - x) * (xy[c + 1] - y) - (xy[b + 1] - y) * (xy[c] - x);
    }
}
