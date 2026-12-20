/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.FloatArray;
import org.megamek.render.IntArray;
import org.megamek.render.vulkan.VulkanMaterials;

/** The unposed contour is independent of its page. UV padding, tint and layer are assigned at upload. */
record VulkanToken(GpuUnitModel visual, int vertexCount, int indexCount) {
    static VulkanToken create(BoardScene.Pixels pixels) {
        var visual = GpuUnitModel.meeple(pixels);
        int vertices = 0, indices = 0;
        for (var part : visual.restPose().joint(MeepleVisual.ROOT).parts) {
            vertices += part.geometry().count();
            indices += part.count();
        }
        return new VulkanToken(visual, vertices, indices);
    }

    /** Write directly into the page and return the conservative culling radius. Indices are token-relative. */
    float append(FloatArray vertices, IntArray indices, BoardScene.Pixels image, VulkanMaterials.Images icons,
          int layer, boolean contact) {
        var local = visual.restPose().local();
        float sx = 2 / Math.max(.001f, local.getWidth());
        float sy = 2 / Math.max(.001f, local.getHeight());
        float u = (float) image.width() / icons.width(), v = (float) image.height() / icons.height();
        // Both faces and the rim of a spinning contact carry the same solid marker color.
        var tint = contact ? GpuColor.linear(GpuMarkers.color(GpuMarkers.SENSOR_RGB)) : null;
        int offset = vertices.size;
        float[] data = vertices.setSize(offset + vertexCount * 16);
        int base = 0;
        double radius2 = 0;
        for (var part : visual.restPose().joint(MeepleVisual.ROOT).parts) {
            var mesh = part.geometry();
            var color = part.finish();
            for (int i = 0; i < mesh.count(); i++) {
                int at = offset + (base + i) * 16;
                System.arraycopy(mesh.vertices(), i * mesh.stride(), data, at, mesh.stride());
                data[at + 6] *= u;
                data[at + 7] *= v;
                data[at + 8] = tint == null ? color.red() : tint.r;
                data[at + 9] = tint == null ? color.green() : tint.g;
                data[at + 10] = tint == null ? color.blue() : tint.b;
                data[at + 11] = color.alpha();
                data[at + 12] = (data[at] - local.getCenterX()) * sx;
                data[at + 13] = (data[at + 1] - local.getCenterY()) * sy;
                data[at + 14] = data[at + 2] / MeepleVisual.HEIGHT;
                data[at + 15] = layer;
                double x = data[at], y = data[at + 1], z = data[at + 2];
                radius2 = Math.max(radius2, x * x + y * y + z * z);
            }
            for (int i = 0; i < part.count(); i++) {
                indices.add(base + mesh.index(part.first() + i));
            }
            base += mesh.count();
        }
        return radius2 == 0 ? 0 : Math.nextUp((float) Math.sqrt(radius2));
    }
}
