/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;

/** Reusable CPU staging for one indexed terrain mesh. The stride counts floats, including any packed attributes. */
final class VulkanMeshWriter implements BoardMeshWriter {
    final FloatArray vertices = new FloatArray();
    final IntArray indices = new IntArray();
    private int stride;

    VulkanMeshWriter(int stride) {
        this.stride = stride;
    }

    int stride() { return stride; }
    int size() { return vertices.size / stride; }

    void clear() {
        vertices.clear();
        indices.clear();
    }

    void reset(int stride) {
        clear();
        this.stride = stride;
    }

    @Override
    public int vertex(float... attributes) {
        int index = size();
        vertices.addAll(attributes, 0, stride);
        return index;
    }

    @Override
    public void triangle(int a, int b, int c) {
        indices.add(a, b, c);
    }
}
