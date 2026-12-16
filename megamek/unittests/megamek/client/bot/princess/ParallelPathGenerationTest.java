/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.bot.princess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.units.BipedMek;
import megamek.common.units.Entity;
import megamek.utils.ClearBoard;
import megamek.utils.EntityLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ParallelPathGenerationTest {
    private final Princess owner = mock(Princess.class);
    private final UnitBehavior behavior = mock(UnitBehavior.class);
    private final Precognition precognition = new Precognition(owner);
    private final PathEnumerator enumerator = precognition.getPathEnumerator();
    private final Game game = enumerator.getGame();

    @BeforeEach
    void setup() {
        game.setBoard(ClearBoard.of(16, 16));
        game.addPlayer(1, new Player(1, "North"));
        game.setCurrentRound(1);
        game.setPhase(GamePhase.MOVEMENT);
        when(owner.getGame()).thenReturn(game);
        when(owner.getUnitBehaviorTracker()).thenReturn(behavior);
    }

    private Entity deploy(Entity unit, int id, Coords position) {
        unit.setId(id);
        unit.setGame(game);
        unit.setOwner(game.getPlayer(1));
        unit.setPosition(position);
        unit.setDeployed(true);
        unit.setDone(false);
        game.addEntity(unit);
        return unit;
    }

    @Test
    void groundBatchPreservesEveryStepInOrderAndRefreshesMovementCaches() {
        Entity jumper = deploy(EntityLoader.loadFromFile("Sagittaire SGT-14D.mtf"), 1, new Coords(7, 7));
        Entity tank = deploy(EntityLoader.loadFromFile("Bulldog Medium Tank.blk"), 2, new Coords(8, 6));
        Entity prone = deploy(EntityLoader.loadFromFile("Atlas AS7-D.mtf"), 3, new Coords(6, 9));
        prone.setProne(true);
        List<Entity> movers = List.of(jumper, tank, prone);
        when(behavior.getWaypointForEntity(jumper)).thenReturn(Optional.of(new Coords(7, 1)));
        PathEnumerator serial = new PathEnumerator(owner, game);
        movers.forEach(serial::recalculateMovesFor);
        assertTrue(serial.getUnitPaths().get(1).stream().anyMatch(MovePath::isJumping));
        enumerator.getLongRangePaths().put(1, List.of());

        assertTrue(enumerator.tryRecalculateGroundMoves(movers));
        assertTrue(enumerator.getLongRangePaths().isEmpty());
        assertEquals(serial.getLastKnownLocations(), enumerator.getLastKnownLocations());
        assertEquals(serial.getUnitPotentialLocations(), enumerator.getUnitPotentialLocations());
        for (Entity mover : movers) {
            int id = mover.getId();
            for (int vertex = 0; vertex < 6; vertex++) {
                assertEquals(serial.getUnitMovableAreas().get(id).getVertexNum(vertex),
                      enumerator.getUnitMovableAreas().get(id).getVertexNum(vertex));
            }
            List<MovePath> expected = serial.getUnitPaths().get(id);
            List<MovePath> actual = enumerator.getUnitPaths().get(id);
            assertFalse(expected.isEmpty());
            assertEquals(expected.size(), actual.size());
            for (int i = 0; i < expected.size(); i++) {
                assertSamePath(expected.get(i), actual.get(i));
            }
        }
    }

    private void assertSamePath(MovePath expected, MovePath actual) {
        assertSame(expected.getEntity(), actual.getEntity());
        assertEquals(expected.getWaypoint(), actual.getWaypoint());
        assertEquals(expected.getKey(), actual.getKey());
        assertEquals(expected.length(), actual.length());
        for (int i = 0; i < expected.length(); i++) {
            MoveStep left = expected.getStep(i);
            MoveStep right = actual.getStep(i);
            assertEquals(left.getType(), right.getType());
            assertEquals(left.getPosition(), right.getPosition());
            assertEquals(left.getFacing(), right.getFacing());
            assertEquals(left.getElevation(), right.getElevation());
            assertEquals(left.getMpUsed(), right.getMpUsed());
            assertEquals(left.getMovementType(expected.isEndStep(left)),
                  right.getMovementType(actual.isEndStep(right)));
        }
    }

    @Test
    void precognitionRetriesTheDirtyQueueInOrderWhenABatchFails() {
        Precognition coordinator = spy(precognition);
        PathEnumerator failing = mock(PathEnumerator.class);
        doReturn(failing).when(coordinator).getPathEnumerator();
        Thread thread = Thread.ofPlatform().daemon().start(coordinator);
        try {
            // Pause the background thread before adding units so only the movement turn drains the queue.
            assertTimeoutPreemptively(Duration.ofSeconds(10), coordinator::ensureUpToDate);
            Entity tank = deploy(EntityLoader.loadFromFile("Bulldog Medium Tank.blk"), 2, new Coords(8, 6));
            Entity mek = deploy(EntityLoader.loadFromFile("Atlas AS7-D.mtf"), 1, new Coords(7, 7));
            assertTimeoutPreemptively(Duration.ofSeconds(10), coordinator::ensureUpToDate);

            var order = inOrder(failing);
            if (PrincessWorkers.parallelism() > 1) {
                order.verify(failing).tryRecalculateGroundMoves(List.of(mek, tank));
            }
            order.verify(failing).recalculateMovesFor(mek);
            order.verify(failing).recalculateMovesFor(tank);
        } finally {
            coordinator.signalDone();
            thread.interrupt();
        }
    }

    @Test
    void failedSearchLeavesTheWholeBatchAvailableForSerialRetry() {
        Entity first = deploy(EntityLoader.loadFromFile("Atlas AS7-D.mtf"), 1, new Coords(7, 7));
        Thread caller = Thread.currentThread();
        AtomicReference<Thread> worker = new AtomicReference<>();
        Entity second = deploy(new BipedMek() {
            @Override
            public int getFacing() {
                // Fail once inside the pathfinder, as it looks up the start node of the forward search.
                if (Thread.currentThread() != caller && worker.compareAndSet(null, Thread.currentThread())) {
                    throw new IllegalStateException("Simulated worker failure");
                }
                return super.getFacing();
            }
        }, 2, new Coords(3, 2));
        enumerator.recalculateMovesFor(first);
        List<MovePath> previous = enumerator.getUnitPaths().get(1);

        assertFalse(enumerator.tryRecalculateGroundMoves(List.of(first, second)));
        assertNotNull(worker.get());
        assertSame(previous, enumerator.getUnitPaths().get(1));
        assertFalse(enumerator.getLastKnownLocations().containsKey(2));
        assertFalse(enumerator.getUnitPaths().containsKey(2));
    }
}
