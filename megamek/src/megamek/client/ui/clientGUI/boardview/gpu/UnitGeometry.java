/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/**
 * A rigid part's shared triangle data for picking, cutting and upload. Attribute offsets and the stride count floats.
 * A missing optional attribute has offset -1. Indices are unsigned shorts, or empty for unindexed cut faces.
 */
record UnitGeometry(float[] vertices, short[] indices, int stride, int position, int normal, int uv, int color) {
    int count() { return vertices.length / stride; }

    int index(int element) { return indices.length == 0 ? element : Short.toUnsignedInt(indices[element]); }

    int offset(int element) { return index(element) * stride; }
}
