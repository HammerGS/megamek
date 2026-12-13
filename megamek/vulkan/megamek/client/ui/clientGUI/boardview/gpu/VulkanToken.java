/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;

/** The caller retains the placement and picking model, and releases the packed arrays after upload. */
record VulkanToken(GpuUnitModel visual, float[] vertices, int[] indices, float radius) {
    static VulkanToken create(BoardScene.Pixels pixels) {
        var visual = GpuUnitModel.meeple(pixels, null);
        try {
            return pack(visual);
        } catch (RuntimeException | Error failure) {
            visual.dispose();
            throw failure;
        }
    }

    private static VulkanToken pack(GpuUnitModel visual) {
        var parts = visual.instance.getNode(MeepleVisual.ROOT).parts;
        int vertexCount = 0, indexCount = 0;
        for (var part : parts) {
            vertexCount += part.meshPart.mesh.getNumVertices();
            indexCount += part.meshPart.size;
        }
        float[] vertices = new float[vertexCount * 16];
        int[] indices = new int[indexCount];
        int base = 0, next = 0;
        double radius2 = 0;
        for (var part : parts) {
            var mesh = part.meshPart.mesh;
            var source = mesh.getVerticesBuffer(false);
            var order = mesh.getIndicesBuffer(false);
            var diffuse = part.material.get(ColorAttribute.class, ColorAttribute.Diffuse);
            var color = diffuse == null ? Color.WHITE : diffuse.color;
            for (int i = 0; i < mesh.getNumVertices(); i++) {
                int at = (base + i) * 16;
                // MeepleVisual's MeshBuilder layout is position, normal and UV.
                source.get(i * 8, vertices, at, 8);
                vertices[at + 8] = color.r;
                vertices[at + 9] = color.g;
                vertices[at + 10] = color.b;
                vertices[at + 11] = color.a;
                double x = vertices[at], y = vertices[at + 1], z = vertices[at + 2];
                radius2 = Math.max(radius2, x * x + y * y + z * z);
            }
            for (int i = 0; i < part.meshPart.size; i++) {
                indices[next++] = base + Short.toUnsignedInt(order.get(part.meshPart.offset + i));
            }
            base += mesh.getNumVertices();
        }
        float radius = radius2 == 0 ? 0 : Math.nextUp((float) Math.sqrt(radius2));
        return new VulkanToken(visual, vertices, indices, radius);
    }
}
