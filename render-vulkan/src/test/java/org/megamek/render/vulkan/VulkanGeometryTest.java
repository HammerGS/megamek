/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.megamek.render.InstancePass.COMMAND_WORDS;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class VulkanGeometryTest {
    private record Packed(VulkanGeometry geometry, VulkanWireframe wire, int[] indices, int[] commands) {
        int firstIndex(int draw) { return commands[draw * COMMAND_WORDS + 2]; }

        int firstVertex(int draw) {
            return commands[draw * COMMAND_WORDS + 3] + indices[geometry.logicalIndex(firstIndex(draw))];
        }
    }

    @Test
    void largeSectionsLimitSpareSpaceAndKeepTheirNeighbourDuringAnEdit() {
        int vertices = 2_000_000;
        var original = new VulkanGeometry();
        original.section(vertices, 0, 0, null);
        original.prepare(new int[0], new int[0], vertices + 3, 0);
        int gap = original.vertices() - vertices - 3;
        assertEquals(4 * 1024 * 1024, gap * 16 * Float.BYTES);

        var edit = new VulkanGeometry();
        edit.section(vertices + 100, 0, 0, original);
        edit.prepare(new int[0], new int[0], vertices + 103, 0);
        assertEquals(original.vertices(), edit.vertices());
        assertEquals(vertices + 100, edit.logicalVertex(original.vertices() - 3));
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

    @Test
    void movingSectionKeepsItsIndicesAfterAnotherChunkOutgrowsItsSlot() {
        var initial = fan(48, null, 1);
        var grown = fan(80, initial.geometry(), 1);
        assertEquals(2, grown.wire().pages());
        assertTrue(grown.firstVertex(1) > initial.firstVertex(1));
        for (int i = 1; i <= 3; i++) {
            assertEquals(initial.indices()[initial.indices().length - i], grown.indices()[grown.indices().length - i]);
        }
    }

    /** The first section is an editable triangle fan. The second always has one unchanged triangle. */
    private static Packed fan(int triangles, VulkanGeometry previous, int... pageStarts) {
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
        return pack(geometry, indices, commands, vertices + 3, 2, pageStarts);
    }

    @Test
    void uploadOnlyChangedRunsAndCountStagingBytesExactly() {
        int block = VulkanGeometry.BLOCK_WORDS;
        var vertices = new float[4 * block + 16];
        var indices = new int[3 * block];
        var original = sealed(vertices, indices);
        vertices[block] = 1;
        vertices[2 * block + 1] = 2;
        vertices[4 * block] = 3;
        indices[block + 1] = 4;
        var edit = sealed(vertices, indices);
        record Copy(int start, int words) { }
        var copies = new ArrayList<Copy>();
        int estimate = edit.retainedBytes(original, 0, null, null);
        assertEquals(2 * block * Float.BYTES, estimate);
        var moves = new ArrayList<Copy>();
        assertEquals(estimate, edit.retainedBytes(original, 0, (start, n) -> copies.add(new Copy(start, n)),
              (start, n) -> moves.add(new Copy(start, n))));
        assertEquals(List.of(new Copy(0, block), new Copy(3 * block, block)), moves);
        assertEquals(List.of(new Copy(block, 2 * block), new Copy(4 * block, 16)), copies);
        copies.clear();
        moves.clear();
        int saved = edit.retainedBytes(original, 1, (start, n) -> copies.add(new Copy(start, n)),
              (start, n) -> moves.add(new Copy(start, n)));
        assertEquals(List.of(new Copy(0, block), new Copy(2 * block, block)), moves);
        assertEquals(2 * block * Integer.BYTES, saved);
        assertEquals(List.of(new Copy(block, block)), copies);
        copies.clear();
        moves.clear();
        assertEquals(0, edit.retainedBytes(null, 0, (start, n) -> copies.add(new Copy(start, n)),
              (start, n) -> moves.add(new Copy(start, n))));
        assertTrue(moves.isEmpty());
        assertEquals(List.of(new Copy(0, vertices.length)), copies);
    }

    @Test
    void relocationCountsOnlyGuaranteedStagingSavings() {
        // At 128 MiB the normal upload uses both 16 MiB windows. Copying in place of staging
        // leaves two 12 MiB windows, freeing 8 MiB toward the transient growth budget.
        assertTrue(VulkanGeometry.Cache.fitsGrowth(70 << 20, 128 << 20, 280L << 20));
        assertFalse(VulkanGeometry.Cache.fitsGrowth(71 << 20, 128 << 20, 280L << 20));
        // A small mesh may not fill either window. Its source must fit without assuming that saving.
        assertTrue(VulkanGeometry.Cache.fitsGrowth(2 << 20, 3 << 20, 7L << 20));
        assertFalse(VulkanGeometry.Cache.fitsGrowth((2L << 20) + 256, 3 << 20, 7L << 20));
        assertFalse(VulkanGeometry.Cache.fitsGrowth(3 << 20, 3 << 20, 7L << 20));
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
    void piecesShareOneGrowthAllowanceBeforeTheNextMesh() {
        var original = new VulkanGeometry();
        original.piece(3200, 9600, 0, null);
        original.finishPieces(null);
        original.prepare(new int[9603], new int[0], 3203, 0);
        var edited = new VulkanGeometry();
        edited.piece(3250, 9750, 0, original);
        edited.finishPieces(original);
        edited.prepare(new int[9753], new int[0], 3253, 0);
        assertEquals(3250, edited.logicalVertex(original.vertices() - 3));
        assertEquals(9750, edited.logicalIndex(original.indices() - 3));
    }

    @Test
    void growthCanBorrowAnEarlierGapWithoutMovingTheNextMesh() {
        var original = new VulkanGeometry();
        original.piece(9, 9, 0, null);
        original.piece(15, 15, 0, null);
        original.prepare(new int[18], new int[0], 18, 0);

        var edited = new VulkanGeometry();
        edited.piece(3, 3, 0, original);
        edited.piece(12, 12, 0, original);
        edited.prepare(new int[15], new int[0], 15, 0);
        assertEquals(3, edited.logicalVertex(6));
        assertEquals(3, edited.logicalIndex(6));
        assertEquals(12, edited.logicalVertex(15));
        assertEquals(12, edited.logicalIndex(15));
        assertEquals(original.vertices(), edited.vertices());
        assertEquals(original.indices(), edited.indices());
    }

    @Test
    void growthAcrossSeveralPiecesUsesTheEarlierGapToKeepALargeTailInPlace() {
        var initial = district(30, 6, 48, null);
        var edited = district(18, 18, 48, initial.geometry());
        for (int i : new int[] { 3, 4 }) {
            assertEquals(initial.firstVertex(i), edited.firstVertex(i));
            assertEquals(initial.firstIndex(i), edited.firstIndex(i));
        }
        assertEquals(initial.geometry().vertices(), edited.geometry().vertices());
        assertEquals(initial.geometry().indices(), edited.geometry().indices());
    }

    @Test
    void aSmallTailKeepsTheLargerRunAtItsOriginalAddress() {
        var initial = district(30, 6, 3, null);
        var edited = district(18, 18, 3, initial.geometry());
        assertEquals(initial.firstVertex(1), edited.firstVertex(1));
        assertEquals(initial.firstIndex(1), edited.firstIndex(1));
    }

    private static Packed district(int first, int last, int tail, VulkanGeometry previous) {
        var geometry = new VulkanGeometry();
        int[] sizes = { first, 6, last, 6, tail };
        int[] indices = new int[Arrays.stream(sizes).sum()];
        int[] commands = new int[COMMAND_WORDS * sizes.length];
        int end = 0;
        for (int i = 0; i < sizes.length; i++) {
            commands[i * COMMAND_WORDS] = sizes[i];
            commands[i * COMMAND_WORDS + 1] = 1;
            commands[i * COMMAND_WORDS + 2] = end;
            end += sizes[i];
            if (i < 3) { geometry.piece(end, end, i + 1, previous); }
            if (i == 3) { geometry.section(end, end, i + 1, previous); }
        }
        for (int j = 0; j < indices.length; j++) { indices[j] = j; }
        return pack(geometry, indices, commands, end, sizes.length);
    }

    @Test
    void onlyTheMatchingEndOfACompactedRunCanKeepTheLargerGap() {
        var original = new VulkanGeometry();
        original.piece(1500, 1500, 0, null);
        original.section(1503, 1503, 0, null);
        original.prepare(new int[1506], new int[0], 1506, 0);

        for (int count : new int[] { 1200, 1197 }) {
            var edit = new VulkanGeometry();
            edit.piece(count, count, 0, original);
            // The vertices keep the same count. The index range grows.
            edit.section(count + 3, count + 6, 0, original);
            assertEquals(count == 1200 ? 300 : 0, edit.tailVertexShift());
            assertEquals(0, edit.tailIndexShift());
        }
    }

    @Test
    void removingAndRestoringAnInteriorPieceKeepsEveryOtherAddress() {
        var first = pieces(false, null);
        var cut = pieces(true, first.geometry());
        var restored = pieces(false, cut.geometry());
        for (int i : new int[] { 0, 2, 3 }) {
            assertTrue(cut.geometry().sameVertices(first.geometry(), i));
            assertTrue(cut.geometry().sameIndices(first.geometry(), i));
            assertTrue(restored.geometry().sameVertices(first.geometry(), i));
            assertTrue(restored.geometry().sameIndices(first.geometry(), i));
        }
        assertEquals(first.firstVertex(2), cut.firstVertex(1));
        assertEquals(first.firstIndex(2), cut.firstIndex(1));
        assertEquals(9, cut.indices().length);
        assertEquals(12, restored.indices().length);
    }

    private static Packed pieces(boolean cut, VulkanGeometry previous) {
        var geometry = new VulkanGeometry();
        int draws = cut ? 3 : 4;
        int[] indices = new int[3 * draws];
        int[] commands = new int[COMMAND_WORDS * draws];
        int n = 0;
        for (int i = 0; i < 4; i++) {
            if (i != 1 || !cut) {
                commands[COMMAND_WORDS * n] = 3;
                commands[COMMAND_WORDS * n + 1] = 1;
                commands[COMMAND_WORDS * n + 2] = 3 * n;
                for (int j = 3 * n; j < 3 * n + 3; j++) { indices[j] = j; }
                n++;
            }
            if (i < 3) { geometry.piece(3 * n, 3 * n, n, previous); }
        }
        var packed = pack(geometry, indices, commands, indices.length, draws);
        geometry.seal(new float[indices.length * 16], indices);
        return packed;
    }

    @Test
    void mergeCopiesOnlyWhenSourceAndDestinationAreBothContiguous() {
        record Transfer(int first, int at, int words) { }
        var writes = new ArrayList<Transfer>();
        var copies = new VulkanGeometry.Copies((first, at, words) -> writes.add(new Transfer(first, at, words)));
        copies.add(0, 0, 3);
        copies.add(3, 3, 9);
        copies.add(12, 15, 3);
        copies.add(21, 18, 6);
        copies.add(27, 24, 3);
        copies.flush();
        copies.flush();
        assertEquals(List.of(new Transfer(0, 0, 12), new Transfer(12, 15, 3), new Transfer(21, 18, 9)), writes);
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
        // Animated cloth records device offsets before the following trees are packed.
        int clothVertex = 3 + geometry.tailVertexShift();
        int clothIndex = 3 + geometry.tailIndexShift();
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
        assertEquals(clothVertex, packed.firstVertex(1));
        assertEquals(clothIndex, packed.firstIndex(1));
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
    private static Packed pack(VulkanGeometry geometry, int[] indices, int[] commands, int vertices, int opaque,
          int... pageStarts) {
        int[] original = indices.clone(), draws = commands.clone();
        var wire = geometry.prepare(indices, commands, vertices, opaque, pageStarts);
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
