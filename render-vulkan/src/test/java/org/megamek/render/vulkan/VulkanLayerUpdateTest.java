/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class VulkanLayerUpdateTest {
    @Test
    void hashEveryMipAndPreserveThePixelsPosition() throws NoSuchAlgorithmException {
        var hash = MessageDigest.getInstance("SHA-256");
        var pixels = ByteBuffer.allocate(1 + 3 * (16 + 4 + 1)).position(1);
        var before = VulkanLayerUpdate.fingerprints(hash, pixels, 4, 3, 3, 1);
        pixels.put(1 + 3 * (16 + 4) + 1, (byte) 1);
        var after = VulkanLayerUpdate.fingerprints(hash, pixels, 4, 3, 3, 1);
        assertEquals(1, pixels.position());
        assertEquals(List.of(new VulkanLayerUpdate.Range(1, 1)), new VulkanLayerUpdate(before, after).uploads);
    }

    @Test
    void moveOverlapsBeforeUploadingNewLayers() {
        var before = palette(1, 2, 3, 4, 5, 6);
        var after = palette(1, 7, 8, 2, 4, 5, 6);
        var update = new VulkanLayerUpdate(before, after);
        assertEquals(List.of(new VulkanLayerUpdate.Range(1, 2)), update.uploads);
        replay(before, after, update);
    }

    @Test
    void aPackedInsertionMovesEveryDisplacedLayerBeforeOverwritingItsSource() {
        var before = palette(1, 2, 3, 1, 2, 4, 5, 6);
        for (int first = 0; first <= before.length; first++) {
            for (int added = 1; added <= 4; added++) {
                var after = Arrays.copyOf(before, before.length + added);
                System.arraycopy(before, first, after, first + added, before.length - first);
                for (int i = 0; i < added; i++) { after[first + i] = new byte[] { (byte) (10 + i) }; }
                var update = new VulkanLayerUpdate(before, after, first);
                assertEquals(added, update.packedLayers);
                assertEquals(List.of(new VulkanLayerUpdate.Range(first, added)), update.uploads);
                replay(before, after, update);
            }
        }
    }

    @Test
    void aNewChannelCanCopyFromAnAlreadyShiftedLayer() {
        var before = palette(1, 2, 3, 4, 5);
        var after = palette(1, 4, 7, 3, 2, 3, 4, 5);
        var update = new VulkanLayerUpdate(before, after, 1);
        assertEquals(1, update.firstLayer);
        assertEquals(List.of(new VulkanLayerUpdate.Range(2, 1)), update.uploads);
        replay(before, after, update);
    }

    @Test
    void cycleUsesARetiredSlotOrAnIncomingLayerWithoutAllocatingScratchStorage() {
        var before = palette(1, 2, 3, 4);
        var smaller = palette(3, 2, 1);
        var shrink = new VulkanLayerUpdate(before, smaller);
        assertTrue(shrink.uploads.isEmpty());
        replay(before, smaller, shrink);
        var changed = palette(2, 1, 3, 5);
        var edit = new VulkanLayerUpdate(before, changed);
        assertEquals(List.of(new VulkanLayerUpdate.Range(3, 1)), edit.uploads);
        replay(before, changed, edit);
        var swap = palette(2, 1, 3, 4);
        var permutation = new VulkanLayerUpdate(before, swap);
        assertEquals(1, permutation.uploads.size());
        assertEquals(1, permutation.uploads.getFirst().layers());
        replay(before, swap, permutation);
    }

    @Test
    void preserveContentsAcrossReorderingCyclesDuplicatesAndSizeChanges() {
        var random = new Random(1234);
        for (int trial = 0; trial < 500; trial++) {
            var before = palette(random.ints(1 + random.nextInt(48), 0, 24).toArray());
            var after = palette(random.ints(1 + random.nextInt(48), 0, 24).toArray());
            replay(before, after, new VulkanLayerUpdate(before, after));
        }
    }

    private static byte[][] palette(int... ids) {
        return Arrays.stream(ids).mapToObj(id -> new byte[] { (byte) id }).toArray(byte[][]::new);
    }

    private static void replay(byte[][] before, byte[][] after, VulkanLayerUpdate update) {
        var image = Arrays.copyOf(before, Math.max(before.length, after.length));
        for (var pass : update.passes) {
            var sources = new BitSet();
            var destinations = new BitSet();
            for (var move : pass) {
                sources.set(move.from());
                assertFalse(destinations.get(move.to()));
                destinations.set(move.to());
                image[move.to()] = image[move.from()];
            }
            assertFalse(sources.intersects(destinations));
        }
        var packed = Arrays.copyOfRange(after, update.firstLayer, update.firstLayer + update.packedLayers);
        for (var range : update.uploads) {
            System.arraycopy(packed, range.first() - update.firstLayer, image, range.first(), range.layers());
        }
        assertArrayEquals(after, Arrays.copyOf(image, after.length));
    }

    @Test
    void boundedReserveHandlesSmallEditsAndDeviceLimits() {
        assertEquals(50, VulkanLayerUpdate.capacity(44, 256));
        assertEquals(78, VulkanLayerUpdate.capacity(72, 256));
        assertEquals(256, VulkanLayerUpdate.capacity(254, 256));
        assertTrue(VulkanLayerUpdate.fits(45, 50));
        assertFalse(VulkanLayerUpdate.fits(51, 50));
        assertFalse(VulkanLayerUpdate.fits(41, 50));
        for (int size = 1; size <= 256; size++) {
            int capacity = VulkanLayerUpdate.capacity(size, 256);
            assertTrue(VulkanLayerUpdate.fits(size, capacity));
            assertTrue(capacity <= 256 && capacity <= size + size / 5 && capacity <= size + 6);
        }
    }

    @Test
    void aSnapshotPreventsOwnershipTransferUntilReleased() {
        var releases = new AtomicInteger();
        var owner = new VulkanShared<>("image", ignored -> releases.incrementAndGet());
        var snapshot = owner.retain();
        assertThrows(IllegalStateException.class, owner::take);
        snapshot.close();
        try (var next = new VulkanShared<>(owner.take(), ignored -> releases.incrementAndGet())) {
            assertEquals("image", next.get());
        }
        assertEquals(1, releases.get());
    }
}
