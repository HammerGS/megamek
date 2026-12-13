/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import com.badlogic.gdx.utils.FloatArray;
import org.junit.jupiter.api.Test;

class GeneratedMeshTest {
    @Test
    void movingClippedWallsPreservesMaterialOrderAndDistinctCuts() {
        var wall = new GeneratedMesh();
        wall.triangle("brick", point(1, 0), point(2, 0), point(1, 1));
        wall.triangle("cut", point(-1, 0), point(1, 0), point(-1, 2));
        wall.triangle("cut", point(-1, 3), point(1, 3), point(-1, 5));
        wall.triangle("outside", point(-1, 0), point(-2, 0), point(-1, 1));
        var target = new GeneratedMesh();
        target.triangle("cut", point(2, 0), point(3, 0), point(2, 1));
        wall.moveClippedInto(target, List.of((x, y) -> x));

        assertEquals(0, wall.parts.size());
        assertEquals(List.of("cut", "brick"), List.copyOf(target.parts.keySet()));
        var expected = new GeneratedMesh();
        expected.triangle("cut", point(2, 0), point(3, 0), point(2, 1));
        expected.triangle("cut", point(0, 0), point(1, 0), point(0, 1));
        expected.triangle("cut", point(0, 3), point(1, 3), point(0, 4));
        assertArrayEquals(expected.parts.get("cut").toArray(), target.parts.get("cut").toArray());
        assertEquals(3 * RigidGlb.STRIDE, target.parts.get("brick").size);
    }

    private static float[] point(float x, float y) {
        var vertex = new float[RigidGlb.STRIDE];
        vertex[0] = x;
        vertex[1] = y;
        vertex[10] = x + y;
        return vertex;
    }

    @Test
    void weldPreservesCollidingSeamsAcrossArrayGrowthAndSourceReuse() {
        var vertices = new FloatArray(2);
        var weld = new GeneratedMesh.Welder(vertices, 2);
        // These two records have the same 31-based hash. The first must survive source reuse.
        float[] source = { 0f, 0f };
        assertEquals(0, weld.add(source, 0));
        source[0] = source[1] = -0f;
        assertEquals(1, weld.add(source, 0));
        vertices.add(0f, 0f);
        assertEquals(0, weld.weldLast());
        assertEquals(1, weld.add(source, 0));
        assertArrayEquals(new float[] { 0f, 0f, -0f, -0f }, vertices.toArray());

        // A new fragment sharing the same buffer must have independent indices.
        weld.clear();
        vertices.add(-0f, -0f);
        assertEquals(2, weld.weldLast());
        assertEquals(2, weld.add(source, 0));
        assertEquals(6, vertices.size);
    }
}
