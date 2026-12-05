/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.FloatArray;

/**
 * libGDX's side of the draw buckets (GpuDrawBuckets), and the only code of theirs that names its types: a bucket is
 * submitted to a ModelBatch as one placeholder part with one of its parts' materials, so the batch's sorter orders it
 * and its shader binds program and material once, as for any part; the placeholder's mesh then draws the bucket. The
 * way GpuIndirectInstances' groups reach their programs. Parts become rows when they lie in the geometry pool
 * untransformed; a bucket is the rows of one material value, vertex layout and place.
 */
final class GpuBucketBridge implements Disposable {
    private static final float[] IDENTITY = new Matrix4().val;

    /**
     * A list of parts as rows of their buckets, and the parts that are no rows, which draw one by one as before.
     * Each row keeps the part it stands for, in the material it draws in, for a frame that draws no rows (#render).
     */
    static final class Parts {
        private final List<GpuDrawBuckets.Row> rows = new ArrayList<>();
        private final Array<Renderable> rowParts = new Array<>(), loose = new Array<>();
        private final int generation;

        private Parts(int generation) { this.generation = generation; }
    }

    /**
     * {@code place}: a road coat's place among its list's coats of its layer. Coats of one layer in one mesh blend in
     * mesh order (GpuOpaqueSorter); buckets of one layer are submitted in the order of their places, which keeps it.
     */
    private record Key(String id, Attributes value, VertexAttributes layout, int place) { }

    private final class Entry {
        final GpuDrawBuckets.Bucket bucket = new GpuDrawBuckets.Bucket();
        final Renderable placeholder = new Renderable();
        final int place;

        Entry(Renderable first, int place) {
            this.place = place;
            placeholder.material = first.material;
            placeholder.meshPart.set("bucket", new BucketMesh(bucket, first.meshPart.mesh.getVertexAttributes()), 0, 1,
                  GL20.GL_TRIANGLES);
        }
    }

    /** What libGDX binds and draws for a bucket: the bucket's rows through the pool's vertex arrays. */
    private final class BucketMesh extends Mesh {
        private final GpuDrawBuckets.Bucket bucket;
        private final int[] bound;

        BucketMesh(GpuDrawBuckets.Bucket bucket, VertexAttributes layout) {
            super(true, 0, 0, layout);
            this.bucket = bucket;
            bound = new int[layout.size()];
        }

        /** The parts the bucket's rows stand for this frame, in the order it draws them. */
        Array<Renderable> rows() {
            Array<Renderable> parts = new Array<>();
            for (Parts list : filled) {
                for (int i = 0; i < list.rows.size(); i++) {
                    if (list.rows.get(i).bucket() == bucket) { parts.add(list.rowParts.get(i)); }
                }
            }
            return parts;
        }

        @Override
        public void bind(ShaderProgram shader, int[] locations, int[] instanceLocations) {
            // libGDX lends its own array: kept by value.
            if (locations != null) { System.arraycopy(locations, 0, bound, 0, bound.length); return; }
            VertexAttributes layout = getVertexAttributes();
            for (int i = 0; i < bound.length; i++) { bound[i] = shader.getAttributeLocation(layout.get(i).alias); }
        }

        @Override
        public void unbind(ShaderProgram shader, int[] locations, int[] instanceLocations) {
            Gdx.gl30.glBindVertexArray(0);
        }

        @Override
        public void render(ShaderProgram shader, int primitiveType, int offset, int count, boolean autoBind) {
            if (autoBind) { bind(shader, null, null); }
            bucket.draw(primitiveType, bound);
            if (autoBind) { unbind(shader, null, null); }
        }
    }

    private final Map<Key, Entry> entries = new LinkedHashMap<>();
    /** The entries by place, in the order they were made within a place: the order they are submitted in. */
    private final List<Entry> ordered = new ArrayList<>();
    private final List<Parts> shown = new ArrayList<>(), filled = new ArrayList<>();
    private int generation;
    private boolean enabled = true;

    /** Off: every part is submitted alone, as in a perspective view; benchmarks and tests compare the two. */
    void setEnabled(boolean value) { enabled = value; }

    /**
     * The parts a bucket's placeholder stands for this frame, with its program and environment, as the bucket draws
     * them; null for any other part (GpuTerrainBatch#ranges).
     */
    static Array<Renderable> rows(Renderable part) {
        if (!(part.meshPart.mesh instanceof BucketMesh mesh)) { return null; }
        Array<Renderable> rows = mesh.rows();
        for (Renderable row : rows) {
            row.shader = part.shader;
            row.environment = part.environment;
        }
        return rows;
    }

    /** The rows of {@code source}'s parts, in their order; kept by their owner while {@link #current}. */
    Parts parts(Array<Renderable> source) { return parts(source, part -> true, part -> part.material); }

