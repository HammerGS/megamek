/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.List;
import javax.swing.SwingUtilities;

import megamek.client.Client;
import megamek.client.GamePause;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The players service's game pause (GpuPlayers.Pause), which the dock shows while only bots play: offered once no
 * human player has units, and Pause game asks the server through the game window's GamePause.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
@Timeout(180)
class GpuBotCommandsTest {

    /** The game around the fixture's local player: an allied bot, an enemy player and an enemy bot. */
    private record Bots(GpuPlayers players, Client client) { }

    @Test
    void theSnapshotListsThePlayersAndKeepsItsInstanceWhileNothingChanges() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            Bots game = GpuTestSupport.onSwing(() -> bots(fixture));
            GpuPlayers.Snapshot shown = GpuTestSupport.onSwing(game.players()::capture);
            assertEquals(List.of("GPU review", "Princess", "Opponent", "Enemy bot", "Bot Two"),
                  shown.players().stream().map(GpuPlayers.PlayerRow::name).toList());
            assertSame(shown, GpuTestSupport.onSwing(game.players()::capture),
                  "an unchanged game keeps the snapshot's instance");
        }
    }

    @Test
    void pauseIsOfferedOnlyOnceBotsAlonePlayAndAsksTheServer() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            Bots game = GpuTestSupport.onSwing(() -> bots(fixture));
            GpuPlayers.Pause pause = GpuTestSupport.onSwing(game.players()::capture).pause();
            assertFalse(pause.offered(), "a human player still has units");
            game.players().togglePause();
            SwingUtilities.invokeAndWait(() -> { });
            verify(game.client(), never()).sendPause();

            SwingUtilities.invokeAndWait(() -> {
                fixture.player.setBot(true);
                fixture.game.getPlayer(4).setBot(true);
                fixture.game.setPhase(GamePhase.FIRING);
            });
            pause = GpuTestSupport.onSwing(game.players()::capture).pause();
            assertEquals(new GpuPlayers.Pause(true, false), pause);
            game.players().togglePause();
            SwingUtilities.invokeAndWait(() -> { });
            verify(game.client()).sendPause();

            when(game.client().isGamePaused()).thenReturn(true);
            pause = GpuTestSupport.onSwing(game.players()::capture).pause();
            assertTrue(pause.paused(), "the server's pause is shown");
            game.players().togglePause();
            SwingUtilities.invokeAndWait(() -> { });
            verify(game.client()).sendUnpause();
        }
    }

    /**
     * EDT: the fixture's game with Princess, an allied bot with an Atlas on the board, the enemy player Opponent with
     * an Atlas, an enemy bot and a second allied bot without units; a client mock, and the players service of a source
     * whose view has a game window with that client's pause, and runs commands at once.
     */
    private static Bots bots(GpuBoardFixture fixture) throws Exception {
        Player princess = player(fixture, 3, "Princess", 1, true);
        player(fixture, 4, "Opponent", 2, false);
        player(fixture, 5, "Enemy bot", 2, true);
        player(fixture, 6, "Bot Two", 1, true);
        unit(fixture, 2, princess, new Coords(6, 6));
        unit(fixture, 3, fixture.game.getPlayer(4), new Coords(9, 9));
        Client client = mock(Client.class);
        when(client.getGame()).thenReturn(fixture.game);
        when(client.getLocalPlayer()).thenReturn(fixture.player);
        ClientGUI gui = mock(ClientGUI.class);
        when(gui.getClient()).thenReturn(client);
        when(gui.getGamePause()).thenReturn(new GamePause(client));
        BoardClientState view = spy(fixture.view);
        doReturn(gui).when(view).getClientgui();
        GpuBoardSource source = mock(GpuBoardSource.class);
        when(source.currentView()).thenReturn(view);
        when(source.acceptsInput()).thenReturn(true);
        doAnswer(call -> {
            Runnable action = call.getArgument(0);
            SwingUtilities.invokeLater(action);
            return null;
        }).when(source).command(any());
        return new Bots(new GpuPlayers(source), client);
    }

    private static Player player(GpuBoardFixture fixture, int id, String name, int team, boolean bot) {
        Player player = new Player(id, name);
        player.setTeam(team);
        player.setBot(bot);
        fixture.game.addPlayer(id, player);
        return player;
    }

    private static void unit(GpuBoardFixture fixture, int id, Player owner, Coords position) throws Exception {
        Entity entity = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf"))
              .getEntity();
        entity.setId(id);
        entity.setOwner(owner);
        entity.setPosition(position);
        entity.setDeployed(true);
        fixture.game.addEntity(entity, false);
    }
}
