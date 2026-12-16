/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.g3d.model.data.ModelTexture;
import megamek.client.ui.clientGUI.boardview.gpu.GpuTextureCompression.Kind;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The texture cache keeps what it encoded; a damaged file is encoded again; normal maps go to BC5 as unit normals. */
class GpuTextureCompressionTest {
    @TempDir static Path cache;

    @BeforeAll
    static void natives() {
        com.badlogic.gdx.utils.GdxNativesLoader.load();
        System.setProperty(GpuTextureCompression.DIRECTORY_PROPERTY, cache.toString());
    }

    @Test
    void encodesOnceThenReadsTheFile() throws IOException {
        var first = GpuTextureCompression.prepare(image(48, 48, texel -> new int[] { texel % 251, texel % 97, 40, 255 }),
              GpuTextureCompression.Kind.COLOR).levels();
        assertEquals(GpuTextureCompression.BC1_SRGB, first.format());
        assertEquals(6, first.data().length, "48, 24, 12, 6, 3 and 1 texels across");
        long reads = count("read");
        var again = GpuTextureCompression.prepare(image(48, 48, texel -> new int[] { texel % 251, texel % 97, 40, 255 }),
              GpuTextureCompression.Kind.COLOR).levels();
        assertEquals(reads + 1, count("read"), "the second preparation reads the file");
        assertEquals(List.of(first.data()), List.of(again.data()));
    }

    @Test
    void oddCutoutsIncludeTheLastTexelWithoutTintingItsColour() {
        byte[] rgba = { -1, 0, 0, 0, 0, 0, -1, 0, 0, -1, 0, -1 };
        var levels = ColorMipmaps.levels(rgba, 3, 1, Kind.COLOR);
        assertSame(rgba, levels[0]);
        assertArrayEquals(new byte[] { 0, -1, 0, 85 }, levels[1]);
        assertEquals(2, levels.length);
    }

    @Test
    void lowCutoffCanopiesKeepGapsWithoutChangingColourOrSharingOrdinaryMips() {
        assertEquals(Kind.CANOPY, Kind.albedo("canopy-cutout", .30f, null));
        assertEquals(Kind.COLOR, Kind.albedo("canopy-snow-cutout", .30f, null));
        assertEquals(Kind.COLOR, Kind.albedo("canopy-cutout", .50f, null));
        assertEquals(Kind.COLOR, Kind.albedo("impostor", .30f, null));

        // Alternating three leaves and five holes per row. Plain averaging closes every gap at mip four.
        Texel leaf = i -> i % 8 < 3 ? new int[] { 10, 90, 15, 255 } : new int[] { 220, 0, 0, 0 };
        var plain = Kind.COLOR.colorLevels(image(128, 128, leaf));
        var canopy = Kind.CANOPY.colorLevels(image(128, 128, leaf));
        try {
            assertEquals(plain.image().getPixels(), canopy.image().getPixels());
            for (int level = 0; level < plain.levels().length; level++) {
                var before = plain.levels()[level];
                var after = canopy.levels()[level];
                for (int i = 0; i < before.limit(); i++) {
                    int value = before.get(i) & 255;
                    if (i % 4 != 3 || value == 0 || value == 255 || level >= plain.levels().length - 2) {
                        assertEquals(value, after.get(i) & 255);
                    }
                }
            }
            assertTrue((plain.levels()[3].get(3) & 255) > .30f * 255);
            assertTrue((canopy.levels()[3].get(3) & 255) < .30f * 255);
        } finally {
            plain.image().dispose();
            canopy.image().dispose();
        }
        var color = GpuTextureCompression.prepare(image(128, 128, leaf), GpuTextureCompression.Kind.COLOR).levels();
        var leaves = GpuTextureCompression.prepare(image(128, 128, leaf), GpuTextureCompression.Kind.CANOPY).levels();
        assertEquals(color.data()[0], leaves.data()[0]);
        assertTrue(bc4First(color.data()[4], 0) > .30f * 255);
        assertTrue(bc4First(leaves.data()[4], 0) < .30f * 255);
    }

