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

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

import megamek.common.enums.GamePhase;
import megamek.common.event.GameListenerAdapter;
import megamek.common.event.GamePhaseChangeEvent;
import megamek.common.game.IGame;
import megamek.logging.MMLogger;

/**
 * Pause and Continue of a game played by bots only, for every window that offers them. The server says whether the game
 * is paused ({@link AbstractClient#isGamePaused()}); this only asks it to change.
 */
public final class GamePause {
    private static final MMLogger LOGGER = MMLogger.create(GamePause.class);

    private final AbstractClient client;
    // the start pause and the pacing are asked for once, as the game leaves the lobby; due again each time it returns
    private boolean leavingLobby = true;
    private boolean listening;
    private BooleanSupplier startPauseWanted;
    private BooleanSupplier playing;
    private Executor board;
    // the report whose Done, and the mark whose PLAYBACK_SHOWN, wait for the board to show everything up to them; null
    // and -1 when none does. The network thread sets them, the board's end of playback reads them on its own.
    private GamePhase awaitedReport;
    private int awaitedMark = -1;

    public GamePause(AbstractClient client) {
        this.client = client;
    }

    /** @return {@code true} while the server holds the game paused */
    public boolean isPaused() {
        return client.isGamePaused();
    }

    /** @return {@code true} if the game may be paused now: it is out of the lobby and {@link #isPausable} */
    public boolean canPause() {
        return !client.getGame().getPhase().isLounge() && isPausable(client.getGame());
    }

    /** Asks the server to pause the game, when it is not paused and {@link #canPause()}. */
    public void pause() {
        if (!isPaused() && canPause()) {
            client.sendPause();
        }
    }

    /** Asks the server to continue the game while it is paused. */
    public void resume() {
        if (isPaused()) {
            client.sendUnpause();
        }
    }

    /** Continues a paused game, else pauses it when it {@link #canPause()}. */
    public void toggle() {
        if (isPaused()) {
            resume();
        } else {
            pause();
        }
    }

    /**
     * Starts a game of bots only, watched by a human, paused: the bots would otherwise move before the player can give
     * them a single order (HammerGS, 2026-10-03). Orders pass the server's pause, so the player sets roles and routes,
     * then continues.
     *
     * <p>Only the game window asks for this: MekHQ's auto-resolve watches through the Commander window, where nobody
     * would continue. {@code wanted} is the setting Start bots-only games paused.</p>
     *
     * <p>The client only asks, as the game leaves the lobby or loads a scenario
     * ({@link AbstractClient#sendPauseAtStart()}); the server
     * pauses once the units are on the board to give orders to (HammerGS, 2026-10-04), as it opens the initiative report
     * before the first move. Pausing from here when the report arrived raced the bots, whose Done for it often reached
     * the server first, and pausing as the game left the lobby froze it at Receiving Game Data.</p>
     */
    public void pauseAtStart(BooleanSupplier wanted) {
        startPauseWanted = wanted;
        listen();
    }

    /**
     * Paces a game of bots only to this window's playback: the server plays a round in moments, while the board takes
     * its time to show it, so the bots would play rounds ahead of what the player sees, and Pause and victory would
     * come long before the board gets there. The server waits for this client's Done in each report
     * ({@link AbstractClient#sendPaceToPlayback()}), sent once the board has shown the moves and attacks up to it; the
     * playback speed sets how fast the game goes. Between turns, the server waits the same way for each
     * {@link megamek.common.net.enums.PacketCommand#PLAYBACK_MARK} it sends, so the bots play a unit at most ahead of
     * the board and Pause stops the game after the unit the board shows.
     *
     * <p>Only the game window asks for this; the window must call {@link #playbackFinished()} when its board has shown
     * all it was given.</p>
     *
     * @param playing whether the board is still showing moves or attacks
     * @param board   runs a task after the board has taken in the packets received before it: the board queues what it
     *                shows there, so a report or mark checked earlier could find the board idle before its last moves
     */
    public void paceToPlayback(BooleanSupplier playing, Executor board) {
        this.playing = playing;
        this.board = board;
        client.onPlaybackMark(mark -> {
            synchronized (this) {
                awaitedMark = mark;
            }
            board.execute(this::playbackFinished);
        });
        listen();
    }

    /** Answers the report and the mark that wait for the board, once it has shown all it was given. */
    public synchronized void playbackFinished() {
        if (playing.getAsBoolean()) {
            return;
        }
        if (awaitedMark >= 0) {
            client.sendPlaybackShown(awaitedMark);
            awaitedMark = -1;
        }
        if ((awaitedReport != null) && (awaitedReport == client.getGame().getPhase())) {
            awaitedReport = null;
            client.sendDone(true);
        }
    }

    private void listen() {
        if (listening) {
            return;
        }
        listening = true;
        client.getGame().addGameListener(new GameListenerAdapter() {
            @Override
            public void gamePhaseChange(GamePhaseChangeEvent event) {
                phaseChanged(event.getNewPhase());
            }
        });
    }

    private synchronized void phaseChanged(GamePhase phase) {
        awaitedReport = null;
        if (phase.isLounge()) {
            leavingLobby = true;
            return;
        }
        // The game leaves the lobby through one of these, and the server waits for every client's Done in them; the
        // client sends its Done after this event, so the requests always arrive before the game moves on. Earlier
        // phase events can come before the client has even connected, losing them.
        if (leavingLobby && (phase.isExchange() || phase.isStartingScenario())) {
            leavingLobby = false;
            askAtStart();
        }
        if ((playing != null) && phase.isReport() && isPausable(client.getGame())) {
            awaitedReport = phase;
            board.execute(this::playbackFinished);
        }
    }

    private void askAtStart() {
        if (startPauseWanted != null) {
            if (startPauseWanted.getAsBoolean()) {
                LOGGER.info("[BotOrders] asking the server to pause the game once its units are on the board");
                client.sendPauseAtStart();
            } else {
                LOGGER.info("[BotOrders] game starts unpaused: Start bots-only games paused is off in the settings");
            }
        }
        if (playing != null) {
            client.sendPaceToPlayback();
        }
    }

    /**
     * Pausing is only meaningful while a bot-only game is still being watched. It is refused once the game has been
     * decided - at victory, pausing would only freeze the server waiting to be unpaused and block the hand-off back to
     * MekHQ (issue #8888) - and whenever a human player still owns units.
     *
     * @param game the game to test
     *
     * @return {@code true} if the game may be paused right now
     */
    public static boolean isPausable(IGame game) {
        if (game.getPhase().isVictory()) {
            return false;
        }
        return game.getPlayersList().stream().filter(player -> !player.isBot())
              .noneMatch(player -> game.getEntitiesOwnedBy(player) > 0);
    }
}
