/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class InstancePassTest {
    @Test
    void disjointRunsPackContiguouslyForComputeAndIndexedIndirectDraws() {
        int[] jobs = new int[3 * InstancePass.JOB_WORDS];
        int[] parts = new int[2 * InstancePass.PART_WORDS];
        int[] commands = new int[2 * InstancePass.COMMAND_WORDS];
        java.util.Arrays.fill(jobs, -1); // Reusing scratch storage must also reset the reserved word.
        InstancePass.writeJob(jobs, 0, 11, 0, 2);
        InstancePass.writeJob(jobs, 1, 28, 2, 3);
        InstancePass.writeJob(jobs, 2, 4, 5, 1);
        InstancePass.writePart(parts, 0, 0, 2, 9, 0);
        InstancePass.writePart(parts, 1, 2, 1, 7, 5);
        InstancePass.writeCommand(commands, 0, 18, 5, 6, 30, 0);
        InstancePass.writeCommand(commands, 1, 12, 1, 24, 44, 5);

        // Exact std430 ivec4 and five-word indexed command layouts, including nonzero base offsets.
        assertArrayEquals(new int[] { 11, 0, 2, 0, 28, 2, 3, 0, 4, 5, 1, 0 }, jobs);
        assertArrayEquals(new int[] { 0, 2, 9, 0, 2, 1, 7, 5 }, parts);
        assertArrayEquals(new int[] { 18, 5, 6, 30, 0, 12, 1, 24, 44, 5 }, commands);
    }

    @Test
    void largeBatchesFitPortableLimitsWithLessThanOneColumnWasted() {
        for (int count : new int[] { 1, 64, 65_535, 65_536, 65_537, 131_071, 400_000, 1_000_003 }) {
            int width = InstancePass.width(count);
            int height = InstancePass.height(count);
            assertTrue(width > 0 && width <= 65_535 && height > 0 && height <= 65_535);
            int dispatched = width * height;
            assertTrue(dispatched >= count && dispatched - count < height, "dispatch size for " + count);
        }
        assertEquals(0, InstancePass.width(0) * InstancePass.height(0));
    }
}
