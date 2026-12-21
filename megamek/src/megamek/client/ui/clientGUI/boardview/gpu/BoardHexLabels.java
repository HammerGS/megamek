/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import megamek.client.ui.clientGUI.boardview.BoardHexText;

/** Shared selection, placement and visibility rules for the 3D board's hex labels. */
final class BoardHexLabels {
    /** At 40 pixels per hex even the smallest fitted line is readable. At 20 pixels ordinary labels disappear. */
    private static final float MIN_TEXT_PIXELS = 4.3f;

    private BoardHexLabels() { }

    static boolean readable(float size, float pixelsPerUnit) {
        return size * pixelsPerUnit >= MIN_TEXT_PIXELS;
    }

    static List<BoardHexText> labels(BoardScene.Tile tile, boolean tactical, boolean types, boolean covered) {
        var text = tile.text();
        if (tactical) {
            // Hex Types already shows the water depth in the type block.
            int depth = !types && tile.liquid().present() && !tile.frozen() ? Math.max(0, tile.waterDepth()) : 0;
            var cover = tile.cover();
            int cf = cover.structure() > 0 && cover.structure() != BoardScene.Cover.INDUSTRIAL ? cover.cf() : 0;
            if (depth > 0 || cf > 0) {
                return BoardHexText.tactical(text, depth, cf, cover.height(), covered);
            }
        }
        // The tile owns immutable text. Only multiple lines can need reordering around a roof label.
        return text.size() < 2 ? text : BoardHexText.settled(text, text);
    }

    static float roofFit(float roofWidth, float width) {
        return Math.min(1, Math.max(8, roofWidth - 4 * BoardGeometry.hexScale()) / width);
    }

    static float baseline(BoardHexText label, float centerY) {
        return centerY + BoardGeometry.height() / 2 - label.baseline() * BoardGeometry.hexScale();
    }

    /** Keep coloured ink (0), adapt neutral ink to the ground (1), or force white on space and wireframes (2). */
    static int contrast(BoardScene.Tile tile, int argb, boolean wireframe) {
        if (tile.backdrop() == BoardBackdrop.SPACE) { return 2; }
        int green = argb >>> 8 & 255;
        if ((argb >>> 16 & 255) != green || (argb & 255) != green) { return 0; }
        return wireframe ? 2 : 1;
    }

    static float headroom(BoardScene.Tile tile, BoardHexText label) {
        if (label.elevation() > 0 || tile.liquid().present()) { return 0; }
        float scale = BoardGeometry.hexScale();
        return (float) Math.ceil(BoardRelief.decoration(tile) / scale) * scale;
    }
}
