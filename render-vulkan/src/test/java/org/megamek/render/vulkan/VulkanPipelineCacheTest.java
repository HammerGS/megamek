/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.megamek.render.vulkan.VulkanPipelineCache.CacheFile;

/** The on-disk boundary can be tested without native Vulkan libraries or a GPU. */
class VulkanPipelineCacheTest {
    private static final int VENDOR = 0x8086;
    private static final int GPU = 0x1234;
    private static final int DRIVER = 117;

    @TempDir
    Path directory;

    private static ByteBuffer uuid() {
        return ByteBuffer.allocate(16).putLong(0x0123456789ABCDEFL).putLong(0xFEDCBA9876543210L).flip();
    }

    private static ByteBuffer blob(int vendor, int gpu, int value) {
        // Little-endian VkPipelineCacheHeaderVersionOne followed by opaque driver bytes.
        return ByteBuffer.allocateDirect(36).order(ByteOrder.LITTLE_ENDIAN)
              .putInt(32).putInt(1).putInt(vendor).putInt(gpu).put(uuid()).putInt(value).flip();
    }

    private static Path onlyEntry(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            var paths = entries.toList();
            assertEquals(1, paths.size());
            return paths.getFirst();
        }
    }

    @Test
    void diskRoundTripAndReplacementPreserveOnlyTheDriverBlob() throws IOException {
        var local = new CacheFile(directory, VENDOR, GPU, DRIVER, 8, uuid());
        assertEquals(0, local.size());
        assertTrue(local.write(blob(VENDOR, GPU, 1)));
        assertTrue(local.write(blob(VENDOR, GPU, 2)));
        onlyEntry(directory);
        assertFalse(local.write(blob(VENDOR, GPU + 1, 3)));
        var reloaded = new CacheFile(directory, VENDOR, GPU, DRIVER, 8, uuid());
        var restored = ByteBuffer.allocateDirect(reloaded.size());
        assertTrue(reloaded.read(restored));
        assertEquals(blob(VENDOR, GPU, 2), restored);
    }

    @Test
    void rejectsForeignDataEvenWithAValidChecksum() throws IOException {
        var local = new CacheFile(directory, VENDOR, GPU, DRIVER, 8, uuid());
        assertTrue(local.write(blob(VENDOR, GPU, 1)));
        var target = onlyEntry(directory);
        var buffer = ByteBuffer.allocateDirect(local.size());
        assertFalse(new CacheFile(directory, VENDOR, GPU, DRIVER + 1, 8, uuid()).read(buffer));
        var otherUUID = uuid().put(15, (byte) 1);
        assertFalse(new CacheFile(directory, VENDOR, GPU, DRIVER, 8, otherUUID).read(buffer.clear()));
        for (int vendor : new int[] { VENDOR, VENDOR + 1 }) {
            int gpu = vendor == VENDOR ? GPU + 1 : GPU;
            var other = directory.resolve("other-" + vendor);
            var foreign = new CacheFile(other, vendor, gpu, DRIVER, 8, uuid());
            assertTrue(foreign.write(blob(vendor, gpu, 1)));
            Files.copy(onlyEntry(other), target, StandardCopyOption.REPLACE_EXISTING);
            assertFalse(local.read(buffer.clear()));
        }
    }

    @Test
    void rejectsDamagedPrefixPayloadAndLength() throws IOException {
        var local = new CacheFile(directory, VENDOR, GPU, DRIVER, 8, uuid());
        assertTrue(local.write(blob(VENDOR, GPU, 123)));
        var file = onlyEntry(directory);
        var original = Files.readAllBytes(file);
        for (int pos : new int[] { 0, 4, original.length - 1 }) {
            var broken = original.clone();
            broken[pos] ^= 1;
            Files.write(file, broken);
            assertFalse(local.read(ByteBuffer.allocateDirect(local.size())));
        }
        Files.write(file, Arrays.copyOf(original, original.length - 1));
        assertFalse(local.read(ByteBuffer.allocateDirect(local.size())));
        Files.write(file, new byte[2]);
        assertEquals(0, local.size());
        assertFalse(CacheFile.allowed(1L << 32));
        assertFalse(CacheFile.allowed(128L << 20));
    }

    @Test
    void inaccessibleDirectoryLeavesRenderingAvailable() throws IOException {
        var occupied = Files.createFile(directory.resolve("occupied"));
        var local = new CacheFile(occupied, VENDOR, GPU, DRIVER, 8, uuid());
        assertEquals(0, local.size());
        assertFalse(local.write(blob(VENDOR, GPU, 1)));
        assertTrue(Files.isRegularFile(occupied));
    }
}
