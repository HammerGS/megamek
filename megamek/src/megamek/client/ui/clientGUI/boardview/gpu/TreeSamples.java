/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Coverage samples shared by the planting footprint and the camera-facing views of a tree. */
final class TreeSamples {
    private TreeSamples() { }

    @FunctionalInterface
    interface Visitor {
        void hit(int sample, float u, float v, float w);
    }

    /** Barycentrics at sample centres in a square projection. Foliage cards are visible from both sides. */
    static void triangle(int side, float x, float y, float bx, float by, float cx, float cy, Visitor visitor) {
        int left = Math.max(0, (int) Math.ceil(Math.min(x, Math.min(bx, cx)) - .5f));
        int right = Math.min(side - 1, (int) Math.floor(Math.max(x, Math.max(bx, cx)) - .5f));
        int top = Math.max(0, (int) Math.ceil(Math.min(y, Math.min(by, cy)) - .5f));
        int bottom = Math.min(side - 1, (int) Math.floor(Math.max(y, Math.max(by, cy)) - .5f));
        bx -= x;
        by -= y;
        cx -= x;
        cy -= y;
        float area = bx * cy - by * cx;
        if (Math.abs(area) < 1e-7f) { return; }
        for (int j = top; j <= bottom; j++) {
            for (int i = left; i <= right; i++) {
                float dx = i + .5f - x, dy = j + .5f - y;
                float v = (dx * cy - dy * cx) / area, w = (dy * bx - dx * by) / area;
                float u = 1 - v - w;
                if (u >= 0 && v >= 0 && w >= 0) { visitor.hit(j * side + i, u, v, w); }
            }
        }
    }

    static int coordinate(float value, int size) {
        return Math.floorMod((int) Math.floor(value * size), size);
    }
}
