/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.BufferUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL32C;

/**
 * The draw records: a row is one part of a mesh in the geometry pool, and a bucket is the rows that draw with one
 * program and one material, issued as multi-draws instead of a draw per part. Rows belong to whoever built them (a
 * chunk); a bucket's draw arrays are filled from the rows shown, by whoever binds the bucket's program and material
 * (GpuBucketBridge while libGDX does it). Plain: slabs, ints and GL calls. Render thread.
 * <p>A bucket draws its rows in the order they were added, one multi-draw per run of rows that lie in one slab.
 * Which slab a mesh lies in follows the order its owner finished building, which differs from run to run, so the
 * slabs must never decide the order: blended parts of neighbouring chunks overlap in places (a bridge apron across
 * a chunk border), and they blend in the order the terrain adds its chunks, the same in every run.
 */
final class GpuDrawBuckets {
    /**
     * Multi-draw calls issued, and the parts and indices drawn from the pool since the start: by them, and by a
     * pooled mesh's own draws (GpuUploadedMesh#render), which no profiler sees either (draw counts, tests).
     */
    static long multiDraws, partsDrawn, indicesDrawn;

    /** One part: {@code count} indices from {@code firstIndex} of its slab, counted from {@code baseVertex}. */
    record Row(Bucket bucket, GpuGeometryPool.Slab slab, int firstIndex, int count, int baseVertex) { }

    /** A run of a bucket's rows in one slab, as a multi-draw's arguments. */
    private static final class Batch {
        GpuGeometryPool.Slab slab;
        // Positions stay 0 and limits at the capacity, but for the draw, which sees the first {@code size} values.
        IntBuffer counts = BufferUtils.createIntBuffer(16), bases = BufferUtils.createIntBuffer(16);
        PointerBuffer offsets = BufferUtils.createPointerBuffer(16);
        int size;
        long indices;

        void add(Row row) {
            indices += row.count();
            if (size == counts.capacity()) {
                int grown = size * 2;
                counts = BufferUtils.createIntBuffer(grown).put(counts).clear();
                bases = BufferUtils.createIntBuffer(grown).put(bases).clear();
                offsets = BufferUtils.createPointerBuffer(grown).put(offsets).clear();
            }
            counts.put(size, row.count());
            bases.put(size, row.baseVertex());
            offsets.put(size, (long) row.firstIndex() * Short.BYTES);
            size++;
        }
    }

    static final class Bucket {
        private final List<Batch> batches = new ArrayList<>();
        private int used;

        boolean isEmpty() { return used == 0; }

        /** Empties the bucket for the next fill; its arrays stay. */
        void clear() {
            for (int i = 0; i < used; i++) {
                batches.get(i).size = 0;
                batches.get(i).indices = 0;
            }
            used = 0;
        }

        /** Adds a row after every row added before; it joins the last multi-draw when it lies in that one's slab. */
        void add(Row row) {
            if (used == 0 || batches.get(used - 1).slab != row.slab()) {
                if (used == batches.size()) { batches.add(new Batch()); }
                batches.get(used++).slab = row.slab();
            }
            batches.get(used - 1).add(row);
        }

        /**
         * Draws the bucket with the program and material now bound, in the order its rows were added: one
         * multi-draw per run of rows in one slab, through the slab's vertex array for the program's attribute
         * {@code locations} (GpuGeometryPool#bind).
         */
        void draw(int primitive, int[] locations) {
            for (int i = 0; i < used; i++) {
                Batch batch = batches.get(i);
                GpuGeometryPool.bind(batch.slab, locations);
                batch.counts.limit(batch.size);
                batch.offsets.limit(batch.size);
                batch.bases.limit(batch.size);
                GL32C.glMultiDrawElementsBaseVertex(primitive, batch.counts, GL11C.GL_UNSIGNED_SHORT, batch.offsets,
                      batch.bases);
                batch.counts.clear();
                batch.offsets.clear();
                batch.bases.clear();
                multiDraws++;
                partsDrawn += batch.size;
                indicesDrawn += batch.indices;
            }
        }
    }

    private GpuDrawBuckets() { }
}
