/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import megamek.client.ui.Messages;
import megamek.common.Hex;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.game.Game;
import megamek.common.units.AeroSpaceFighter;
import megamek.common.units.BipedMek;
import megamek.common.units.ConvInfantry;
import megamek.common.units.Entity;
import megamek.common.units.Tank;
import megamek.common.units.VTOL;
import org.junit.jupiter.api.Test;

/** The reason the move plan gives for a hex a unit can't end in because of the units already there. */
class GpuStackingTest {
    private static final Coords HEX = new Coords(1, 1);
    private static final Coords AWAY = new Coords(3, 3);

    private final Game game;
    private final Player own = new Player(0, "Blue");

    GpuStackingTest() {
        Board board = new Board(4, 4);
        for (int x = 0; x < 4; x++) {
            for (int y = 0; y < 4; y++) {
                board.setHex(x, y, new Hex());
            }
        }
        game = new Game(board);
        game.addPlayer(0, own);
    }

    @Test
    void aMekCantJoinTwoFriendlyUnitsButATankCanJoinAMek() {
        place(new Tank(), HEX, 0);
        place(new ConvInfantry(), HEX, 0);
        Entity atlas = place(new BipedMek(), AWAY, 0);
        assertEquals(Messages.getString("GpuBoard.hud.move.stack.friendly"), why(atlas, 0),
              "A carrier and the infantry beside it already make two friendly units");

        Entity mek = place(new BipedMek(), new Coords(2, 2), 0);
        Entity maxim = place(new Tank(), AWAY, 0);
        assertNull(GpuStacking.why(maxim, null, 0, mek.getPosition(), 0, 0), "A Mek and a vehicle share a hex");
        Entity other = place(new BipedMek(), new Coords(0, 0), 0);
        assertEquals(Messages.getString("GpuBoard.hud.move.stack.mek"),
              GpuStacking.why(other, null, 0, mek.getPosition(), 0, 0));
    }

    @Test
    void aVtolFliesOverAFullHexButCantLandInIt() {
        place(new Tank(), HEX, 0);
        place(new ConvInfantry(), HEX, 0);
        Entity vtol = place(new VTOL(), AWAY, 4);
        assertNull(why(vtol, 4), "Above the units in the hex, it doesn't share their levels");
        assertEquals(Messages.getString("GpuBoard.hud.move.stack.friendly"), why(vtol, 0));
    }

    @Test
    void aFlyingFighterHasNoStackingLimit() {
        place(new Tank(), HEX, 0);
        place(new ConvInfantry(), HEX, 0);
        AeroSpaceFighter fighter = new AeroSpaceFighter();
        place(fighter, AWAY, 0);
        fighter.setAltitude(3);
        assertNull(why(fighter, 0));
    }

    private String why(Entity unit, int elevation) {
        return GpuStacking.why(unit, null, elevation, HEX, 0, 0);
    }

    private Entity place(Entity unit, Coords at, int elevation) {
        unit.setOwner(own);
        unit.setGame(game);
        game.addEntity(unit);
        unit.setBoardId(0);
        unit.setPosition(at);
        unit.setElevation(elevation);
        unit.setDeployed(true);
        return unit;
    }
}
