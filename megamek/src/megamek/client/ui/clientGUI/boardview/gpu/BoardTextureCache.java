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
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

import megamek.common.Configuration;
import megamek.logging.MMLogger;

/**
 * Vulkan material arrays cached in KTX 1.1 files, in upload order. The key includes the code that
 * prepares the layers. On a hit the original file digests are checked without decoding any maps.
 */
final class BoardTextureCache {
    private static final MMLogger LOGGER = MMLogger.create(BoardTextureCache.class);
    static final String DIRECTORY_PROPERTY = "megamek.gpu.textureCacheDir";
    private static final long CAPACITY = 1L << 30;
    private static final Pattern ENTRY = Pattern.compile("[0-9a-f]{64}\\.ktx");
    private static final Pattern PARTIAL = Pattern.compile("[0-9a-f]{64}-\\d+\\.tmp");

    // KTX 1.1 uses OpenGL enum values in its file header, including for Vulkan upload data.
    private static final int UNSIGNED_BYTE = 0x1401, RGBA = 0x1908, RGBA8 = 0x8058;
    // A terrain load verifies many cached layers on each worker. Reuse its read buffer across files.
    private static final ThreadLocal<byte[]> SOURCE_BUFFER = ThreadLocal.withInitial(() -> new byte[64 * 1024]);
    private static final String SOURCES = "megamek.sources";
    private static final byte[] CHANNEL = "megamek.channel\0".getBytes(StandardCharsets.UTF_8);
    private static final byte[] IDENTIFIER = { (byte) 0xAB, 'K', 'T', 'X', ' ', '1', '1', (byte) 0xBB, '\r', '\n', 0x1A, '\n' };

    private BoardTextureCache() { }

    /** One RGBA8 texture layer, level zero first. */
    record Levels(int width, int height, ByteBuffer[] data) { }

    private static final String ABSENT = "absent";

    /** Verify the source contents with one bounded buffer shared by the files of a cache entry. */
    record Source(File file, String digest) {
        boolean unchanged() {
            if (digest.equals(ABSENT)) { return !file.isFile(); }
            byte[] buffer = SOURCE_BUFFER.get();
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

    /** Plain model images and standard materials depend on an optional side file remaining absent. */
    static void absent(File file) {
        var used = USED.get();
        if (used != null) { used.add(new Source(file.getAbsoluteFile(), ABSENT)); }
    }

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

    /** Key the texture data by its fixed cooking pipeline and inputs. Unavailable code disables caching. */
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
        var hex = HexFormat.of();
        return hex.toHexDigits((int) crc.getValue()) + hex.toHexDigits((int) castagnoli.getValue()) + ":" + length;
    }

    /** One reader's bounded scratch storage. Cache misses without a file allocate no native memory. */
    static final class ReadBuffer {
        private final int capacity;
        private ByteBuffer bytes;
        private ByteBuffer channel;
        /** Sources of this layer, from either a successful read or the subsequent cook on a miss. */
        final Set<Source> sources = new LinkedHashSet<>();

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

    /** Consume all returned layers and auxiliary bytes before the next read on this worker. */
    static Levels[] readArray(String key, int width, int height, int levels, int count, ReadBuffer scratch) {
        scratch.channel = null;
        scratch.sources.clear();
        var kept = read(key, new Layout(width, height, levels, count), scratch, null);
        if (kept == null) { scratch.sources.clear(); }
        return kept;
    }

    /** Keeps {@code layers} under {@code key} as one file, made from {@code sources}. */
    static void writeArray(String key, Levels[] layers, Collection<Source> sources) {
        writeArray(key, layers, sources, null);
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("Every Java platform provides SHA-256", missing);
        }
    }

