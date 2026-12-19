/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardHexGrid.*;

import java.util.List;

import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanCellDrape;
import org.megamek.render.vulkan.VulkanTarget;

/** One instanced hexagon, with four packed words per tile in the scene's column order. */
final class VulkanHexGrid {
    private final VulkanCellDrape grid;
    private final float[] constants = new float[VulkanCellDrape.CONSTANTS];
    private List<BoardScene.Tile> tiles;
    private GpuBattleStatus.Arc arc = GpuBattleStatus.Arc.NONE;
    private int[] cells;
    private int rows, lowest, top;

    VulkanHexGrid(VulkanCellDrape grid) {
        this.grid = grid;
        var shape = new float[TRIANGLES.length * VulkanCellDrape.VERTEX_FLOATS];
        int at = 0;
        for (int i : TRIANGLES) {
            shape[at++] = CORNERS[3 * i];
            shape[at++] = CORNERS[3 * i + 1];
            shape[at++] = 0;
            shape[at++] = CORNERS[3 * i] * BoardGeometry.TILE_WIDTH;
            shape[at++] = CORNERS[3 * i + 1] * BoardGeometry.TILE_HEIGHT;
        }
        grid.geometry(shape, shape.length);
    }

    void update(BoardScene scene, GpuBattleStatus.Arc next, boolean shading) {
        constants[25] = shading ? LEVEL_SHADE : 0;
        if (tiles != scene.tiles()) {
            tiles = scene.tiles();
            rows = scene.height();
            cells = new int[tiles.size() * 4];
            lowest = Integer.MAX_VALUE;
            top = 0;
            int at = 0;
            for (var tile : tiles) {
                cells[at++] = edges(scene, tile);
                cells[at++] = area(scene, tile);
                cells[at++] = tile.elevation() << 8 | marks(tile) | (tile.backdrop() == BoardBackdrop.SPACE ? 16 : 0);
                at++;
                top = Math.max(top, tile.elevation() + tile.cover().height() + PLANE_HEADROOM);
                lowest = Math.min(lowest, tile.elevation());
            }
        } else if (arc.equals(next)) { return; }
        else {
            for (var coords : arc.sides().keySet()) {
                if (scene.tile(coords) != null) { cells[index(coords)] = 0; }
            }
        }
        for (var coords : next.sides().keySet()) {
            if (scene.tile(coords) == null) { continue; }
            var side = overlay(scene, next, coords);
            cells[index(coords)] = (int) side[0] | (int) side[1] << 8 | (int) side[2] << 16 | (int) side[3] << 24;
        }
        arc = next;
        grid.cells(cells);
    }

    private int index(Coords coords) { return (coords.getX() * rows + coords.getY()) * 4 + 3; }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera) {
        System.arraycopy(camera.camera, 0, constants, 0, 16);
        constants[16] = BoardGeometry.width();
        constants[17] = BoardGeometry.height();
        constants[18] = BoardGeometry.level();
        constants[19] = Math.min(1, BoardGeometry.gridShade());
        constants[20] = top * BoardGeometry.level();
        constants[21] = BoardGeometry.hexScale();
        constants[22] = Float.intBitsToFloat(rows);
        constants[24] = lowest;
        constants[26] = LEVEL_SHADE_MAX;
        return grid.draw(cmd, target, constants, tiles == null ? 0 : tiles.size());
    }
}
