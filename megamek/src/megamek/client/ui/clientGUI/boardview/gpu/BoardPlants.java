/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import org.megamek.render.FloatArray;

/**
 * One marsh hex's full reed lattice. Vulkan packs density tiers for camera selection. Ground paint thins
 * the lattice by decal opacity. The editor replants changed terrain, while {@link BoardPlanting} anchors
 * a game's surviving roots to the original ground.
 */
record BoardPlants(FloatArray reeds) {
    /** Null for a hex that grows no reeds. */
    static BoardPlants plant(BoardScene scene, BoardScene.Tile tile, BoardTacticalGeometry.Surface support,
          List<BoardDecals.Stamp> stamps) {
        // A Solaris elevator's steel platform covers its whole hex (BoardElevator).
        if (tile.ultraSublevel() || tile.backdrop().present() || BoardFeatures.shaft(tile)
              || BoardBiome.plantKind(scene, tile) != BoardScene.Biome.MARSH) { return null; }
        return new BoardPlants(GpuBiomeVegetation.plantReeds(scene, tile, support, 1,
              BoardDecals.Opacity.of(stamps)));
    }
}
