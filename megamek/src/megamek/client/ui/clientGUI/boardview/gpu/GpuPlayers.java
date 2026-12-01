/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import megamek.client.GamePause;
import megamek.client.ui.clientGUI.GameCommandsMenu;
import megamek.client.ui.clientGUI.boardview.BoardHexPick;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.game.Game;
import megamek.common.game.VictoryRequest;

/**
 * EDT service for the players panel: the game's players with the states the Swing player list shows, Pause and
 * Continue of a game of bots only with its Request victory, and the board's hex pick while it runs. The bots' orders
 * are the bot sheet's (GpuBots).
 */
final class GpuPlayers {
    /**
     * The board's hex pick (a bot order's targets, or the Move Order editor's waypoints) while it runs: its
     * instructions, and its status once a hex is picked ("" before). The board's left clicks pick hexes; the Done key
     * ends it as its Done does (a bot order goes out), Esc as its Cancel does.
     */
    record Pick(String instructions, String status) { }

    /**
     * One player. {@code team} is the player's team number, {@link Player#TEAM_NONE} (the Swing list's "Lone Wolf")
     * or {@link Player#TEAM_UNASSIGNED}. {@code seeAll}, {@code singleBlind} and {@code ignoresDoubleBlind} are the
     * visibility modes the Swing list marks.
     */
    record PlayerRow(int id, String name, int team, int rgb, boolean local, boolean done, boolean bot,
          boolean observer, boolean ghost, boolean gameMaster, boolean seeAll, boolean singleBlind,
          boolean ignoresDoubleBlind) { }

    /**
     * Pause and Continue of a game of bots only ({@link GamePause}): whether it may be paused now, and whether the
     * server holds it paused.
     */
    record Pause(boolean pausable, boolean paused) {
        static final Pause NONE = new Pause(false, false);

        /** Whether the game offers Pause or Continue now. */
        boolean offered() {
            return pausable || paused;
        }
    }

    /**
     * The local player's request for victory ({@link VictoryRequest}): the round at whose end the battle ends, the
     * names of the opponents who conceded and of those who haven't, and whether it lapsed. A lapsed request shows
     * through the round after its own.
     */
    record Victory(int round, boolean lapsed, List<String> conceded, List<String> holdouts) {
        static final Victory NONE = new Victory(0, false, List.of(), List.of());

        Victory {
            conceded = List.copyOf(conceded);
            holdouts = List.copyOf(holdouts);
        }

        /** Whether a request waits for its round's end. */
        boolean pending() {
            return round > 0 && !lapsed;
        }

        /** Whether there is a request to show, pending or lapsed. */
        boolean shown() {
            return round > 0;
        }
    }

    /**
     * The players in id order, the game's pause ({@link Pause#NONE} for none), the hex pick that runs (null) and the
     * local player's request for victory ({@link Victory#NONE} for none).
     */
    record Snapshot(List<PlayerRow> players, Pause pause, Pick pick, Victory victory) {
        static final Snapshot EMPTY = new Snapshot(List.of());

        Snapshot {
            players = List.copyOf(players);
            pause = pause == null ? Pause.NONE : pause;
            victory = victory == null ? Victory.NONE : victory;
        }

        Snapshot(List<PlayerRow> players) {
            this(players, Pause.NONE, null, Victory.NONE);
        }

        Snapshot(List<PlayerRow> players, Pause pause, Pick pick) {
            this(players, pause, pick, Victory.NONE);
        }
    }

    private final GpuBoardSource source;
    private Snapshot snapshot = Snapshot.EMPTY;

    GpuPlayers(GpuBoardSource source) {
        this.source = source;
    }

    /**
     * EDT: the players of the source's game in id order, as the Swing player list shows them; the previous instance
     * while nothing changed.
     */
    Snapshot capture() {
        GpuBoardSource.requireSwingThread();
        var view = source.currentView();
        Player local = view.getLocalPlayer();
        List<PlayerRow> rows = view.game.getPlayersList().stream()
              .sorted(Comparator.comparingInt(Player::getId))
              .map(player -> new PlayerRow(player.getId(), player.getName(), player.getTeam(),
                    player.getColour().getColour().getRGB(), local != null && local.getId() == player.getId(),
                    player.isDone(), player.isBot(), player.isObserver(), player.isGhost(), player.isGameMaster(),
                    player.getSeeAll(), player.getSingleBlind(), player.canIgnoreDoubleBlind()))
              .toList();
        GamePause gamePause = gamePause();
        Pause pause = gamePause == null ? Pause.NONE : new Pause(gamePause.canPause(), gamePause.isPaused());
        BoardHexPick picker = picker();
        Pick pick = picker == null ? null
              : new Pick(picker.instructions(), picker.hasHexes() ? picker.status() : "");
        Snapshot next = new Snapshot(rows, pause, pick, victory(view.game, local));
        if (!next.equals(snapshot)) {
            snapshot = next;
        }
        return snapshot;
    }

    /** GL thread: continues the paused game, else pauses it when it may be paused. */
    void togglePause() {
        source.command(() -> {
            GamePause gamePause = gamePause();
            if (gamePause != null) {
                gamePause.toggle();
            }
        });
    }

    /** GL thread: asks the player to confirm, then requests victory, as the Commands menu's Request victory does. */
    void requestVictory() {
        source.command(() -> {
            var gui = source.currentView().getClientgui();
            if (gui != null) {
                new GameCommandsMenu(gui).requestVictory();
            }
        });
    }

    /** GL thread: ends the hex pick that runs, as its Done ({@code send}: the order goes out) or Cancel does. */
    void endPick(boolean send) {
        source.command(() -> {
            BoardHexPick picker = picker();
            if (picker != null && send) {
                picker.done();
            } else if (picker != null) {
                picker.cancel();
            }
        });
    }

    /** GL thread: the board's left click on {@code coords} goes to the hex pick that runs, and to nothing else. */
    void pickHex(Coords coords) {
        source.command(() -> {
            BoardHexPick picker = picker();
            if (picker != null) {
                picker.click(coords);
            }
        });
    }

    /** EDT: the closing window cancels the hex pick, whose Done and Cancel it showed. */
    void close() {
        BoardHexPick picker = picker();
        if (picker != null) {
            picker.cancel();
        }
    }

    /** EDT: the request for victory the local player (or their team) made, {@link Victory#NONE} for none. */
    private Victory victory(Game game, Player local) {
        var gui = source.currentView().getClientgui();
        VictoryRequest request = gui == null ? null : gui.getClient().getVictoryRequest();
        if (request == null || local == null || !request.isBy(local)
              || (request.lapsed() && game.getRoundCount() > request.round() + 1)) {
            return Victory.NONE;
        }
        return new Victory(Math.max(1, request.round()), request.lapsed(), names(game, request.conceded()),
              names(game, request.holdouts()));
    }

    private static List<String> names(Game game, List<Integer> playerIds) {
        return playerIds.stream().map(game::getPlayer).filter(Objects::nonNull).map(Player::getName).toList();
    }

    /** EDT: the game window's pause, null without one. */
    private GamePause gamePause() {
        var gui = source.currentView().getClientgui();
        return gui == null ? null : gui.getGamePause();
    }

    /** EDT: the board's hex pick while it runs (a bot order's, or the Move Order editor's), else null. */
    private BoardHexPick picker() {
        return source.currentView().getHexPick();
    }
}
