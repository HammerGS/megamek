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
package megamek.server.totalWarfare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import megamek.common.Player;
import megamek.common.game.Game;
import megamek.common.game.VictoryRequest;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.Packet;
import megamek.server.Server;
import megamek.server.commands.DefeatCommand;
import megamek.server.victory.VictoryResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The server tells every client of a request for victory: made, conceded to, and lapsed at its round's end. */
class VictoryRequestSyncTest {

    private Game game;
    private TWGameManager gameManager;
    private Player you;
    private Player enemy;
    private final List<VictoryRequest> sent = new ArrayList<>();

    @BeforeEach
    void setUp() {
        game = spy(new Game());
        TWGameManager manager = new TWGameManager();
        manager.setGame(game);
        gameManager = spy(manager);
        doNothing().when(gameManager).send(anyInt(), any(Packet.class));
        doNothing().when(gameManager).sendServerChat(anyString());
        doAnswer(invocation -> {
            Packet packet = invocation.getArgument(0);
            if (packet.command() == PacketCommand.VICTORY_REQUEST) {
                sent.add(packet.getObject(0) instanceof VictoryRequest request ? request : null);
            }
            return null;
        }).when(gameManager).send(any(Packet.class));
        you = new Player(1, "You");
        you.setTeam(1);
        game.addPlayer(1, you);
        enemy = new Player(2, "Enemy");
        enemy.setTeam(2);
        game.addPlayer(2, enemy);
        game.setRoundCount(3);
    }

    @Test
    void aRequestGoesToEveryClient() {
        gameManager.forceVictory(you, false, false);

        assertEquals(1, sent.size());
        VictoryRequest request = sent.getFirst();
        assertEquals(1, request.team());
        assertEquals(3, request.round());
        assertEquals(List.of(2), request.holdouts());
    }

    @Test
    void aConcessionGoesToEveryClient() {
        gameManager.forceVictory(you, false, false);
        Server server = mock(Server.class);
        when(server.getGame()).thenReturn(game);
        when(server.getPlayer(2)).thenReturn(enemy);

        new DefeatCommand(server, gameManager).run(2, new String[] { "/defeat" });

        assertEquals(2, sent.size());
        assertEquals(List.of(2), sent.getLast().conceded());
        assertTrue(sent.getLast().holdouts().isEmpty());
    }

    @Test
    void aRequestWithoutVictoryLapsesAtItsRoundsEnd() {
        gameManager.forceVictory(you, false, false);
        VictoryResult noVictory = mock(VictoryResult.class);
        when(noVictory.processVictory(game)).thenAnswer(invocation -> {
            game.cancelVictory();
            return List.of();
        });
        doReturn(noVictory).when(game).getVictoryResult();

        assertFalse(gameManager.victory());

        assertEquals(2, sent.size());
        assertTrue(sent.getLast().lapsed());
        assertEquals(List.of(2), sent.getLast().holdouts());
    }

    @Test
    void noRequestSendsNoLapse() {
        VictoryResult noVictory = mock(VictoryResult.class);
        when(noVictory.processVictory(game)).thenReturn(List.of());
        doReturn(noVictory).when(game).getVictoryResult();

        gameManager.victory();

        assertTrue(sent.isEmpty());
    }
}
