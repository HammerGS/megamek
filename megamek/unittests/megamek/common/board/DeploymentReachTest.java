/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package megamek.common.board;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import megamek.common.Hex;
import megamek.common.Player;
import megamek.common.enums.GamePhase;
import megamek.common.equipment.EquipmentType;
import megamek.common.game.Game;
import megamek.common.rules.RulesManager;
import megamek.common.rules.totalwarfare.TWRulesManager;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.Tank;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Covers telling a walk-on unit whose edge has no hex it may stand in, such as a submarine on a dry edge. */
class DeploymentReachTest {

    private static final int SIZE = 10;

    private RulesManager originalRulesManager;
    private Game game;
    private Board board;
    private Tank submarine;

    @BeforeEach
    void setUp() {
        EquipmentType.initializeTypes();
        originalRulesManager = Game.rulesManager;
        Game.rulesManager = new TWRulesManager();
        Game.rulesManager.getRulesGame().setWalkOnDeployment(true);

        Hex[] hexes = new Hex[SIZE * SIZE];
        for (int index = 0; index < hexes.length; index++) {
            hexes[index] = new Hex();
        }
        board = new Board(SIZE, SIZE, hexes);
        board.setBoardType(BoardType.GROUND);
        Player owner = new Player(0, "Owner");
        owner.setStartingPos(Board.START_N);
        game = new Game();
        game.setBoard(board);
        game.addPlayer(0, owner);
        game.setPhase(GamePhase.MOVEMENT);
        game.setCurrentRound(1);

        submarine = new Tank();
        submarine.setId(1);
        submarine.setOwner(owner);
        submarine.setWeight(50);
        submarine.setMovementMode(EntityMovementMode.SUBMARINE);
        submarine.setStartingPos(Board.START_N);
        submarine.setDeployRound(0);
        game.addEntity(submarine);
    }

    @AfterEach
    void tearDown() {
        Game.rulesManager = originalRulesManager;
    }

    @Test
    void aSubmarineCannotEnterFromADryEdge() {
        // Water away from the edge does not help: a walk-on unit enters on the edge row
        board.setHex(new Coords(4, 5), new Hex(0, "water:2", ""));

        assertFalse(DeploymentReach.hasLegalHex(game, submarine));
    }

    @Test
    void oneWaterHexOnTheEdgeLetsTheSubmarineEnter() {
        board.setHex(new Coords(4, 0), new Hex(0, "water:2", ""));

        assertTrue(DeploymentReach.hasLegalHex(game, submarine));
        assertTrue(DeploymentReach.canDeployAt(game, board, submarine, new Coords(4, 0)));
        assertFalse(DeploymentReach.canDeployAt(game, board, submarine, new Coords(5, 0)));
    }

    @Test
    void aMapNotMadeYetTellsNothing() {
        assertTrue(DeploymentReach.hasLegalHex(game, List.of(new Board(0, 0)), submarine));
    }

    @Test
    void theLobbyChecksTheBoardTheMapSettingsMakeBeforeTheGameHasIt() {
        Game.rulesManager.getRulesGame().setWalkOnDeployment(false);
        Game lobby = new Game();
        lobby.setPhase(GamePhase.LOUNGE);
        Player owner = new Player(0, "Owner");
        owner.setStartingPos(Board.START_ANY);
        lobby.addPlayer(0, owner);
        Tank tracked = new Tank();
        tracked.setId(2);
        tracked.setOwner(owner);
        tracked.setWeight(50);
        tracked.setMovementMode(EntityMovementMode.TRACKED);
        tracked.setStartingPos(Board.START_ANY);
        lobby.addEntity(tracked);
        Board game0 = lobby.getBoard(0);

        Hex[] hexes = new Hex[SIZE * SIZE];
        for (int index = 0; index < hexes.length; index++) {
            hexes[index] = new Hex(0, "water:2", "");
        }
        Board probed = new Board(SIZE, SIZE, hexes);
        probed.setBoardType(BoardType.GROUND);
        assertFalse(DeploymentReach.hasLegalHex(lobby, List.of(probed), tracked), "deep water all over strands it");

        probed.setHex(new Coords(7, 3), new Hex());
        assertTrue(DeploymentReach.hasLegalHex(lobby, List.of(probed), tracked), "one dry hex is somewhere to stand");
        assertSame(game0, lobby.getBoard(0), "the game keeps its own board");
    }
}
