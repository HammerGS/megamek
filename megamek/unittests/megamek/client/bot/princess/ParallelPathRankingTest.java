/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.bot.princess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import megamek.utils.ClearBoard;
import megamek.utils.EntityLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ParallelPathRankingTest {
    private final Princess princess = new Princess("North", "localhost", 0) {
        @Override
        public void sendDishonoredData() {
            // Local game, no server connection.
        }
    };
    private final Game game = princess.getGame();

    @BeforeEach
    void setup() {
        game.setBoard(ClearBoard.of(16, 16));
        game.addPlayer(1, new Player(1, "North"));
        game.addPlayer(2, new Player(2, "South"));
        game.getPlayer(1).setTeam(1);
        game.getPlayer(2).setTeam(2);
        princess.setLocalPlayerNumber(1);
        game.setCurrentRound(1);
        game.setPhase(GamePhase.MOVEMENT);
    }

    @AfterEach
    void tearDown() {
        princess.die();
    }

    private Entity deploy(String file, int id, Coords position, int facing) {
        Entity unit = EntityLoader.loadFromFile(file);
        unit.setId(id);
        unit.setGame(game);
        unit.setOwner(game.getPlayer(id == 1 ? 1 : 2));
        unit.setPosition(position);
        unit.setFacing(facing);
        unit.setSecondaryFacing(facing, false);
        unit.setDeployed(true);
        unit.setDone(id != 1);
        game.addEntity(unit);
        return unit;
    }

    @Test
    void parallelAndSerialRankingAgreeOnEveryScoreAndTiedPath() {
        Entity mover = deploy("Atlas AS7-D.mtf", 1, new Coords(7, 7), 0);
        Entity rear = deploy("Devastator DVS-X10 MUSE EARTH.mtf", 2, new Coords(7, 4), 0);
        Entity side = deploy("Bulldog Medium Tank.blk", 3, new Coords(10, 6), 4);
        Entity other = deploy("Storm Raider STM-R4.mtf", 4, new Coords(6, 9), 0);
        princess.initialize();
        assertTrue(rear.canFlipArms());
        assertTrue(side.canChangeSecondaryFacing());
        List<Entity> enemies = List.of(rear, other, side);
        PathEnumerator enumerator = new PathEnumerator(princess, game);
        enumerator.recalculateMovesFor(mover);
        List<MovePath> paths = enumerator.getUnitPaths().get(mover.getId());
        assertFalse(paths.isEmpty());

        Thread caller = Thread.currentThread();
        Set<Entity> evaluatedByWorkers = ConcurrentHashMap.newKeySet();
        Set<Thread> pilotingWorkers = ConcurrentHashMap.newKeySet();
        class TestRanker extends BasicPathRanker {
            boolean parallel;
            boolean failWorker;

            TestRanker() {
                super(princess);
                setPathEnumerator(enumerator);
            }

            @Override
            protected boolean canParallelize(List<MovePath> candidates) {
                // Exercise the worker path even when the test JVM has only one processor.
                return parallel && !candidates.isEmpty();
            }

            @Override
            protected List<TargetRoll> getPSRList(MovePath path) {
                if (Thread.currentThread() != caller) {
                    pilotingWorkers.add(Thread.currentThread());
                }
                return super.getPSRList(path);
            }

            @Override
            double calculateDamagePotential(Entity enemy, EntityState shooter, MovePath path, EntityState target,
                  int distance, Game currentGame) {
                if (Thread.currentThread() != caller) {
                    evaluatedByWorkers.add(enemy);
                    if (failWorker && enemy == side) {
                        throw new IllegalStateException("Simulated worker failure");
                    }
                }
                return super.calculateDamagePotential(enemy, shooter, path, target, distance, currentGame);
            }
        }
        TestRanker ranker = new TestRanker();
        int range = princess.getMaxWeaponRange(mover);
        princess.getUnitBehaviorTracker().beginRanking(mover, princess);
        try {
            var serial = ranker.rankPaths(paths, game, range, 0.5, enemies, List.of(mover)).stream().toList();
            assertTrue(serial.size() > 1);
            assertTrue(evaluatedByWorkers.isEmpty());
            assertTrue(pilotingWorkers.isEmpty());
            ranker.parallel = true;
            var parallel = ranker.rankPaths(paths, game, range, 0.5, enemies, List.of(mover)).stream().toList();
            assertEquals(Set.of(rear, side), evaluatedByWorkers);
            assertFalse(pilotingWorkers.isEmpty());
            assertEquals(serial, parallel);
            assertEquals(serial.stream().map(RankedPath::getScores).toList(),
                  parallel.stream().map(RankedPath::getScores).toList());

            // No partial results may leak into a serial retry or the next pass.
            evaluatedByWorkers.clear();
            ranker.failWorker = true;
            var retried = ranker.rankPaths(paths, game, range, 0.5, enemies, List.of(mover)).stream().toList();
            assertTrue(evaluatedByWorkers.contains(side));
            assertEquals(serial, retried);
            assertEquals(0, mover.getSecondaryFacing());
            assertEquals(4, side.getSecondaryFacing());
            assertFalse(rear.getArmsFlipped());

            // A later pass has only one eligible moved enemy. It must drop all prior estimates.
            side.setDone(false);
            enumerator.recalculateMovesFor(side);
            assertFalse(ranker.evaluateAsMoved(side));
            ranker.failWorker = false;
            evaluatedByWorkers.clear();
            var changed = ranker.rankPaths(paths, game, range, 0.5, enemies, List.of(mover)).stream().toList();
            assertTrue(evaluatedByWorkers.isEmpty());
            ranker.parallel = false;
            assertEquals(ranker.rankPaths(paths, game, range, 0.5, enemies, List.of(mover)).stream().toList(), changed);
        } finally {
            princess.getUnitBehaviorTracker().endRanking();
        }
    }

    @Test
    void changesToEquipmentOrOrientationKeepTheUsualSerialEvaluation() {
        Entity mover = deploy("Atlas AS7-D.mtf", 1, new Coords(7, 7), 0);
        princess.initialize();
        FireControl fireControl = princess.getFireControl(mover);
        assertTrue(fireControl.canProjectInParallel(mover));
        game.setPhase(GamePhase.TARGETING);
        mover.setAlreadyTwisted(true);
        game.setPhase(GamePhase.MOVEMENT);
        assertFalse(fireControl.canProjectInParallel(mover));
        mover.setAlreadyTwisted(false);
        assertTrue(fireControl.canProjectInParallel(mover));
        var ammo = mover.getAmmo().getFirst();
        ammo.setSwitchedReason(1502);
        assertFalse(fireControl.canProjectInParallel(mover));
        ammo.setSwitchedReason(0);
        assertTrue(fireControl.canProjectInParallel(mover));
        game.getOptions().getOption(OptionsConstants.ADVANCED_COMBAT_TAC_OPS_RAPID_AC).setValue(true);
        assertFalse(fireControl.canProjectInParallel(mover));
    }
}
