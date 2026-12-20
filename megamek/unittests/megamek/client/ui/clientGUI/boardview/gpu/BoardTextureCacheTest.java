/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BoardTextureCacheTest {
    @TempDir static Path cache;
    private static String previous;

    @BeforeAll
    static void useTestCache() {
        previous = System.setProperty(BoardTextureCache.DIRECTORY_PROPERTY, cache.toString());
    }

    @AfterAll
    static void restoreCache() {
        if (previous == null) { System.clearProperty(BoardTextureCache.DIRECTORY_PROPERTY); }
        else { System.setProperty(BoardTextureCache.DIRECTORY_PROPERTY, previous); }
    }

    @Test
    void aCookedArrayIsReadWhileItsSourcesStand() throws IOException {
        Path source = Files.writeString(cache.resolve("source.txt"), "one");
        byte[] original = Files.readAllBytes(source);
        var sources = new HashSet<BoardTextureCache.Source>();
        var layer = BoardTextureCache.recording(sources, () -> {
            BoardTextureCache.used(source.toFile(), original);
            return new BoardTextureCache.Levels(2, 1, new ByteBuffer[] {
                  ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }),
                  ByteBuffer.wrap(new byte[] { 9, 10, 11, 12 }) });
        });
        String key = BoardTextureCache.cookKey("test", List.of("two layers"));
        BoardTextureCache.writeArray(key, new BoardTextureCache.Levels[] { layer, layer }, sources);
        var scratch = new BoardTextureCache.ReadBuffer(4096);
        var kept = BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch);
        assertEquals(2, kept.length);
        for (var read : kept) { assertEquals(List.of(layer.data()), List.of(read.data())); }
        // Contents alone: the same length and time.
        var time = Files.getLastModifiedTime(source);
        Files.writeString(source, "two");
        Files.setLastModifiedTime(source, time);
        assertNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch),
              "a changed source is cooked again");
        Files.writeString(source, "one");
        assertEquals(2, BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch).length,
              "its contents restored, the file is read again");
    }

    @Test
    void aNewMaterialOnlyInvalidatesTheMatchingModelImage() throws IOException {
        var sources = new HashSet<BoardTextureCache.Source>();
        var image = cache.resolve("depot_albedo.png").toFile();
        BoardMaterialFiles.write(cache, image.getName(), new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB));
        var key = BoardTextureCache.cookKey("test", List.of("depot"));
        var layers = twoLayers(ByteBuffer.allocate(24));
        var bytes = Files.readAllBytes(image.toPath());
        BoardTextureCache.recording(sources, () -> {
            assertNull(GpuMaterialMaps.modelMap(image, ModelTexture.USAGE_DIFFUSE, cache.toFile()));
            BoardTextureCache.used(image, bytes);
            return null;
        });
        BoardTextureCache.writeArray(key, layers, sources);
        BoardMaterialFiles.tres(cache, "warehouse");
        var scratch = new BoardTextureCache.ReadBuffer(4096);
        assertNotNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch));
        BoardMaterialFiles.tres(cache, "depot");
        assertNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch),
              "the image now has an authored material");
        sources.clear();
        BoardTextureCache.recording(sources, () -> {
            var map = GpuMaterialMaps.modelMap(image, ModelTexture.USAGE_DIFFUSE, cache.toFile());
            return GpuMaterialMaps.packPixels(map.material(), map.layout());
        });
        BoardTextureCache.writeArray(key, layers, sources);
        assertNotNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch));
        Files.writeString(cache.resolve("depot.gdshader"), "shader_type spatial;");
        assertNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch),
              "a standard material cannot have an adjacent shader");
    }

    @Test
    void packedChannelSharesArraySourcesAndReaderLifetime() throws IOException {
        var source = Files.writeString(cache.resolve("finish.bin"), "a");
        var sources = new HashSet<BoardTextureCache.Source>();
        var layer = BoardTextureCache.recording(sources, () -> {
            BoardTextureCache.used(source.toFile(), new byte[] { 'a' });
            return new BoardTextureCache.Levels(2, 1, new ByteBuffer[] {
                  ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }),
                  ByteBuffer.wrap(new byte[] { 9, 10, 11, 12 }) });
        });
        String key = BoardTextureCache.cookKey("test", List.of("packed finish"));
        var scratch = new BoardTextureCache.ReadBuffer(4096);
        var layers = new BoardTextureCache.Levels[] { layer, layer };
        for (var channel : List.of(new byte[] { -1 }, new byte[] { 0 }, new byte[] { 0, -1, 72 })) {
            BoardTextureCache.writeArray(key, layers, sources, channel);
            var kept = BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch);
            assertEquals(ByteBuffer.wrap(channel), scratch.channel());
            assertEquals(sources, scratch.sources);
            assertEquals(List.of(layer.data()), List.of(kept[1].data()));
        }
        Files.writeString(source, "b");
        assertNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch));
        assertNull(scratch.channel());
        assertTrue(scratch.sources.isEmpty());
        BoardTextureCache.writeArray(key, layers, Set.of(), new byte[] { 0, -1, 72 });
        assertNotNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch));
        assertEquals(3, scratch.channel().remaining());
        assertTrue(scratch.sources.isEmpty());
        BoardTextureCache.writeArray(key, layers, Set.of());
        assertNotNull(BoardTextureCache.readArray(key, 2, 1, 2, 2, scratch));
        assertNull(scratch.channel());
    }

    private static BoardTextureCache.Levels[] twoLayers(ByteBuffer data) {
        var layers = new BoardTextureCache.Levels[2];
        for (int i = 0; i < layers.length; i++) {
            layers[i] = new BoardTextureCache.Levels(2, 1,
                  new ByteBuffer[] { data.slice(i * 12, 8), data.slice(i * 12 + 8, 4) });
        }
        return layers;
    }

    @Test
    void cachedMipsScatterIntoUploadSlicesWithoutAdvancingThem() throws IOException {
        var source = Files.writeString(cache.resolve("ice.txt"), "v1");
        var sources = new HashSet<BoardTextureCache.Source>();
        BoardTextureCache.recording(sources, () -> {
            BoardTextureCache.used(source.toFile(), new byte[] { 'v', '1' });
            return true;
        });
        var bytes = ByteBuffer.allocate(24);
        for (int i = 0; i < bytes.capacity(); i++) { bytes.put(i, (byte) (i + 1)); }
        var original = twoLayers(bytes);
        String key = BoardTextureCache.cookKey("test", List.of("ice upload"));
        BoardTextureCache.writeArray(key, original, sources);

        var plane = ByteBuffer.allocateDirect(26);
        var upload = twoLayers(plane.slice(1, 24));
        var verified = new HashSet<BoardTextureCache.Source>();
        assertTrue(BoardTextureCache.recording(verified, () -> BoardTextureCache.readInto(key, upload)));
        assertEquals(sources, verified);
        assertEquals(bytes, plane.slice(1, 24));
        assertEquals(0, plane.get(0));
        assertEquals(0, plane.get(25));
        for (var layer : upload) {
            for (var mip : layer.data()) { assertEquals(0, mip.position()); }
        }

        Files.writeString(source, "v2");
        assertFalse(BoardTextureCache.readInto(key, upload));
        Files.writeString(source, "v1");
        var path = cache.resolve(key + ".ktx");
        byte[] file = Files.readAllBytes(path);
        Files.write(path, Arrays.copyOf(file, file.length - 1));
        assertFalse(BoardTextureCache.readInto(key, upload));
        file[file.length - 12] ^= 1; // Last mip length, ahead of its two RGBA pixels.
        Files.write(path, file);
        assertFalse(BoardTextureCache.readInto(key, upload));
    }

    @Test
    void reusedArrayReadsRespectFileBoundsAndLeaveIndependentReadsIntact() throws IOException {
        var a = new BoardTextureCache.Levels(1, 1,
              new ByteBuffer[] { ByteBuffer.wrap(new byte[] { 1, 2, 3, 4 }) });
        var b = new BoardTextureCache.Levels(1, 1,
              new ByteBuffer[] { ByteBuffer.wrap(new byte[] { 5, 6, 7, 8 }) });
        String key = BoardTextureCache.cookKey("test", List.of("worker reads"));
        BoardTextureCache.writeArray(key, new BoardTextureCache.Levels[] { a, b }, Set.of());
        var file = cache.resolve(key + ".ktx");
        byte[] whole = Files.readAllBytes(file);
        var small = new BoardTextureCache.ReadBuffer(whole.length - 1);
        assertNull(BoardTextureCache.readArray(key, 1, 1, 1, 2, small), "Over budget is a miss");
        var owned = BoardTextureCache.readArray(key, 1, 1, 1, 2, new BoardTextureCache.ReadBuffer(whole.length));
        var scratch = new BoardTextureCache.ReadBuffer(whole.length);
        var borrowed = BoardTextureCache.readArray(key, 1, 1, 1, 2, scratch);
        assertEquals(a.data()[0], borrowed[0].data()[0]);

        BoardTextureCache.writeArray(key, new BoardTextureCache.Levels[] { b }, Set.of());
        var next = BoardTextureCache.readArray(key, 1, 1, 1, 1, scratch);
        assertEquals(b.data()[0], next[0].data()[0]);
        assertEquals(b.data()[0], borrowed[0].data()[0], "The next read reused the same storage");
        assertEquals(a.data()[0], owned[0].data()[0], "An independent reader owns its bytes");

        Files.write(file, Arrays.copyOf(whole, whole.length - 1));
        assertNull(BoardTextureCache.readArray(key, 1, 1, 1, 2, scratch), "No stale tail on truncation");
        Files.write(file, whole);
        assertEquals(b.data()[0], BoardTextureCache.readArray(key, 1, 1, 1, 2, scratch)[1].data()[0]);
    }

    @Test
    void pruningDropsUnusedEntriesThenTheLeastRecentlyUsedBeyondTheCapacity(@TempDir Path directory)
          throws IOException {
        Instant now = Instant.parse("2026-10-15T12:00:00Z");
        Path recent = file(directory, '1', ".ktx", 100, now.minus(Duration.ofHours(1)));
        Path older = file(directory, '2', ".ktx", 100, now.minus(Duration.ofDays(2)));
        Path oldest = file(directory, '3', ".ktx", 100, now.minus(Duration.ofDays(3)));
        Path expired = file(directory, '4', ".ktx", 10, now.minus(Duration.ofDays(31)));
        Path abandoned = file(directory, '5', "-7.tmp", 10, now.minus(Duration.ofDays(2)));
        Path writing = file(directory, '6', "-8.tmp", 10, now.minus(Duration.ofMinutes(1)));
        Path foreign = directory.resolve("notes.txt");
        Files.writeString(foreign, "kept");
        Files.setLastModifiedTime(foreign, FileTime.from(now.minus(Duration.ofDays(400))));

        BoardTextureCache.prune(directory, now, 350);
        assertFalse(Files.exists(expired), "An entry unused for 31 days expires, though it would fit");
        assertTrue(Files.exists(recent) && Files.exists(older) && Files.exists(oldest));
        assertFalse(Files.exists(abandoned), "A day-old partial write is abandoned");
        assertTrue(Files.exists(writing), "Another MegaMek may still be writing");
        assertTrue(Files.exists(foreign), "Other files are left alone");

        BoardTextureCache.prune(directory, now, 250);
        assertTrue(Files.exists(recent) && Files.exists(older), "The most recently used entries fit");
        assertFalse(Files.exists(oldest), "The least recently used entry exceeds the capacity");
    }

    /** A file named like an entry of the digit, with the suffix, size and last use. */
    private static Path file(Path directory, char digit, String suffix, int size, Instant used) throws IOException {
        Path file = directory.resolve(String.valueOf(digit).repeat(64) + suffix);
        Files.write(file, new byte[size]);
        Files.setLastModifiedTime(file, FileTime.from(used));
        return file;
    }
}
