/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelCache;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.math.Matrix3;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.ShortArray;

/**
 * Combines the visible chunks' opaque colour/texture props. Sources must be the chunks' persistent cached renderables:
 * geometry, transforms and materials stay fixed until a chunk replaces those renderables. Source meshes and
 * materials remain borrowed; this helper owns only the meshes of its spatial pages. Supply hidden chunks too:
 * camera movement selects cached index ranges, while replacement sources invalidate only their own page.
 */
final class GpuPropBatch implements Disposable {
    static final int CHUNKS_PER_PAGE = GpuMeshPage.CHUNKS_PER_PAGE;
    private static final float[] IDENTITY = new Matrix4().val;
    private static final BiPredicate<GpuMeshPage, Renderable> JOINS = (page, part) -> eligible(part);
    private final Map<Integer, GpuMeshPage> pages = new HashMap<>();
    private final Array<Renderable> separate = new Array<>();
    private boolean enabled = true;
    private long rebuilds;

    void setEnabled(boolean value) { enabled = value; }

    void begin() {
        separate.clear();
        if (enabled) { pages.values().forEach(GpuMeshPage::begin); }
    }

    /** A chunk cache's persistent renderables: a page takes them from its first eligible part on. */
    void add(Array<Renderable> parts, int pageId, boolean visible) {
        if (parts.isEmpty()) { return; }
        GpuMeshPage page = enabled ? pages.get(pageId) : null;
        for (Renderable value : parts) {
            if (enabled && page == null && eligible(value)) { pages.put(pageId, page = new GpuMeshPage()); }
            if (!(page != null && page.offer(value, visible, JOINS)) && visible) { separate.add(value); }
        }
    }

    /** Preparation alone consumes the merge budget; submitting unrelated draws must not starve later pages. */
    void advance(long deadline) {
        if (enabled) {
            for (GpuMeshPage page : pages.values()) { if (page.advance(deadline)) { rebuilds++; } }
        }
    }

    void render(ModelBatch batch, Environment environment) {
        if (enabled) {
            for (GpuMeshPage page : pages.values()) { page.render(batch, environment); }
        }
        for (Renderable value : separate) {
            value.environment = environment;
            value.shader = null;
            batch.render(value);
        }
    }

    /**
     * The maps a board material's .tres gives a prop (RigidGlb.boardSurface, GpuAssets.finish). The merge keeps each
     * material whole and the model shader takes its tangent frame from screen derivatives, so they batch as colour does.
     */
    private static final long BOARD_MAPS = TextureAttribute.Normal | TextureAttribute.Ambient | TextureAttribute.Emissive
          | TextureAttribute.Bump;

    private static boolean eligible(Renderable value) {
        long mask = value.material.getMask();
        var depth = value.material.get(com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute.class,
              com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute.Type);
        if (depth != null && (!depth.depthMask || depth.depthRangeNear != 0 || depth.depthRangeFar != 1
              || depth.depthFunc != GL20.GL_LESS && depth.depthFunc != GL20.GL_LEQUAL)) { return false; }
        return value.bones == null && !value.meshPart.mesh.isInstanced()
              && value.meshPart.primitiveType == GL20.GL_TRIANGLES && value.meshPart.size > 0
              && value.meshPart.mesh.getNumIndices() > 0
              && Arrays.equals(value.worldTransform.val, IDENTITY)
              && ((mask & ~(ColorAttribute.Diffuse | TextureAttribute.Diffuse | GpuModelMaterial.TYPE
                    | GpuLinearColors.TYPE | GpuBuildingPaint.TYPE | BOARD_MAPS)) == 0
                    || GpuTerrain.batchableSculpt(value.material));
    }

