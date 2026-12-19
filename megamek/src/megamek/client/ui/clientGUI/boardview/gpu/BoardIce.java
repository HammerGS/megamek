/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Optical material modes for land and roads. The board snapshot already hides undetected black ice. */
final class BoardIce {
    private BoardIce() { }

    static int coat(BoardScene scene, BoardScene.Tile tile, boolean paved) {
        return tile.frozen() ? 1 : tile.blackIce() && paved ? 2 : fringe(scene, tile, paved);
    }

    /**
     * A dry tile beside ice at its level draws its side of their jagged shared border: 4 beside frozen land, 5 also
     * beside detected black ice, which only paved ground carries. The ice shader finds the border itself.
     */
    private static int fringe(BoardScene scene, BoardScene.Tile tile, boolean paved) {
        if (scene == null || tile.frozen() || tile.blackIce() || tile.liquid().present()) { return 0; }
        for (int direction = 0; direction < 6; direction++) {
            var other = scene.neighbor(tile, direction);
            if (other == null || other.liquid().present() || other.elevation() != tile.elevation()) { continue; }
            if (other.frozen() || paved && other.blackIce()) { return paved ? 5 : 4; }
        }
        return 0;
    }
}
