/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

/** A decoded asset in board coordinates. Nodes can instance indexed geometry without duplicating its buffers. */
class ModelData {
    String id;
    final List<ModelMesh> meshes = new ArrayList<>(1);
    final List<ModelNode> nodes = new ArrayList<>(1);
    final List<ModelMaterial> materials = new ArrayList<>(1);

    /** One untransformed piece, such as a rail, flag or clipped building slice. */
    void addPiece(String name, String material, float[] vertices, short[] indices) {
        meshes.add(new ModelMesh(name, vertices, new ModelMeshPart(name, indices)));
        var node = new ModelNode();
        node.id = name;
        node.parts = new ModelNodePart[] { new ModelNodePart(name, material) };
        nodes.add(node);
    }
}
