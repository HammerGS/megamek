/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.Coords;
import megamek.common.enums.MoveStepType;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import org.junit.jupiter.api.Test;

/** Movement geometry common to both renderers, independent of any graphics context. */
class GpuMoveRouteTest {
    private final BoardScene.Unit mover = UnitPlaybackFixture.unit(7, 0);
    private final BoardScene scene = new BoardScene(0, 1, 3, List.of(tile(0), tile(1), tile(2)),
          List.of(mover), List.of(), mover.id(), "MOVEMENT", List.of());
    private final BoardSurface.Cache surfaces = new BoardSurface.Cache();

    private static BoardScene.Tile tile(int row) {
        return BoardScenes.newTile(new Coords(0, row), 0, -1, false, 0, BoardScene.Surface.GRASS, List.of(), List.of());
    }

    private GpuMovePlan.Snapshot plan(List<GpuMovePlan.Step> route, List<GpuMovePlan.Step> hover,
          List<GpuMovePlan.Step> pins, int facing) {
        return new GpuMovePlan.Snapshot(true, true, false, mover.id(), GpuMovePlan.Mode.AUTO, false, "", route, hover,
              pins, route.isEmpty() ? null : route.getLast().coords(), facing, 2, 5, EntityMovementType.MOVE_WALK,
              "", true, 0, 0, true, List.of(), true, true, true, Map.of(), Set.of(), 0, false);
    }

    @Test
    void aJumpHasOneArcAndTheFinalFacingOverridesTheLandingStep() {
        var over = new GpuMovePlan.Step(new Coords(0, 1), 0, 0, 3, GpuMovePlan.Band.JUMP, true);
        var land = new GpuMovePlan.Step(new Coords(0, 2), 0, 0, 3, GpuMovePlan.Band.JUMP, false);
        var move = plan(List.of(over, land), List.of(), List.of(), 0);
        var path = GpuMoveRoute.build(scene, surfaces, move, mover, 9);
        assertEquals(1, path.legs().size());
        assertEquals(2, path.hexes());
        assertEquals(land.coords(), path.ghost().arrival().coords());
        assertEquals(0, path.ghost().arrival().facing());
        assertTrue(path.arrow().tip().y > path.center().y);
        var jump = path.legs().getFirst();
        assertTrue(jump.jump());
        assertEquals(14, jump.strokes().size());
        var crest = jump.strokes().get(6);
        assertEquals(crest.from(), crest.to());
        assertTrue(crest.from().z > Math.max(jump.from().z, jump.to().z) + BoardGeometry.width() / 2);
    }

    @Test
    void theRingReplacesTheRouteHeadingBothAtHomeAndOnLanding() {
        for (var at : List.of(mover.location().coords(), new Coords(0, 2))) {
            var step = new GpuMovePlan.Step(at, 0, 0, 3, GpuMovePlan.Band.JUMP, false);
            var move = plan(List.of(step), List.of(), List.of(), 0);
            var preview = new GpuFacingRing.Preview(mover.id(), at, 2, false, true);
            var path = GpuMoveRoute.build(scene, surfaces, move, mover, Entity.NONE, preview);
            assertNull(path.arrow());
            if (at.equals(mover.location().coords())) {
                assertNull(path.ghost());
            } else {
                assertEquals(2, path.ghost().arrival().facing());
            }
        }
    }

    @Test
    void aimingBeforeTheFirstVectorStepKeepsTheCoastingGhostAndItsEndpoint() {
        var end = new Coords(0, 2);
        var space = new GpuFlight.Space(end, false, "2 S", null, null, false, null, null);
        var flight = GpuHudFixtures.with(new GpuFlight(2, 2, 0, 0, 6, 9, 0), Map.of("space", space));
        var traits = new GpuMovePlan.Traits(false, false, false, 0, false, flight);
        var move = GpuHudFixtures.with(plan(List.of(), List.of(), List.of(), 0),
              Map.of("planner", false, "traits", traits));
        var preview = new GpuFacingRing.Preview(mover.id(), end, 5, false, true);
        var route = GpuMoveRoute.build(scene, surfaces, move, mover, Entity.NONE, preview);
        assertEquals(end, route.ghost().arrival().coords());
        assertEquals(5, route.ghost().arrival().facing());
        assertNull(route.arrow());
    }

    @Test
    void aTurnOnAnUpperFloorKeepsBothVerticalLegsAndThePinnedFloor() {
        var here = mover.location().coords();
        var up = new GpuMovePlan.Step(here, 0, 5, 0, GpuMovePlan.Band.WALK, false);
        var turn = new GpuMovePlan.Step(here, 0, 5, 3, GpuMovePlan.Band.WALK, false);
        var down = new GpuMovePlan.Step(here, 0, 1, 3, GpuMovePlan.Band.BACK, false);
        var move = plan(List.of(up, turn, down), List.of(), List.of(turn), -1);
        var path = GpuMoveRoute.build(scene, surfaces, move, mover, Entity.NONE);
        assertEquals(2, path.legs().size());
        assertEquals(9, path.hexes());
        var descent = path.legs().getLast();
        assertFalse(descent.draped());
        assertEquals(GpuMovePlan.Band.BACK, descent.band());
        assertEquals(4 * BoardGeometry.level(), descent.from().z - descent.to().z, .001f);
        assertTrue(descent.strokes().getFirst().from().z > descent.strokes().getFirst().to().z);
        assertEquals(4 * BoardGeometry.level(), path.pins().getFirst().center().z - path.center().z, .001f);
        assertTrue(path.arrow().tip().y < path.center().y);
    }

    @Test
    void attackApproachStaysVisibleOverItsTargetWithoutCoveringItWithAGhost() {
        var land = new GpuMovePlan.Step(new Coords(0, 2), 0, 0, 3, GpuMovePlan.Band.JUMP, false);
        var dfa = new GpuMoveAttack(mover.id(), 9, land.coords(), 0, "Atlas", MoveStepType.DFA,
              "8+", 42, 17, 11, "9+", 28);
        for (boolean armed : List.of(false, true)) {
            var move = plan(armed ? List.of(land) : List.of(), armed ? List.of() : List.of(land), List.of(), 0);
            var attack = GpuHudFixtures.with(move,
                  Map.of("attacks", new GpuMoveAttack.Options(List.of(dfa), dfa, armed)));
            var drawn = GpuMoveRoute.build(scene, surfaces, attack, mover, 9);
            assertTrue(drawn.legs().getFirst().jump());
            assertEquals(land.coords(), drawn.destination().coords());
            assertNull(drawn.ghost());
        }
    }

    @Test
    void facingOnlyPreviewHasNoArrivalAndDisappearsOverAUnit() {
        var turn = new GpuMovePlan.Step(mover.location().coords(), 0, 0, 3, GpuMovePlan.Band.WALK, false);
        var preview = plan(List.of(), List.of(turn), List.of(), 0);
        var path = GpuMoveRoute.build(scene, surfaces, preview, mover, Entity.NONE);
        assertTrue(path.legs().isEmpty());
        assertNull(path.ghost());
        assertTrue(path.arrow().tip().y < path.center().y);
        assertNull(GpuMoveRoute.build(scene, surfaces, preview, mover, 9));
        var aim = new GpuFacingRing.Preview(mover.id(), mover.location().coords(), 2, false, true);
        assertNull(GpuMoveRoute.build(scene, surfaces, preview, mover, Entity.NONE, aim));
    }
}
