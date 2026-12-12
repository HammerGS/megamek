/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.glutils.IndexBufferObject;
import com.badlogic.gdx.graphics.glutils.IndexData;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.glutils.VertexData;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.IntArray;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL31C;

/**
 * A static mesh whose vertices live only in their GL buffer: setVertices uploads them and keeps no copy in memory, as
 * libGDX's buffers do (the terrain's ground and its merged pages, whose copies were as large as the GPU's). Reads
 * (getVertices, the radii) come back from the buffer over the span asked; its parts' bounds are the boxes kept as they
 * were uploaded (#keepBox), and page merges copy its ranges buffer to buffer (GpuPropBatch.Merge). Indices keep
 * libGDX's copy: they are small and the merges select ranges by them. Render thread, as every GL call.
 * <p>A pooled mesh (#pooled) is the same to its readers, but its vertices and indices are runs of a geometry pool's
 * slab instead of buffers of its own: the form the draw buckets draw.
 */
final class GpuUploadedMesh extends Mesh {
    // Exact boxes of its parts by their indices' offset and count, as Mesh#extendBoundingBox finds them.
    private final Map<Long, BoundingBox> boxes = new HashMap<>();
    /** Its place in a geometry pool; null for a mesh with buffers of its own. */
    private final GpuGeometryPool.Run run;

    GpuUploadedMesh(VertexAttributes attributes, int maxVertices, int maxIndices) {
        super(new Vertices(attributes, maxVertices, null), new IndexBufferObject(true, maxIndices), false);
        run = null;
    }

    private GpuUploadedMesh(VertexAttributes attributes, GpuGeometryPool.Run run) {
        super(new Vertices(attributes, run.vertices(), run), new Indices(run), false);
        this.run = run;
    }

    /**
     * A mesh of exactly {@code vertices} and {@code indices} that lives in {@code pool}. To libGDX it is a mesh like
     * any other; the draw buckets (GpuBucketBridge) draw its parts together with other meshes' in one call.
     */
    static GpuUploadedMesh pooled(GpuGeometryPool pool, VertexAttributes attributes, int vertices, int indices) {
        List<Integer> format = new ArrayList<>();
        for (VertexAttribute attribute : attributes) {
            format.addAll(List.of(attribute.numComponents, attribute.type, attribute.normalized ? 1 : 0,
                  attribute.offset));
        }
        GpuGeometryPool.Run run = pool.take(new GpuGeometryPool.Format(attributes.vertexSize, format), vertices,
              indices);
        return new GpuUploadedMesh(attributes, run);
    }

    GpuGeometryPool.Run run() { return run; }

    @Override
    public void render(ShaderProgram shader, int primitiveType, int offset, int count, boolean autoBind) {
        if (run == null) {
            super.render(shader, primitiveType, offset, count, autoBind);
            return;
        }
        if (count == 0) { return; }
        if (autoBind) { bind(shader); }
        Gdx.gl20.glDrawElements(primitiveType, count, GL20.GL_UNSIGNED_SHORT,
              (run.firstIndex() + offset) * Short.BYTES);
        if (autoBind) { unbind(shader); }
    }

    @Override
    public float[] getVertices(int srcOffset, int count, float[] vertices, int destOffset) {
        // As Mesh#getVertices: count -1 reads to the end, or as far as the array holds.
        if (count == -1) {
            int max = getNumVertices() * getVertexSize() / Float.BYTES;
            count = Math.min(max - srcOffset, vertices.length - destOffset);
        }
        if (count <= 0 || destOffset < 0 || destOffset >= vertices.length) {
            throw new IndexOutOfBoundsException();
        }
        if (vertices.length - destOffset < count) {
            throw new IllegalArgumentException("not enough room in vertices array, has " + vertices.length
                  + " floats, needs " + count);
        }
        readVertices(srcOffset, count).get(vertices, destOffset, count);
        return vertices;
    }

    /** Borrowed on the render thread until the next upload or readback. Offsets and lengths are in floats. */
    FloatBuffer readVertices(int from, int count) {
        Objects.checkFromIndexSize(from, count, getNumVertices() * getVertexSize() / Float.BYTES);
        return ((Vertices) vertices).read(from, count);
    }

    /** Keeps {@code part}'s exact box, from the vertices and indices it is uploaded from. */
    void keepBox(MeshPart part, float[] vertices, short[] indices) {
        VertexAttribute position = getVertexAttribute(VertexAttributes.Usage.Position);
        int stride = getVertexSize() / Float.BYTES, at = position.offset / Float.BYTES;
        int components = position.numComponents;
        BoundingBox box = new BoundingBox().inf();
        Vector3 point = new Vector3();
        for (int i = part.offset; i < part.offset + part.size; i++) {
            int k = Short.toUnsignedInt(indices[i]) * stride + at;
            box.ext(point.set(vertices[k], components > 1 ? vertices[k + 1] : 0, components > 2 ? vertices[k + 2] : 0));
        }
        boxes.put((long) part.offset << 32 | part.size, box);
    }

