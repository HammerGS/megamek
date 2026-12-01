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
package megamek.common.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import megamek.common.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A request for victory names the opponents who must concede, as the server decides the victory. */
class VictoryRequestTest {

    private Game game;
    private Player you;
    private Player ally;
    private Player enemy;
    private Player rival;
    private Player watcher;

    @BeforeEach
    void setUp() {
        game = new Game();
        you = player(1, "You", 1);
        ally = player(2, "Ally", 1);
        enemy = player(3, "Enemy", 2);
        rival = player(4, "Rival", 3);
        watcher = player(5, "Watcher", 2);
        watcher.setObserver(true);
    }

    private Player player(int id, String name, int team) {
        Player player = new Player(id, name);
        player.setTeam(team);
        game.addPlayer(id, player);
        return player;
    }

    private void request(int playerId, int team) {
        game.setForceVictory(true);
        game.setVictoryPlayerId(playerId);
        game.setVictoryTeam(team);
    }

    @Test
    void thereIsNoneWithoutARequest() {
        assertNull(VictoryRequest.of(game));
    }

    @Test
    void aTeamsRequestWaitsForEveryOtherTeam() {
        request(Player.PLAYER_NONE, 1);
        enemy.setAdmitsDefeat(true);
        VictoryRequest request = VictoryRequest.of(game);

        assertEquals(List.of(3, 4), request.opponents());
        assertEquals(List.of(3), request.conceded());
        assertEquals(List.of(4), request.holdouts());
        assertTrue(request.isBy(you));
        assertTrue(request.isBy(ally));
        assertFalse(request.isBy(enemy));
        assertEquals(List.of(enemy, rival), VictoryRequest.opponentsOf(game.getPlayersList(), ally));
    }

    @Test
    void aLoneWolfsRequestWaitsForEveryoneElse() {
        you.setTeam(Player.TEAM_NONE);
        request(you.getId(), Player.TEAM_NONE);
        VictoryRequest request = VictoryRequest.of(game);

        assertEquals(List.of(2, 3, 4), request.opponents());
        assertTrue(request.isBy(you));
        assertFalse(request.isBy(ally));
        assertEquals(List.of(ally, enemy, rival), VictoryRequest.opponentsOf(game.getPlayersList(), you));
    }

    @Test
    void itTakesTheRoundAndLapsesWithIt() {
        game.setRoundCount(4);
        request(Player.PLAYER_NONE, 1);
        VictoryRequest request = VictoryRequest.of(game);

        assertEquals(4, request.round());
        assertFalse(request.lapsed());
        VictoryRequest lapsed = request.lapse();
        assertTrue(lapsed.lapsed());
        assertEquals(request.opponents(), lapsed.opponents());
        assertEquals(4, lapsed.round());
    }
}
