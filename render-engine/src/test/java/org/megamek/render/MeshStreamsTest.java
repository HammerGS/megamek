/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

class MeshStreamsTest {
    @Test
    void placementEqualityIgnoresUnusedCapacityAndTracksEdits() {
        var first = new FloatArray(new float[] { 1, 2, Float.NaN, -0f });
        var second = new FloatArray(9);
        second.addAll(first);
        second.add(99);
        assertNotEquals(first, second);
        second.truncate(first.size);
        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        second.set(3, 0f);
        assertNotEquals(first, second);
    }

    @Test
    void growingDuringACopyKeepsTheOriginalRangeAndReusesSpaceAfterClear() {
        var vertices = new FloatArray(3);
        vertices.add(1, 2, 3);
        vertices.addAll(vertices.items, 1, 2);
        assertArrayEquals(new float[] { 1, 2, 3, 2, 3 }, vertices.shrink());
        var packed = vertices.items;
        vertices.clear();
        vertices.add(4, 5, 6, 7);
        assertSame(packed, vertices.items);
        assertArrayEquals(new float[] { 4, 5, 6, 7 }, vertices.toArray());
    }

    @Test
    void aTruncatedRangeIsExcludedFromTheNextUpload() {
        var indices = new IntArray(0);
        indices.add(0, 1, 2);
        indices.add(1, 2, 3);
        indices.truncate(3);
        indices.addAll(indices);
        assertArrayEquals(new int[] { 0, 1, 2, 0, 1, 2 }, indices.shrink());
        assertEquals(2, indices.peek());
    }
}