    /** Hash only the classes involved in a fixed cooking pipeline. JAR and loose classes share the same keys. */
    static String cookingCode(Class<?>... classes) {
        var hash = sha256();
        hash.update(org.lwjgl.Version.getVersion().getBytes(StandardCharsets.UTF_8));
        var names = new java.util.TreeSet<String>();
        try {
            for (var type : classes) {
                for (var member : type.getNestMembers()) {
                    names.add("/" + member.getName().replace('.', '/') + ".class");
                }
            }
            byte[] buffer = new byte[16384];
            for (String path : names) {
                try (var input = BoardTextureCache.class.getResourceAsStream(path)) {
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

    private static Path directory() {
        String chosen = System.getProperty(DIRECTORY_PROPERTY, "");
        return chosen.isBlank() ? new File(Configuration.configDir(), "gpu-texture-cache").toPath() : Path.of(chosen);
    }

    /** Store optional channel data and every layer together, sharing the same source fingerprints. */
    static void writeArray(String key, Levels[] layers, Collection<Source> sources, byte[] auxiliary) {
        // Unreadable declarations fall back to raw images. Never cache the fallback over a present declaration.
        if (sources.stream().anyMatch(source -> source.digest.equals(ABSENT) && source.file.isFile())) { return; }
        Path temporary = null;
        try {
            Path directory = directory();
            Files.createDirectories(directory);
            Levels first = layers[0];
            int count = first.data().length;
            byte[] keyValue = keyValue(sources);
            int payload = auxiliary == null ? 0 : CHANNEL.length + auxiliary.length;
            int extra = payload == 0 ? 0 : 4 + (payload + 3) / 4 * 4;
            ByteBuffer header = ByteBuffer.allocate(64 + keyValue.length + extra).order(ByteOrder.LITTLE_ENDIAN);
            header.put(IDENTIFIER).putInt(0x04030201).putInt(UNSIGNED_BYTE).putInt(1)
                  .putInt(RGBA).putInt(RGBA8).putInt(RGBA).putInt(first.width()).putInt(first.height())
                  .putInt(0).putInt(layers.length).putInt(1).putInt(count).putInt(keyValue.length + extra);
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
            prune(directory, Instant.now(), CAPACITY - PRUNE_STEP);
        } catch (IOException | RuntimeException failure) {
            LOGGER.debug(failure, "Could not prune the texture cache in {}", directory);
        }
    }

    private record Layout(int width, int height, int levels, int count) { }

    /**
     * Read a cached array directly into caller-owned upload slices in mip order. All slices retain
     * their positions. On a miss the caller must refill them, including after a stale source check.
     */
    static boolean readInto(String key, Levels[] destination) {
        var first = destination[0];
        var layout = new Layout(first.width(), first.height(), first.data().length, destination.length);
        return read(key, layout, null, destination) != null;
    }

    private static int bytes(int width, int height, int level) {
        return Math.max(1, width >> level) * Math.max(1, height >> level) * 4;
    }

    /** Reverse the gathering write. Only header, source fingerprints and mip lengths need temporary storage. */
    private static ByteBuffer scatter(FileChannel file, int length, Levels[] destination) throws IOException {
        var first = destination[0];
        int levels = first.data().length;
        for (int i = 0; i < levels; i++) {
            int bytes = bytes(first.width(), first.height(), i);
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

    private static Levels[] read(String key, Layout expected, ReadBuffer scratch, Levels[] destination) {
        Path file = directory().resolve(key + ".ktx");
        ByteBuffer in;
        try (var channel = FileChannel.open(file)) {
            long length = channel.size();
            if (length > Integer.MAX_VALUE) { return damaged(file); }
            if (destination != null) {
                in = scatter(channel, (int) length, destination);
            } else {
                in = scratch.borrow((int) length);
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
            if (in.getInt() != 0x04030201 || in.getInt() != UNSIGNED_BYTE || in.getInt() != 1
                  || in.getInt() != RGBA || in.getInt() != RGBA8 || in.getInt() != RGBA) {
                return damaged(file);
            }
            int width = in.getInt(), height = in.getInt();
            if (in.getInt() != 0) { return damaged(file); }
            int count = in.getInt();
            if (in.getInt() != 1) { return damaged(file); }
            int levels = in.getInt();
            if (!new Layout(width, height, levels, count).equals(expected)) { return damaged(file); }
            int keyValues = in.getInt();
            if (keyValues < 0 || keyValues > in.remaining()) { return damaged(file); }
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
            if (!unchanged(metadata, scratch == null ? USED.get() : scratch.sources)) { return null; }
            in.position(end);
            if (destination != null && in.remaining() != Integer.BYTES * levels) { return damaged(file); }
            var data = destination == null ? new ByteBuffer[count][levels] : null;
            for (int level = 0; level < levels; level++) {
                int size = bytes(width, height, level);
                if (in.getInt() != size * count) { return damaged(file); }
                if (destination != null) { continue; }
                for (int layer = 0; layer < count; layer++) {
                    data[layer][level] = in.slice(in.position(), size);
                    in.position(in.position() + size);
                }
            }
            if (in.hasRemaining()) { return damaged(file); }
            try {
                Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(Instant.now()));
            } catch (IOException ignored) {
                // Only its pruning order changes.
            }
            if (destination != null) { return destination; }
            var result = new Levels[count];
            for (int layer = 0; layer < count; layer++) {
                result[layer] = new Levels(width, height, data[layer]);
            }
            scratch.channel = auxiliary;
            return result;
        } catch (BufferUnderflowException | IllegalArgumentException | IndexOutOfBoundsException truncated) {
            return damaged(file);
        }
    }

    /** Whether every source the key/value data lists holds what it held when the file was made. */
    private static boolean unchanged(ByteBuffer keyValues, Set<Source> sources) {
        if (!keyValues.hasRemaining()) { return true; }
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
                if (!source.unchanged()) { return false; }
                if (sources != null) { sources.add(source); }
                checked = true;
            }
        }
        return checked;
    }

    private static Levels[] damaged(Path file) {
        try { Files.deleteIfExists(file); } catch (IOException ignored) { }
        return null;
    }

    /**
     * Deletes entries unused for longer than 30 days, then, most recently used first, every entry beyond
     * {@code capacity} bytes, and partial writes abandoned for a day. Other files are left alone.
     */
    static void prune(Path directory, Instant now, long capacity) throws IOException {
        record Entry(Path file, Instant used, long size) { }
        Instant expired = now.minus(Duration.ofDays(30)), abandoned = now.minus(Duration.ofDays(1));
        List<Entry> entries = new ArrayList<>();
        // Times and sizes as the listing gives them: reading each file's own took five times as long on Windows, on the
        // window's thread at launch (130 ms for 6,400 entries). A linked folder is followed, as a listing would.
        Files.walkFileTree(directory, EnumSet.of(FileVisitOption.FOLLOW_LINKS), 1, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                String name = file.getFileName().toString();
                Instant used = attributes.lastModifiedTime().toInstant();
                if (!attributes.isRegularFile()) { return FileVisitResult.CONTINUE; }
                if (ENTRY.matcher(name).matches()) {
                    entries.add(new Entry(file, used, attributes.size()));
                } else if (PARTIAL.matcher(name).matches() && used.isBefore(abandoned)) {
                    Files.deleteIfExists(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException gone) {
                // Deleted meanwhile, by another MegaMek's pruning say.
                return FileVisitResult.CONTINUE;
            }
        });
        entries.sort(Comparator.comparing(Entry::used).reversed());
        long kept = 0;
        for (Entry entry : entries) {
            kept += entry.size();
            if (kept > capacity || entry.used().isBefore(expired)) { Files.deleteIfExists(entry.file()); }
        }
    }
}