    /**
     * A page's merge, a source range at a time. Chunk caches already contain world-space vertices: each range's
     * referenced vertices are appended as they are and its indices renumbered, into meshes of up to 65536 vertices with
     * one part per run of a material. A frame continues it for its share of time only (GpuMeshPage.advance). A range
     * placed by a transform (a chunk's props, #cache) is appended in world space. A merge with a source on the GPU
     * only (GpuUploadedMesh) assembles its meshes in a GL buffer: such a range in place is copied there buffer to
     * buffer, bounded by its kept box, and the others are written there; its meshes keep no memory copy either.
     */
    static final class Merge implements Disposable {
        final Array<Renderable> merged = new Array<>();
        final Array<GpuMeshPage.Range> ranges = new Array<>();
        private final Array<Renderable> ordered;
        private final FloatArray points = new FloatArray(), vertices = new FloatArray();
        private final ShortArray indices = new ShortArray(), elements = new ShortArray();
        // Per vertex of the current range's span, its index in the mesh being filled, or -1 where unreferenced.
        private final IntArray renumbered = new IntArray();
        private final BoundingBox bounds = new BoundingBox();
        private final Matrix3 turn = new Matrix3();
        private final Vector3 point = new Vector3();
        private VertexAttributes attributes;
        private Material material;
        private Renderable combined;
        // The next source range, and the first part of the mesh being filled.
        private int next, first;
        // A source keeps its vertices on the GPU only: the mesh being filled is the GL buffer assembly (of
        // assemblyBytes), holding assembled vertices.
        private final boolean onGpu;
        private int assembly, assemblyBytes, assembled;

        Merge(Array<Renderable> source) {
            ordered = new Array<>(source);
            sort(ordered);
            boolean gpu = false;
            for (Renderable part : ordered) { gpu |= part.meshPart.mesh instanceof GpuUploadedMesh; }
            onGpu = gpu;
        }

        /** The vertices in the mesh being filled. */
        private int filled(int stride) { return onGpu ? assembled : vertices.size / stride; }

        /** The assembly for the current layout: 65536 vertices. */
        private int assembly() {
            int bytes = 65536 * attributes.vertexSize;
            if (assembly != 0 && assemblyBytes != bytes) { releaseAssembly(); }
            if (assembly == 0) {
                assembly = GpuUploadedMesh.buffer(bytes);
                assemblyBytes = bytes;
            }
            return assembly;
        }

        private void releaseAssembly() {
            if (assembly != 0) { GpuUploadedMesh.delete(assembly); }
            assembly = 0;
        }

        /** Merges at least one range, and more until the deadline (System.nanoTime); true once all are merged. */
        boolean step(long deadline) {
            try {
                do {
                    if (next == ordered.size) {
                        flush();
                        releaseAssembly();
                        return true;
                    }
                    append(ordered.get(next++));
                } while (System.nanoTime() < deadline);
                return false;
            } catch (RuntimeException | Error failure) {
                dispose();
                throw failure;
            }
        }

