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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import megamek.common.Player;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.InvalidPacketDataException;
import megamek.common.net.packets.Packet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A game of bots only waits in its reports, and between turns, for the board of a watcher who asked for it, so the bots
 * play no faster than the watcher sees the game.
 */
class PlaybackPacingTest {

    private static final int WATCHER_ID = 1;
    private static final int BOT_ID = 2;
    private static final long PATIENCE = TWGameManager.PLAYBACK_PATIENCE_MILLIS;

    private Game game;
    private TWGameManager gameManager;
    private Player watcher;

    @BeforeEach
    void setUp() {
        game = new Game();
        // the packet helper keeps the manager it was made for, so that one gets the game before it is spied on; a
        // loaded game's players are ghosts until they connect, so they join after it
        TWGameManager manager = new TWGameManager();
        manager.setGame(game);
        gameManager = spy(manager);
        doNothing().when(gameManager).send(any(Packet.class));
        doNothing().when(gameManager).send(anyInt(), any(Packet.class));
        watcher = new Player(WATCHER_ID, "Watcher");
        watcher.setObserver(true);
        game.addPlayer(WATCHER_ID, watcher);
        Player bot = new Player(BOT_ID, "Bot");
        bot.setBot(true);
        game.addPlayer(BOT_ID, bot);
        game.setPhase(GamePhase.FIRING_REPORT);
    }

    private void shown(int mark) {
        gameManager.handlePacket(WATCHER_ID, new Packet(PacketCommand.PLAYBACK_SHOWN, mark));
    }

    private void verifyMarkSent(int mark) {
        verify(gameManager).send(eq(WATCHER_ID), argThat(packet -> packet.command() == PacketCommand.PLAYBACK_MARK
              && markOf(packet) == mark));
    }

    private static int markOf(Packet packet) {
        try {
            return packet.getIntValue(0);
        } catch (InvalidPacketDataException e) {
            return -1;
        }
    }

    @Test
    void theNextTurnWaitsForTheWatchersBoard() {
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        int[] turns = { 0 };
        gameManager.afterPlayback(() -> turns[0]++);
        verifyMarkSent(1);
        assertEquals(0, turns[0]);

        shown(0);
        assertEquals(0, turns[0]);
        shown(1);
        shown(1);
        assertEquals(1, turns[0]);
    }

    @Test
    void theNextTurnStartsAtOnceWithoutAWatcher() {
        game.setPhase(GamePhase.MOVEMENT);
        int[] turns = { 0 };
        gameManager.afterPlayback(() -> turns[0]++);
        assertEquals(1, turns[0]);
        verify(gameManager, never()).send(anyInt(), any(Packet.class));
    }

    @Test
    void aWatcherWhoLeavesNoLongerHoldsTheGame() {
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        int[] turns = { 0 };
        gameManager.afterPlayback(() -> turns[0]++);
        doNothing().when(gameManager).sendServerChat(anyString());
        gameManager.disconnect(watcher);
        assertEquals(1, turns[0]);
    }

    private void askToPace() {
        gameManager.handlePacket(WATCHER_ID, new Packet(PacketCommand.PACE_TO_PLAYBACK));
    }

    @Test
    void aReportWaitsForTheWatcherWhoAskedForIt() {
        gameManager.resetActivePlayersDone();
        assertTrue(watcher.isDone());

        askToPace();
        gameManager.resetActivePlayersDone();
        assertFalse(watcher.isDone());
        assertTrue(gameManager.awaitsPlayback(watcher));
    }

    @Test
    void onlyReportsWaitForThePlayback() {
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        gameManager.resetActivePlayersDone();
        assertTrue(watcher.isDone());
        assertFalse(gameManager.awaitsPlayback(watcher));
    }

    @Test
    void theLobbyForgetsTheWatcherAndAGhostIsNotAwaited() {
        askToPace();
        gameManager.forgetPlaybackWatchers();
        assertFalse(gameManager.awaitsPlayback(watcher));

        askToPace();
        watcher.setGhost(true);
        assertFalse(gameManager.awaitsPlayback(watcher));
    }

    @Test
    void aBoardThatStopsAnsweringHoldsTheNextTurnOnlyUntilThePatienceRunsOut() {
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        int[] turns = { 0 };
        gameManager.afterPlayback(() -> turns[0]++);

        gameManager.checkStalledPlayback(0, false);
        gameManager.checkStalledPlayback(PATIENCE - 1, false);
        assertEquals(0, turns[0]);
        gameManager.checkStalledPlayback(PATIENCE, false);
        assertEquals(1, turns[0]);
    }

    @Test
    void theTimePausedDoesNotCount() {
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        int[] turns = { 0 };
        gameManager.afterPlayback(() -> turns[0]++);

        gameManager.checkStalledPlayback(0, false);
        gameManager.checkStalledPlayback(PATIENCE, true);
        gameManager.checkStalledPlayback(PATIENCE + 1, false);
        assertEquals(0, turns[0]);
        gameManager.checkStalledPlayback(2 * PATIENCE, false);
        assertEquals(1, turns[0]);
    }

    @Test
    void eachTurnHasItsOwnPatience() {
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        int[] turns = { 0 };
        gameManager.afterPlayback(() -> turns[0]++);
        gameManager.checkStalledPlayback(0, false);
        shown(1);
        gameManager.afterPlayback(() -> turns[0]++);

        gameManager.checkStalledPlayback(PATIENCE - 1, false);
        gameManager.checkStalledPlayback(PATIENCE + 1, false);
        assertEquals(1, turns[0]);
    }

    @Test
    void aLapsedBoardIsSentTheMarksAndPacesTheGameAgainOnceItAnswers() {
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        int[] turns = { 0 };
        gameManager.afterPlayback(() -> turns[0]++);
        gameManager.checkStalledPlayback(0, false);
        gameManager.checkStalledPlayback(PATIENCE, false);

        gameManager.afterPlayback(() -> turns[0]++);
        verifyMarkSent(2);
        assertEquals(2, turns[0]);

        // a late answer, to a mark long gone, shows the board has caught up
        shown(1);
        gameManager.afterPlayback(() -> turns[0]++);
        verifyMarkSent(3);
        assertEquals(2, turns[0]);
        shown(3);
        assertEquals(3, turns[0]);
    }

    @Test
    void aReportPlaysOnWithoutABoardThatStopsAnswering() {
        doNothing().when(gameManager).checkReady();
        askToPace();
        gameManager.resetActivePlayersDone();

        gameManager.checkStalledPlayback(0, false);
        gameManager.checkStalledPlayback(PATIENCE, false);
        assertTrue(watcher.isDone());
        assertFalse(gameManager.awaitsPlayback(watcher));
        verify(gameManager).checkReady();
    }

    @Test
    void nothingTimesOutWhileNothingWaits() {
        doNothing().when(gameManager).checkReady();
        askToPace();
        game.setPhase(GamePhase.MOVEMENT);
        gameManager.checkStalledPlayback(0, false);
        gameManager.checkStalledPlayback(2 * PATIENCE, false);
        verify(gameManager, never()).checkReady();

        game.setPhase(GamePhase.FIRING_REPORT);
        gameManager.resetActivePlayersDone();
        assertTrue(gameManager.awaitsPlayback(watcher));
    }
}
