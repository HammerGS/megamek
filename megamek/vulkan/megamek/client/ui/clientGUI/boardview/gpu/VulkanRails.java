/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.utils.NumberUtils;

/** Adapt the shared rail and maglev builder to the board model's linear colour and UV layout. */
final class VulkanRails {
    private static final int STRIDE = 7; // Position, normal and packed ABGR.
    private static final float[] LINEAR = new float[256];

    static {
        for (int i = 0; i < LINEAR.length; i++) { LINEAR[i] = GpuColor.linear(i / 255f); }
    }

    private VulkanRails() { }

    static RigidGlb.Data model(BoardRail.Layout layout) {
        if (layout.paths().isEmpty()) { return null; }
        var source = BoardRail.model(layout);
        var mesh = source.meshes.first();
        if (mesh.parts[0].indices.length == 0) { return null; }

        // BoardRail already uses the same local Z-up frame as the guideway's picking triangles.
        // Keep the indices and winding. These untextured surfaces leave both UV components zero.
        float[] packed = mesh.vertices;
        mesh.vertices = new float[packed.length / STRIDE * RigidGlb.STRIDE];
        mesh.attributes = new VertexAttribute[] { VertexAttribute.Position(), VertexAttribute.Normal(),
              VertexAttribute.ColorUnpacked(), VertexAttribute.TexCoords(0) };
        for (int src = 0, dst = 0; src < packed.length; src += STRIDE, dst += RigidGlb.STRIDE) {
            System.arraycopy(packed, src, mesh.vertices, dst, 6);
            int abgr = NumberUtils.floatToIntColor(packed[src + 6]);
            mesh.vertices[dst + 6] = LINEAR[abgr & 255];
            mesh.vertices[dst + 7] = LINEAR[abgr >>> 8 & 255];
            mesh.vertices[dst + 8] = LINEAR[abgr >>> 16 & 255];
            mesh.vertices[dst + 9] = (abgr >>> 24) / 255f;
        }

        var result = new RigidGlb.Data();
        result.id = source.id;
        result.meshes.add(mesh);
        result.nodes.addAll(source.nodes);
        result.materials.addAll(source.materials);
        result.surfaces.put(source.materials.first().id, new RigidGlb.Surface(.85f, 0, null));
        return result;
    }
}