        private void append(Renderable value) {
            Mesh mesh = value.meshPart.mesh;
            boolean placed = !Arrays.equals(value.worldTransform.val, IDENTITY);
            // A range on the GPU only, in place, is copied buffer to buffer: only its indices are read.
            boolean copied = onGpu && !placed && mesh instanceof GpuUploadedMesh;
            int stride = mesh.getVertexSize() / Float.BYTES, span, start = 0;
            if (copied) {
                long range = copyIndices(mesh, value.meshPart.offset, value.meshPart.size, indices);
                start = (int) (range >>> 32);
                span = (int) range - start + 1;
            } else {
                // Only the referenced vertex span, reusing scratch buffers instead of retaining whole chunk arrays.
                copyVertices(mesh, value.meshPart.offset, value.meshPart.size, points, indices);
                span = points.size / stride;
            }
            // A sparse range's span can hold many vertices it does not reference: append only those it does.
            int[] index = renumbered.setSize(span);
            Arrays.fill(index, 0, span, -1);
            int referenced = 0;
            for (int i = 0; i < indices.size; i++) {
                int vertex = Short.toUnsignedInt(indices.items[i]);
                if (index[vertex] < 0) { index[vertex] = 0; referenced++; }
            }
            if (attributes == null || !attributes.equals(mesh.getVertexAttributes())
                  || filled(stride) + referenced > 65536) {
                flush();
                attributes = mesh.getVertexAttributes();
                material = null;
            }
            if (material == null || !sameMaterial(material, value.material)) {
                combined = new Renderable();
                combined.material = material = value.material;
                combined.meshPart.primitiveType = GL20.GL_TRIANGLES;
                combined.meshPart.offset = elements.size;
                merged.add(combined);
                bounds.inf();
            }
            int position = attributes.findByUsage(VertexAttributes.Usage.Position).offset / Float.BYTES;
            if (copied) {
                // Each run of referenced vertices copied buffer to buffer; the range's bounds are its kept box.
                int size = attributes.vertexSize, source = ((GpuUploadedMesh) mesh).vertexBuffer(), target = assembly();
                for (int vertex = 0, slot = assembled; vertex < span; ) {
                    if (index[vertex] < 0) {
                        vertex++;
                        continue;
                    }
                    int run = vertex;
                    while (run < span && index[run] >= 0) {
                        index[run] = slot + run - vertex;
                        run++;
                    }
                    GpuUploadedMesh.copy(source, (long) (start + vertex) * size, target, (long) slot * size,
                          (long) (run - vertex) * size);
                    slot += run - vertex;
                    assembled = slot;
                    vertex = run;
                }
                mesh.extendBoundingBox(bounds, value.meshPart.offset, value.meshPart.size, null);
            }
            // Its normals, tangents and binormals turn with it, as MeshBuilder turns them.
            if (placed) { turn.set(value.worldTransform).inv().transpose(); }
            int[] turned = placed ? directions(attributes) : new int[0];
            for (int vertex = 0, slot = filled(stride); !copied && vertex < span; vertex++) {
                if (index[vertex] < 0) { continue; }
                index[vertex] = slot++;
                int at = vertices.size + position;
                vertices.addAll(points.items, vertex * stride, stride);
                float[] added = vertices.items;
                if (placed) {
                    point.set(added[at], added[at + 1], added[at + 2]).mul(value.worldTransform);
                    added[at] = point.x;
                    added[at + 1] = point.y;
                    added[at + 2] = point.z;
                    for (int direction : turned) {
                        int from = at - position + direction;
                        point.set(added[from], added[from + 1], added[from + 2]).mul(turn).nor();
                        added[from] = point.x;
                        added[from + 1] = point.y;
                        added[from + 2] = point.z;
                    }
                }
                bounds.ext(added[at], added[at + 1], added[at + 2]);
            }
            if (onGpu && !copied) {
                // Held in memory (or placed): its appended vertices are written to the assembly.
                GpuUploadedMesh.write(assembly(), (long) assembled * attributes.vertexSize, vertices.items, 0,
                      vertices.size);
                assembled += vertices.size / stride;
                vertices.clear();
            }
            int offset = elements.size;
            short[] added = elements.ensureCapacity(indices.size);
            for (int i = 0; i < indices.size; i++) {
                added[offset + i] = (short) index[Short.toUnsignedInt(indices.items[i])];
            }
            elements.size += indices.size;
            combined.meshPart.size = elements.size - combined.meshPart.offset;
            bounds.getCenter(combined.meshPart.center);
            bounds.getDimensions(combined.meshPart.halfExtents).scl(.5f);
            combined.meshPart.radius = combined.meshPart.halfExtents.len();
            ranges.add(new GpuMeshPage.Range(value, combined, offset, indices.size));
        }

        /** The float offsets of the layout's normal, tangent and binormal: what turns with a placed part. */
        static int[] directions(VertexAttributes layout) {
            IntArray result = new IntArray(3);
            for (int usage : new int[] { VertexAttributes.Usage.Normal, VertexAttributes.Usage.Tangent,
                  VertexAttributes.Usage.BiNormal }) {
                var attribute = layout.findByUsage(usage);
                if (attribute != null) { result.add(attribute.offset / Float.BYTES); }
            }
            return result.toArray();
        }

