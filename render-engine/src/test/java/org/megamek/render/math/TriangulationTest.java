/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class TriangulationTest {
    @Test
    void concaveOutlinesKeepTheirNotchAndTheirCollinearRimSampleInBothDirections() {
        float[] xy = { 0, 0, 2, 0, 4, 0, 4, 4, 3, 4, 3, 1, 1, 1, 1, 4, 0, 4 };
        for (int pass = 0; pass < 2; pass++) {
            var indices = Triangulation.polygon(xy);
            assertEquals(21, indices.length);
            assertEquals(10, area(xy, indices));
            for (int i = 0; i < xy.length / 2; i++) {
                int point = i;
                assertTrue(Arrays.stream(indices).anyMatch(j -> j == point));
            }
            for (int i = 0; i < xy.length; i += 2) { xy[i] = -xy[i]; }
        }
    }

    @Test
    void aDistantLatticeWithCoCircularAndDuplicatePointsHasNoGapsOrFlippedFaces() {
        float[] xy = new float[2 * (81 + 20)];
        for (int i = 0; i < 81; i++) {
            xy[2 * i] = 20_000 + (i % 9) * .125f;
            xy[2 * i + 1] = -36_000 + (i / 9) * .125f;
        }
        System.arraycopy(xy, 8, xy, 162, 40);
        var mesh = Delaunay.triangulate(xy, xy.length);
        assertEquals(8 * 8 * 2 * 3, mesh.size);
        assertEquals(1, area(xy, mesh.toArray()));
    }

    @Test
    void reusingWorkerForCollinearPointsClearsThePreviousMesh() {
        float[] points = { 1, 2, 2, 4, 4, 8, 5, 5 };
        assertEquals(6, Delaunay.triangulate(points, 8).size);
        assertTrue(Delaunay.triangulate(points, 6).isEmpty());
    }

    private static double area(float[] xy, int[] indices) {
        double sum = 0;
        for (int i = 0; i < indices.length; i += 3) {
            int a = indices[i] * 2, b = indices[i + 1] * 2, c = indices[i + 2] * 2;
            double cross = (xy[b] - xy[a]) * (xy[c + 1] - xy[a + 1]) - (xy[b + 1] - xy[a + 1]) * (xy[c] - xy[a]);
            assertTrue(cross < 0);
            sum -= cross * .5;
        }
        return sum;
    }
}
