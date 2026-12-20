/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/** Local rigid transform and the material assigned to each visible part. Absent transforms are identity. */
final class ModelNode {
    private static final ModelNodePart[] NO_PARTS = {};
    private static final ModelNode[] NO_CHILDREN = {};

    String id;
    Vector3 translation;
    Quaternion rotation;
    Vector3 scale;
    ModelNodePart[] parts = NO_PARTS;
    ModelNode[] children = NO_CHILDREN;
}
