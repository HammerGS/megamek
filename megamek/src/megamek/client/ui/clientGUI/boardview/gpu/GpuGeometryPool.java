/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/**
 * Shared GL buffers for static geometry (the draw records, GpuDrawBuckets): per vertex format, slabs of a fixed size,
 * each one vertex buffer and one 16-bit index buffer that never grow. Nothing is copied buffer to buffer, so one code
 * path serves GL 4.1 to 4.6. A mesh takes one run of vertices and one of indices in a slab; its indices count from the
 * run's first vertex, the base vertex of its draws. Parts of many meshes in one slab draw with one call. Plain GL:
 * formats, buffer names and ints. Render thread.
 */
final class GpuGeometryPool {
    /**
     * A slab's fixed budget: 2 MB of vertices and 131,072 indices (0.25 MB). Small, because a slab stays while one
     * mesh lives in it; a mesh that fits no slab is not pooled (#take). A pool is for meshes that leave together:
     * the terrain keeps one for the far level, which chunks keep for good, and one for the levels that come and go.
     */
    static final int SLAB_VERTEX_BYTES = 2 << 20, SLAB_INDICES = 1 << 17;

    /** A vertex format: bytes a vertex and, per attribute, components, GL type, normalized (1 or 0), byte offset. */
    record Format(int stride, List<Integer> attributes) { }

    /** One vertex buffer and one index buffer of a format, and their vertex arrays by attribute locations. */
    static final class Slab {
        final GpuGeometryPool pool;
        final Format format;
        final GpuBufferStore vertices, indices = GpuBufferStore.fixed(Short.BYTES, SLAB_INDICES);
        private final List<int[]> locations = new ArrayList<>();
        private final List<Integer> arrays = new ArrayList<>();

        private Slab(GpuGeometryPool pool, Format format) {
            this.pool = pool;
            this.format = format;
            vertices = GpuBufferStore.fixed(format.stride(), SLAB_VERTEX_BYTES / format.stride());
        }
    }

    /** A mesh's place in a slab: its first vertex (the base vertex of its draws) and its first index. */
    record Run(Slab slab, int firstVertex, int vertices, int firstIndex, int indices) { }

    /** What the pool holds: its slabs (each the fixed budget) and what the runs in use take of them. */
    record Usage(int slabs, long slabBytes, long vertexBytes, long indices) { }

    private final Map<Format, List<Slab>> slabs = new HashMap<>();
    private long vertexBytes, indices;

    /**
     * A run of {@code vertices} and {@code indices} in the first slab of {@code format} with room, else in a new
     * slab; null for a mesh larger than a slab, which keeps buffers of its own.
     */
    Run take(Format format, int vertices, int indices) {
        if (vertices > SLAB_VERTEX_BYTES / format.stride() || indices > SLAB_INDICES) { return null; }
        List<Slab> list = slabs.computeIfAbsent(format, key -> new ArrayList<>());
        for (Slab slab : list) {
            Run run = take(slab, vertices, indices);
            if (run != null) { return run; }
        }
        Slab slab = new Slab(this, format);
        list.add(slab);
        return take(slab, vertices, indices);
    }

    private Run take(Slab slab, int vertices, int indices) {
        int vertex = slab.vertices.fit(vertices);
        if (vertex < 0) { return null; }
        int index = slab.indices.fit(indices);
        if (index < 0) {
            slab.vertices.give(vertex, vertices);
            return null;
        }
        vertexBytes += (long) vertices * slab.format.stride();
        this.indices += indices;
        return new Run(slab, vertex, vertices, index, indices);
    }

    /**
     * Gives a run back; a slab left without any run is freed (a level's meshes leave together at a level switch).
     * After {@link #dispose} the slabs are gone already: a mesh disposed later only gives its numbers back.
     */
    void give(Run run) {
        Slab slab = run.slab();
        slab.vertices.give(run.firstVertex(), run.vertices());
        slab.indices.give(run.firstIndex(), run.indices());
        vertexBytes -= (long) run.vertices() * slab.format.stride();
        indices -= run.indices();
        List<Slab> list = slabs.get(slab.format);
        if (list != null && slab.vertices.empty() && slab.indices.empty() && list.remove(slab)) { dispose(slab); }
    }

    private static void dispose(Slab slab) {
        for (int array : slab.arrays) { GL30C.glDeleteVertexArrays(array); }
        slab.vertices.dispose();
        slab.indices.dispose();
    }

    /**
     * Binds the slab's vertex array for a program whose attribute locations are the first entries of
     * {@code locations}, one per attribute of the format (-1: not used); made at the first use of those locations.
     */
    static void bind(Slab slab, int[] locations) {
        List<Integer> attributes = slab.format.attributes();
        int count = attributes.size() / 4;
        for (int i = 0; i < slab.locations.size(); i++) {
            if (Arrays.equals(slab.locations.get(i), 0, count, locations, 0, count)) {
                GL30C.glBindVertexArray(slab.arrays.get(i));
                return;
            }
        }
        int array = GL30C.glGenVertexArrays();
        GL30C.glBindVertexArray(array);
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, slab.vertices.handle);
        for (int i = 0; i < count; i++) {
            if (locations[i] < 0) { continue; }
            GL20C.glEnableVertexAttribArray(locations[i]);
            GL20C.glVertexAttribPointer(locations[i], attributes.get(i * 4), attributes.get(i * 4 + 1),
                  attributes.get(i * 4 + 2) != 0, slab.format.stride(), (long) attributes.get(i * 4 + 3));
        }
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, 0);
        GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, slab.indices.handle);
        slab.locations.add(Arrays.copyOf(locations, count));
        slab.arrays.add(array);
    }

    Usage usage() {
        int count = slabs.values().stream().mapToInt(List::size).sum();
        return new Usage(count, (long) count * (SLAB_VERTEX_BYTES + SLAB_INDICES * Short.BYTES), vertexBytes, indices);
    }

    void dispose() {
        for (List<Slab> list : slabs.values()) { list.forEach(GpuGeometryPool::dispose); }
        slabs.clear();
    }
}
