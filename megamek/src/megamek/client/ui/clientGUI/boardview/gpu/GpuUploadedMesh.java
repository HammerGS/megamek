/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.glutils.IndexBufferObject;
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
 */
final class GpuUploadedMesh extends Mesh {
    // Exact boxes of its parts by their indices' offset and count, as Mesh#extendBoundingBox finds them.
    private final Map<Long, BoundingBox> boxes = new HashMap<>();

    GpuUploadedMesh(VertexAttributes attributes, int maxVertices, int maxIndices) {
        super(new Vertices(attributes, maxVertices), new IndexBufferObject(true, maxIndices), false);
    }

    @Override
    public float[] getVertices(int srcOffset, int count, float[] vertices, int destOffset) {
        // As Mesh#getVertices: count -1 reads to the end, or as far as the array holds.
        int max = getNumVertices() * getVertexSize() / Float.BYTES;
        if (count == -1) { count = Math.min(max - srcOffset, vertices.length - destOffset); }
        if (srcOffset < 0 || count <= 0 || srcOffset + count > max || destOffset < 0 || destOffset >= vertices.length) {
            throw new IndexOutOfBoundsException();
        }
        if (vertices.length - destOffset < count) {
            throw new IllegalArgumentException("not enough room in vertices array, has " + vertices.length
                  + " floats, needs " + count);
        }
        ((Vertices) this.vertices).read(srcOffset, count, vertices, destOffset);
        return vertices;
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

    /** Its vertex buffer, which merges copy from. */
    int vertexBuffer() { return ((Vertices) this.vertices).bufferHandle; }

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
        ((Vertices) this.vertices).read(first * stride, span.length, span, 0);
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
        // The render thread: a read is a GL call, which a worker cannot make (libGDX's copies could be read anywhere).
        private final Thread owner = Thread.currentThread();
        private int vertices;
        // Named as libGDX's buffers name it, so tools that read a mesh's handle find this one too.
        private int bufferHandle;
        private int vaoHandle = -1;

        Vertices(VertexAttributes attributes, int maxVertices) {
            this.attributes = attributes;
            this.maxVertices = maxVertices;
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

        /** {@code count} floats from float {@code from} of the buffer into {@code out} from {@code at}. */
        void read(int from, int count, float[] out, int at) {
            requireOwner();
            FloatBuffer scratch = staging(count);
            Gdx.gl20.glBindBuffer(GL20.GL_ARRAY_BUFFER, bufferHandle);
            GL15C.glGetBufferSubData(GL20.GL_ARRAY_BUFFER, (long) from * Float.BYTES, scratch);
            scratch.get(out, at, count);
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
            Gdx.gl20.glBindBuffer(GL20.GL_ARRAY_BUFFER, bufferHandle);
            Gdx.gl20.glBufferData(GL20.GL_ARRAY_BUFFER, count * Float.BYTES, scratch, GL20.GL_STATIC_DRAW);
            vertices = count * Float.BYTES / attributes.vertexSize;
        }

        /** {@code count} vertices from the start of {@code buffer}, copied on the GPU. */
        void copy(int buffer, int count) {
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
            GL15C.glGetBufferSubData(GL20.GL_ARRAY_BUFFER, 0, whole);
            return whole;
        }

        @Override
        public void bind(ShaderProgram shader) { bind(shader, null); }

        @Override
        public void bind(ShaderProgram shader, int[] locations) {
            Gdx.gl30.glBindVertexArray(vaoHandle);
            bindAttributes(shader, locations);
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
}
