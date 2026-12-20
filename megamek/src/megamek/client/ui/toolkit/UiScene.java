/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import megamek.client.ui.widgets.Texture;
import org.megamek.render.math.Matrix3;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/**
 * A window's mesh draws, ordered with its widgets. A draw records its parameters immediately. Unchanged geometry
 * can stay on the GPU across frames. All shaders and their parameter layouts are compiled at build time.
 */
public final class UiScene {
    public enum Primitive { TRIANGLES, LINES, POINTS }
    public enum Blend { OPAQUE, ALPHA, PREMULTIPLIED, ADD, LIGHT }
    public enum Depth { OFF, TEST, WRITE }
    public enum Format { REPEAT, ARRAY, RGBA32F, RGBA16I, R16F_VOLUME, RG16F_ARRAY }

    public interface Resource {
        void dispose();
    }

    /** A reusable offscreen view. Pixels are in the same row order as an ordinary UI image. */
    public interface Target extends Texture, Resource {
        void begin();
        void end();
    }

    /** A reusable image of the desktop up to the point where capture is called. */
    public interface Snapshot extends Texture, Resource {
        void capture();
    }

    public interface Renderer {
        Texture texture(int width, int height, int layers, Format format, ByteBuffer pixels);
        Target target(int width, int height);
        Snapshot snapshot(int width, int height);
        void prepare(Program program, Mesh mesh, Blend blend, Depth depth);
        void clearDepth();
        Texture bake(Program program, int size, int layers, Format format);
        void draw(Program program, Mesh mesh, Blend blend, Depth depth, int first, int count);
        void release(Resource resource);
    }

    private static Renderer renderer;

    private UiScene() { }

    public static void renderer(Renderer active) { renderer = active; }

    public static Texture rgbaRepeat(int width, int height, ByteBuffer rgba) {
        return renderer.texture(width, height, 1, Format.REPEAT, rgba);
    }

    public static Texture rgbaArray(int width, int height, int layers, ByteBuffer rgba) {
        return renderer.texture(width, height, layers, Format.ARRAY, rgba);
    }

    public static Texture rgba32f(int width, int height, float[] rgba) {
        var pixels = ByteBuffer.allocate(rgba.length * Float.BYTES).order(ByteOrder.nativeOrder());
        pixels.asFloatBuffer().put(rgba);
        return renderer.texture(width, height, 1, Format.RGBA32F, pixels);
    }

    public static Texture rgba16i(int width, int height, short[] rgba) {
        var pixels = ByteBuffer.allocate(rgba.length * Short.BYTES).order(ByteOrder.nativeOrder());
        pixels.asShortBuffer().put(rgba);
        return renderer.texture(width, height, 1, Format.RGBA16I, pixels);
    }

    public static Target target(int width, int height) { return renderer.target(width, height); }

    public static Snapshot snapshot(int width, int height) { return renderer.snapshot(width, height); }

    /** Start a new depth range while preserving previously drawn colours. */
    public static void clearDepth() { renderer.clearDepth(); }

    /** Interleaved float attributes in shader location order, optionally indexed with unsigned shorts. */
    public static final class Mesh implements Resource {
        public final Primitive primitive;
        public final int[] components;
        public final int stride;
        private float[] vertices;
        private boolean shared;
        private short[] indices;
        private int vertexFloats, indexCount, version;

        public Mesh(int... components) { this(Primitive.TRIANGLES, components); }

        public Mesh(Primitive primitive, int... components) {
            this.primitive = primitive;
            this.components = components;
            int width = 0;
            for (int size : components) { width += size; }
            stride = width;
        }

        public Mesh vertices(float[] data) { return vertices(data, 0, data.length); }

        /** Use already immutable geometry without copying a potentially large model in the render loop. */
        public Mesh sharedVertices(float[] data) {
            if (data.length % stride != 0) { throw new IllegalArgumentException("Incomplete scene vertex"); }
            shared = true;
            vertices = data;
            vertexFloats = data.length;
            version++;
            return this;
        }

        public Mesh vertices(float[] data, int offset, int length) {
            if (length % stride != 0) { throw new IllegalArgumentException("Incomplete scene vertex"); }
            if (shared) { vertices = null; shared = false; }
            if (vertices == null || vertices.length < length) {
                vertices = new float[vertices == null ? length : Math.max(length, vertices.length * 3 / 2)];
            }
            vertexFloats = length;
            System.arraycopy(data, offset, vertices, 0, length);
            version++;
            return this;
        }

        public Mesh indices(short[] data) { return indices(data, 0, data.length); }

        public Mesh indices(short[] data, int offset, int length) {
            if (indices == null || indices.length < length) {
                indices = new short[indices == null ? length : Math.max(length, indices.length * 3 / 2)];
            }
            indexCount = length;
            System.arraycopy(data, offset, indices, 0, length);
            version++;
            return this;
        }

