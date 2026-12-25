/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** A named triangle set and its surface on one instance of a model node. */
final class ModelNodePart {
    final String meshPartId;
    final String materialId;

    ModelNodePart(String meshPartId, String materialId) {
        this.meshPartId = meshPartId;
        this.materialId = materialId;
    }
}
