/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.badlogic.gdx.utils.FloatArray;
import org.junit.jupiter.api.Test;

class GeneratedMeshTest {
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
