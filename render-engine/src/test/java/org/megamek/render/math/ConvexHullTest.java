/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.megamek.render.FloatArray;

class ConvexHullTest {
    @Test
    void preservesInputWhileDroppingRepeatedInteriorAndCollinearPoints() {
        var points = new FloatArray(64);
        points.addAll(1, 1, -3, 1, 1, -2, 0, 0, -3, -2, -3, -1, -1, -2, 1, -2);
        points.items[points.size] = 100;
        var original = points.items.clone();
        assertArrayEquals(new float[] { -3, -2, 1, -2, 1, 1, -3, 1 }, ConvexHull.of(points));
        assertArrayEquals(original, points.items);
    }

    @Test
    void flatAndCoincidentFootprintsHaveOnlyTheirDistinctExtremes() {
        assertArrayEquals(new float[0], ConvexHull.of(new float[0]));
        assertArrayEquals(new float[] { 0, -2 }, ConvexHull.of(new float[] { -0f, -2, 0, -2 }));
        assertArrayEquals(new float[] { 0, -3, 0, 4 }, ConvexHull.of(new float[] { 0, -1, -0f, 4, 0, -3 }));
        assertArrayEquals(new float[] { -2, 2, 2, -2 }, ConvexHull.of(new float[] { 0, 0, 2, -2, -2, 2 }));
        assertThrows(IllegalArgumentException.class, () -> ConvexHull.of(new float[] { 1 }));
    }
}
