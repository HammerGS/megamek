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
package megamek.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import megamek.common.Player;
import megamek.common.enums.GamePhase;
import megamek.common.event.GameListener;
import megamek.common.event.GamePhaseChangeEvent;
import megamek.common.game.IGame;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Pause and Continue of a game of bots only: pausing is refused at victory (issue #8888), while a human owns units and
 * in the lobby; the start pause and the pacing are asked for once, as the game leaves the lobby, and a report is done
 * once the board has shown it.
 */
class GamePauseTest {
    private static Player bot() {
        Player player = mock(Player.class);
        when(player.isBot()).thenReturn(true);
        return player;
    }

    private static Player human() {
        Player player = mock(Player.class);
        when(player.isBot()).thenReturn(false);
        return player;
    }

    private static IGame gameInPhase(GamePhase phase, List<Player> players) {
        IGame game = mock(IGame.class);
        when(game.getPhase()).thenReturn(phase);
        when(game.getPlayersList()).thenReturn(players);
        return game;
    }

    @Test
    void botOnlyGameInPlayCanBePaused() {
        IGame game = gameInPhase(GamePhase.MOVEMENT, List.of(bot(), bot()));
        assertTrue(GamePause.isPausable(game));
    }

    @Test
    void gameAtVictoryCannotBePaused() {
        // Even a bot-only game must not be paused once it is over: pausing there freezes the server and blocks the
        // hand-off back to MekHQ. See issue #8888.
        IGame game = gameInPhase(GamePhase.VICTORY, List.of(bot(), bot()));
        assertFalse(GamePause.isPausable(game));
    }

    @Test
    void gameWithAHumanOwningUnitsCannotBePaused() {
        Player human = human();
        IGame game = gameInPhase(GamePhase.MOVEMENT, List.of(human, bot()));
        when(game.getEntitiesOwnedBy(human)).thenReturn(3);
        assertFalse(GamePause.isPausable(game));
    }

    @Test
    void gameWithAHumanOwningNoUnitsCanBePaused() {
        Player human = human();
        IGame game = gameInPhase(GamePhase.MOVEMENT, List.of(human, bot()));
        when(game.getEntitiesOwnedBy(human)).thenReturn(0);
        assertTrue(GamePause.isPausable(game));
    }

    private static GameListener startPauseListener(AbstractClient client, boolean wanted) {
        IGame game = mock(IGame.class);
        when(client.getGame()).thenReturn(game);
        new GamePause(client).pauseAtStart(() -> wanted);
        ArgumentCaptor<GameListener> listener = ArgumentCaptor.forClass(GameListener.class);
        verify(game).addGameListener(listener.capture());
        return listener.getValue();
    }

    private static void enter(GameListener listener, GamePhase phase) {
        listener.gamePhaseChange(new GamePhaseChangeEvent(listener, GamePhase.UNKNOWN, phase));
    }

    @Test
    void theStartPauseIsAskedOnceAsTheGameLeavesTheLobby() {
        // the server pauses once the units are on the board (HammerGS, 2026-10-04); the client only asks, in a phase
        // the server ends only after this client's Done, so the request is never lost or late
        AbstractClient client = mock(AbstractClient.class);
        GameListener listener = startPauseListener(client, true);

        enter(listener, GamePhase.UNKNOWN);
        enter(listener, GamePhase.LOUNGE);
        verify(client, never()).sendPauseAtStart();
        enter(listener, GamePhase.EXCHANGE);
        enter(listener, GamePhase.INITIATIVE_REPORT);
        enter(listener, GamePhase.EXCHANGE);
        verify(client).sendPauseAtStart();

        enter(listener, GamePhase.LOUNGE);
        enter(listener, GamePhase.STARTING_SCENARIO);
        verify(client, times(2)).sendPauseAtStart();
        verify(client, never()).sendPause();
    }

    @Test
    void theStartPauseIsNotAskedWhenTheSettingIsOff() {
        AbstractClient client = mock(AbstractClient.class);
        enter(startPauseListener(client, false), GamePhase.EXCHANGE);
        verify(client, never()).sendPauseAtStart();
    }

    private static GameListener pacingListener(AbstractClient client, IGame game, GamePause pause,
          BooleanSupplier playing) {
        return pacingListener(client, game, pause, playing, Runnable::run);
    }

    private static GameListener pacingListener(AbstractClient client, IGame game, GamePause pause,
          BooleanSupplier playing, Executor board) {
        when(client.getGame()).thenReturn(game);
        pause.paceToPlayback(playing, board);
        ArgumentCaptor<GameListener> listener = ArgumentCaptor.forClass(GameListener.class);
        verify(game).addGameListener(listener.capture());
        return listener.getValue();
    }

    @Test
    void theBoardAsksOnceToPaceTheGameAsItLeavesTheLobby() {
        AbstractClient client = mock(AbstractClient.class);
        IGame game = gameInPhase(GamePhase.EXCHANGE, List.of(bot()));
        GameListener listener = pacingListener(client, game, new GamePause(client), () -> false);

        enter(listener, GamePhase.EXCHANGE);
        enter(listener, GamePhase.EXCHANGE);
        verify(client).sendPaceToPlayback();
        verify(client, never()).sendPauseAtStart();
    }

    @Test
    void aReportIsDoneOnceTheBoardHasShownIt() {
        AbstractClient client = mock(AbstractClient.class);
        IGame game = gameInPhase(GamePhase.FIRING_REPORT, List.of(human(), bot()));
        boolean[] playing = { true };
        GamePause pause = new GamePause(client);
        GameListener listener = pacingListener(client, game, pause, () -> playing[0]);

        enter(listener, GamePhase.FIRING_REPORT);
        pause.playbackFinished();
        verify(client, never()).sendDone(true);

        playing[0] = false;
        pause.playbackFinished();
        pause.playbackFinished();
        verify(client).sendDone(true);
    }

    @Test
    void aReportTheBoardHasAlreadyShownIsDoneAtOnce() {
        AbstractClient client = mock(AbstractClient.class);
        IGame game = gameInPhase(GamePhase.END_REPORT, List.of(bot()));
        enter(pacingListener(client, game, new GamePause(client), () -> false), GamePhase.END_REPORT);
        verify(client).sendDone(true);
    }

    private static IntConsumer markHandler(AbstractClient client) {
        ArgumentCaptor<IntConsumer> handler = ArgumentCaptor.forClass(IntConsumer.class);
        verify(client).onPlaybackMark(handler.capture());
        return handler.getValue();
    }

    @Test
    void aMarkIsShownOnceTheBoardHasPlayedUpToIt() {
        // the server holds the next turn until the board has shown the last one, so a pause stops after what it shows
        AbstractClient client = mock(AbstractClient.class);
        IGame game = gameInPhase(GamePhase.MOVEMENT, List.of(bot()));
        boolean[] playing = { true };
        GamePause pause = new GamePause(client);
        pacingListener(client, game, pause, () -> playing[0]);

        markHandler(client).accept(7);
        pause.playbackFinished();
        verify(client, never()).sendPlaybackShown(7);

        playing[0] = false;
        pause.playbackFinished();
        pause.playbackFinished();
        verify(client).sendPlaybackShown(7);
        verify(client, never()).sendDone(true);
    }

    @Test
    void marksAndReportsAreCheckedAfterTheBoardHasTakenInTheirMoves() {
        // the board queues a move's animation on its own thread, so checking at once could find it still idle
        AbstractClient client = mock(AbstractClient.class);
        IGame game = gameInPhase(GamePhase.FIRING_REPORT, List.of(bot()));
        List<Runnable> board = new ArrayList<>();
        GameListener listener = pacingListener(client, game, new GamePause(client), () -> false, board::add);

        markHandler(client).accept(3);
        enter(listener, GamePhase.FIRING_REPORT);
        verify(client, never()).sendPlaybackShown(3);
        verify(client, never()).sendDone(true);

        board.forEach(Runnable::run);
        verify(client).sendPlaybackShown(3);
        verify(client).sendDone(true);
    }

    @Test
    void neitherALeftReportNorAGameWithHumanUnitsIsPaced() {
        AbstractClient client = mock(AbstractClient.class);
        Player human = human();
        IGame game = gameInPhase(GamePhase.FIRING_REPORT, List.of(human, bot()));
        boolean[] playing = { true };
        GamePause pause = new GamePause(client);
        GameListener listener = pacingListener(client, game, pause, () -> playing[0]);

        enter(listener, GamePhase.FIRING_REPORT);
        when(game.getPhase()).thenReturn(GamePhase.END);
        playing[0] = false;
        pause.playbackFinished();

        when(game.getPhase()).thenReturn(GamePhase.END_REPORT);
        when(game.getEntitiesOwnedBy(human)).thenReturn(2);
        enter(listener, GamePhase.END_REPORT);
        verify(client, never()).sendDone(true);
    }

    @Test
    void pausesOnlyAPausableGameAndContinuesOnlyAPausedOne() {
        AbstractClient client = mock(AbstractClient.class);
        IGame game = gameInPhase(GamePhase.MOVEMENT, List.of(bot()));
        when(client.getGame()).thenReturn(game);
        GamePause pause = new GamePause(client);

        pause.resume();
        verify(client, never()).sendUnpause();
        pause.toggle();
        verify(client).sendPause();

        when(client.isGamePaused()).thenReturn(true);
        pause.pause();
        pause.toggle();
        verify(client).sendPause();
        verify(client).sendUnpause();
    }

    @Test
    void aGameInTheLobbyCannotBePaused() {
        AbstractClient client = mock(AbstractClient.class);
        IGame game = gameInPhase(GamePhase.LOUNGE, List.of(bot()));
        when(client.getGame()).thenReturn(game);
        new GamePause(client).pause();
        verify(client, never()).sendPause();
    }
}
