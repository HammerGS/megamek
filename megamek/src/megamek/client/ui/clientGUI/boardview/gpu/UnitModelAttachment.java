/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;

/** Per-instance rigid attachment. The asset library, never this binding, owns the shared mesh resources. */
final class UnitModelAttachment {
    private final ModelInstance parent;
    private final Node node;
    private final ModelInstance child;
    private final Matrix4 local;

    UnitModelAttachment(ModelInstance parent, ModelInstance child, UnitModelDescriptor.Hardpoint hardpoint,
          Matrix4 fit) {
        this.parent = parent;
        this.node = parent.getNode(hardpoint.node());
        if (node == null) {
            throw new IllegalArgumentException("Missing attachment parent: " + hardpoint.node());
        }
        this.child = child;
        this.local = hardpoint.transform().mul(fit);
    }

    /** Parent pose must have been evaluated first; this operation allocates no per-frame transforms. */
    void update() {
        child.transform.set(parent.transform).mul(node.globalTransform).mul(local);
    }

    /** Whether any of the node's drawn parts is shown and unwrecked: the active detail level, not a lost location. */
    static boolean visible(Node node) {
        if (!node.parts.isEmpty()) {
            for (var part : node.parts) {
                if (part.enabled && !part.material.id.endsWith(UnitDamageDisplay.WRECKED_SUFFIX)) {
                    return true;
                }
            }
            return false;
        }
        for (Node child : node.getChildren()) {
            if (visible(child)) {
                return true;
            }
        }
        return false;
    }

    /** The caller owns output vectors. No position or facing is inferred from game rules here. */
    static void emitter(ModelInstance instance, UnitModelDescriptor.Emitter emitter, Vector3 position,
          Vector3 direction) {
        Node node = instance.getNode(emitter.node());
        if (node == null) {
            throw new IllegalArgumentException("Missing emitter node: " + emitter.node());
        }
        emitter(instance, node, emitter, position, direction);
    }

    /** Formation members may share node IDs; resolve within the member before evaluating its world transform. */
    static void emitter(ModelInstance instance, Node node, UnitModelDescriptor.Emitter emitter, Vector3 position,
          Vector3 direction) {
        emitter.world(instance.transform, node.globalTransform, position, direction);
    }
}
