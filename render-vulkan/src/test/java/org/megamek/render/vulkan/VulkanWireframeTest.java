/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;
import static org.megamek.render.InstancePass.COMMAND_WORDS;

import org.junit.jupiter.api.Test;

class VulkanWireframeTest {
    @Test
    void sharedModelIsRebasedOnceAndWaterIsUntouched() {
        int[] indices = { 0, 1, 2, 0, 1, 2, 2, 3, 0, 0, 1, 2 };
        int[] commands = {
              3, 1, 0, 0, 0,
              6, 0, 3, 4, 1,
              6, 3, 3, 4, 5,
              6, 2, 3, 4, 8,
              3, 1, 9, 8, 10
        };
        var wire = VulkanWireframe.prepare(indices, commands, 11, 4);
        assertEquals(4, wire.draws());
        assertEquals(1, wire.pages());
        assertEquals(0, wire.first(0));
        assertEquals(4, wire.end(0));
        assertEquals(0, wire.base(0));
        assertArrayEquals(new int[] { 0, 1, 2, 4, 5, 6, 6, 7, 4, 0, 1, 2 }, indices);
        assertArrayEquals(new int[] {
              3, 1, 0, 0, 0,
              6, 0, 3, 0, 1,
              6, 3, 3, 0, 5,
              6, 2, 3, 0, 8,
              3, 1, 9, 8, 10
        }, commands);
    }

    @Test
    void pageBoundaryPreservesEveryShadedVertexAndAlignsStorageReads() {
        // A full page, an unaligned model repeated across two draws, global terrain indices, then a short page.
        int[] indices = { 0, 1, 7, 0, 1, 2, 13, 14, 15, 0, 1, 2 };
        int[] commands = {
              3, 1, 0, 0, 0,
              3, 2, 3, 9, 1,
              3, 1, 3, 9, 3,
              3, 1, 6, 0, 4,
              3, 1, 9, 16, 5
        };
        int[] original = indices.clone(), shaded = commands.clone();
        var wire = VulkanWireframe.prepare(indices, commands, 19, 5, 8);
        assertEquals(3, wire.pages());
        assertEquals(1, wire.first(1));
        assertEquals(4, wire.end(1));
        assertEquals(8, wire.base(1));
        assertEquals(3, wire.vertices(2));
        int seen = 0;
        for (int page = 0; page < wire.pages(); page++) {
            assertEquals(seen, wire.first(page));
            assertEquals(0, wire.base(page) % 4);
            assertTrue(wire.vertices(page) <= 8);
            assertTrue(wire.base(page) + wire.vertices(page) <= 19);
            for (int draw = wire.first(page); draw < wire.end(page); draw++) {
                int at = draw * COMMAND_WORDS;
                assertEquals(wire.base(page), commands[at + 3]);
                for (int i = 0; i < shaded[at]; i++) {
                    int index = shaded[at + 2] + i;
                    assertTrue(indices[index] >= 0 && indices[index] < wire.vertices(page));
                    assertEquals(original[index] + shaded[at + 3], indices[index] + commands[at + 3]);
                }
                seen++;
            }
        }
        assertEquals(5, seen);
    }

    @Test
    void rejectsAnExcludedDrawThatSharesIndicesWithAnEarlierRebasedDraw() {
        int[] indices = { 0, 1, 2, 0, 1, 2 };
        int[] commands = { 3, 1, 0, 3, 0, 3, 1, 3, 0, 1, 3, 1, 0, 0, 2 };
        assertThrows(IllegalArgumentException.class, () -> VulkanWireframe.prepare(indices, commands, 6, 1));
        assertEquals(3, commands[3]);
        assertEquals(0, indices[0]);
    }

    @Test
    void rejectsPagesOutsideTheBoundMesh() {
        var wire = VulkanWireframe.prepare(new int[] { 0, 1, 2 }, new int[] { 3, 1, 0, 3, 0 }, 6, 1);
        assertThrows(IllegalArgumentException.class, () -> wire.checkBounds(6, 0));
        assertThrows(IllegalArgumentException.class, () -> wire.checkBounds(5, 1));
    }

    @Test
    void rejectsConflictingOrUnrepresentableSlicesBeforeRewriting() {
        int[] indices = { 0, 1, 2, 1, 2, 8 };
        int[] commands = { 3, 1, 0, 3, 0, 3, 1, 3, 0, 1 };
        // The last triangle spans eight vertices, but its aligned storage window needs nine.
        assertThrows(IllegalArgumentException.class, () -> VulkanWireframe.prepare(indices, commands, 9, 2, 8));
        assertEquals(3, commands[3]);
        assertEquals(0, indices[0]);
        commands[7] = 0;
        assertThrows(IllegalArgumentException.class, () -> VulkanWireframe.prepare(indices, commands, 9, 2));
        assertThrows(IllegalArgumentException.class, () -> VulkanWireframe.prepare(indices, commands, 9, 1));
        assertThrows(IllegalArgumentException.class, () ->
              VulkanWireframe.prepare(indices, new int[] { 3, 1, 1, 0, 0 }, 9, 1));
        assertThrows(IllegalArgumentException.class, () ->
              VulkanWireframe.prepare(indices, new int[] { 3, 1, 0, Integer.MAX_VALUE, 0 }, 9, 1));
    }
}
