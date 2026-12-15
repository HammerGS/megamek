/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.bot.princess;

import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.game.Game;
import megamek.common.units.Entity;
import megamek.utils.ClearBoard;
import megamek.utils.EntityLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

abstract class PrincessGameFixture {
    final Princess princess = new Princess("North", "localhost", 0) {
        @Override
        public void sendDishonoredData() {
            // Local game, no server connection.
        }
    };
    final Game game = princess.getGame();

    @BeforeEach
    void setupGame() {
        game.setBoard(ClearBoard.of(16, 16));
        game.addPlayer(1, new Player(1, "North"));
        game.addPlayer(2, new Player(2, "South"));
        game.getPlayer(1).setTeam(1);
        game.getPlayer(2).setTeam(2);
        princess.setLocalPlayerNumber(1);
        game.setCurrentRound(1);
    }

    @AfterEach
    void tearDown() {
        princess.die();
    }

    Entity deploy(String file, int id, Coords position, int facing) {
        Entity unit = EntityLoader.loadFromFile(file);
        unit.setId(id);
        unit.setGame(game);
        unit.setOwner(game.getPlayer(id == 1 ? 1 : 2));
        unit.setPosition(position);
        unit.setFacing(facing);
        unit.setSecondaryFacing(facing, false);
        unit.setDeployed(true);
        unit.setDone(id != 1);
        game.addEntity(unit);
        return unit;
    }
}
