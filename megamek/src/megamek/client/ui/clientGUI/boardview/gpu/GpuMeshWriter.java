/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;

/** Only the GL mesh pages use unsigned 16-bit indices. */
record GpuMeshWriter(MeshPartBuilder mesh, MeshPartBuilder.VertexInfo liquid) implements BoardMeshWriter {
    GpuMeshWriter(MeshPartBuilder mesh) {
        this(mesh, null);
    }

    /** GL terrain pages pack the last four sheet or spray channels into a single colour. */
    static GpuMeshWriter liquid(MeshPartBuilder mesh) {
        return new GpuMeshWriter(mesh, new MeshPartBuilder.VertexInfo());
    }

    static short terrain(MeshPartBuilder mesh, TerrainVertex vertex) {
        return mesh.vertex(vertex.position, vertex.normal, vertex.color, vertex.uv);
    }

    static void triangle(MeshPartBuilder mesh, TerrainVertex a, TerrainVertex b, TerrainVertex c) {
        mesh.triangle(terrain(mesh, a), terrain(mesh, b), terrain(mesh, c));
    }

    @Override
    public int vertex(float... data) {
        if (liquid == null) { return Short.toUnsignedInt(mesh.vertex(data)); }
        liquid.setPos(data[0], data[1], data[2]).setNor(data[3], data[4], data[5])
              .setUV(data[6], data[7]).setCol(data[8], data[9], data[10], data[11]);
        return Short.toUnsignedInt(mesh.vertex(liquid));
    }

    @Override
    public void triangle(int a, int b, int c) {
        mesh.triangle((short) a, (short) b, (short) c);
    }
}