    /**
     * As {@link #parts(Array)}: only the parts {@code rows} accepts become rows, and each part draws in the material
     * {@code materials} names for it (a level top's cached twin), as a row or alone. Empty parts are left out.
     */
    Parts parts(Array<Renderable> source, Predicate<Renderable> rows, Function<Renderable, Material> materials) {
        Parts parts = new Parts(generation);
        FloatArray coatLayers = new FloatArray();
        for (Renderable original : source) {
            // An empty part (a paint draw whose decal found no receiving face here) draws nothing.
            if (original.meshPart.size <= 0) { continue; }
            Renderable part = original;
            Material material = materials.apply(original);
            if (material != original.material) {
                part = new Renderable().set(original);
                part.material = material;
            }
            GpuGeometryPool.Run run = part.meshPart.mesh instanceof GpuUploadedMesh mesh ? mesh.run() : null;
            if (run == null || part.meshPart.primitiveType != GL20.GL_TRIANGLES || part.bones != null
                  || !Arrays.equals(part.worldTransform.val, IDENTITY) || !rows.test(original)) {
                parts.loose.add(part);
                continue;
            }
            int place = 0;
            if (part.material.has(GpuRoads.Mask.TYPE)) {
                float layer = GpuRoads.layer(part.material);
                for (int i = 0; i < coatLayers.size; i++) {
                    if (coatLayers.get(i) == layer) { place++; }
                }
                coatLayers.add(layer);
            }
            parts.rows.add(new GpuDrawBuckets.Row(entry(part, place).bucket, run.slab(),
                  run.firstIndex() + part.meshPart.offset, part.meshPart.size));
            parts.rowParts.add(part);
        }
        return parts;
    }

    private Entry entry(Renderable part, int place) {
        Attributes value = new Attributes();
        value.set(part.material);
        Key key = new Key(part.material.id, value, part.meshPart.mesh.getVertexAttributes(), place);
        Entry entry = entries.get(key);
        if (entry == null) {
            entry = new Entry(part, place);
            entries.put(key, entry);
            int at = ordered.size();
            while (at > 0 && ordered.get(at - 1).place > place) { at--; }
            ordered.add(at, entry);
        }
        return entry;
    }

    /** Whether {@code parts} were made since the last {@link #clear}: else their owner asks for them again. */
    boolean current(Parts parts) { return parts != null && parts.generation == generation; }

    /** A frame's start: nothing shown yet. */
    void begin() { shown.clear(); }

    /** Shows {@code parts} this frame; the lists shown draw in the order they were shown. */
    void show(Parts parts) { shown.add(parts); }

    /**
     * Submits the frame: each bucket with rows shown as one part, then the parts that are no rows. The buckets are
     * filled again only when the lists shown are not last frame's. With {@code rows} false every part is submitted
     * alone, the rows' too: a perspective view's programs take values per part (GpuTerrain#detail), which a
     * bucket's one placeholder cannot give.
     */
    void render(ModelBatch batch, Environment environment, boolean rows) {
        rows &= enabled;
        if (rows && !shown.equals(filled)) {
            for (Entry entry : ordered) { entry.bucket.clear(); }
            for (Parts parts : shown) {
                for (GpuDrawBuckets.Row row : parts.rows) { row.bucket().add(row); }
            }
            filled.clear();
            filled.addAll(shown);
        }
        for (Entry entry : ordered) {
            if (!rows || entry.bucket.isEmpty()) { continue; }
            entry.placeholder.shader = null;
            entry.placeholder.environment = environment;
            batch.render(entry.placeholder);
        }
        for (Parts parts : shown) {
            if (!rows) { submit(batch, environment, parts.rowParts); }
            submit(batch, environment, parts.loose);
        }
    }

    private static void submit(ModelBatch batch, Environment environment, Array<Renderable> parts) {
        for (Renderable part : parts) {
            part.shader = null;
            part.environment = environment;
            batch.render(part);
        }
    }

    /** Buckets that hold rows this frame, and all buckets (statistics, tests). */
    int[] buckets() {
        return new int[] { (int) ordered.stream().filter(entry -> !entry.bucket.isEmpty()).count(), ordered.size() };
    }

    /**
     * Forgets every bucket: materials changed in place (a family program adopted, the lighting configuration), so
     * their values and programs may differ now. Parts made before are no longer {@link #current}.
     */
    void clear() {
        for (Entry entry : ordered) { entry.placeholder.meshPart.mesh.dispose(); }
        entries.clear();
        ordered.clear();
        filled.clear();
        shown.clear();
        generation++;
    }

    @Override
    public void dispose() { clear(); }
}
