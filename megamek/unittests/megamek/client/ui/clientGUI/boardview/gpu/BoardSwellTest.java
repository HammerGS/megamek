/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import megamek.common.board.Coords;
import megamek.common.units.EntityMovementType;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class BoardSwellTest {
    private static final Coords AT = new Coords(0, 0);

    private static BoardScene.Tile water(int depth, boolean frozen) {
        return BoardScenes.newTile(AT, 0, depth, frozen, 0, BoardScene.Surface.SAND, List.of(), List.of());
    }

    @Test
    void onlyFloatingPosesFollowTheSurface() {
        var tile = water(1, false);
        var position = BoardGeometry.center(AT, 0);
        assertTrue(BoardSwell.afloat(tile, position));
        assertFalse(BoardSwell.afloat(water(1, true), position));
        assertFalse(BoardSwell.afloat(water(0, false), position));
        position.z = BoardGeometry.groundZ(tile);
        assertFalse(BoardSwell.afloat(tile, position));
        position.z = BoardGeometry.waterZ(tile) + BoardRelief.metres(3);
        assertFalse(BoardSwell.afloat(tile, position));
        var waypoint = new BoardScene.Waypoint(AT, 0, 0);
        var hull = new BoardScene.Unit(1, 0, "", waypoint, null, false, null, 1, false);
        var airborne = new BoardScene.Unit(2, 0, "", waypoint, null, false, null, 1, true);
        var contact = new BoardScene.Unit(3, 0, "", waypoint, null, true, null, 1, false);
        var jump = new UnitMotion.Sample(true, EntityMovementType.MOVE_JUMP, .1f, 1, 0, 1, 0, 0, null);
        assertTrue(BoardSwell.canFloat(hull, UnitMotion.Sample.STILL));
        assertFalse(BoardSwell.canFloat(hull, jump));
        assertFalse(BoardSwell.canFloat(airborne, UnitMotion.Sample.STILL));
        assertFalse(BoardSwell.canFloat(contact, UnitMotion.Sample.STILL));
    }

    @Test
    void longReplayAndDistantBoardDoNotAmplifyGusts() {
        var sea = new BoardSwell();
        var mean = new Vector3(0, 1, .8f);
        var air = new Vector3();
        float gravity = BoardAtmosphere.STANDARD_GRAVITY;
        var pos = BoardGeometry.center(new Coords(120, 150), 0);
        float time = 3419;
        BoardWind.sample(mean, time, air);
        assertTrue(sea.update(mean, air, gravity, time));
        float start = sea.offset(pos);
        assertFalse(sea.update(mean, air, gravity, time));
        assertEquals(start, sea.offset(pos));
        float next = time + 1f / 60;
        sea.update(mean, BoardWind.sample(mean, next, air), gravity, next);
        assertEquals(start, sea.offset(pos), BoardRelief.metres(.05f));
        assertTrue(sea.update(mean, air, 0, next));
        assertEquals(0, sea.offset(pos));
        assertFalse(sea.update(mean, air, 0, next + 1));
        assertTrue(sea.update(mean, BoardWind.sample(mean, time, air), gravity, time));
        assertEquals(start, sea.offset(pos));
    }
}