        /** The parts from first on share one new mesh of the appended vertices and indices. */
        private void flush() {
            if (elements.size > 0) {
                Mesh mesh;
                if (onGpu) {
                    var uploaded = new GpuUploadedMesh(attributes, assembled, elements.size);
                    uploaded.setVertices(assembly, assembled);
                    mesh = uploaded;
                } else {
                    int count = vertices.size / (attributes.vertexSize / Float.BYTES);
                    mesh = new Mesh(true, count, elements.size, attributes);
                    mesh.setVertices(vertices.items, 0, vertices.size);
                }
                mesh.setIndices(elements.items, 0, elements.size);
                for (int i = first; i < merged.size; i++) { merged.get(i).meshPart.mesh = mesh; }
            }
            vertices.clear();
            elements.clear();
            assembled = 0;
            first = merged.size;
        }

        @Override
        public void dispose() {
            disposeMeshes(merged);
            ranges.clear();
            releaseAssembly();
        }
    }

    /** An indexed range's vertex span: its vertices into {@code points}, its indices local to them. */
    static void copyVertices(Mesh mesh, int offset, int count, FloatArray points, ShortArray indices) {
        long span = copyIndices(mesh, offset, count, indices);
        int first = (int) (span >>> 32), stride = mesh.getVertexSize() / Float.BYTES;
        int floats = ((int) span - first + 1) * stride;
        mesh.getVertices(first * stride, floats, points.setSize(floats), 0);
    }

    /** An indexed range's indices, local to its first vertex; its first vertex (high half) and last (low half). */
    static long copyIndices(Mesh mesh, int offset, int count, ShortArray indices) {
        short[] selected = indices.setSize(count);
        mesh.getIndices(offset, count, selected, 0);
        int first = 65535, last = 0;
        for (int i = 0; i < count; i++) {
            int vertex = Short.toUnsignedInt(selected[i]);
            first = Math.min(first, vertex);
            last = Math.max(last, vertex);
        }
        for (int i = 0; i < count; i++) { selected[i] = (short) (Short.toUnsignedInt(selected[i]) - first); }
        return (long) first << 32 | last;
    }

    /** Counts completed page merges, which source replacement causes, never visibility changes. */
    long rebuilds() { return rebuilds; }

    /** Whether a page the last frame showed has a merge still to make (GpuMeshPage#needsBuild). */
    boolean merging() { return enabled && pages.values().stream().anyMatch(GpuMeshPage::needsBuild); }

    /**
     * Packs the instances {@code submit} adds into tightly sized meshes in world space for destination, a part per run
     * of a material; source meshes remain borrowed. Their indexed triangles go through this class's own merge: libGDX's
     * ModelCache copies a part's whole mesh and looks every index up in a hash map (45 ms for the 45 rubble piles of a
     * city chunk after a strike, in the frame that finished the chunk). Anything else packs through ModelCache.
     */
    static void cache(Array<Renderable> destination, Consumer<List<ModelInstance>> submit) {
        List<ModelInstance> instances = new ArrayList<>();
        submit.accept(instances);
        Array<Renderable> parts = GpuTerrainDepth.snapshot(instances);
        boolean triangles = true;
        for (int i = parts.size - 1; i >= 0; i--) {
            Renderable part = parts.get(i);
            // ModelCache leaves skinned parts out.
            if (part.bones != null) { parts.removeIndex(i); continue; }
            triangles &= part.meshPart.primitiveType == GL20.GL_TRIANGLES && part.meshPart.mesh.getNumIndices() > 0;
        }
        if (triangles) {
            Merge merge = new Merge(parts);
            merge.step(Long.MAX_VALUE);
            destination.addAll(merge.merged);
            return;
        }
        ModelCache.TightMeshPool meshes = new ModelCache.TightMeshPool();
        ModelCache builder = new ModelCache(new ModelCache.Sorter(), meshes);
        try {
            builder.begin();
            instances.forEach(builder::add);
            builder.end();
            builder.getRenderables(destination, null);
        } catch (RuntimeException | Error failure) {
            meshes.dispose();
            destination.clear();
            throw failure;
        }
    }

