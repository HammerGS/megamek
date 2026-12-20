/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Shared rigid vertex buffer in {@link RigidGlb#STRIDE} floats per vertex with named triangle ranges. */
final class ModelMesh {
    final String id;
    final float[] vertices;
    final ModelMeshPart[] parts;

    ModelMesh(String id, float[] vertices, ModelMeshPart... parts) {
        this.id = id;
        this.vertices = vertices;
        this.parts = parts;
    }
}
