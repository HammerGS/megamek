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
import java.util.stream.IntStream;

/**
 * Device addresses for a sequence of independently editable meshes, followed by a dense tail.
 * CPU arrays remain compact. Small gaps on the device absorb local growth without changing the
 * addresses of every subsequent vertex or breaking the shared indexed and wireframe draw order.
 */
public final class VulkanGeometry {
    private static final int STRIDE = 16;
    private record Span(int first, int count, int target) {
        int shift() { return target - first; }
        int end() { return target + count; }
    }
    private record Section(Span vertices, Span indices, int drawEnd) { }

    private final ArrayList<Section> sections = new ArrayList<>();
    private int vertexEnd, indexEnd, vertexNext, indexNext;
    private byte[][] fingerprints;
    private boolean packed;

    /** Record cumulative counts before the next editable mesh. The previous layout is only a placement hint. */
    public void section(int vertices, int indices, int draws, VulkanGeometry previous) {
        int i = sections.size();
        boolean matched = previous != null && i + 1 < previous.sections.size();
        var current = matched ? previous.sections.get(i) : null;
        var following = matched ? previous.sections.get(i + 1) : null;
        var entry = add(vertices, indices, draws);
        vertexNext = next(entry.vertices, matched ? current.vertices : null, matched ? following.vertices.target : -1, 4);
        indexNext = next(entry.indices, matched ? current.indices : null, matched ? following.indices.target : -1, 3);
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

    private static int next(Span span, Span old, int previous, int alignment) {
        int end = span.end();
        if (span.count == 0) { return end; }
        if (previous >= end && previous - end <= Math.max(256, span.count / 2)) { return previous; }
        // Keep about six percent spare, unless a neighbour's growth is consuming this slot.
        int extra = old != null && span.count == old.count && previous < end ? 0 : Math.max(alignment, span.count / 16);
        return Math.multiplyExact(alignment, Math.ceilDiv(Math.addExact(end, extra), alignment));
    }

    /**
     * Add the tail, then map vertex bases before EID computes its storage windows. Indices are
     * still dense during that step. Publish device index addresses last, before appending shadow aliases.
     */
    public VulkanWireframe prepare(int[] indices, int[] commands, int vertexCount, int opaqueDraws) {
        var tail = add(vertexCount, indices.length, commands.length / COMMAND_WORDS);
        packed = true;
        vertexNext = tail.vertices.end();
        indexNext = tail.indices.end();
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
        var wire = VulkanWireframe.prepare(indices, commands, vertexNext, opaqueDraws);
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
    public int tailVertexShift() { return sections.getLast().vertices.shift(); }
    public int tailIndexShift() { return sections.getLast().indices.shift(); }

    public int logicalVertex(int address) { return logical(address, true); }
    public int logicalIndex(int address) { return logical(address, false); }

    private int logical(int address, boolean vertex) {
        int lower = 0, upper = sections.size();
        while (lower < upper) {
            int mid = (lower + upper) >>> 1;
            var section = sections.get(mid);
            var span = vertex ? section.vertices : section.indices;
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
        // Hash disjoint ranges on the loader, with one scratch buffer per worker. Keep small scenes serial.
        int groups = Math.min(Math.min(8, Runtime.getRuntime().availableProcessors()),
              Math.min(sections.size(), 1 + vertices.length / (2 << 20)));
        if (groups == 1) {
            hash(vertices, indices, 0, sections.size());
        } else {
            IntStream.range(0, groups).parallel().forEach(i ->
                  hash(vertices, indices, sections.size() * i / groups, sections.size() * (i + 1) / groups));
        }
    }

    private void hash(float[] vertices, int[] indices, int from, int to) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
        var bytes = ByteBuffer.allocate(64 << 10).order(ByteOrder.nativeOrder());
        var floats = bytes.asFloatBuffer();
        var ints = bytes.asIntBuffer();
        for (int i = from; i < to; i++) {
            var section = sections.get(i);
            var v = section.vertices;
            for (int start = v.first * STRIDE, end = start + v.count * STRIDE; start < end;) {
                int n = Math.min(end - start, floats.capacity());
                floats.put(0, vertices, start, n);
                digest.update(bytes.array(), 0, n * Float.BYTES);
                start += n;
            }
            fingerprints[2 * i] = digest.digest();
            var s = section.indices;
            for (int start = s.first, end = start + s.count; start < end;) {
                int n = Math.min(end - start, ints.capacity());
                ints.put(0, indices, start, n);
                digest.update(bytes.array(), 0, n * Integer.BYTES);
                start += n;
            }
            fingerprints[2 * i + 1] = digest.digest();
        }
    }

    /**
     * Owns one arena between completed submissions. Only vertices and indices persist. Culling, instance
     * animation and indirect execution can all change the rest, so each install restores the dynamic ranges.
     */
    public static final class Cache implements AutoCloseable {
        private VulkanDevice device;
        private VulkanBuffer arena;
        private VulkanGeometry resident, pending;
        private boolean borrowed;
        private final BitSet changed = new BitSet();

        private boolean fits(VulkanDevice gpu, int bytes) {
            return device == gpu && arena != null && bytes <= arena.size() && bytes > arena.size() / 2;
        }

        VulkanBuffer acquire(VulkanDevice gpu, int bytes, int usage) {
            if (borrowed) { throw new IllegalStateException("Previous batch still installed"); }
            if (!fits(gpu, bytes)) {
                close();
                // Grow once for small topology changes, with a ceiling on unused memory.
                int reserve = Math.min(Integer.MAX_VALUE - bytes, Math.min(8 << 20, bytes / 8));
                arena = new VulkanBuffer(gpu, bytes + reserve, usage, false);
                device = gpu;
            }
            borrowed = true;
            return arena;
        }

        int savedBytes(VulkanDevice gpu, int bytes, VulkanGeometry layout) {
            return !fits(gpu, bytes) ? 0 : transfer(layout, null, null, null);
        }

        void upload(VulkanGeometry layout, VulkanUploads uploads, float[] vertices, int[] indices) {
            // A failed recording or submission can leave the arena partly overwritten.
            try {
                transfer(layout, uploads, vertices, indices);
                pending = layout;
            } finally {
                resident = null;
            }
        }

        /** Publish only after every upload has completed successfully. Empty batches have no arena to publish. */
        public void commit() {
            if (!borrowed) { return; }
            if (pending == null) { throw new IllegalStateException("No recorded geometry"); }
            resident = pending;
            pending = null;
            changed.clear();
        }

        private int transfer(VulkanGeometry layout, VulkanUploads uploads, float[] vertices, int[] indices) {
            if (layout.fingerprints == null) { throw new IllegalStateException("Unsealed geometry"); }
            int saved = 0;
            for (int i = 0; i < layout.sections.size(); i++) {
                var entry = layout.sections.get(i);
                var old = resident == null || i >= resident.sections.size() ? null : resident.sections.get(i);
                Span v = entry.vertices;
                if (!changed.get(i) && old != null && old.vertices.target == v.target && old.vertices.count == v.count
                      && Arrays.equals(resident.fingerprints[2 * i], layout.fingerprints[2 * i])) {
                    saved += v.count * STRIDE * Float.BYTES;
                } else if (uploads != null && v.count != 0) {
                    uploads.copyTo(arena, v.target * STRIDE * Float.BYTES, v.count * STRIDE,
                          (dst, start, n) -> dst.asFloatBuffer().put(vertices, v.first * STRIDE + start, n));
                }
                Span t = entry.indices;
                int target = layout.vertices() * STRIDE + t.target;
                if (old != null && resident.vertices() * STRIDE + old.indices.target == target
                      && old.indices.count == t.count
                      && Arrays.equals(resident.fingerprints[2 * i + 1], layout.fingerprints[2 * i + 1])) {
                    saved += t.count * Integer.BYTES;
                } else if (uploads != null && t.count != 0) {
                    uploads.copyTo(arena, target * Integer.BYTES, t.count,
                          (dst, start, n) -> dst.asIntBuffer().put(indices, t.first + start, n));
                }
            }
            return saved;
        }

        void verticesChanged(int first, int count) {
            // Flags deform in place. Do not mistake the original upload for the current vertex contents.
            for (int i = resident.sections.size() - 1; i >= 0; i--) {
                var span = resident.sections.get(i).vertices;
                if (span.end() <= first) { break; }
                if (span.target < first + count) { changed.set(i); }
            }
        }

        void release() {
            pending = null;
            borrowed = false;
        }

        @Override
        public void close() {
            if (borrowed) { throw new IllegalStateException("Retire the installed batch first"); }
            if (arena != null) { arena.close(); }
            arena = null;
            resident = null;
            changed.clear();
            device = null;
        }
    }
}