    /** A merge's order: parts of one layout and material follow one another. */
    private static void sort(Array<Renderable> parts) {
        // Level tops (GpuFamilyPrograms.flat) compare equal to their material, so the sort alone would leave them
        // interleaved with it chunk by chunk, a run each: after it, each forms one run.
        ModelCache.Sorter sorter = new ModelCache.Sorter();
        parts.sort((a, b) -> {
            int order = sorter.compare(a, b);
            return order != 0 ? order
                  : Boolean.compare(GpuFamilyPrograms.isFlat(a.material), GpuFamilyPrograms.isFlat(b.material));
        });
    }

    /** Whether two parts draw as one: level tops keep their own program, though their attributes are the same. */
    private static boolean sameMaterial(Material a, Material b) {
        return a.same(b, true) && GpuFamilyPrograms.isFlat(a) == GpuFamilyPrograms.isFlat(b);
    }

    /** A range of a mesh held in memory, placed by {@code transform} (a copy): what {@link #packed} reads. */
    record Placed(Mesh mesh, int offset, int size, Matrix4 transform) { }

    /** Placed ranges of one layout that draw with one material, in their order. */
    record Run(Material material, VertexAttributes layout, List<Placed> parts) { }

    /**
     * A mesh as GpuIndirectInstances' pools hold one, in world space: {@code vertices} of {@code layout}, every one
     * referenced, numbered as {@code indices} first reach them, and their box.
     */
    record Packed(Material material, VertexAttributes layout, FloatBuffer vertices, ShortBuffer indices,
          float[] min, float[] max) { }

    /**
     * The instances' parts as {@link #packed} merges them, in a merge's order ({@link Merge}): runs of one layout and
     * material. Null where a part is not indexed triangles of a mesh held in memory, which {@link #cache} merges.
     * Render thread: the materials and layouts are compared here, not by the worker.
     */
    static List<Run> runs(List<ModelInstance> instances) {
        Array<Renderable> parts = GpuTerrainDepth.snapshot(instances);
        for (Renderable part : parts) {
            Mesh mesh = part.meshPart.mesh;
            if (part.bones != null || part.meshPart.primitiveType != GL20.GL_TRIANGLES || mesh.getNumIndices() == 0
                  || mesh instanceof GpuUploadedMesh) { return null; }
        }
        sort(parts);
        List<Run> runs = new ArrayList<>();
        Run run = null;
        for (Renderable part : parts) {
            VertexAttributes layout = part.meshPart.mesh.getVertexAttributes();
            if (run == null || !run.layout().equals(layout) || !sameMaterial(run.material(), part.material)) {
                runs.add(run = new Run(part.material, layout, new ArrayList<>()));
            }
            run.parts().add(new Placed(part.meshPart.mesh, part.meshPart.offset, part.meshPart.size,
                  new Matrix4(part.worldTransform)));
        }
        return runs;
    }

