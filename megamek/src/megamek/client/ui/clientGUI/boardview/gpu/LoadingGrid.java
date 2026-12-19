/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** The terrain section grid, in logical units from its centre with positive Y up. Turn tall maps clockwise. */
record LoadingGrid(int rows, boolean turned, float across, float down, float radius) {
    static final float HALF_HEIGHT = .8660254f;
    static final int WAITING = 0xFF34464D, EMPTY = 0xFF111E23;
    static final int INK = 0xFF102923, TEXT = 0xFFE6E9E9;

    static LoadingGrid fit(TerrainLoadProgress.Sections sections, float width, float height) {
        int columns = sections.columns(), rows = sections.rows();
        float across = 2 + 1.5f * (columns - 1);
        float down = 2 * HALF_HEIGHT * (rows + (columns > 1 ? .5f : 0));
        boolean turned = rows > columns;
        float radius = Math.min(30, Math.min(width / (turned ? down : across), height / (turned ? across : down)));
        return new LoadingGrid(rows, turned, across, down, radius);
    }

    float inset() { return Math.min(2, radius * .12f); }
    boolean numbered() { return radius >= 14; }

    float x(int index) { return turned ? -vertical(index) : horizontal(index); }
    float y(int index) { return turned ? -horizontal(index) : vertical(index); }

    private float horizontal(int index) {
        return (1 + index / rows * 1.5f - across / 2) * radius;
    }

    private float vertical(int index) {
        return (down / 2 - (1 + 2 * (index % rows) + index / rows % 2) * HALF_HEIGHT) * radius;
    }

    static float brightness(float pulse) { return .30f + .12f * (1 + (float) Math.sin(pulse)); }
}
