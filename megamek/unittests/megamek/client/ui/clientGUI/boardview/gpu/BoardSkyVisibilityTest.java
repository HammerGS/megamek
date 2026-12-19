/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;

class BoardSkyVisibilityTest {
    @Test
    void removingAHighRoofRevealsTheLowerRoofAndTheAlleyBelowItsEdge() throws Exception {
        var board = Board.createEmptyBoard(9, 9);
        var low = BoardScenes.CENTER;
        var high = low.translated(0);
        board.setHex(low, new Hex(0, "pavement:1;building:2:1;bldg_elev:2;bldg_cf:40", ""));
        board.setHex(high, new Hex(0, "pavement:1;building:2:8;bldg_elev:5;bldg_cf:40", ""));
        var scene = BoardScenes.scene(board);
        var roofs = new HashMap<Coords, BoardSkyVisibility.Roof>();
        var both = BoardSkyVisibility.field(scene, roofs);
        var a = roofs.get(low);
        var b = roofs.get(high);
        assertNotNull(a);
        assertNotNull(b);
        var lower = new float[both.heights().length];
        var upper = lower.clone();
        var floors = lower.clone();
        a.add(both.width(), lower, floors);
        b.add(both.width(), upper, new float[upper.length]);
        boolean overlap = false, fringe = false;
        for (int i = 0; i < lower.length; i++) {
            if (lower[i] > 0 && upper[i] > 0) {
                assertEquals(upper[i], both.heights()[i]);
                overlap = true;
            }
            if (lower[i] > 0 && floors[i] == 0) { fringe = true; }
        }
        assertTrue(overlap, "The two connected wings must both shade the shared edge");
        assertTrue(fringe, "A shaded alley is still at ground level");
        for (int levels : new int[] { 1, 0, 5 }) {
            board.getHex(high).setStandingFloors(levels);
            scene = BoardScenes.scene(board);
            roofs.remove(high);
            var replay = BoardSkyVisibility.field(scene, roofs);
            var fresh = BoardSkyVisibility.field(scene);
            assertSame(a, roofs.get(low));
            assertArrayEquals(fresh.heights(), replay.heights());
            assertArrayEquals(fresh.floors(), replay.floors());
            assertEquals(fresh.layers(), replay.layers());
        }
    }
}
