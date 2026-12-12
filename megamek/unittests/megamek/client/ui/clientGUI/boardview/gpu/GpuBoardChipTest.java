/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.badlogic.gdx.scenes.scene2d.Actor;
import org.junit.jupiter.api.Test;

/** The board chip's column, shared by deployment's and movement's chips: the chip on the unit, inside the window. */
class GpuBoardChipTest {
    private static Actor actor(float width, float height) {
        Actor actor = new Actor();
        actor.setSize(width, height);
        return actor;
    }

    @Test
    void theChipStandsCentredOnTheUnit() {
        Actor chip = actor(140, 40);
        GpuBoardChip.stack(actor(800, 600), 400, 200, chip, null);
        assertEquals(200, chip.getY());
        assertEquals(330, chip.getX());
    }

    @Test
    void underTheWindowsCornerTheChipStaysInside() {
        Actor chip = actor(140, 40);
        GpuBoardChip.stack(actor(800, 600), 790, 590, chip, null);
        assertEquals(600 - GpuBoardChip.MARGIN - 40, chip.getY());
        assertEquals(800 - GpuBoardChip.MARGIN - 140, chip.getX());
    }
}