    @Test
    void frondsRetainTheirLeafletsUntilTheImpostorSwitch() {
        var palm = new RigidGlb.Image("palm", null, "palm-frond-cutout_albedo.png", 0, 0, 0, 0);
        var date = new RigidGlb.Image("date#clamp", null, "vegetation/date-palm-frond-cutout_albedo.png", 0, 0, 0, 0);
        assertEquals(Kind.FROND, Kind.albedo("canopy-cutout", .5f, palm));
        assertEquals(Kind.FROND, Kind.albedo("canopy-cutout", .5f, date));
        assertEquals(Kind.COLOR, Kind.albedo("canopy-snow-cutout", .5f, palm));
        assertEquals(Kind.COLOR, Kind.albedo("impostor", .5f, palm));

        // More leaflets at the base than the tip. The higher coverage must survive in the 2x2 level alone.
        Texel frond = i -> i % 16 < (i < 128 * 64 ? 4 : 2)
              ? new int[] { 60, 95, 40, 255 } : new int[] { 200, 50, 0, 0 };
        var plain = Kind.COLOR.colorLevels(image(128, 128, frond));
        var chain = Kind.FROND.colorLevels(image(128, 128, frond));
        try {
            assertEquals(plain.image().getPixels(), chain.image().getPixels());
            for (int level = 0; level < chain.levels().length; level++) {
                var before = plain.levels()[level];
                var after = chain.levels()[level];
                if (level < 3) { assertEquals(before, after); }
                for (int j = 0; j < before.limit(); j++) {
                    if (j % 4 != 3) { assertEquals(before.get(j), after.get(j)); }
                }
            }
            assertTrue((chain.levels()[5].get(3) & 255) >= 128);
            assertTrue((chain.levels()[5].get(11) & 255) < 128);
            assertTrue((chain.levels()[6].get(3) & 255) < 128);
        } finally {
            plain.image().dispose();
            chain.image().dispose();
        }
        var compressed = GpuTextureCompression.prepare(image(128, 128, frond), Kind.FROND).levels();
        assertTrue(bc4First(compressed.data()[6], 0) >= 128);
        assertTrue(bc4First(compressed.data()[7], 0) < 128);
    }

    @Test
    void coniferMipsRetainSmallSpraysWithoutClosingTheFinalLevel() {
        // A clamped glTF sampler adds a suffix to the key. The file still identifies the authored cutout.
        var pine = new RigidGlb.Image("pine#sampler", null, "vegetation/conifer-cutout_albedo.png", 0, 0, 0, 0);
        var snow = new RigidGlb.Image("snow", null, "vegetation/conifer-snow-cutout_albedo.png", 0, 0, 0, 0);
        assertEquals(Kind.CONIFER, Kind.albedo("canopy-cutout", .5f, pine));
        assertEquals(Kind.CONIFER, Kind.albedo("canopy-snow-cutout", .5f, snow));
        assertEquals(Kind.CANOPY, Kind.albedo("canopy-cutout", .3f, pine));
        assertEquals(Kind.COLOR, Kind.albedo("impostor", .5f, pine));

        // One third of a spray survives in each quadrant. The 2x2 mip must still show needles.
        Texel needles = i -> i % 32 < 11
              ? new int[] { 20, 60, 10, 255 } : new int[] { 80, 0, 0, 0 };
        var chain = Kind.CONIFER.colorLevels(image(128, 128, needles));
        var plain = Kind.COLOR.colorLevels(image(128, 128, needles));
        try {
            assertEquals(plain.image().getPixels(), chain.image().getPixels());
            for (int i = 0; i < chain.levels().length; i++) {
                var before = plain.levels()[i];
                var after = chain.levels()[i];
                if (i < 4) { assertEquals(before, after); }
                else {
                    for (int j = 0; j < before.limit(); j++) {
                        if (j % 4 != 3) { assertEquals(before.get(j), after.get(j)); }
                    }
                }
            }
            assertTrue((chain.levels()[5].get(3) & 255) >= 128);
            assertTrue((chain.levels()[6].get(3) & 255) < 128);
        } finally {
            plain.image().dispose();
            chain.image().dispose();
        }
        var encoded = GpuTextureCompression.prepare(image(128, 128, needles), GpuTextureCompression.Kind.CONIFER).levels();
        assertTrue(bc4First(encoded.data()[6], 0) >= 128);
        assertTrue(bc4First(encoded.data()[7], 0) < 128);
    }

