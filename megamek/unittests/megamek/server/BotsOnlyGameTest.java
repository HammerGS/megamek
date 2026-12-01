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

package megamek.server;

import static megamek.MMConstants.LOCALHOST_IP;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.ObjectInputFilter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import megamek.client.AbstractClient;
import megamek.client.GamePause;
import megamek.client.HeadlessClient;
import megamek.client.bot.AIType;
import megamek.client.bot.BotClient;
import megamek.client.bot.BotFactory;
import megamek.common.Player;
import megamek.common.enums.GamePhase;
import megamek.common.event.GameListenerAdapter;
import megamek.common.event.GamePhaseChangeEvent;
import megamek.common.game.Game;
import megamek.common.loaders.MekSummaryCache;
import megamek.common.net.marshalling.SanityInputFilter;
import megamek.common.scenario.Scenario;
import megamek.common.scenario.ScenarioLoader;
import megamek.common.units.Entity;
import megamek.server.totalWarfare.TWGameManager;
import megamek.utils.ServerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Plays a game of bots only on a real server, watched by a headless client that paces it as the game window does
 * ({@link GamePause}): the game starts paused, a report and each turn wait for the watcher's board, Pause stops the
 * game after the unit the board shows, and a requested victory ends the game at the end of its round. The mocked tests
 * check each piece; this one checks they hold together over the network, with Princess playing.
 */
class BotsOnlyGameTest {

    private static final String WATCHER = "Commander";
    private static final long WAIT_SECONDS = 90;
    // how long the game must stay put to count as held
    private static final long HOLD_MILLIS = 1_500;

    private static final String SCENARIO = """
          MMSVersion: 2
          name: Bots only
          planet: None
          description: Two Princess lances, watched by a commander with no units.
          map:
            boards:
              - file: Map Set 2/16x17 BattleTech.board
          options:
            off:
              - check_victory
          factions:
            - name: Commander
              team: 1
            - name: Allied Lance
              team: 1
              bot:
                ai: PRINCESS
              units:
                - fullname: Wolverine WVR-6R
                  at: [ 5, 15 ]
                  facing: 0
                - fullname: Hunchback HBK-4G
                  at: [ 10, 15 ]
                  facing: 0
            - name: Enemy Lance
              team: 2
              bot:
                ai: PRINCESS
              units:
                - fullname: Griffin GRF-1N
                  at: [ 5, 2 ]
                  facing: 3
                - fullname: Warhammer WHM-6R
                  at: [ 10, 2 ]
                  facing: 3
          """;

    private final List<AbstractClient> clients = new ArrayList<>();
    private Server server;
    private Game game;
    private HeadlessClient watcher;
    private GamePause pause;
    // whether the watcher's board is still showing moves or attacks: all of them, or only the reports'
    private final AtomicBoolean boardBusy = new AtomicBoolean();
    private final AtomicBoolean reportsBusy = new AtomicBoolean();
    private final List<String> phases = new CopyOnWriteArrayList<>();

    @TempDir
    Path tempDir;

    @BeforeAll
    static void loadUnits() {
        MekSummaryCache.getInstance(true);
        if (ObjectInputFilter.Config.getSerialFilter() == null) {
            ObjectInputFilter.Config.setSerialFilter(new SanityInputFilter());
        }
    }

