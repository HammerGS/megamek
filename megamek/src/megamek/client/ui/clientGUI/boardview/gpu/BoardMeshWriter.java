/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Indexed triangles in the shape's vertex layout. Each vertex is copied before the caller reuses its data. */
interface BoardMeshWriter {
    /** Append a vertex and return its zero-based index in the current mesh. */
    int vertex(float... attributes);

    void triangle(int a, int b, int c);

    default void quad(int a, int b, int c, int d) {
        triangle(a, b, c);
        triangle(c, d, a);
    }
}