        public int count() { return indices != null ? indexCount : vertexFloats / stride; }
        public int vertexFloats() { return vertexFloats; }
        public int indexCount() { return indexCount; }
        public int version() { return version; }
        /** Read-only storage. A dynamic mesh can keep spare capacity beyond the active floats and indices. */
        public float[] vertexData() { return vertices; }
        public short[] indexData() { return indices; }

        @Override
        public void dispose() {
            if (renderer != null) { renderer.release(this); }
            vertices = null;
            indices = null;
            vertexFloats = indexCount = 0;
        }
    }

    /** The two stages and their shared, packed parameter block. The desktop owns the native pipelines. */
    public static final class Program implements Resource {
        private final Class<?> owner;
        private final String name;
        private final Map<String, Integer> offsets = new HashMap<>();
        private final Map<String, Integer> bindings = new HashMap<>();
        public final ByteBuffer parameters;
        public final Texture[] images;
        private boolean cull;

        private Program(Class<?> owner, String name) throws IOException {
            this.owner = owner;
            this.name = name;
            String path = "spv/" + name + ".layout";
            var stream = owner.getResourceAsStream(path);
            if (stream == null) { throw new IOException("Missing " + owner.getPackageName() + "/" + path); }
            try (var in = new DataInputStream(stream)) {
                parameters = ByteBuffer.allocate(in.readInt()).order(ByteOrder.nativeOrder());
                for (int n = in.readInt(); n > 0; n--) { offsets.put(in.readUTF(), in.readInt()); }
                images = new Texture[in.readInt()];
                for (int i = 0; i < images.length; i++) { bindings.put(in.readUTF(), i); }
            }
        }

        public Class<?> owner() { return owner; }
        public String shader(String suffix) { return name + "." + suffix; }

        public void cull(boolean backFaces) { cull = backFaces; }
        public boolean cull() { return cull; }

        // Different materials share the same prop writer. Only write members used by this pair of stages.
        public void image(String key, Texture page) {
            Integer binding = bindings.get(key);
            if (binding != null) { images[binding] = page; }
        }

        public void uniform(String key, float x) {
            Integer offset = offsets.get(key);
            if (offset != null) { parameters.putFloat(offset, x); }
        }

        public void uniform(String key, float x, float y) {
            Integer offset = offsets.get(key);
            if (offset != null) { parameters.putFloat(offset, x).putFloat(offset + 4, y); }
        }

        public void uniform(String key, float x, float y, float z) {
            Integer offset = offsets.get(key);
            if (offset != null) { parameters.putFloat(offset, x).putFloat(offset + 4, y).putFloat(offset + 8, z); }
        }

        public void uniform(String key, float x, float y, float z, float w) {
            Integer offset = offsets.get(key);
            if (offset != null) {
                parameters.putFloat(offset, x).putFloat(offset + 4, y).putFloat(offset + 8, z).putFloat(offset + 12, w);
            }
        }

        public void uniform(String key, Vector2 value) { uniform(key, value.x, value.y); }
        public void uniform(String key, Vector3 value) { uniform(key, value.x, value.y, value.z); }

        public void uniform(String key, Matrix4 value) {
            Integer offset = offsets.get(key);
            if (offset == null) { return; }
            for (int i = 0; i < 16; i++) { parameters.putFloat(offset + 4 * i, value.val[i]); }
        }

        public void uniform(String key, Matrix3 value) {
            Integer offset = offsets.get(key);
            if (offset == null) { return; }
            for (int column = 0; column < 3; column++) {
                for (int row = 0; row < 3; row++) {
                    parameters.putFloat(offset + 16 * column + 4 * row, value.val[column * 3 + row]);
                }
            }
        }

        public void integer(String key, int x) {
            Integer offset = offsets.get(key);
            if (offset != null) { parameters.putInt(offset, x); }
        }

        public void integer(String key, int x, int y) {
            Integer offset = offsets.get(key);
            if (offset != null) { parameters.putInt(offset, x).putInt(offset + 4, y); }
        }

        /** Create the native pipeline during loading, before an effect's first visible frame. */
        public void prepare(Mesh mesh, Blend blend, Depth depth) { renderer.prepare(this, mesh, blend, depth); }

        /** Evaluate a lookup table once on the GPU. It can be sampled by subsequent draws in the same frame. */
        public Texture bake(int size, int layers, Format format) { return renderer.bake(this, size, layers, format); }

        public void draw(Mesh mesh, Blend blend, Depth depth) {
            draw(mesh, blend, depth, 0, mesh.count());
        }

        public void draw(Mesh mesh, Blend blend, Depth depth, int first, int count) {
            if (count == 0) { return; }
            Objects.checkFromIndexSize(first, count, mesh.count());
            renderer.draw(this, mesh, blend, depth, first, count);
        }

        @Override
        public void dispose() {
            if (renderer != null) { renderer.release(this); }
            Arrays.fill(images, null);
        }

        public String name() { return name; }
    }

    public static Program program(Class<?> owner, String name) {
        try {
            return new Program(owner, name);
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot load scene program " + name, ex);
        }
    }
}
