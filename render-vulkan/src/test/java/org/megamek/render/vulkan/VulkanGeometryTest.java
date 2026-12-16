/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.megamek.render.InstancePass.COMMAND_WORDS;

import org.junit.jupiter.api.Test;

class VulkanGeometryTest {
    private record Packed(VulkanGeometry geometry, VulkanWireframe wire, int[] indices, int[] commands) {
        int firstIndex(int draw) { return commands[draw * COMMAND_WORDS + 2]; }

        int firstVertex(int draw) {
            return commands[draw * COMMAND_WORDS + 3] + indices[geometry.logicalIndex(firstIndex(draw))];
        }
    }

    @Test
    void growingAndShrinkingOneChunkKeepsTheNextTrianglesInPlace() {
        var original = fan(48, null);
        var grew = fan(49, original.geometry());
        var shrank = fan(47, grew.geometry());
        for (var edited : new Packed[] { grew, shrank }) {
            assertEquals(original.firstVertex(1), edited.firstVertex(1));
            assertEquals(original.firstIndex(1), edited.firstIndex(1));
        }
    }

    @Test
    void growthBeyondBothSlotsLeavesRoomForAnotherEdit() {
        var original = fan(48, null);
        int triangles = Math.max(original.firstVertex(1), original.firstIndex(1) / 3) + 1;
        var larger = fan(triangles, original.geometry());
        assertTrue(larger.firstVertex(1) >= triangles + 2);
        assertTrue(larger.firstIndex(1) >= 3 * triangles);
        var next = fan(triangles + 1, larger.geometry());
        assertEquals(larger.firstVertex(1), next.firstVertex(1));
        assertEquals(larger.firstIndex(1), next.firstIndex(1));
    }

    /** The first section is an editable triangle fan. The second always has one unchanged triangle. */
    private static Packed fan(int triangles, VulkanGeometry previous) {
        int vertices = triangles + 2, count = 3 * triangles;
        var geometry = new VulkanGeometry();
        geometry.section(vertices, count, 1, previous);
        geometry.section(vertices + 3, count + 3, 2, previous);
        int[] indices = new int[count + 3];
        for (int i = 0; i < triangles; i++) {
            indices[3 * i + 1] = i + 1;
            indices[3 * i + 2] = i + 2;
        }
        for (int i = 0; i < 3; i++) { indices[count + i] = vertices + i; }
        int[] commands = { count, 1, 0, 0, 0, 3, 1, count, 0, 1 };
        return pack(geometry, indices, commands, vertices + 3, 2);
    }

    @Test
    void fingerprintsIncludeEveryBlockAndKeepIndicesSeparate() {
        float[] vertices = new float[(2 << 20) + 16];
        int[] indices = new int[3 * 180_000];
        var original = sealed(vertices, indices);
        var copy = sealed(vertices, indices);
        assertTrue(copy.sameVertices(original, 0));
        assertTrue(copy.sameIndices(original, 0));
        for (int at : new int[] { 0, vertices.length / 2, vertices.length - 1 }) {
            vertices[at] = 1;
            var changed = sealed(vertices, indices);
            assertFalse(changed.sameVertices(original, 0));
            assertTrue(changed.sameIndices(original, 0));
            vertices[at] = 0;
        }
        indices[indices.length - 1] = 1;
        var reordered = sealed(vertices, indices);
        assertTrue(reordered.sameVertices(original, 0));
        assertFalse(reordered.sameIndices(original, 0));
    }

    private static VulkanGeometry sealed(float[] vertices, int[] indices) {
        var geometry = new VulkanGeometry();
        int[] draws = { indices.length, 1, 0, 0, 0 };
        geometry.prepare(indices, draws, vertices.length / 16, 0);
        geometry.seal(vertices, indices);
        return geometry;
    }

    @Test
    void addingRubbleKeepsTheStreetAndItsIndicesInPlace() {
        var original = street(64, null);
        var collapsed = street(67, original);
        var restored = street(64, collapsed);
        for (var edited : new VulkanGeometry[] { collapsed, restored }) {
            assertTrue(edited.sameVertices(original, 0));
            assertTrue(edited.sameIndices(original, 0));
            assertEquals(original.indexOffset(), edited.indexOffset());
        }
        var large = street(512, collapsed);
        assertFalse(large.sameIndices(original, 0));
        assertTrue(large.indexOffset() >= large.vertices() * 16 * Float.BYTES);
        assertEquals(original.indexOffset(), street(64, large).indexOffset());
    }