    @Test
    void aCookedArrayIsReadWhileItsSourcesStand() throws IOException {
        Path source = Files.writeString(cache.resolve("source.txt"), "one");
        byte[] original = Files.readAllBytes(source);
        var sources = new HashSet<GpuTextureCompression.Source>();
        var layer = GpuTextureCompression.recording(sources, () -> {
            GpuTextureCompression.used(source.toFile(), original);
            return new GpuTextureCompression.Levels(GpuTextureCompression.RGBA8, 2, 1, new ByteBuffer[] {
                  ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }),
                  ByteBuffer.wrap(new byte[] { 9, 10, 11, 12 }) });
        });
        String key = GpuTextureCompression.cookKey(List.of("two layers"));
        GpuTextureCompression.writeArray(key, new GpuTextureCompression.Levels[] { layer, layer }, sources);
        var kept = GpuTextureCompression.readArray(key, GpuTextureCompression.RGBA8, 2, 1, 2, 2);
        assertEquals(2, kept.length);
        for (var read : kept) { assertEquals(List.of(layer.data()), List.of(read.data())); }
        // Contents alone: the same length and time.
        var time = Files.getLastModifiedTime(source);
        Files.writeString(source, "two");
        Files.setLastModifiedTime(source, time);
        assertNull(GpuTextureCompression.readArray(key, GpuTextureCompression.RGBA8, 2, 1, 2, 2),
              "a changed source is cooked again");
        Files.writeString(source, "one");
        assertEquals(2, GpuTextureCompression.readArray(key, GpuTextureCompression.RGBA8, 2, 1, 2, 2).length,
              "its contents restored, the file is read again");
    }

    @Test
    void aNewMaterialOnlyInvalidatesTheMatchingModelImage() throws IOException {
        var sources = new HashSet<GpuTextureCompression.Source>();
        var image = cache.resolve("depot_albedo.png").toFile();
        BoardMaterialFiles.write(cache, image.getName(), new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB));
        var key = GpuTextureCompression.cookKey(List.of("depot"));
        var layers = twoLayers(ByteBuffer.allocate(24));
        var bytes = Files.readAllBytes(image.toPath());
        GpuTextureCompression.recording(sources, () -> {
            assertNull(GpuMaterialMaps.modelMap(image, ModelTexture.USAGE_DIFFUSE, cache.toFile()));
            GpuTextureCompression.used(image, bytes);
            return null;
        });
        GpuTextureCompression.writeArray(key, layers, sources);
        BoardMaterialFiles.tres(cache, "warehouse");
        var scratch = new GpuTextureCompression.ReadBuffer(4096);
        assertNotNull(GpuTextureCompression.readArray(key, layers[0].format(), 2, 1, 2, 2, scratch));
        BoardMaterialFiles.tres(cache, "depot");
        assertNull(GpuTextureCompression.readArray(key, layers[0].format(), 2, 1, 2, 2, scratch),
              "the image now has an authored material");
        sources.clear();
        GpuTextureCompression.recording(sources, () -> {
            var map = GpuMaterialMaps.modelMap(image, ModelTexture.USAGE_DIFFUSE, cache.toFile());
            return GpuMaterialMaps.packPixels(map.material(), map.layout());
        });
        GpuTextureCompression.writeArray(key, layers, sources);
        assertNotNull(GpuTextureCompression.readArray(key, layers[0].format(), 2, 1, 2, 2, scratch));
        Files.writeString(cache.resolve("depot.gdshader"), "shader_type spatial;");
        assertNull(GpuTextureCompression.readArray(key, layers[0].format(), 2, 1, 2, 2, scratch),
              "a standard material cannot have an adjacent shader");
    }

    @Test
    void packedChannelSharesArraySourcesAndReaderLifetime() throws IOException {
        var source = Files.writeString(cache.resolve("finish.bin"), "a");
        var sources = new HashSet<GpuTextureCompression.Source>();
        var layer = GpuTextureCompression.recording(sources, () -> {
            GpuTextureCompression.used(source.toFile(), new byte[] { 'a' });
            return new GpuTextureCompression.Levels(GpuTextureCompression.RGBA8, 2, 1, new ByteBuffer[] {
                  ByteBuffer.wrap(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }),
                  ByteBuffer.wrap(new byte[] { 9, 10, 11, 12 }) });
        });
        String key = GpuTextureCompression.cookKey(List.of("packed finish"));
        var scratch = new GpuTextureCompression.ReadBuffer(4096);
        var layers = new GpuTextureCompression.Levels[] { layer, layer };
        for (var channel : List.of(new byte[] { -1 }, new byte[] { 0 }, new byte[] { 0, -1, 72 })) {
            GpuTextureCompression.writeArray(key, layers, sources, channel);
            var kept = GpuTextureCompression.readArray(key, layer.format(), 2, 1, 2, 2, scratch);
            assertEquals(ByteBuffer.wrap(channel), scratch.channel());
            assertEquals(sources, scratch.sources);
            assertEquals(List.of(layer.data()), List.of(kept[1].data()));
        }
        Files.writeString(source, "b");
        assertNull(GpuTextureCompression.readArray(key, layer.format(), 2, 1, 2, 2, scratch));
        assertNull(scratch.channel());
        assertTrue(scratch.sources.isEmpty());
        GpuTextureCompression.writeArray(key, layers, Set.of(), new byte[] { 0, -1, 72 });
        assertNotNull(GpuTextureCompression.readArray(key, layer.format(), 2, 1, 2, 2, scratch));
        assertEquals(3, scratch.channel().remaining());
        assertTrue(scratch.sources.isEmpty());
        GpuTextureCompression.writeArray(key, layers, Set.of());
        assertNotNull(GpuTextureCompression.readArray(key, layer.format(), 2, 1, 2, 2, scratch));
        assertNull(scratch.channel());
    }

    private static GpuTextureCompression.Levels[] twoLayers(ByteBuffer data) {
        var layers = new GpuTextureCompression.Levels[2];
        for (int i = 0; i < layers.length; i++) {
            layers[i] = new GpuTextureCompression.Levels(GpuTextureCompression.RGBA8, 2, 1,
                  new ByteBuffer[] { data.slice(i * 12, 8), data.slice(i * 12 + 8, 4) });
        }
        return layers;
    }

    @Test
    void cachedMipsScatterIntoUploadSlicesWithoutAdvancingThem() throws IOException {
        var source = Files.writeString(cache.resolve("ice.txt"), "v1");
        var sources = new HashSet<GpuTextureCompression.Source>();
        GpuTextureCompression.recording(sources, () -> {
            GpuTextureCompression.used(source.toFile(), new byte[] { 'v', '1' });
            return true;
        });
        var bytes = ByteBuffer.allocate(24);
        for (int i = 0; i < bytes.capacity(); i++) { bytes.put(i, (byte) (i + 1)); }
        var original = twoLayers(bytes);
        String key = GpuTextureCompression.cookKey(List.of("ice upload"));
        GpuTextureCompression.writeArray(key, original, sources);

        var plane = ByteBuffer.allocateDirect(26);
        var upload = twoLayers(plane.slice(1, 24));
        var verified = new HashSet<GpuTextureCompression.Source>();
        assertTrue(GpuTextureCompression.recording(verified, () -> GpuTextureCompression.readInto(key, upload)));
        assertEquals(sources, verified);
        assertEquals(bytes, plane.slice(1, 24));
        assertEquals(0, plane.get(0));
        assertEquals(0, plane.get(25));
        for (var layer : upload) {
            for (var mip : layer.data()) { assertEquals(0, mip.position()); }
        }

        Files.writeString(source, "v2");
        assertFalse(GpuTextureCompression.readInto(key, upload));
        Files.writeString(source, "v1");
        var path = cache.resolve(key + ".ktx");
        byte[] file = Files.readAllBytes(path);
        Files.write(path, Arrays.copyOf(file, file.length - 1));
        assertFalse(GpuTextureCompression.readInto(key, upload));
        file[file.length - 12] ^= 1; // Last mip length, ahead of its two RGBA pixels.
        Files.write(path, file);
        assertFalse(GpuTextureCompression.readInto(key, upload));
    }

    @Test
    void reusedArrayReadsRespectFileBoundsAndLeaveIndependentReadsIntact() throws IOException {
        int format = GpuTextureCompression.RGBA8;
        var a = new GpuTextureCompression.Levels(format, 1, 1,
              new ByteBuffer[] { ByteBuffer.wrap(new byte[] { 1, 2, 3, 4 }) });
        var b = new GpuTextureCompression.Levels(format, 1, 1,
              new ByteBuffer[] { ByteBuffer.wrap(new byte[] { 5, 6, 7, 8 }) });
        String key = GpuTextureCompression.cookKey(List.of("worker reads"));
        GpuTextureCompression.writeArray(key, new GpuTextureCompression.Levels[] { a, b }, Set.of());
        var file = cache.resolve(key + ".ktx");
        byte[] whole = Files.readAllBytes(file);
        var small = new GpuTextureCompression.ReadBuffer(whole.length - 1);
        assertNull(GpuTextureCompression.readArray(key, format, 1, 1, 1, 2, small), "Over budget is a miss");
        var owned = GpuTextureCompression.readArray(key, format, 1, 1, 1, 2);
        var scratch = new GpuTextureCompression.ReadBuffer(whole.length);
        var borrowed = GpuTextureCompression.readArray(key, format, 1, 1, 1, 2, scratch);
        assertEquals(a.data()[0], borrowed[0].data()[0]);

        GpuTextureCompression.writeArray(key, new GpuTextureCompression.Levels[] { b }, Set.of());
        var next = GpuTextureCompression.readArray(key, format, 1, 1, 1, 1, scratch);
        assertEquals(b.data()[0], next[0].data()[0]);
        assertEquals(b.data()[0], borrowed[0].data()[0], "The next read reused the same storage");
        assertEquals(a.data()[0], owned[0].data()[0], "The ordinary reader owns its bytes");

        Files.write(file, Arrays.copyOf(whole, whole.length - 1));
        assertNull(GpuTextureCompression.readArray(key, format, 1, 1, 1, 2, scratch), "No stale tail on truncation");
        Files.write(file, whole);
        assertEquals(b.data()[0], GpuTextureCompression.readArray(key, format, 1, 1, 1, 2, scratch)[1].data()[0]);
    }

    @Test
    void fileBackedModelSkipsDecodeUntilItsMaterialChanges() throws IOException {
        var color = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        BoardMaterialFiles.plain(cache, "sample/model", color);
        Path file = cache.resolve("sample/model_albedo.png");
        Path definition = file.resolveSibling("model.tres");
        var kind = GpuTextureCompression.Kind.COLOR;
        var map = GpuMaterialMaps.modelMap(file.toFile(), ModelTexture.USAGE_DIFFUSE, cache.toFile());
        var first = GpuTextureCompression.prepareModel(file.toString(), kind, map.pixels()).levels();
        var hit = GpuTextureCompression.levels(file.toString(), kind, () -> fail("A cache hit decoded the image"));
        assertEquals(List.of(first.data()), List.of(hit.data()));
        assertEquals(GpuTextureCompression.BC1_SRGB, hit.format());

        var time = Files.getLastModifiedTime(definition);
        Files.writeString(definition, Files.readString(definition).replace("1.0)", "0.5)"));
        Files.setLastModifiedTime(definition, time);
        var changed = GpuMaterialMaps.modelMap(file.toFile(), ModelTexture.USAGE_DIFFUSE, cache.toFile());
        var tinted = GpuTextureCompression.prepareModel(file.toString(), kind, changed.pixels()).levels();
        assertEquals(GpuTextureCompression.BC3_SRGB, tinted.format(), "The material now has translucent albedo");

        color.setRGB(0, 0, 0xffffff);
        BoardMaterialFiles.write(file.getParent(), file.getFileName().toString(), color);
        var repainted = GpuTextureCompression.prepareModel(file.toString(), kind, changed.pixels()).levels();
        assertNotEquals(List.of(tinted.data()), List.of(repainted.data()));
    }

    @Test
    void aDamagedFileIsEncodedAgain() throws IOException {
        Set<Path> before = files();
        var first = GpuTextureCompression.prepare(image(32, 16, texel -> new int[] { 9, texel % 200, 77, 255 }),
              GpuTextureCompression.Kind.DATA).levels();
        Set<Path> written = files();
        written.removeAll(before);
        assertEquals(1, written.size(), "one file kept");
        Path file = written.iterator().next();
        byte[] whole = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(whole, whole.length - 5));
        long encoded = count("encoded");
        var again = GpuTextureCompression.prepare(image(32, 16, texel -> new int[] { 9, texel % 200, 77, 255 }),
              GpuTextureCompression.Kind.DATA).levels();
        assertEquals(encoded + 1, count("encoded"));
        assertEquals(List.of(first.data()), List.of(again.data()));
        assertArrayEquals(whole, Files.readAllBytes(file), "the file is whole again");
    }

    @Test
    void normalMapsGoToBc5AsUnitNormals() {
        // x 0.57, y 0, z 1: 15 % too long, as one of the shipped maps; the programs read its direction.
        var normals = GpuTextureCompression.prepare(image(16, 16, texel -> new int[] { 200, 128, 255, 255 }),
              GpuTextureCompression.Kind.NORMAL).levels();
        assertEquals(GpuTextureCompression.BC5, normals.format());
        int x = bc4First(normals.data()[0], 0), y = bc4First(normals.data()[0], 8);
        float fx = x / 127.5f - 1, fy = y / 127.5f - 1;
        assertEquals(0.495f, fx, 0.01f, "x of the unit normal, not of the stored one");
        assertEquals(0f, fy, 0.01f);
        // A tree impostor's atlas: mean normals with depth in alpha stays RGBA8, untaken.
        var atlas = GpuTextureCompression.prepare(image(16, 16, texel -> new int[] { 128, 128, 255, texel % 255 }),
              GpuTextureCompression.Kind.NORMAL);
        assertNull(atlas.levels());
        atlas.image().dispose();
    }

    private interface Texel { int[] rgba(int texel); }

    private static Pixmap image(int width, int height, Texel texel) {
        Pixmap image = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        ByteBuffer pixels = image.getPixels();
        for (int i = 0; i < width * height; i++) {
            for (int value : texel.rgba(i)) { pixels.put((byte) value); }
        }
        pixels.flip();
        return image;
    }

    private static Set<Path> files() throws IOException {
        try (Stream<Path> files = Files.list(cache)) {
            return files.filter(path -> path.toString().endsWith(".ktx")).collect(Collectors.toCollection(HashSet::new));
        }
    }

    /** The census count named {@code what} ("read" or "encoded"). */
    private static long count(String what) {
        Matcher matcher = Pattern.compile(what + " (\\d+)").matcher(GpuTextureCompression.census());
        assertTrue(matcher.find());
        return Long.parseLong(matcher.group(1));
    }

    /** The first texel's value in the BC4 block at {@code offset} (BC5: red at 0, green at 8). */
    private static int bc4First(ByteBuffer level, int offset) {
        int r0 = level.get(offset) & 255, r1 = level.get(offset + 1) & 255, index = level.get(offset + 2) & 7;
        if (index == 0) { return r0; }
        if (index == 1) { return r1; }
        if (r0 > r1) { return ((8 - index) * r0 + (index - 1) * r1) / 7; }
        if (index == 6) { return 0; }
        if (index == 7) { return 255; }
        return ((6 - index) * r0 + (index - 1) * r1) / 5;
    }
}
