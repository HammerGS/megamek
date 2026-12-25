/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import megamek.client.Client;
import megamek.client.lobby.AutoResolveRun.Outcome;
import megamek.common.Player;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import org.junit.jupiter.api.Test;

class BattleResultsTest {
    @Test
    void distinguishesEliminatedPlayersFromSpectatorsBeforeVictoryChangesObserverFlags() {
        Client client = mock(Client.class);
        Player me = new Player(1, "Local");
        me.setTeam(2);
        Game game = new Game();
        game.addPlayer(me.getId(), me);
        game.setPhase(GamePhase.END_REPORT);
        game.setVictoryTeam(2);
        when(client.getLocalPlayer()).thenReturn(me);
        when(client.getGame()).thenReturn(game);
        assertEquals(Outcome.VICTORY, GpuBattleResults.capture(client, null, null, false).outcome());

        me.setObserver(true);
        me.setTeam(Player.TEAM_NONE);
        me.setInitialEntityCount(1);
        assertEquals(Outcome.DEFEAT, GpuBattleResults.capture(client, null, null, false).outcome());
        me.setInitialEntityCount(0);
        var spectator = GpuBattleResults.capture(client, null, null, false);
        game.setPhase(GamePhase.VICTORY);
        assertNull(spectator.outcome());
    }
}
