/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.megamek.render.InstancePass.COMMAND_WORDS;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;

/**
 * Device addresses for a sequence of independently editable meshes, followed by a dense tail.
 * CPU arrays remain compact. Small gaps on the device absorb local growth without changing the
 * addresses of every subsequent vertex or breaking the shared indexed and wireframe draw order.
 */
public final class VulkanGeometry {
    private static final int STRIDE = 16;
    private static final int MAX_GAP_WORDS = 1 << 20;
    private record Span(int first, int count, int target) {
        int shift() { return target - first; }
        int end() { return target + count; }
        Span limitShift(int limit) { return shift() > limit ? new Span(first, count, first + limit) : this; }
    }
    private record Section(Span vertices, Span indices, int drawEnd) {
        Span span(boolean vertex) { return vertex ? vertices : indices; }
    }

    private final ArrayList<Section> sections = new ArrayList<>();
    private int vertexEnd, indexEnd, vertexNext, indexNext;
    private int indexBase, firstPiece;
    private byte[][] fingerprints;
    private boolean packed;

    /** Record cumulative counts before the next editable mesh. The previous layout is only a placement hint. */
    public void section(int vertices, int indices, int draws, VulkanGeometry previous) {
        int i = sections.size();
        if (i == 0 && previous != null) { indexBase = previous.indexBase; }
        boolean matched = previous != null && i + 1 < previous.sections.size();
        var current = matched ? previous.sections.get(i) : null;
        var following = matched ? previous.sections.get(i + 1) : null;
        if (matched && firstPiece < i) {
            int v = fitShift(previous, true, vertexNext - vertexEnd, vertexEnd, vertices);
            int t = fitShift(previous, false, indexNext - indexEnd, indexEnd, indices);
            vertexNext = vertexEnd + v;
            indexNext = indexEnd + t;
            for (int pos = i - 1; pos >= firstPiece; pos--) {
                var piece = sections.get(pos);
                if (piece.vertices.shift() <= v && piece.indices.shift() <= t) { break; }
                sections.set(pos, new Section(piece.vertices.limitShift(v), piece.indices.limitShift(t), piece.drawEnd));
            }
        }
        firstPiece = i + 1;
        var entry = add(vertices, indices, draws);
        vertexNext = next(entry.vertices, matched ? current.vertices : null,
              matched ? following.vertices.target : -1, 4, STRIDE);
        indexNext = next(entry.indices, matched ? current.indices : null,
              matched ? following.indices.target : -1, 3, 1);
    }

    /**
     * A series of small meshes that can disappear independently. Pack them tightly on first load.
     * A missing mesh still has a boundary but no draw or CPU data. Keep the following address
     * until gaps would occupy more than an eighth of the packed prefix.
     */
    public void piece(int vertices, int indices, int draws, VulkanGeometry previous) {
        int next = sections.size() + 1;
        var following = previous != null && next < previous.sections.size() ? previous.sections.get(next) : null;
        // A growing piece can use space vacated on its left. Never overlap the new preceding
        // mesh or move a piece that still fits at its original address.
        if (following != null && !sections.isEmpty()) {
            var last = sections.getLast();
            vertexNext = Math.clamp(following.vertices.target - (vertices - vertexEnd), last.vertices.end(), vertexNext);
            indexNext = Math.clamp(following.indices.target - (indices - indexEnd), last.indices.end(), indexNext);
        }
        var entry = add(vertices, indices, draws);
        vertexNext = retain(entry.vertices, vertices, following == null ? 0 : following.vertices.target);
        indexNext = retain(entry.indices, indices, following == null ? 0 : following.indices.target);
    }

    /** Allow a run of tightly packed pieces to grow without moving the next mesh family.
     * Share one allowance across the whole run, capped at one MiB each for vertices and indices. */
    public void finishPieces(VulkanGeometry previous) {
        firstPiece = sections.size();
        int allowance = MAX_GAP_WORDS / 4;
        int next = sections.size();
        var following = previous != null && next < previous.sections.size() ? previous.sections.get(next) : null;
        if (following == null || vertexNext > following.vertices.target) {
            vertexNext = Math.addExact(vertexNext, Math.min(allowance / STRIDE, vertexEnd / 32));
        }
        if (following == null || indexNext > following.indices.target) {
            indexNext = Math.addExact(indexNext, 3 * Math.min(allowance / 3, indexEnd / (32 * 3)));
        }
    }