    @AfterEach
    void tearDown() {
        clients.forEach(AbstractClient::die);
        if (server != null) {
            server.die();
        }
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void aGameOfBotsOnlyPausesPacesAndEndsWhenAsked() throws Exception {
        start();

        // the game starts paused, once the units are on the board, before any of them moves
        awaitThat("the game pauses at its start", () -> watcher.isGamePaused() && game.getPhase().isReport());
        assertTrue(game.getPhase().isReport(), "paused in " + game.getPhase());
        GamePhase startPhase = game.getPhase();
        holds("the start pause", () -> (game.getPhase() == startPhase) && (moved() == 0));

        // a busy board holds the next turn: the bots play one unit ahead of it at most
        boardBusy.set(true);
        pause.resume();
        awaitThat("a unit moves", () -> game.getPhase().isMovement() && (moved() == 1));
        holds("the busy board", () -> game.getPhase().isMovement() && (moved() == 1));

        // paused while the board catches up, the game stops after the unit the board shows
        pause.pause();
        awaitThat("the game pauses mid-phase", watcher::isGamePaused);
        boardBusy.set(false);
        pause.playbackFinished();
        holds("the pause mid-phase", () -> game.getPhase().isMovement() && (moved() == 1));

        // a busy board holds a report too
        reportsBusy.set(true);
        pause.resume();
        awaitThat("the movement report", () -> game.getPhase().isReport());
        GamePhase report = game.getPhase();
        holds("the report the board has not shown", () -> game.getPhase() == report);
        reportsBusy.set(false);
        pause.playbackFinished();

        // a victory requested in the next round ends the game once that round is played out
        int round = game.getCurrentRound() + 1;
        awaitThat("the next round", () -> game.getCurrentRound() == round);
        watcher.sendChat("/victory");
        awaitThat("the request reaches the watcher", () -> watcher.getVictoryRequest() != null);
        assertNotNull(watcher.getVictoryRequest());
        awaitThat("the game ends", () -> watcher.getGame().getPhase() == GamePhase.VICTORY);
        assertEquals(round, watcher.getGame().getCurrentRound());
    }

    /** Loads the scenario on a new server and connects the watcher, then a Princess for each other faction. */
    private void start() throws Exception {
        File file = tempDir.resolve("BotsOnly.mms").toFile();
        Files.writeString(file.toPath(), SCENARIO);
        Scenario scenario = new ScenarioLoader(file).load();
        game = (Game) scenario.createGame();
        TWGameManager gameManager = new TWGameManager();
        server = ServerFactory.createServer(gameManager);
        server.setGame(game);
        scenario.applyDamage(gameManager);
        gameManager.calculatePlayerInitialCounts();
        List<Player> players = game.getPlayersList().stream().sorted(Comparator.comparingInt(Player::getId)).toList();

        // The scenario starts once the players who have joined it are done; the server's pause holds the Done of every
        // client until all of them have joined, so no bot's player is still an empty seat as the game starts
        watcher = new HeadlessClient(WATCHER, LOCALHOST_IP, server.getPort()) {
            @Override
            public void changePhase(GamePhase phase) {
                if (phase.isStartingScenario()) {
                    sendPause();
                }
                super.changePhase(phase);
            }
        };
        clients.add(watcher);
        watcher.getGame().addGameListener(new GameListenerAdapter() {
            @Override
            public void gamePhaseChange(GamePhaseChangeEvent event) {
                phases.add(watcher.getGame().getCurrentRound() + ":" + event.getNewPhase());
            }
        });
        pause = new GamePause(watcher);
        pause.pauseAtStart(() -> true);
        pause.paceToPlayback(() -> boardBusy.get() || (reportsBusy.get() && watcher.getGame().getPhase().isReport()),
              Runnable::run);
        assertTrue(watcher.connect(), "the watcher connects");
        awaitThat("the watcher's player", () -> watcher.getLocalPlayer() != null);
        awaitThat("the pause until everyone joins", watcher::isGamePaused);

        for (Player player : players) {
            if (player.getName().equals(WATCHER)) {
                continue;
            }
            BotClient bot = BotFactory.createBot(AIType.PRINCESS, player.getName(), LOCALHOST_IP, server.getPort());
            clients.add(bot);
            assertTrue(bot.connect(), player.getName() + " connects");
            awaitThat(player.getName() + "'s player", () -> bot.getLocalPlayer() != null);
            bot.sendPlayerInfo();
        }
        watcher.sendUnpause();
    }

    /** @return the units that have moved in the current phase */
    private long moved() {
        return game.getEntitiesVector().stream().filter(Entity::isDone).count();
    }

    private void awaitThat(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + what + "; the watcher saw " + phases);
            }
            Thread.sleep(20);
        }
    }

    private void holds(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HOLD_MILLIS);
        while (System.nanoTime() < end) {
            assertTrue(condition.getAsBoolean(), what + " does not hold; the watcher saw " + phases);
            Thread.sleep(20);
        }
    }
}