    /** Its vertex buffer, which merges copy from; a pooled mesh has none of its own. */
    int vertexBuffer() {
        if (run != null) { throw new UnsupportedOperationException("A pooled mesh has no buffer to merge from"); }
        return ((Vertices) this.vertices).bufferHandle;
    }

    /** Its {@code count} vertices copied from the start of {@code buffer} (a merge's assembly). */
    void setVertices(int buffer, int count) { ((Vertices) this.vertices).copy(buffer, count); }

    /** A GL buffer of {@code bytes}, its contents undefined: a merge's assembly. */
    static int buffer(long bytes) {
        int handle = Gdx.gl20.glGenBuffer();
        Gdx.gl20.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, handle);
        Gdx.gl20.glBufferData(GL31C.GL_COPY_WRITE_BUFFER, Math.toIntExact(bytes), null, GL20.GL_STATIC_DRAW);
        return handle;
    }

    /** {@code bytes} from {@code from} at {@code fromOffset} to {@code to} at {@code toOffset}, on the GPU. */
    static void copy(int from, long fromOffset, int to, long toOffset, long bytes) {
        GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, from);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, to);
        GL31C.glCopyBufferSubData(GL31C.GL_COPY_READ_BUFFER, GL31C.GL_COPY_WRITE_BUFFER, fromOffset, toOffset, bytes);
    }

    /** {@code count} floats of {@code values} from {@code from} into {@code to} at byte {@code offset}. */
    static void write(int to, long offset, float[] values, int from, int count) {
        FloatBuffer scratch = Vertices.staging(count);
        scratch.put(values, from, count).flip();
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, to);
        GL15C.glBufferSubData(GL31C.GL_COPY_WRITE_BUFFER, offset, scratch);
    }

    static void delete(int buffer) { Gdx.gl20.glDeleteBuffer(buffer); }

    /**
     * As Mesh#extendBoundingBox: a part's kept box, else from the vertices the part's indices name (one read of their
     * span).
     */
    @Override
    public BoundingBox extendBoundingBox(BoundingBox out, int offset, int count, Matrix4 transform) {
        BoundingBox kept = transform == null ? boxes.get((long) offset << 32 | count) : null;
        if (kept != null) { return out.ext(kept); }
        int indexed = getNumIndices(), max = indexed == 0 ? getNumVertices() : indexed;
        if (offset < 0 || count < 1 || offset + count > max) {
            throw new GdxRuntimeException("Invalid part specified ( offset=" + offset + ", count=" + count
                  + ", max=" + max + " )");
        }
        VertexAttribute position = getVertexAttribute(VertexAttributes.Usage.Position);
        int stride = getVertexSize() / Float.BYTES, at = position.offset / Float.BYTES;
        int components = position.numComponents;
        short[] order = indexed == 0 ? null : new short[count];
        int first = offset, last = offset + count - 1;
        if (order != null) {
            getIndices(offset, count, order, 0);
            first = 65535;
            last = 0;
            for (short index : order) {
                first = Math.min(first, Short.toUnsignedInt(index));
                last = Math.max(last, Short.toUnsignedInt(index));
            }
        }
        float[] span = new float[(last - first + 1) * stride];
        readVertices(first * stride, span.length).get(span);
        Vector3 point = new Vector3();
        for (int i = 0; i < count; i++) {
            int k = ((order == null ? offset + i : Short.toUnsignedInt(order[i])) - first) * stride + at;
            if (components < 1 || components > 3) { continue; }
            point.set(span[k], components > 1 ? span[k + 1] : 0, components > 2 ? span[k + 2] : 0);
            if (transform != null) { point.mul(transform); }
            out.ext(point);
        }
        return out;
    }

    /** libGDX's VertexBufferObjectWithVAO without the memory copy: the same vertex array and attribute binding. */
    private static final class Vertices implements VertexData {
        private static final IntBuffer HANDLE = BufferUtils.newIntBuffer(1);
        // One staging buffer for uploads and reads, as large as the largest so far (render thread only).
        private static FloatBuffer staging = BufferUtils.newFloatBuffer(0);
        private final VertexAttributes attributes;
        private final int maxVertices;
        private final IntArray cachedLocations = new IntArray();
        // A pooled mesh: its run, and the run's first byte in the slab's buffer.
        private final GpuGeometryPool.Run run;
        private final long base;
        // The render thread: a read is a GL call, which a worker cannot make (libGDX's copies could be read anywhere).
        private final Thread owner = Thread.currentThread();
        private int vertices;
        // Named as libGDX's buffers name it, so tools that read a mesh's handle find this one too.
        private int bufferHandle;
        private int vaoHandle = -1;

        Vertices(VertexAttributes attributes, int maxVertices, GpuGeometryPool.Run run) {
            this.attributes = attributes;
            this.maxVertices = maxVertices;
            this.run = run;
            base = run == null ? 0 : (long) run.firstVertex() * attributes.vertexSize;
            if (run != null) {
                // The slab's buffer and its vertex arrays (#bind): none of its own.
                bufferHandle = run.slab().vertices.handle;
                return;
            }
            bufferHandle = Gdx.gl20.glGenBuffer();
            HANDLE.clear();
            Gdx.gl30.glGenVertexArrays(1, HANDLE);
            vaoHandle = HANDLE.get();
        }

        private static FloatBuffer staging(int floats) {
            if (staging.capacity() < floats) {
                staging = BufferUtils.newFloatBuffer(Math.max(floats, staging.capacity() * 2));
            }
            staging.clear();
            staging.limit(floats);
            return staging;
        }

        FloatBuffer read(int from, int count) {
            requireOwner();
            FloatBuffer scratch = staging(count);
            Gdx.gl20.glBindBuffer(GL20.GL_ARRAY_BUFFER, bufferHandle);
            GL15C.glGetBufferSubData(GL20.GL_ARRAY_BUFFER, base + (long) from * Float.BYTES, scratch);
            return scratch;
        }

        private void requireOwner() {
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException("An uploaded mesh is read on the render thread only, not on "
                      + Thread.currentThread().getName());
            }
        }

        @Override
        public int getNumVertices() { return vertices; }

        @Override
        public int getNumMaxVertices() { return maxVertices; }

        @Override
        public VertexAttributes getAttributes() { return attributes; }

        @Override
        public void setVertices(float[] values, int offset, int count) {
            FloatBuffer scratch = staging(count);
            scratch.put(values, offset, count).flip();
            vertices = count * Float.BYTES / attributes.vertexSize;
            if (run != null) {
                run.slab().vertices.write(run.firstVertex(), scratch);
                return;
            }
            Gdx.gl20.glBindBuffer(GL20.GL_ARRAY_BUFFER, bufferHandle);
            Gdx.gl20.glBufferData(GL20.GL_ARRAY_BUFFER, count * Float.BYTES, scratch, GL20.GL_STATIC_DRAW);
        }

        /** {@code count} vertices from the start of {@code buffer}, copied on the GPU. */
        void copy(int buffer, int count) {
            if (run != null) { throw new UnsupportedOperationException("A pooled mesh is not a merge's target"); }
            long bytes = (long) count * attributes.vertexSize;
            Gdx.gl20.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, bufferHandle);
            Gdx.gl20.glBufferData(GL31C.GL_COPY_WRITE_BUFFER, Math.toIntExact(bytes), null, GL20.GL_STATIC_DRAW);
            GpuUploadedMesh.copy(buffer, 0, bufferHandle, 0, bytes);
            vertices = count;
        }

        @Override
        public void updateVertices(int targetOffset, float[] values, int sourceOffset, int count) {
            throw new UnsupportedOperationException("An uploaded mesh's vertices are set once");
        }

        /** The whole buffer read back, for libGDX's own readers (bounds, radii); a writable buffer is never kept. */
        @Override
        public FloatBuffer getBuffer() { return getBuffer(true); }

        @Override
        public FloatBuffer getBuffer(boolean forWriting) {
            if (forWriting) { throw new UnsupportedOperationException("An uploaded mesh keeps no vertices to write"); }
            requireOwner();
            int floats = vertices * attributes.vertexSize / Float.BYTES;
            FloatBuffer whole = BufferUtils.newFloatBuffer(floats);
            Gdx.gl20.glBindBuffer(GL20.GL_ARRAY_BUFFER, bufferHandle);
            GL15C.glGetBufferSubData(GL20.GL_ARRAY_BUFFER, base, whole);
            return whole;
        }

        @Override
        public void bind(ShaderProgram shader) { bind(shader, null); }

        @Override
        public void bind(ShaderProgram shader, int[] locations) {
            if (run != null) {
                GpuGeometryPool.bind(run.slab(), locations != null ? locations : locations(shader));
                return;
            }
            Gdx.gl30.glBindVertexArray(vaoHandle);
            bindAttributes(shader, locations);
        }

        private int[] locations(ShaderProgram shader) {
            int[] locations = new int[attributes.size()];
            for (int i = 0; i < locations.length; i++) {
                locations[i] = shader.getAttributeLocation(attributes.get(i).alias);
            }
            return locations;
        }

        private void bindAttributes(ShaderProgram shader, int[] locations) {
            boolean stillValid = cachedLocations.size != 0;
            int count = attributes.size();
            if (stillValid) {
                if (locations == null) {
                    for (int i = 0; stillValid && i < count; i++) {
                        stillValid = shader.getAttributeLocation(attributes.get(i).alias) == cachedLocations.get(i);
                    }
                } else {
                    stillValid = locations.length == cachedLocations.size;
                    for (int i = 0; stillValid && i < count; i++) {
                        stillValid = locations[i] == cachedLocations.get(i);
                    }
                }
            }
            if (stillValid) { return; }
            Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, bufferHandle);
            unbindAttributes(shader);
            cachedLocations.clear();
            for (int i = 0; i < count; i++) {
                VertexAttribute attribute = attributes.get(i);
                cachedLocations.add(locations == null ? shader.getAttributeLocation(attribute.alias) : locations[i]);
                int location = cachedLocations.get(i);
                if (location < 0) { continue; }
                shader.enableVertexAttribute(location);
                shader.setVertexAttribute(location, attribute.numComponents, attribute.type, attribute.normalized,
                      attributes.vertexSize, attribute.offset);
            }
        }

        private void unbindAttributes(ShaderProgram shader) {
            for (int i = 0; i < cachedLocations.size; i++) {
                int location = cachedLocations.get(i);
                if (location >= 0) { shader.disableVertexAttribute(location); }
            }
        }

        @Override
        public void unbind(ShaderProgram shader) { unbind(shader, null); }

        @Override
        public void unbind(ShaderProgram shader, int[] locations) { Gdx.gl30.glBindVertexArray(0); }

        @Override
        public void invalidate() {
            throw new UnsupportedOperationException("An uploaded mesh cannot restore its vertices after a context "
                  + "loss");
        }

        @Override
        public void dispose() {
            if (run != null) {
                // The run goes back to its slab, once.
                if (bufferHandle != 0) { run.slab().pool.give(run); }
                bufferHandle = 0;
                return;
            }
            Gdx.gl20.glBindBuffer(GL20.GL_ARRAY_BUFFER, 0);
            Gdx.gl20.glDeleteBuffer(bufferHandle);
            bufferHandle = 0;
            if (vaoHandle != -1) {
                HANDLE.clear();
                HANDLE.put(vaoHandle);
                HANDLE.flip();
                Gdx.gl30.glDeleteVertexArrays(1, HANDLE);
                vaoHandle = -1;
            }
        }
    }

    /**
     * A pooled mesh's indices: in its slab's index buffer from the run's first index, where they name the slab's
     * vertices (each plus the run's first vertex), with a copy in memory as libGDX's index buffers keep one, which
     * names the mesh's own vertices (readers select ranges by them). The slab's vertex arrays hold the buffer.
     */
    private static final class Indices implements IndexData {
        // One staging buffer for the slab's values, as large as the largest so far (render thread only).
        private static ShortBuffer staging = BufferUtils.newShortBuffer(0);
        private final GpuGeometryPool.Run run;
        private final ShortBuffer copy;

        Indices(GpuGeometryPool.Run run) {
            this.run = run;
            copy = BufferUtils.newShortBuffer(run.indices());
            copy.limit(0);
        }

        @Override
        public int getNumIndices() { return copy.limit(); }

        @Override
        public int getNumMaxIndices() { return copy.capacity(); }

        @Override
        public void setIndices(short[] indices, int offset, int count) {
            copy.clear();
            copy.put(indices, offset, count).flip();
            write();
        }

        private void write() {
            int count = copy.limit(), first = run.firstVertex();
            if (staging.capacity() < count) {
                staging = BufferUtils.newShortBuffer(Math.max(count, staging.capacity() * 2));
            }
            staging.clear();
            for (int i = 0; i < count; i++) { staging.put((short) (Short.toUnsignedInt(copy.get(i)) + first)); }
            staging.flip();
            run.slab().indices.write(run.firstIndex(), staging);
        }

        @Override
        public void setIndices(ShortBuffer indices) {
            int position = indices.position();
            copy.clear();
            copy.put(indices).flip();
            indices.position(position);
            write();
        }

        @Override
        public void updateIndices(int targetOffset, short[] indices, int offset, int count) {
            throw new UnsupportedOperationException("A pooled mesh's indices are set once");
        }

        @Override
        public ShortBuffer getBuffer() { return copy; }

        @Override
        public ShortBuffer getBuffer(boolean forWriting) { return copy; }

        @Override
        public void bind() { }

        @Override
        public void unbind() { }

        @Override
        public void invalidate() {
            throw new UnsupportedOperationException("A pooled mesh cannot restore its indices after a context loss");
        }

        @Override
        public void dispose() { }
    }
}