    private static VulkanGeometry street(int vertices, VulkanGeometry previous) {
        var geometry = new VulkanGeometry();
        geometry.section(3, 3, 1, previous);
        int[] indices = { 0, 1, 2, 0, 1, 2 };
        int[] commands = { 3, 1, 0, 0, 0, 3, 1, 3, vertices - 3, 1 };
        pack(geometry, indices, commands, vertices, 2);
        geometry.seal(new float[vertices * 16], indices);
        return geometry;
    }

    @Test
    void clearingTheLastGeometryLeavesAnEmptyBatch() {
        var previous = fan(2, null).geometry();
        var cleared = new VulkanGeometry();
        cleared.section(0, 0, 0, previous);
        cleared.section(0, 0, 0, previous);
        cleared.prepare(new int[0], new int[0], 0, 0);
        assertEquals(0, cleared.vertices());
        assertEquals(0, cleared.indices());
        assertEquals(0, cleared.indexOffset());
    }

    @Test
    void emptySectionsAndSharedTailMeshesPreserveEveryDraw() {
        var geometry = new VulkanGeometry();
        geometry.section(0, 0, 0, null);
        geometry.section(3, 3, 1, null);
        geometry.section(3, 3, 1, null);
        geometry.section(6, 6, 2, null);
        geometry.section(6, 6, 2, null);
        int[] indices = { 0, 1, 2, 3, 4, 5, 0, 1, 2, 2, 3, 0, 0, 1, 2 };
        int[] commands = {
              3, 1, 0, 0, 0,
              3, 1, 3, 0, 1,
              6, 2, 6, 6, 2,
              6, 0, 6, 6, 4,
              3, 1, 12, 10, 4
        };
        var packed = pack(geometry, indices, commands, 13, 4);
        assertEquals(packed.firstIndex(2), packed.firstIndex(3));
        assertEquals(packed.firstVertex(2), packed.firstVertex(3));
        assertEquals(packed.firstIndex(2) + 6, packed.firstIndex(4));
        assertEquals(packed.firstVertex(2) + 4, packed.firstVertex(4));
    }

    @Test
    void wireframePagesAddressTheSamePhysicalVerticesAsIndexedDraws() {
        // Sparse vertex IDs cross the 128 MiB storage limit without allocating the vertex data.
        int far = (128 << 20) / (16 * Float.BYTES) + 1;
        var geometry = new VulkanGeometry();
        geometry.section(3, 3, 1, null);
        int[] indices = { 0, 1, 2, 0, 1, 2 };
        int[] commands = { 3, 1, 0, 0, 0, 3, 1, 3, far, 1 };
        var packed = pack(geometry, indices, commands, far + 3, 2);
        assertEquals(2, packed.wire().pages());
        assertEquals(1, packed.wire().first(1));
    }

    /** Resolve each device index through the dense upload arrays and compare with the original triangle. */
    private static Packed pack(VulkanGeometry geometry, int[] indices, int[] commands, int vertices, int opaque) {
        int[] original = indices.clone(), draws = commands.clone();
        var wire = geometry.prepare(indices, commands, vertices, opaque);
        assertEquals(opaque, wire.draws());
        wire.checkBounds(geometry.vertices(), commands.length / COMMAND_WORDS);
        int page = 0;
        for (int draw = 0; draw < commands.length / COMMAND_WORDS; draw++) {
            int at = draw * COMMAND_WORDS, first = commands[at + 2], base = commands[at + 3];
            assertEquals(draws[at], commands[at]);
            assertEquals(draws[at + 1], commands[at + 1]);
            assertEquals(draws[at + 4], commands[at + 4]);
            assertEquals(0, first % 3);
            assertTrue(first >= 0 && first + commands[at] <= geometry.indices());
            if (draw < opaque) {
                if (draw == wire.end(page)) { page++; }
                assertTrue(wire.first(page) <= draw && draw < wire.end(page));
                assertEquals(wire.base(page), base);
                assertEquals(0, base % 4);
            }
            for (int i = 0; i < commands[at]; i++) {
                int logical = geometry.logicalIndex(first + i);
                assertEquals(draws[at + 2] + i, logical);
                int index = indices[logical];
                if (draw < opaque) { assertTrue(index >= 0 && index < wire.vertices(page)); }
                assertTrue(base + index >= 0 && base + index < geometry.vertices());
                assertEquals(draws[at + 3] + original[logical], geometry.logicalVertex(base + index));
            }
        }
        return new Packed(geometry, wire, indices, commands);
    }
}
