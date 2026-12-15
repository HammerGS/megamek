/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelTexture;
import com.badlogic.gdx.utils.BufferUtils;
import megamek.common.Configuration;
import megamek.logging.MMLogger;
import org.lwjgl.stb.STBDXT;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Model textures stored block-compressed: colour maps BC1 or BC3 in sRGB, normal maps BC5 (x and y; model-surface.glsl and
 * terrain-foliage.frag rebuild z where a normal map reads blue 0), finish maps BC1 or BC3, heightmaps BC4; nothing needs
 * GL 4.2's BPTC, so macOS's 4.1 takes the same formats. An image is encoded once, its mip levels made as the uncompressed
 * texture's (GpuColorTexture's alpha-weighted colour levels; a box filter for data, as glGenerateMipmap's, each level's
 * normals then made unit as the programs normalise them), by LWJGL's stb_dxt, and kept as a KTX file in the texture cache
 * beside the program cache. File-backed models use the same source checks as material arrays to skip decoding.
 * Embedded images are keyed by their pixels, format and encoder. Where the driver lacks a format, or
 * {@code -Dmegamek.gpu.compressedTextures=false} is given, the texture is RGBA8 as before.
 * <p>
 * The board's material arrays (GpuAssets) are cooked into the same cache: each unit of layers as the upload takes it
 * (colour BC3 in sRGB where the card has it, data RGBA8 with its mips), keyed by the code that cooks
 * ({@link #cookKey}) and what the layers are, the files the cooking read listed in the file with their contents'
 * digests ({@link #recording}): a later load reads the file and decodes nothing, and a source whose contents
 * changed, or a new build, cooks again. The cache keeps at most {@link #CAPACITY} bytes, least recently used first,
 * as the program cache does.
 */
final class GpuTextureCompression {
    private static final MMLogger LOGGER = MMLogger.create(GpuTextureCompression.class);
    /**
     * {@code -Dmegamek.gpu.compressedTextures=false} makes every model texture and material colour array RGBA8, as a
     * driver without the formats has it.
     */
    static final boolean ON = Boolean.parseBoolean(System.getProperty("megamek.gpu.compressedTextures", "true"));
    /** {@code -Dmegamek.gpu.textureCacheDir=...} keeps the files elsewhere, as the program cache's property does. */
    static final String DIRECTORY_PROPERTY = "megamek.gpu.textureCacheDir";
    /** Part of every file's key: files another encoder or setting made are not read. */
    private static final String ENCODER = "stb_dxt highqual 2 unit normals";
    static final long CAPACITY = 1L << 30;

    static final int BC1_SRGB = 0x8C4C, BC3_SRGB = 0x8C4F, BC1 = 0x83F0, BC3 = 0x83F3, BC4 = 0x8DBB, BC5 = 0x8DBD;
    /** Uncompressed layers of the material arrays, as their upload stores them. */
    static final int RGBA8 = 0x8058, SRGB8_ALPHA8 = 0x8C43;
    private static final int GL_RED = 0x1903, GL_RG = 0x8227, GL_RGB = 0x1907, GL_RGBA = 0x1908;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    /** The key of a cooked file's one key/value pair: the files it was made from ({@link #recording}). */
    // A terrain load verifies many cached layers on each worker. Reuse its read buffer across files.
    private static final ThreadLocal<byte[]> SOURCE_BUFFER = ThreadLocal.withInitial(() -> new byte[64 * 1024]);
    private static final String SOURCES = "megamek.sources";
    private static final byte[] CHANNEL = "megamek.channel\0".getBytes(StandardCharsets.UTF_8);
    private static final byte[] IDENTIFIER = { (byte) 0xAB, 'K', 'T', 'X', ' ', '1', '1', (byte) 0xBB, '\r', '\n', 0x1A, '\n' };

    /** How a model image's role is stored: its colour (sRGB) with alpha as coverage or paint, a normal, finish data, height. */
    enum Kind {
        COLOR(BC1_SRGB, BC3_SRGB), CANOPY(BC1_SRGB, BC3_SRGB), CONIFER(BC1_SRGB, BC3_SRGB),
        FROND(BC1_SRGB, BC3_SRGB), PAINT(BC3_SRGB, BC3_SRGB),
        NORMAL(BC5, 0), DATA(BC1, BC3), HEIGHT(BC4, BC4);

        final int opaqueFormat, alphaFormat;

        Kind(int opaqueFormat, int alphaFormat) {
            this.opaqueFormat = opaqueFormat;
            this.alphaFormat = alphaFormat;
        }

        /** GL and Vulkan must choose the same coverage when the card shrinks to a few texels. */
        static Kind albedo(String material, float cutoff, RigidGlb.Image image) {
            boolean canopy = "canopy-cutout".equals(material);
            if (canopy && cutoff == .30f) { return CANOPY; }
            if (cutoff != .5f || image == null || image.file() == null
                  || !(canopy || "canopy-snow-cutout".equals(material))) { return COLOR; }
            return switch (new File(image.file()).getName()) {
                case "conifer-cutout_albedo.png", "conifer-snow-cutout_albedo.png" -> CONIFER;
                case "palm-frond-cutout_albedo.png", "date-palm-frond-cutout_albedo.png" -> canopy ? FROND : COLOR;
                default -> COLOR;
            };
        }

        GpuColorTexture.Cutout colorLevels(Pixmap image) {
            return switch (this) {
                case CANOPY -> GpuColorTexture.canopyLevels(image);
                case CONIFER -> GpuColorTexture.coniferLevels(image);
                case FROND -> GpuColorTexture.frondLevels(image);
                case COLOR, PAINT -> GpuColorTexture.allLevels(image, this == PAINT);
                default -> throw new IllegalArgumentException("Expected a colour texture");
            };
        }
    }

    /** An image's compressed mip levels, level 0 first. */
    record Levels(int format, int width, int height, ByteBuffer[] data) { }

    /** {@link #prepare}'s result: the levels, or the image itself where it stays as today. */
    record Prepared(Levels levels, Pixmap image) { }

    private static final AtomicLong HITS = new AtomicLong(), ENCODED = new AtomicLong(), ENCODING = new AtomicLong();
    private static Boolean s3tc, srgb;

    private GpuTextureCompression() { }

    /**
     * The storage of a model image read in glTF role {@code usage} ({@code paint}: an albedo whose alpha is a paint mask),
     * or null where it stays as today: the property is off, the role has no compressed form, or the driver lacks it.
     * Call on the GL thread.
     */
    static Kind kind(int usage, boolean paint) {
        if (!ON) { return null; }
        detect();
        // RGTC (BC4, BC5) is core since GL 3.0.
        return switch (usage) {
            case ModelTexture.USAGE_DIFFUSE -> srgb ? paint ? Kind.PAINT : Kind.COLOR : null;
            case ModelTexture.USAGE_EMISSIVE -> srgb ? Kind.COLOR : null;
            case ModelTexture.USAGE_NORMAL -> Kind.NORMAL;
            case ModelTexture.USAGE_AMBIENT, GpuMaterialMaps.METALLIC_ROUGHNESS_USAGE -> s3tc ? Kind.DATA : null;
            case GpuMaterialMaps.HEIGHT_USAGE -> Kind.HEIGHT;
            default -> null;
        };
    }

    /** The material colour arrays' format: BC3 in sRGB (height in alpha), or 0 where they stay RGBA8. GL thread. */
    static int colorArrayFormat() {
        if (!ON) { return 0; }
        detect();
        return srgb ? BC3_SRGB : 0;
    }

    private static synchronized void detect() {
        if (s3tc != null) { return; }
        boolean dxt = Gdx.graphics.supportsExtension("GL_EXT_texture_compression_s3tc");
        srgb = dxt && Gdx.graphics.supportsExtension("GL_EXT_texture_sRGB");
        s3tc = dxt;
        // stb_dxt's first call fills its tables: here, before the pool's threads call it together.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            STBDXT.stb_compress_dxt_block(stack.calloc(16), stack.calloc(64), true, STBDXT.STB_DXT_HIGHQUAL);
        }
        LOGGER.info("Compressed textures: S3TC {}, its sRGB forms {}, RGTC core", s3tc, srgb);
    }

    /** A file-backed model can reuse all its levels before allocating or decoding the source pixels. */
    static Prepared prepareModel(String source, Kind kind, Supplier<Pixmap> pixels) {
        String key = source == null ? null : cookKey(List.of("model", ENCODER, kind.name(), source));
        if (key == null) { return prepare(pixels.get(), kind); }
        Levels[] cached = read(key, kind, null);
        if (cached != null) {
            HITS.incrementAndGet();
            return new Prepared(cached[0], null);
        }
        var sources = new LinkedHashSet<Source>();
        Pixmap image = recording(sources, pixels);
        return prepare(image, kind, sources.isEmpty() ? null : key, sources);
    }

    /**
     * {@code image}'s levels in {@code kind}'s format, read from the cache or encoded and kept there; it takes the image.
     * A normal map whose alpha carries data or whose texels do not face out of the surface (a tree impostor's mean normals
     * and depth) comes back as it is, untaken.
     */
    static Prepared prepare(Pixmap image, Kind kind) {
        return prepare(image, kind, null, List.of());
    }

    private static Prepared prepare(Pixmap image, Kind kind, String key, Collection<Source> sources) {
        byte[] rgba;
        try {
            rgba = rgba(image);
        } catch (RuntimeException | Error failure) { image.dispose(); throw failure; }
        int width = image.getWidth(), height = image.getHeight();
        int format = kind.opaqueFormat == kind.alphaFormat || opaque(rgba) ? kind.opaqueFormat : kind.alphaFormat;
        if (format == 0 || (kind == Kind.NORMAL && !facesOut(rgba))) { return new Prepared(null, image); }
        if (key == null) {
            key = key(kind, format, width, height, rgba);
            Levels[] cached = read(key, null, new Layout(format, width, height, levelCount(width, height), 0));
            if (cached != null) {
                image.dispose();
                HITS.incrementAndGet();
                return new Prepared(cached[0], null);
            }
        }
        long start = System.nanoTime();
        byte[][] levels = switch (kind) {
            case COLOR, CANOPY, CONIFER, FROND, PAINT -> colorLevels(image, rgba, kind);
            case NORMAL -> unit(dataLevels(image, rgba));
            case DATA, HEIGHT -> dataLevels(image, rgba);
        };
        ByteBuffer[] data = new ByteBuffer[levels.length];
        for (int level = 0, w = width, h = height; level < levels.length; level++, w = Math.max(1, w / 2), h = Math.max(1, h / 2)) {
            data[level] = encode(levels[level], w, h, format);
        }
        ENCODING.addAndGet(System.nanoTime() - start);
        ENCODED.incrementAndGet();
        var result = new Levels(format, width, height, data);
        write(key, new Levels[] { result }, false, sources, null);
        return new Prepared(result, null);
    }

    /** {@link #prepare}'s levels of an image whose first preparation compressed it (a managed texture's reload). */
    static Levels levels(String source, Kind kind, Supplier<Pixmap> pixels) {
        var prepared = prepareModel(source, kind, pixels);
        if (prepared.levels() == null) {
            prepared.image().dispose();
            throw new IllegalStateException("A compressed texture's image no longer compresses");
        }
        return prepared.levels();
    }

    /** A managed texture of {@code first}, prepared again from {@code again} if the context is restored. */
    static Texture texture(Levels first, Supplier<Levels> again, boolean color) {
        return new Texture(new Data(first, again, color));
    }

    /** For development runs: files read, images encoded and the encoding's summed thread time. */
    static String census() {
        return "texture cache read " + HITS.get() + " encoded " + ENCODED.get() + " encoding ms "
              + ENCODING.get() / 1_000_000 + " cooked read " + COOKED_HITS.get() + " made " + COOKED.get();
    }

    private static final AtomicLong COOKED_HITS = new AtomicLong(), COOKED = new AtomicLong();

    /** Verify the source contents with one bounded buffer shared by the files of a cache entry. */
    record Source(File file, String digest) {
        boolean unchanged(byte[] buffer) {
            var crc = new CRC32();
            var castagnoli = new CRC32C();
            try (var in = Files.newInputStream(file.toPath())) {
                long length = 0;
                for (int n; (n = in.read(buffer)) != -1;) {
                    crc.update(buffer, 0, n);
                    castagnoli.update(buffer, 0, n);
                    length += n;
                }
                return digest.equals(fingerprint(crc, castagnoli, length));
            } catch (IOException | RuntimeException unreadable) {
                return false;
            }
        }
    }

    /** The files {@link #used} notes while {@link #recording} work runs on this thread. */
    private static final ThreadLocal<Set<Source>> USED = new ThreadLocal<>();

    /** Record the definition as parsed, even if the file changed before the texture was packed. */
    static void used(GodotMaterial.Source source) {
        if (USED.get() != null) { used(source.file(), source.text().getBytes(StandardCharsets.UTF_8)); }
    }

    /** Record the exact bytes being decoded, even if the file changes during preparation. */
    static void used(File file, byte[] encoded) {
        var used = USED.get();
        if (used != null) {
            used.add(new Source(file.getAbsoluteFile(), digest(encoded)));
        }
    }

    /** {@code work}'s result; every file read meanwhile on this thread ({@link #used}) is added to {@code used}. */
    static <T> T recording(Set<Source> used, Supplier<T> work) {
        var outer = USED.get();
        USED.set(used);
        try {
            return work.get();
        } finally {
            USED.set(outer);
            if (outer != null) { outer.addAll(used); }
        }
    }

    /**
     * A cooked file's key: SHA-256 of the code that cooks ({@link #code}) and {@code parts}, which say what was cooked;
     * null where the code cannot be named, and then nothing is kept.
     */
    static String cookKey(List<String> parts) {
        return cookKey(code(), parts);
    }

    static String cookKey(String code, List<String> parts) {
        if (code == null) { return null; }
        var digest = sha256();
        digest.update(code.getBytes(StandardCharsets.UTF_8));
        for (String part : parts) { digest.update(('\n' + part).getBytes(StandardCharsets.UTF_8)); }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * A digest of {@code bytes}, for a part of a {@link #cookKey} held in memory and for a source's contents: their
     * CRC-32, their CRC-32C (64 bits together) and their length. The JVM computes both in hardware from the first call,
     * where a load would hash its hundred megabytes of maps through SHA-256 before the JIT compiled it.
     */
    static String digest(byte[] bytes) {
        var crc = new CRC32();
        var castagnoli = new CRC32C();
        crc.update(bytes);
        castagnoli.update(bytes);
        return fingerprint(crc, castagnoli, bytes.length);
    }

    private static String fingerprint(CRC32 crc, CRC32C castagnoli, long length) {
        return String.format("%08x%08x:%d", crc.getValue(), castagnoli.getValue(), length);
    }

    /**
     * {@code count} kept layers ({@link #writeArray}) of {@code format} with {@code levels} levels, or null: none, one
     * that does not match, or one whose sources changed since.
     */
    static Levels[] readArray(String key, int format, int width, int height, int levels, int count) {
        return readArray(key, format, width, height, levels, count, null);
    }

    /** One reader's bounded scratch storage. Cache misses without a file allocate no native memory. */
    static final class ReadBuffer {
        private final int capacity;
        private ByteBuffer bytes;
        private ByteBuffer channel;

        /** Optional single-channel mip data, borrowed for the same lifetime as the array levels. */
        ByteBuffer channel() { return channel; }

        ReadBuffer(int capacity) {
            if (capacity <= 0) { throw new IllegalArgumentException("Empty texture read buffer"); }
            this.capacity = capacity;
        }

        private ByteBuffer borrow(int size) {
            if (size > capacity) { return null; }
            if (bytes == null) { bytes = ByteBuffer.allocateDirect(capacity); }
            return bytes.clear().limit(size);
        }
    }

    /** With scratch, consume all returned levels before reading another file into it. */
    static Levels[] readArray(String key, int format, int width, int height, int levels, int count,
          ReadBuffer scratch) {
        if (scratch != null) { scratch.channel = null; }
        var kept = read(key, null, new Layout(format, width, height, levels, count), scratch, null);
        if (kept != null) { COOKED_HITS.incrementAndGet(); }
        return kept;
    }

    /** Keeps {@code layers} under {@code key} as one file, made from {@code sources}. */
    static void writeArray(String key, Levels[] layers, Collection<Source> sources) {
        writeArray(key, layers, sources, null);
    }

    /** Store auxiliary material data with the same source fingerprints and atomic replacement as the RGBA layers. */
    static void writeArray(String key, Levels[] layers, Collection<Source> sources, byte[] auxiliary) {
        COOKED.incrementAndGet();
        write(key, layers, true, sources, auxiliary);
    }

    /**
     * Levels of a colour array's layer, level 0 given: RGB averaged in linear light and alpha as it is, as
     * glGenerateMipmap averages an sRGB texture, all of them encoded in {@code format}.
     */
    static ByteBuffer[] colorArrayLevels(ByteBuffer level0, int width, int height, int format) {
        byte[] rgba = new byte[width * height * 4];
        level0.get(level0.position(), rgba);
        byte[][] levels = boxLevels(rgba, width, height, true);
        ByteBuffer[] data = new ByteBuffer[levels.length];
        for (int level = 0, w = width, h = height; level < levels.length; level++) {
            data[level] = encode(levels[level], w, h, format);
            w = Math.max(1, w / 2);
            h = Math.max(1, h / 2);
        }
        return data;
    }

    /** A full mip chain's length. */
    static int levelCount(int width, int height) { return 32 - Integer.numberOfLeadingZeros(Math.max(width, height)); }

    /** The bytes of one level of one layer in {@code format}. */
    static int size(int width, int height, int format) {
        return format == RGBA8 || format == SRGB8_ALPHA8 ? width * height * 4
              : ((width + 3) / 4) * ((height + 3) / 4) * blockBytes(format);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("Every Java platform provides SHA-256", missing);
        }
    }

    /** Hash only the classes involved in a fixed cooking pipeline. JAR and loose classes share the same keys. */
    static String cookingCode(Class<?>... classes) {
        var hash = sha256();
        hash.update(libraryVersions().getBytes(StandardCharsets.UTF_8));
        var names = new java.util.TreeSet<String>();
        try {
            for (var type : classes) {
                for (var member : type.getNestMembers()) {
                    names.add("/" + member.getName().replace('.', '/') + ".class");
                }
            }
            byte[] buffer = new byte[16384];
            for (String path : names) {
                try (var input = GpuTextureCompression.class.getResourceAsStream(path)) {
                    if (input == null) { return null; }
                    for (int n; (n = input.read(buffer)) > 0;) { hash.update(buffer, 0, n); }
                }
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            LOGGER.info("Cannot fingerprint material classes: {}", failure.toString());
            return null;
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    private static String libraryVersions() {
        return "libGDX " + com.badlogic.gdx.Version.VERSION + " LWJGL " + org.lwjgl.Version.getVersion();
    }

    private static String code;
    private static boolean codeRead;

    /**
     * The code for OpenGL arrays with arbitrary layer suppliers: a digest of the libraries' versions and of each place on the
     * class path that holds this package, a folder by its class files' names, lengths and times, a jar by its path,
     * length and time. A build that changes how a layer is made therefore never reads one an older build made. Null
     * where a place is neither.
     */
    private static synchronized String code() {
        if (codeRead) { return code; }
        codeRead = true;
        var lines = new java.util.TreeSet<String>();
        lines.add(libraryVersions());
        try {
            var loader = GpuTextureCompression.class.getClassLoader();
            String folder = GpuTextureCompression.class.getPackageName().replace('.', '/');
            var places = new java.util.LinkedHashSet<>(java.util.Collections.list(loader.getResources(folder)));
            // A jar without folder entries answers only for its files.
            places.add(GpuTextureCompression.class.getResource(GpuTextureCompression.class.getSimpleName() + ".class"));
            for (var place : places) {
                if (!place(place, lines)) {
                    LOGGER.info("Material arrays are not cooked: the code at {} cannot be named", place);
                    return null;
                }
            }
        } catch (IOException | RuntimeException failure) {
            LOGGER.info("Material arrays are not cooked: {}", failure.toString());
            return null;
        }
        code = digest(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
        return code;
    }

    /** Adds the lines naming the classes at {@code place} to {@code lines}; false where it is not a folder or a jar. */
    private static boolean place(java.net.URL place, Set<String> lines) throws IOException {
        try {
            if ("jar".equals(place.getProtocol())) {
                var jar = Path.of(((java.net.JarURLConnection) place.openConnection()).getJarFileURL().toURI());
                lines.add("jar " + jar + ' ' + Files.size(jar) + ' ' + Files.getLastModifiedTime(jar).toMillis());
                return true;
            }
            if (!"file".equals(place.getProtocol())) { return false; }
            Path path = Path.of(place.toURI());
            Path folder = Files.isDirectory(path) ? path : path.getParent();
            // Names, lengths and times as the listing gives them, as the program cache's pruning reads them.
            Files.walkFileTree(folder, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), 1,
                  new java.nio.file.SimpleFileVisitor<>() {
                      @Override
                      public java.nio.file.FileVisitResult visitFile(Path file,
                            java.nio.file.attribute.BasicFileAttributes attributes) {
                          if (file.getFileName().toString().endsWith(".class")) {
                              lines.add(file + " " + attributes.size() + ' '
                                    + attributes.lastModifiedTime().toMillis());
                          }
                          return java.nio.file.FileVisitResult.CONTINUE;
                      }
                  });
            return true;
        } catch (java.net.URISyntaxException | IllegalArgumentException unnamed) {
            return false;
        }
    }

    /** The image's texels as RGBA8, as today's upload expands other layouts. */
    private static byte[] rgba(Pixmap image) {
        Pixmap source = image;
        if (image.getFormat() != Pixmap.Format.RGBA8888) {
            source = new Pixmap(image.getWidth(), image.getHeight(), Pixmap.Format.RGBA8888);
            source.setBlending(Pixmap.Blending.None);
            source.drawPixmap(image, 0, 0);
        }
        try {
            byte[] bytes = new byte[image.getWidth() * image.getHeight() * 4];
            source.getPixels().get(0, bytes);
            return bytes;
        } finally {
            if (source != image) { source.dispose(); }
        }
    }

    private static boolean opaque(byte[] rgba) {
        for (int i = 3; i < rgba.length; i += 4) {
            if (rgba[i] != (byte) 255) { return false; }
        }
        return true;
    }

    /** Whether all but 1% of the texels are normals facing out of the surface, at least half a unit long. */
    private static boolean facesOut(byte[] rgba) {
        int off = 0;
        for (int i = 0; i < rgba.length; i += 4) {
            float x = (rgba[i] & 255) / 127.5f - 1, y = (rgba[i + 1] & 255) / 127.5f - 1, z = (rgba[i + 2] & 255) / 127.5f - 1;
            if (x * x + y * y + z * z < .25f || z < 0) { off++; }
        }
        return off <= rgba.length / 400;
    }

    /**
     * Each level's normals made unit in place (RGB, alpha kept): the direction the programs read after normalising, so the
     * z they rebuild from BC5's x and y is today's.
     */
    private static byte[][] unit(byte[][] levels) {
        for (byte[] level : levels) {
            for (int i = 0; i < level.length; i += 4) {
                float x = (level[i] & 255) / 127.5f - 1, y = (level[i + 1] & 255) / 127.5f - 1, z = (level[i + 2] & 255) / 127.5f - 1;
                float length = (float) Math.sqrt(x * x + y * y + z * z);
                if (length < 1e-6f) { continue; }
                level[i] = (byte) Math.round(Math.clamp(x / length * 127.5f + 127.5f, 0f, 255f));
                level[i + 1] = (byte) Math.round(Math.clamp(y / length * 127.5f + 127.5f, 0f, 255f));
                level[i + 2] = (byte) Math.round(Math.clamp(z / length * 127.5f + 127.5f, 0f, 255f));
            }
        }
        return levels;
    }

    /** Level 0 and the colour levels below it as today's texture makes them (GpuColorTexture#allLevels); takes the image. */
    private static byte[][] colorLevels(Pixmap image, byte[] rgba, Kind kind) {
        var cutout = kind.colorLevels(image);
        try {
            byte[][] levels = new byte[cutout.levels().length + 1][];
            levels[0] = rgba;
            for (int level = 1; level < levels.length; level++) {
                ByteBuffer below = cutout.levels()[level - 1];
                levels[level] = new byte[below.remaining()];
                below.get(below.position(), levels[level]);
            }
            return levels;
        } finally { cutout.image().dispose(); }
    }

    /** Level 0 and box-filtered levels below it, as glGenerateMipmap makes them; takes the image. */
    private static byte[][] dataLevels(Pixmap image, byte[] rgba) {
        int width = image.getWidth(), height = image.getHeight();
        image.dispose();
        return boxLevels(rgba, width, height, false);
    }

    /** Level 0 and box-filtered levels below it; {@code srgb}: RGB averaged in linear light. */
    static byte[][] boxLevels(byte[] rgba, int width, int height, boolean srgb) {
        var levels = new ArrayList<byte[]>();
        levels.add(rgba);
        while (width > 1 || height > 1) {
            int w = Math.max(1, width / 2), h = Math.max(1, height / 2);
            byte[] from = levels.getLast(), next = new byte[w * h * 4];
            for (int y = 0; y < h; y++) {
                int y0 = Math.min(2 * y, height - 1) * width, y1 = Math.min(2 * y + 1, height - 1) * width;
                for (int x = 0; x < w; x++) {
                    int x0 = Math.min(2 * x, width - 1), x1 = Math.min(2 * x + 1, width - 1);
                    int a = (y0 + x0) * 4, b = (y0 + x1) * 4, c = (y1 + x0) * 4, d = (y1 + x1) * 4;
                    int at = (y * w + x) * 4;
                    for (int channel = 0; channel < 4; channel++) {
                        if (srgb && channel < 3) {
                            float sum = GpuColorTexture.linearCode(from[a + channel])
                                  + GpuColorTexture.linearCode(from[b + channel])
                                  + GpuColorTexture.linearCode(from[c + channel])
                                  + GpuColorTexture.linearCode(from[d + channel]);
                            next[at + channel] = (byte) GpuColorTexture.srgbCode(.25f * sum);
                        } else {
                            next[at + channel] = (byte) (((from[a + channel] & 255) + (from[b + channel] & 255)
                                  + (from[c + channel] & 255) + (from[d + channel] & 255) + 2) >> 2);
                        }
                    }
                }
            }
            levels.add(next);
            width = w;
            height = h;
        }
        return levels.toArray(byte[][]::new);
    }
    private static int blockBytes(int format) {
        return format == BC1 || format == BC1_SRGB || format == BC4 ? 8 : 16;
    }

    /** One level's 4x4 blocks; a partial block repeats the level's last column and row. */
    private static ByteBuffer encode(byte[] rgba, int width, int height, int format) {
        int across = (width + 3) / 4, down = (height + 3) / 4, bytes = blockBytes(format);
        ByteBuffer out = BufferUtils.newByteBuffer(across * down * bytes);
        long address = MemoryUtil.memAddress(out);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer block = stack.malloc(64);
            long source = MemoryUtil.memAddress(block);
            for (int by = 0; by < down; by++) {
                for (int bx = 0; bx < across; bx++) {
                    for (int py = 0; py < 4; py++) {
                        int y = Math.min(by * 4 + py, height - 1);
                        for (int px = 0; px < 4; px++) {
                            int from = (y * width + Math.min(bx * 4 + px, width - 1)) * 4, texel = py * 4 + px;
                            switch (format) {
                                case BC4 -> block.put(texel, rgba[from]);
                                case BC5 -> block.put(texel * 2, rgba[from]).put(texel * 2 + 1, rgba[from + 1]);
                                default -> block.put(texel * 4, rgba[from]).put(texel * 4 + 1, rgba[from + 1])
                                      .put(texel * 4 + 2, rgba[from + 2]).put(texel * 4 + 3, rgba[from + 3]);
                            }
                        }
                    }
                    long destination = address + (long) (by * across + bx) * bytes;
                    switch (format) {
                        case BC4 -> STBDXT.nstb_compress_bc4_block(destination, source);
                        case BC5 -> STBDXT.nstb_compress_bc5_block(destination, source);
                        default -> STBDXT.nstb_compress_dxt_block(destination, source, bytes == 16 ? 1 : 0, STBDXT.STB_DXT_HIGHQUAL);
                    }
                }
            }
        }
        return out;
    }

    private static Path directory() {
        String chosen = System.getProperty(DIRECTORY_PROPERTY, "");
        return chosen.isBlank() ? new File(Configuration.configDir(), "gpu-texture-cache").toPath() : Path.of(chosen);
    }

    private static String key(Kind kind, int format, int width, int height, byte[] rgba) {
        var digest = sha256();
        digest.update((ENCODER + '\n' + kind + '\n' + Integer.toHexString(format) + '\n' + width + 'x' + height + '\n')
              .getBytes(StandardCharsets.UTF_8));
        digest.update(rgba);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static boolean raw(int format) { return format == RGBA8 || format == SRGB8_ALPHA8; }

    /**
     * A KTX 1.1 file (Khronos): its 64-byte header, the {@link #SOURCES} pair where there are sources, then each
     * level's size and data, every layer's in turn where {@code array}. One texture is a file of no array elements.
     */
    private static void write(String key, Levels[] layers, boolean array, Collection<Source> sources, byte[] auxiliary) {
        Path temporary = null;
        try {
            Path directory = directory();
            Files.createDirectories(directory);
            Levels first = layers[0];
            int format = first.format(), count = first.data().length;
            byte[] keyValue = keyValue(sources);
            int payload = auxiliary == null ? 0 : CHANNEL.length + auxiliary.length;
            int extra = payload == 0 ? 0 : 4 + (payload + 3) / 4 * 4;
            int base = switch (format) {
                case BC1, BC1_SRGB -> GL_RGB;
                case BC4 -> GL_RED;
                case BC5 -> GL_RG;
                default -> GL_RGBA;
            };
            boolean raw = raw(format);
            ByteBuffer header = ByteBuffer.allocate(64 + keyValue.length + extra).order(ByteOrder.LITTLE_ENDIAN);
            header.put(IDENTIFIER).putInt(0x04030201).putInt(raw ? GL_UNSIGNED_BYTE : 0).putInt(1)
                  .putInt(raw ? GL_RGBA : 0).putInt(format).putInt(base).putInt(first.width()).putInt(first.height())
                  .putInt(0)
                  .putInt(array ? layers.length : 0).putInt(1).putInt(count).putInt(keyValue.length + extra);
            if (auxiliary != null) {
                header.putInt(payload).put(CHANNEL).put(auxiliary).position(64 + extra);
            }
            header.put(keyValue);
            // Gather the existing upload buffers without copying an entire mip chain onto the heap.
            ByteBuffer[] parts = new ByteBuffer[1 + count * (1 + layers.length)];
            int next = 0;
            parts[next++] = header.flip();
            for (int level = 0; level < count; level++) {
                int size = 0;
                for (Levels layer : layers) { size += layer.data()[level].remaining(); }
                parts[next++] = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(size).flip();
                for (Levels layer : layers) { parts[next++] = layer.data()[level].duplicate(); }
            }
            temporary = Files.createTempFile(directory, key + "-", ".tmp");
            long total = 0;
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                for (int firstPart = 0; firstPart < parts.length;) {
                    long written = channel.write(parts, firstPart, parts.length - firstPart);
                    if (written == 0) { throw new IOException("Incomplete KTX write"); }
                    total += written;
                    while (firstPart < parts.length && !parts[firstPart].hasRemaining()) { firstPart++; }
                }
            }
            pruneFor(directory, total);
            Path target = directory.resolve(key + ".ktx");
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException plain) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temporary = null;
        } catch (IOException | RuntimeException failure) {
            LOGGER.debug(failure, "Could not keep a texture in the cache");
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
    }

    /** The {@link #SOURCES} pair: a line a file, its contents' digest and its path; none without sources. */
    private static byte[] keyValue(Collection<Source> sources) {
        if (sources.isEmpty()) { return new byte[0]; }
        var text = new StringBuilder(SOURCES).append('\0');
        for (Source source : sources) {
            text.append(source.digest()).append(' ').append(source.file()).append('\n');
        }
        byte[] pair = text.append('\0').toString().getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(4 + (pair.length + 3) / 4 * 4).order(ByteOrder.LITTLE_ENDIAN).putInt(pair.length)
              .put(pair).array();
    }

    /** Bytes the cache may take between two prunings, and those written since the last (-1: none yet here). */
    private static final long PRUNE_STEP = CAPACITY / 16;
    private static long unpruned = -1;

    /**
     * Keeps the cache within {@link #CAPACITY} with {@code bytes} about to be added: at a process's first write and
     * whenever {@link #PRUNE_STEP} bytes were written since, it keeps the most recently used files up to
     * {@link #CAPACITY} less {@link #PRUNE_STEP}, so a load that cooks a whole build never takes the cache past it.
     */
    private static synchronized void pruneFor(Path directory, long bytes) {
        if (unpruned >= 0 && unpruned + bytes <= PRUNE_STEP) {
            unpruned += bytes;
            return;
        }
        unpruned = bytes;
        try {
            GpuProgramCache.prune(directory, java.time.Instant.now(), GpuProgramCache.UNUSED, CAPACITY - PRUNE_STEP);
        } catch (IOException | RuntimeException failure) {
            LOGGER.debug(failure, "Could not prune the texture cache in {}", directory);
        }
    }

    /** Expected KTX storage for arrays and already decoded images. A standalone texture has zero array elements. */
    private record Layout(int format, int width, int height, int levels, int count) { }

    /** Validate against a model's role before decoding, or an exact layout when known. A miss is rebuilt. */
    private static Levels[] read(String key, Kind model, Layout expected) {
        return read(key, model, expected, null, null);
    }

    /**
     * Read a cached array directly into caller-owned upload slices in mip order. All slices retain
     * their positions. On a miss the caller must refill them, including after a stale source check.
     */
    static boolean readInto(String key, Levels[] destination) {
        var first = destination[0];
        var layout = new Layout(first.format(), first.width(), first.height(), first.data().length, destination.length);
        var kept = read(key, null, layout, null, destination);
        if (kept == null) { return false; }
        COOKED_HITS.incrementAndGet();
        return true;
    }

    /** Reverse the gathering write. Only header, source fingerprints and mip lengths need temporary storage. */
    private static ByteBuffer scatter(FileChannel file, int length, Levels[] destination) throws IOException {
        var first = destination[0];
        int levels = first.data().length;
        for (int i = 0; i < levels; i++) {
            int bytes = size(Math.max(1, first.width() >> i), Math.max(1, first.height() >> i), first.format());
            for (var layer : destination) {
                if (layer.data()[i].remaining() != bytes) { throw new IOException("Wrong upload slice size"); }
                length -= bytes;
            }
        }
        int header = length - Integer.BYTES * levels;
        if (header < 64) { throw new IOException("Truncated KTX array"); }
        var metadata = ByteBuffer.allocateDirect(length);
        var buffers = new ByteBuffer[1 + levels * (destination.length + 1)];
        int next = 0;
        buffers[next++] = metadata.slice(0, header);
        for (int i = 0; i < levels; i++) {
            buffers[next++] = metadata.slice(header + i * Integer.BYTES, Integer.BYTES);
            for (var layer : destination) { buffers[next++] = layer.data()[i].duplicate(); }
        }
        for (int start = 0; start < next;) {
            if (file.read(buffers, start, next - start) <= 0) { throw new IOException("Incomplete KTX read"); }
            while (start < next && !buffers[start].hasRemaining()) { start++; }
        }
        return metadata;
    }

    private static Levels[] read(String key, Kind model, Layout expected, ReadBuffer scratch, Levels[] destination) {
        Path file = directory().resolve(key + ".ktx");
        ByteBuffer in;
        try (var channel = FileChannel.open(file)) {
            long length = channel.size();
            if (length > Integer.MAX_VALUE) { return damaged(file); }
            if (destination != null) {
                in = scatter(channel, (int) length, destination);
            } else {
                in = scratch == null ? ByteBuffer.allocateDirect((int) length) : scratch.borrow((int) length);
                if (in == null) { return null; }
                while (in.hasRemaining() && channel.read(in) >= 0) { }
                in.flip();
            }
            in.order(ByteOrder.LITTLE_ENDIAN);
        } catch (NoSuchFileException absent) {
            return null;
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
        try {
            for (byte signature : IDENTIFIER) {
                if (in.get() != signature) { return damaged(file); }
            }
            boolean raw = expected != null && raw(expected.format());
            if (in.getInt() != 0x04030201 || in.getInt() != (raw ? GL_UNSIGNED_BYTE : 0) || in.getInt() != 1
                  || in.getInt() != (raw ? GL_RGBA : 0)) {
                return damaged(file);
            }
            int format = in.getInt();
            in.getInt(); // glBaseInternalFormat
            int width = in.getInt(), height = in.getInt();
            if (in.getInt() != 0) { return damaged(file); }
            int count = in.getInt();
            if (in.getInt() != 1) { return damaged(file); }
            int levels = in.getInt();
            if (model != null) {
                if (count != 0 || width <= 0 || height <= 0 || (long) width * height > Integer.MAX_VALUE / 4
                      || levels != levelCount(width, height) || format == 0
                      || (format != model.opaqueFormat && format != model.alphaFormat)) {
                    return damaged(file);
                }
            } else if (!new Layout(format, width, height, levels, count).equals(expected)) {
                return damaged(file);
            }
            int keyValues = in.getInt();
            if (keyValues < 0 || (model != null && keyValues == 0)) { return damaged(file); }
            int end = in.position() + keyValues;
            ByteBuffer auxiliary = null;
            var metadata = in.slice(in.position(), keyValues).order(ByteOrder.LITTLE_ENDIAN);
            if (metadata.remaining() >= 4 + CHANNEL.length
                  && metadata.slice(4, CHANNEL.length).equals(ByteBuffer.wrap(CHANNEL))) {
                int size = metadata.getInt();
                if (size < CHANNEL.length || size > metadata.remaining()) { return damaged(file); }
                auxiliary = metadata.slice(4 + CHANNEL.length, size - CHANNEL.length);
                metadata.position(4 + (size + 3) / 4 * 4);
            }
            if (!unchanged(metadata)) { return null; }
            in.position(end);
            int layers = Math.max(1, count);
            if (destination != null && in.remaining() != Integer.BYTES * levels) { return damaged(file); }
            var data = destination == null ? new ByteBuffer[layers][levels] : null;
            for (int level = 0; level < levels; level++) {
                int size = size(Math.max(1, width >> level), Math.max(1, height >> level), format);
                if (in.getInt() != size * layers) { return damaged(file); }
                if (destination != null) { continue; }
                for (int layer = 0; layer < layers; layer++) {
                    data[layer][level] = in.slice(in.position(), size);
                    in.position(in.position() + size);
                }
            }
            try {
                Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(java.time.Instant.now()));
            } catch (IOException ignored) {
                // Only its pruning order changes.
            }
            if (destination != null) { return destination; }
            var result = new Levels[layers];
            for (int layer = 0; layer < layers; layer++) {
                result[layer] = new Levels(format, width, height, data[layer]);
            }
            if (scratch != null) { scratch.channel = auxiliary; }
            return result;
        } catch (BufferUnderflowException | IllegalArgumentException | IndexOutOfBoundsException truncated) {
            return damaged(file);
        }
    }

    /** Whether every source the key/value data lists holds what it held when the file was made. */
    private static boolean unchanged(ByteBuffer keyValues) {
        if (!keyValues.hasRemaining()) { return true; }
        byte[] buffer = SOURCE_BUFFER.get();
        boolean checked = false;
        while (keyValues.remaining() >= 4) {
            int size = keyValues.getInt();
            if (size < 0 || size > keyValues.remaining()) { return false; }
            byte[] pair = new byte[size];
            keyValues.get(pair);
            keyValues.position(Math.min(keyValues.limit(), keyValues.position() + (4 - size % 4) % 4));
            String text = new String(pair, StandardCharsets.UTF_8);
            if (!text.startsWith(SOURCES + '\0')) { continue; }
            if (!text.endsWith("\0")) { return false; }
            for (String line : text.substring(SOURCES.length() + 1, text.length() - 1).split("\n")) {
                String[] parts = line.split(" ", 2);
                if (parts.length < 2) { return false; }
                var source = new Source(new File(parts[1]), parts[0]);
                if (!source.unchanged(buffer)) { return false; }
                checked = true;
            }
        }
        return checked;
    }

    private static Levels[] damaged(Path file) {
        try { Files.deleteIfExists(file); } catch (IOException ignored) { }
        return null;
    }

    /** Compressed levels as a texture's data: uploaded level by level, read again from the cache on a context restore. */
    static final class Data implements TextureData {
        private final Supplier<Levels> source;
        /** sRGB colour, as GpuColorTexture#isColor answers. */
        final boolean color;
        private final int width, height;
        private Levels levels;

        Data(Levels first, Supplier<Levels> source, boolean color) {
            this.levels = first;
            this.source = source;
            this.color = color;
            this.width = first.width();
            this.height = first.height();
        }

        @Override public TextureDataType getType() { return TextureDataType.Custom; }
        @Override public boolean isPrepared() { return levels != null; }
        @Override public void prepare() {
            if (levels != null) { throw new IllegalStateException("Compressed texture is already prepared"); }
            levels = source.get();
        }
        @Override public void consumeCustomData(int target) {
            if (levels == null) { throw new IllegalStateException("Compressed texture is not prepared"); }
            try {
                ByteBuffer[] data = levels.data();
                for (int level = 0, w = width, h = height; level < data.length; level++, w = Math.max(1, w / 2), h = Math.max(1, h / 2)) {
                    Gdx.gl.glCompressedTexImage2D(target, level, levels.format(), w, h, 0, data[level].remaining(), data[level]);
                }
            } finally { levels = null; }
        }
        @Override public Pixmap consumePixmap() { throw new UnsupportedOperationException("Compressed texture"); }
        @Override public boolean disposePixmap() { return false; }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public Pixmap.Format getFormat() { return Pixmap.Format.RGBA8888; }
        @Override public boolean useMipMaps() { return true; }
        @Override public boolean isManaged() { return true; }
    }
}