    /**
     * The runs merged in world space, each into as few meshes as 65,536 vertices a mesh allow: what {@link #cache}
     * makes of the same parts, as the pools take it (GpuIndirectInstances.Prepared). It reads the meshes' buffers
     * without moving their positions, compares no material and touches no GL, so a worker thread may run it while the
     * meshes live; their normals, tangents and binormals turn with them, as MeshBuilder turns them.
     */
    static List<Packed> packed(List<Run> runs) {
        List<Packed> result = new ArrayList<>();
        Vector3 point = new Vector3();
        Matrix3 turn = new Matrix3();
        ShortArray source = new ShortArray();
        IntArray renumbered = new IntArray();
        for (Run run : runs) {
            VertexAttributes layout = run.layout();
            int stride = layout.vertexSize / Float.BYTES;
            int position = layout.findByUsage(VertexAttributes.Usage.Position).offset / Float.BYTES;
            int[] turned = Merge.directions(layout);
            float[] vertex = new float[stride];
            FloatArray vertices = new FloatArray();
            ShortArray indices = new ShortArray();
            float[] min = new float[3], max = new float[3];
            Arrays.fill(min, Float.MAX_VALUE);
            Arrays.fill(max, -Float.MAX_VALUE);
            for (Placed part : run.parts()) {
                ShortBuffer meshIndices = part.mesh().getIndicesBuffer(false);
                FloatBuffer meshVertices = part.mesh().getVerticesBuffer(false);
                short[] read = source.setSize(part.size());
                meshIndices.get(part.offset(), read, 0, part.size());
                int first = 65535, last = 0;
                for (int i = 0; i < part.size(); i++) {
                    first = Math.min(first, Short.toUnsignedInt(read[i]));
                    last = Math.max(last, Short.toUnsignedInt(read[i]));
                }
                int[] index = renumbered.setSize(last - first + 1);
                Arrays.fill(index, 0, last - first + 1, -1);
                int referenced = 0;
                for (int i = 0; i < part.size(); i++) {
                    int at = Short.toUnsignedInt(read[i]) - first;
                    if (index[at] < 0) { index[at] = 0; referenced++; }
                }
                if (vertices.size / stride + referenced > 65536) {
                    result.add(packed(run, vertices, indices, min, max));
                    vertices.clear();
                    indices.clear();
                    Arrays.fill(min, Float.MAX_VALUE);
                    Arrays.fill(max, -Float.MAX_VALUE);
                }
                Arrays.fill(index, 0, last - first + 1, -1);
                boolean placed = !Arrays.equals(part.transform().val, IDENTITY);
                if (placed) { turn.set(part.transform()).inv().transpose(); }
                for (int i = 0; i < part.size(); i++) {
                    int at = Short.toUnsignedInt(read[i]) - first;
                    if (index[at] < 0) {
                        index[at] = vertices.size / stride;
                        meshVertices.get((first + at) * stride, vertex, 0, stride);
                        if (placed) {
                            point.set(vertex[position], vertex[position + 1], vertex[position + 2])
                                  .mul(part.transform());
                            vertex[position] = point.x;
                            vertex[position + 1] = point.y;
                            vertex[position + 2] = point.z;
                            for (int direction : turned) {
                                point.set(vertex[direction], vertex[direction + 1], vertex[direction + 2])
                                      .mul(turn).nor();
                                vertex[direction] = point.x;
                                vertex[direction + 1] = point.y;
                                vertex[direction + 2] = point.z;
                            }
                        }
                        for (int axis = 0; axis < 3; axis++) {
                            min[axis] = Math.min(min[axis], vertex[position + axis]);
                            max[axis] = Math.max(max[axis], vertex[position + axis]);
                        }
                        vertices.addAll(vertex, 0, stride);
                    }
                    indices.add((short) index[at]);
                }
            }
            if (indices.size > 0) { result.add(packed(run, vertices, indices, min, max)); }
        }
        return result;
    }

    private static Packed packed(Run run, FloatArray vertices, ShortArray indices, float[] min, float[] max) {
        FloatBuffer floats = com.badlogic.gdx.utils.BufferUtils.newFloatBuffer(vertices.size);
        floats.put(vertices.items, 0, vertices.size).flip();
        ShortBuffer shorts = com.badlogic.gdx.utils.BufferUtils.newShortBuffer(indices.size);
        shorts.put(indices.items, 0, indices.size).flip();
        return new Packed(run.material(), run.layout(), floats, shorts, min.clone(), max.clone());
    }

    static void disposeMeshes(Array<Renderable> renderables) {
        Set<Mesh> meshes = new HashSet<>();
        for (Renderable value : renderables) {
            // An interrupted page builder may not have assigned the current mesh to its parts yet.
            if (value.meshPart.mesh != null) { meshes.add(value.meshPart.mesh); }
        }
        meshes.forEach(Mesh::dispose);
        renderables.clear();
    }

    @Override
    public void dispose() {
        pages.values().forEach(GpuMeshPage::dispose);
        pages.clear();
        separate.clear();
    }
}
