/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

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
        var parts = visual.restPose().joint(MeepleVisual.ROOT).parts;
        int vertexCount = 0, indexCount = 0;
        for (var part : parts) {
            vertexCount += part.geometry().count();
            indexCount += part.count();
        }
        float[] vertices = new float[vertexCount * 16];
        int[] indices = new int[indexCount];
        int base = 0, next = 0;
        double radius2 = 0;
        for (var part : parts) {
            var mesh = part.geometry();
            var color = part.finish();
            for (int i = 0; i < mesh.count(); i++) {
                int at = (base + i) * 16;
                System.arraycopy(mesh.vertices(), i * mesh.stride(), vertices, at, mesh.stride());
                vertices[at + 8] = color.red();
                vertices[at + 9] = color.green();
                vertices[at + 10] = color.blue();
                vertices[at + 11] = color.alpha();
                double x = vertices[at], y = vertices[at + 1], z = vertices[at + 2];
                radius2 = Math.max(radius2, x * x + y * y + z * z);
            }
            for (int i = 0; i < part.count(); i++) {
                indices[next++] = base + mesh.index(part.first() + i);
            }
            base += mesh.count();
        }
        float radius = radius2 == 0 ? 0 : Math.nextUp((float) Math.sqrt(radius2));
        return new VulkanToken(visual, vertices, indices, radius);
    }
}