    /** A growing run can push a large, unchanged mesh out of its slot despite gaps a few pieces back.
     * Shifts increase monotonically. Cap the overflowing suffix only if it fits within the run and
     * the resident data it displaces is smaller than the two sections it can keep in place. */
    private int fitShift(VulkanGeometry previous, boolean vertex, int shift, int start, int end) {
        int size = sections.size();
        var current = previous.sections.get(size).span(vertex);
        var following = previous.sections.get(size + 1).span(vertex);
        int limit = Math.min(current.target - start, following.target - end);
        // Keep a matching final section when a large edit compacts the preceding pieces. Only
        // reuse space already present in the old layout, up to a fifth of the address range.
        if (limit > shift && end - start == current.count && limit <= start / 4) { return limit; }
        if (limit < 0 || limit >= shift) { return shift; }
        int budget = current.count + following.count;
        for (int i = size - 1; i >= 0; i--) {
            var span = sections.get(i).span(vertex);
            if (span.shift() <= limit) { break; }
            if (i < firstPiece) { return shift; }
            if (span.target == previous.sections.get(i).span(vertex).target) {
                budget -= span.count;
                if (budget <= 0) { return shift; }
            }
        }
        return limit;
    }

    private static int retain(Span span, int packed, int next) {
        return next >= span.end() && next - packed <= Math.max(256, packed / 8) ? next : span.end();
    }

    private Section add(int vertices, int indices, int draws) {
        if (packed || vertices < vertexEnd || indices < indexEnd || indices % 3 != 0
              || draws < (sections.isEmpty() ? 0 : sections.getLast().drawEnd)) {
            throw new IllegalArgumentException("Invalid editable mesh boundary");
        }
        var entry = new Section(new Span(vertexEnd, vertices - vertexEnd, vertexNext),
              new Span(indexEnd, indices - indexEnd, indexNext), draws);
        sections.add(entry);
        vertexEnd = vertices;
        indexEnd = indices;
        return entry;
    }

    private static int next(Span span, Span old, int previous, int alignment, int stride) {
        int end = span.end();
        if (span.count == 0) { return end; }
        if (previous >= end && previous - end <= Math.max(256, span.count / 2)) { return previous; }
        // Cap new gaps at the same four MiB as the arena split. Keep existing addresses when possible.
        int extra = old != null && span.count == old.count && previous < end ? 0
              : Math.clamp(span.count / 16, alignment, MAX_GAP_WORDS / stride);
        return Math.multiplyExact(alignment, Math.ceilDiv(Math.addExact(end, extra), alignment));
    }

    /**
     * Add the tail, then map vertex bases before EID computes its storage windows. Indices are
     * still dense during that step. A page start at the first draw of a movable section keeps its
     * indices relative to that section. Publish device index addresses last, before appending shadow aliases.
     */
    public VulkanWireframe prepare(int[] indices, int[] commands, int vertexCount, int opaqueDraws, int... pageStarts) {
        var tail = add(vertexCount, indices.length, commands.length / COMMAND_WORDS);
        packed = true;
        vertexNext = tail.vertices.end();
        indexNext = tail.indices.end();
        // The same buffer holds vertices followed by indices. Split the arena's growth allowance
        // between them so adding a few building meshes does not move every intact street's indices.
        int words = Math.multiplyExact(vertexNext, STRIDE);
        int spare = Math.min(MAX_GAP_WORDS, words / 16);
        if (sections.size() == 1 || words == 0) {
            indexBase = words;
        } else if (indexBase < words || indexBase - words > 2 * spare) {
            indexBase = Math.addExact(words, spare);
        }
        int at = 0;
        for (var section : sections) {
            var span = section.indices;
            for (; at < section.drawEnd * COMMAND_WORDS; at += COMMAND_WORDS) {
                int start = commands[at + 2];
                if (start < span.first || commands[at] > span.first + span.count - start) {
                    throw new IllegalArgumentException("Draw straddles mesh sections");
                }
                commands[at + 3] = Math.addExact(commands[at + 3], section.vertices.shift());
            }
        }
        var wire = VulkanWireframe.prepare(indices, commands, vertexNext, opaqueDraws, VulkanWireframe.PAGE_VERTICES,
              pageStarts);
        at = 0;
        for (var section : sections) {
            for (; at < section.drawEnd * COMMAND_WORDS; at += COMMAND_WORDS) {
                commands[at + 2] += section.indices.shift();
            }
        }
        return wire;
    }

    public int vertices() { return vertexNext; }
    public int indices() { return indexNext; }
    int indexOffset() { return Math.multiplyExact(indexBase, Integer.BYTES); }
    public int tailVertexShift() { return sections.getLast().vertices.shift(); }
    public int tailIndexShift() { return sections.getLast().indices.shift(); }

    public int logicalVertex(int address) { return logical(address, true); }
    public int logicalIndex(int address) { return logical(address, false); }

