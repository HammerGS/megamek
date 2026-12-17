/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.common.moves;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import megamek.common.GameBoardTestCase;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.MoveStepType;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.BipedMek;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityMovementType;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;

class RoofRubbleTest extends GameBoardTestCase {
    private static final Coords FROM = new Coords(0, 0), TO = new Coords(0, 1);

    private Hex damagedBuilding() {
        var destination = new Hex(0, "building:3:0;bldg_cf:80;bldg_elev:5;pavement:1", "");
        destination.setStandingFloors(2);
        var board = new Board();
        board.newData(1, 2, new Hex[] { new Hex(2, "pavement:1", ""), destination }, null);
        getGame().setBoard(board);
        return destination;
    }

    @Test
    void enteringTheRuinOnFootPaysForRubbleDespitePavementBelow() {
        var destination = damagedBuilding();
        var mek = new BipedMek();
        var path = getMovePathFor(mek, 0, EntityMovementMode.BIPED, MoveStepType.CLIMB_MODE_ON, MoveStepType.FORWARDS);
        var step = path.getLastStep();
        assertEquals(2, step.getElevation());
        assertEquals(2, step.getMp(), "Level step and ordinary rubble");
        assertNotEquals(TargetRoll.CHECK_FALSE, mek.checkRubbleMove(step, EntityMovementType.MOVE_WALK,
              destination, FROM, TO, true, true).getValue());
        assertEquals(TargetRoll.CHECK_FALSE, mek.checkRubbleMove(step, EntityMovementType.MOVE_JUMP,
              destination, FROM, TO, false, false).getValue());
        assertNotEquals(TargetRoll.CHECK_FALSE, mek.checkRubbleMove(step, EntityMovementType.MOVE_JUMP,
              destination, FROM, TO, true, false).getValue());
        var elsewhere = mock(MoveStep.class);
        for (int elevation : new int[] { 0, 1, 3 }) {
            when(elsewhere.getElevation()).thenReturn(elevation);
            assertNull(destination.roofRubble(elevation));
            assertEquals(TargetRoll.CHECK_FALSE, mek.checkRubbleMove(elsewhere, EntityMovementType.MOVE_WALK,
                  destination, FROM, TO, true, false).getValue());
        }
    }

    @Test
    void aClassicRubbleMarkerCannotTurnAnOrdinaryRoofIntoUltraRubble() {
        var board = new Board();
        board.load("""
              size 1 2
              hex 0101 2 "pavement:1" ""
              hex 0102 0 "building:3:0;bldg_cf:80;bldg_elev:2;pavement:1;rubble:6" ""
              end
              """, null);
        getGame().setBoard(board);
        var mek = new BipedMek();
        var path = getMovePathFor(mek, 0, EntityMovementMode.BIPED, MoveStepType.CLIMB_MODE_ON, MoveStepType.FORWARDS);
        var step = path.getLastStep();
        assertEquals(2, step.getElevation());
        assertEquals(2, step.getMp(), "Level step and ordinary rubble");
        assertEquals(3, board.getHex(TO).roofRubble(2).getLevel());
        assertFalse(board.getHex(TO).containsTerrain(Terrains.RUBBLE));
        assertNull(board.getHex(TO).roofRubble(0));
    }

    @Test
    void finalCollapseLeavesOrdinaryRubbleAndNoRoof() {
        var destination = damagedBuilding();
        var board = getGame().getBoard();
        assertNotNull(board.getBuildingAt(TO));
        assertFalse(destination.containsTerrain(Terrains.RUBBLE));
        assertEquals(3, destination.roofRubble(2).getLevel());
        board.collapseBuilding(TO);
        assertNull(board.getBuildingAt(TO));
        assertFalse(destination.hasRoofRubble());
        assertNull(destination.roofRubble(2));
        assertEquals(3, destination.terrainLevel(Terrains.RUBBLE));
        assertEquals(5, destination.getRuin(Terrains.BLDG_ELEV).getLevel());
    }
}
