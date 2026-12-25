/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Triangle indices are unsigned shorts local to the parent mesh. */
final class ModelMeshPart {
    final String id;
    final short[] indices;

    ModelMeshPart(String id, short[] indices) {
        this.id = id;
        this.indices = indices;
    }
}
