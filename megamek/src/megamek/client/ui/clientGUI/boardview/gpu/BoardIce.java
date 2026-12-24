/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Optical material modes for land and roads. The board snapshot already hides undetected black ice. */
final class BoardIce {
    private BoardIce() { }

    static int coat(BoardScene scene, BoardScene.Tile tile, boolean paved) {
        return tile.frozen() ? 1 : tile.blackIce() && paved ? 2 : fringe(scene, tile, paved);
    }

    /**
     * Dry land draws its side of the broken edge (4), including the foot of a slope owned by the higher tile.
     * Pavement also carries detected black ice (5). The shader finds the border from the ground under each point.
     */
    private static int fringe(BoardScene scene, BoardScene.Tile tile, boolean paved) {
        if (scene == null || tile.frozen() || tile.blackIce() || tile.liquid().present()) { return 0; }
        for (int direction = 0; direction < 6; direction++) {
            var other = scene.neighbor(tile, direction);
            if (other == null || other.liquid().present()) { continue; }
            boolean level = other.elevation() == tile.elevation();
            if (level && paved && other.blackIce()) { return 5; }
            if (!other.frozen()) { continue; }
            if (level || (other.elevation() < tile.elevation() && BoardGeometry.tuning().stepsBetweenTops())) {
                return paved ? 5 : 4;
            }
        }
        return 0;
    }
}