    private int logical(int address, boolean vertex) {
        int lower = 0, upper = sections.size();
        while (lower < upper) {
            int mid = (lower + upper) >>> 1;
            var span = sections.get(mid).span(vertex);
            if (address < span.target) { upper = mid; }
            else if (address >= span.end()) { lower = mid + 1; }
            else { return address - span.shift(); }
        }
        throw new IllegalArgumentException("Address outside mesh data");
    }

    /** Hash only the final packed data, including resolved material layers and EID indices, on the loader. */
    public void seal(float[] vertices, int[] indices) {
        if (!packed || fingerprints != null || vertices.length != vertexEnd * STRIDE || indices.length != indexEnd) {
            throw new IllegalArgumentException("Geometry does not match the packed ranges");
        }
        fingerprints = new byte[sections.size() * 2][];
        // A single section (particularly the models and water at the end) can outweigh the rest
        // of the board. Hash fixed-size blocks independently and compare the complete ordered digest list.
        var work = new ArrayList<Block>();
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            blocks(work, 2 * i, section.vertices, STRIDE);
            blocks(work, 2 * i + 1, section.indices, 1);
        }
        int groups = Math.min(Math.min(8, Runtime.getRuntime().availableProcessors()),
              Math.min(work.size(), 1 + vertices.length / (2 << 20)));
        var next = new AtomicInteger();
        if (groups <= 1) {
            hash(vertices, indices, work, next);
        } else {
            IntStream.range(0, groups).parallel().forEach(i -> hash(vertices, indices, work, next));
        }
    }

    // A typical model edit touches a few hundred KiB of a much larger instanced mesh section.
    static final int BLOCK_WORDS = 1 << 16;
    private static final int SHA256_BYTES = 32;

    private record Block(int slot, int offset, int first, int count) { }

    private void blocks(List<Block> work, int slot, Span span, int stride) {
        int words = span.count * stride;
        int blocks = Math.ceilDiv(words, BLOCK_WORDS);
        fingerprints[slot] = new byte[blocks * SHA256_BYTES];
        for (int i = 0; i < blocks; i++) {
            int start = i * BLOCK_WORDS;
            work.add(new Block(slot, i * SHA256_BYTES, span.first * stride + start,
                  Math.min(BLOCK_WORDS, words - start)));
        }
    }

    private void hash(float[] vertices, int[] indices, List<Block> work, AtomicInteger next) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
        var bytes = ByteBuffer.allocate(64 << 10).order(ByteOrder.nativeOrder());
        var floats = bytes.asFloatBuffer();
        var ints = bytes.asIntBuffer();
        for (int i; (i = next.getAndIncrement()) < work.size();) {
            var block = work.get(i);
            for (int start = block.first, end = start + block.count; start < end;) {
                int n = Math.min(end - start, ints.capacity());
                if ((block.slot & 1) == 0) { floats.put(0, vertices, start, n); }
                else { ints.put(0, indices, start, n); }
                digest.update(bytes.array(), 0, n * Integer.BYTES);
                start += n;
            }
            System.arraycopy(digest.digest(), 0, fingerprints[block.slot], block.offset, SHA256_BYTES);
        }
    }

    boolean sameVertices(VulkanGeometry previous, int section) {
        var current = sections.get(section).vertices;
        var old = previous.sections.get(section).vertices;
        return old.target == current.target && old.count == current.count
              && Arrays.equals(previous.fingerprints[2 * section], fingerprints[2 * section]);
    }

    boolean sameIndices(VulkanGeometry previous, int section) {
        var current = sections.get(section).indices;
        var old = previous.sections.get(section).indices;
        return previous.indexBase + old.target == indexBase + current.target
              && old.count == current.count
              && Arrays.equals(previous.fingerprints[2 * section + 1], fingerprints[2 * section + 1]);
    }

    /** A matching block can remain at its old address or travel directly between two arenas. */
    int retainedBytes(VulkanGeometry previous, int slot, BiConsumer<Integer, Integer> copy,
          BiConsumer<Integer, Integer> move) {
        var section = sections.get(slot / 2);
        int words = (slot & 1) == 0 ? section.vertices.count * STRIDE : section.indices.count;
        int start = 0, saved = 0;
        if (previous != null) {
            var old = previous.fingerprints[slot];
            var next = fingerprints[slot];
            int common = Math.min(old.length, next.length);
            for (int hash = 0, at = 0; hash < common; hash += SHA256_BYTES, at += BLOCK_WORDS) {
                if (!Arrays.equals(old, hash, hash + SHA256_BYTES, next, hash, hash + SHA256_BYTES)) { continue; }
                if (copy != null && start < at) { copy.accept(start, at - start); }
                int count = Math.min(BLOCK_WORDS, words - at);
                if (move != null) { move.accept(at, count); }
                saved += count;
                start = at + count;
            }
        }
        if (copy != null && start < words) { copy.accept(start, words - start); }
        return saved * Integer.BYTES;
    }

    /** Adjacent pieces in both buffers still cost a single transfer on a cold load. Offsets are in words. */
    static final class Copies {
        interface Write { void copy(int source, int target, int words); }

        private final Write write;
        private int source, target, words;

        Copies(Write write) { this.write = write; }

        void add(int first, int at, int size) {
            if (source + words != first || target + words != at) { flush(); }
            if (words == 0) {
                source = first;
                target = at;
            }
            words += size;
        }

        void flush() {
            if (words == 0) { return; }
            write.copy(source, target, words);
            words = 0;
        }
    }

    /**
     * Only vertices and indices persist. An offscreen snapshot can keep an immutable mesh alive while
     * the editor installs another revision. Instances, culling and indirect draws belong to each batch.
     */
    public static final class Cache implements AutoCloseable {
        private VulkanDevice device;
        private VulkanShared<VulkanBuffer> arena;
        private VulkanBuffer source;
        private VulkanGeometry resident, pending;
        private boolean borrowed, deforming;
        private final BitSet changed = new BitSet();

        public Cache fork() {
            var copy = new Cache();
            if (resident != null && source == null && !deforming) {
                copy.device = device;
                copy.arena = arena.retain();
                copy.resident = resident;
            }
            return copy;
        }

        public boolean relocating() { return source != null; }

        public int sharedBytes() { return arena != null && arena.shared() ? arena.get().size() : 0; }

        /** Detach before any upload or in-place animation could overwrite another session's mesh. */
        public void prepare(VulkanGeometry layout, boolean deforming) {
            // A reservation can be abandoned before a batch takes ownership.
            if (source != null) { close(); }
            if (arena != null && arena.shared() && (deforming || resident.indexBase != layout.indexBase
                  || !resident.sections.equals(layout.sections)
                  || !Arrays.deepEquals(resident.fingerprints, layout.fingerprints))) {
                close();
            }
            this.deforming = deforming;
        }

        private boolean fits(VulkanDevice gpu, int bytes) {
            return device == gpu && arena != null && bytes <= arena.get().size() && bytes > arena.get().size() / 2;
        }

        /** Keep the same spare capacity whether growing by device copies or a complete replacement. */
        private static int capacity(int bytes, VulkanGeometry layout) {
            int gap = (layout.indexBase - layout.vertices() * STRIDE) * Integer.BYTES;
            int allowance = Math.min(8 << 20, (bytes - gap) / 8);
            return bytes + Math.min(Integer.MAX_VALUE - bytes, Math.max(0, allowance - gap));
        }

        private static VulkanShared<VulkanBuffer> mesh(VulkanDevice gpu, int size) {
            var buffer = new VulkanBuffer(gpu, size, VulkanIndexedBatch.MESH_USAGE, false);
            return new VulkanShared<>(buffer, VulkanBuffer::close);
        }

        VulkanBuffer acquire(VulkanDevice gpu, int bytes, VulkanGeometry layout) {
            if (borrowed) { throw new IllegalStateException("Previous batch still installed"); }
            if (!fits(gpu, bytes)) {
                close();
                arena = mesh(gpu, capacity(bytes, layout));
                device = gpu;
            }
            borrowed = true;
            return arena.get();
        }

        /** Count only the guaranteed reduction in staging. Materials and instance records can only add to it. */
        static boolean fitsGrowth(long old, int raw, long replacement) {
            int staging = Math.min(raw, VulkanUploads.stagingLimit(false));
            long extra = old - Math.max(0, staging - VulkanUploads.stagingLimit(true));
            return extra * 5L <= replacement + staging;
        }

        /** Reserve before sizing the staging buffer. On allocation pressure, replace the old mesh as usual. */
        int reserve(VulkanDevice gpu, int bytes, VulkanGeometry layout) {
            if (borrowed) { throw new IllegalStateException("Previous batch still installed"); }
            if (fits(gpu, bytes)) { return transfer(layout, null, null, null, relocating()); }
            if (device != gpu || arena == null || arena.shared() || resident == null || bytes <= arena.get().size()) {
                return 0;
            }
            long old = arena.get().allocatedBytes();
            int saved = transfer(layout, null, null, null, true);
            if (saved < (1 << 20)) { return 0; }
            // Retaining the source through upload may increase transient device bytes by at most a fifth.
            int size = capacity(bytes, layout);
            int raw = (layout.vertexEnd * STRIDE + layout.indexEnd) * Integer.BYTES;
            if (!fitsGrowth(old, raw, gpu.memoryUsage().bytes() - old + size)) { return 0; }
            try {
                var replacement = mesh(gpu, size);
                source = arena.take();
                arena = replacement;
                return saved;
            } catch (VulkanDevice.MemoryFull unavailable) {
                return 0;
            }
        }

        void upload(VulkanGeometry layout, VulkanUploads uploads, float[] vertices, int[] indices) {
            // A failed recording or submission can leave the arena partly overwritten.
            try {
                transfer(layout, uploads, vertices, indices, relocating());
                pending = layout;
            } finally {
                resident = null;
            }
        }

        /** Publish only after every upload has completed successfully. Empty batches have no arena to publish. */
        public void commit() {
            if (!borrowed) { return; }
            if (pending == null) { throw new IllegalStateException("No recorded geometry"); }
            retireSource();
            resident = pending;
            pending = null;
            changed.clear();
        }

        private int transfer(VulkanGeometry layout, VulkanUploads uploads, float[] vertices, int[] indices,
              boolean relocating) {
            if (layout.fingerprints == null) { throw new IllegalStateException("Unsealed geometry"); }
            var points = uploads == null ? null : new Copies((first, at, words) ->
                  uploads.copyTo(arena.get(), at * Float.BYTES, words,
                        (dst, start, n) -> dst.asFloatBuffer().put(vertices, first + start, n)));
            var order = uploads == null ? null : new Copies((first, at, words) ->
                  uploads.copyTo(arena.get(), at * Integer.BYTES, words,
                        (dst, start, n) -> dst.asIntBuffer().put(indices, first + start, n)));
            var moves = !relocating || uploads == null ? null : new Copies((first, at, words) ->
                  uploads.copy(source, arena.get(), first, at, words));
            if (moves != null) { uploads.readTransfers(source); }
            int saved = 0;
            for (int i = 0; i < layout.sections.size(); i++) {
                var entry = layout.sections.get(i);
                var old = resident != null && i < resident.sections.size() ? resident.sections.get(i) : null;
                Span v = entry.vertices;
                boolean retained = old != null && !changed.get(i);
                if (!relocating && retained && layout.sameVertices(resident, i)) {
                    saved += v.count * STRIDE * Float.BYTES;
                } else if (v.count != 0) {
                    var previous = retained && (relocating || old.vertices.target == v.target) ? resident : null;
                    saved += layout.retainedBytes(previous, 2 * i, points == null ? null
                          : (at, words) -> points.add(v.first * STRIDE + at, v.target * STRIDE + at, words),
                          moves == null ? null : (at, words) ->
                                moves.add(old.vertices.target * STRIDE + at, v.target * STRIDE + at, words));
                }
                Span t = entry.indices;
                int target = layout.indexBase + t.target;
                if (!relocating && old != null && layout.sameIndices(resident, i)) {
                    saved += t.count * Integer.BYTES;
                } else if (t.count != 0) {
                    var previous = old != null && (relocating || resident.indexBase + old.indices.target == target)
                          ? resident : null;
                    saved += layout.retainedBytes(previous, 2 * i + 1, order == null ? null
                          : (at, words) -> order.add(t.first + at, target + at, words),
                          moves == null ? null : (at, words) ->
                                moves.add(resident.indexBase + old.indices.target + at, target + at, words));
                }
            }
            if (moves != null) { moves.flush(); }
            if (points != null) { points.flush(); }
            if (order != null) { order.flush(); }
            return saved;
        }

        void verticesChanged(int first, int count) {
            if (arena.shared()) { throw new IllegalStateException("Cannot deform shared vertices"); }
            // Flags deform in place. Do not mistake the original upload for the current vertex contents.
            for (int i = resident.sections.size() - 1; i >= 0; i--) {
                var span = resident.sections.get(i).vertices;
                if (span.end() <= first) { break; }
                if (span.target < first + count) { changed.set(i); }
            }
        }

        private void retireSource() {
            if (source != null) {
                source.close();
                source = null;
                // A binding failure between acquire and upload can leave the destination completely empty.
                resident = null;
            }
        }

        void release() {
            retireSource();
            pending = null;
            borrowed = false;
        }

        @Override
        public void close() {
            if (borrowed) { throw new IllegalStateException("Retire the installed batch first"); }
            retireSource();
            if (arena != null) { arena.close(); }
            arena = null;
            resident = null;
            changed.clear();
            device = null;
        }
    }
}
