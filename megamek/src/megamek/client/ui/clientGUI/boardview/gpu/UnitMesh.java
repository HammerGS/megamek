/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Map;

import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.VertexAttributes.Usage;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMesh;
import com.badlogic.gdx.graphics.glutils.IndexData;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.graphics.glutils.VertexData;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;

/**
 * The shared pose graph needs a Mesh for each node's bounds. Its CPU models borrow the decoded arrays directly,
 * with no native buffers or GL handles. GL models still own their uploaded meshes.
 */
final class UnitMesh extends Mesh {
    private final UnitGeometry geometry;

    UnitMesh(VertexAttributes attributes, float[] vertices, short[] indices) {
        super(new Vertices(attributes, FloatBuffer.wrap(vertices).asReadOnlyBuffer()),
              new Indices(ShortBuffer.wrap(indices).asReadOnlyBuffer()), true);
        // Mesh registers under the current Gdx.app, which can change when the HUD opens. Drop that registration
        // immediately on the same render thread. Both array views have no native or GL resources to release.
        super.dispose();
        geometry = geometry(attributes, vertices, indices);
    }

    static UnitMesh rigid(ModelMesh source) {
        var attributes = new VertexAttributes(source.attributes);
        if (source.parts.length == 1) {
            return new UnitMesh(attributes, source.vertices, source.parts[0].indices);
        }
        var groups = new short[source.parts.length][];
        for (int i = 0; i < groups.length; i++) { groups[i] = source.parts[i].indices; }
        return new UnitMesh(attributes, source.vertices, UnitGeometry.pack(groups));
    }

    @Override
    public BoundingBox extendBoundingBox(BoundingBox box, int first, int count, Matrix4 transform) {
        return UnitBounds.extend(box, geometry, first, count, transform);
    }

    @Override
    public void dispose() { }

    /** CPU-only models keep their data for their entire lifetime. */
    static UnitGeometry geometry(NodePart part) {
        return ((UnitMesh) part.meshPart.mesh).geometry;
    }

    /** Picker and shatter caches need a snapshot only when the model lives in GL buffers. */
    static UnitGeometry read(Mesh mesh, Map<Mesh, UnitGeometry> copies) {
        return mesh instanceof UnitMesh unit ? unit.geometry : copies.computeIfAbsent(mesh, UnitMesh::copy);
    }

    private static UnitGeometry copy(Mesh mesh) {
        var vertices = new float[mesh.getNumVertices() * mesh.getVertexSize() / Float.BYTES];
        var indices = new short[mesh.getNumIndices()];
        mesh.getVertices(vertices);
        if (indices.length != 0) { mesh.getIndices(indices); }
        return geometry(mesh.getVertexAttributes(), vertices, indices);
    }

    private static UnitGeometry geometry(VertexAttributes attributes, float[] vertices, short[] indices) {
        return new UnitGeometry(vertices, indices, attributes.vertexSize / Float.BYTES,
              attributes.getOffset(Usage.Position), attributes.getOffset(Usage.Normal, -1),
              attributes.getOffset(Usage.TextureCoordinates, -1), attributes.getOffset(Usage.ColorUnpacked, -1));
    }

    private record Vertices(VertexAttributes attributes, FloatBuffer buffer) implements VertexData {
        @Override
        public int getNumVertices() { return buffer.capacity() * Float.BYTES / attributes.vertexSize; }

        @Override
        public int getNumMaxVertices() { return getNumVertices(); }

        @Override
        public VertexAttributes getAttributes() { return attributes; }

        @Override
        public FloatBuffer getBuffer() { return buffer; }

        @Override
        public FloatBuffer getBuffer(boolean forWriting) { return buffer; }

        @Override
        public void setVertices(float[] values, int offset, int count) { throw new UnsupportedOperationException(); }

        @Override
        public void updateVertices(int target, float[] values, int offset, int count) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void bind(ShaderProgram shader) { throw new UnsupportedOperationException(); }

        @Override
        public void bind(ShaderProgram shader, int[] locations) { throw new UnsupportedOperationException(); }

        @Override
        public void unbind(ShaderProgram shader) { }

        @Override
        public void unbind(ShaderProgram shader, int[] locations) { }

        @Override
        public void invalidate() { }

        @Override
        public void dispose() { }
    }

    private record Indices(ShortBuffer buffer) implements IndexData {
        @Override
        public int getNumIndices() { return buffer.capacity(); }

        @Override
        public int getNumMaxIndices() { return getNumIndices(); }

        @Override
        public ShortBuffer getBuffer() { return buffer; }

        @Override
        public ShortBuffer getBuffer(boolean forWriting) { return buffer; }

        @Override
        public void setIndices(short[] values, int offset, int count) { throw new UnsupportedOperationException(); }

        @Override
        public void setIndices(ShortBuffer indices) { throw new UnsupportedOperationException(); }

        @Override
        public void updateIndices(int target, short[] values, int offset, int count) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void bind() { throw new UnsupportedOperationException(); }

        @Override
        public void unbind() { }

        @Override
        public void invalidate() { }

        @Override
        public void dispose() { }
    }
}
