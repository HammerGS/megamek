/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;

import megamek.common.board.Coords;
import megamek.common.game.GameTurn;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class GpuSelectionPlaybackTest {
    @Test
    void aShutDownMekKeepsItsRingThroughTerrainUntilItActs() throws Exception {
        try (var fixture = GpuBoardFixture.create()) {
            var marks = new GpuBoardMarks();
            var state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            SwingUtilities.invokeAndWait(() -> {
                fixture.entity.setProne(true);
                fixture.entity.setShutDown(true);
                fixture.game.setTurnVector(List.of(new GameTurn(fixture.player.getId())));
                fixture.game.setTurnIndex(0, fixture.player.getId());
            });
            for (boolean done : List.of(false, true)) {
                SwingUtilities.invokeAndWait(() -> {
                    fixture.entity.setDone(done);
                    fixture.source.refresh();
                });
                var frame = fixture.source.takeFrame();
                state.update(frame.status(), GpuUnitRecord.Snapshot.EMPTY, false);
                marks.update(frame, state, false, Entity.NONE);
                assertEquals(Entity.NONE, marks.acting());
                List<Float> hidden = new ArrayList<>();
                marks.draw(true, unit -> new UnitFootprint.Pose(unit, new Vector3(), 0),
                      (a, b, c, color, opacity) -> hidden.add(opacity));
                assertEquals(done, hidden.isEmpty());
                assertTrue(hidden.stream().allMatch(opacity -> opacity > 0));
            }
        }
    }

    @Test
    void selectionRingTravelsWithTheModelInsteadOfAppearingAtItsDestination() {
        var start = UnitPlaybackFixture.unit(1, 0);
        var end = UnitPlaybackFixture.unit(1, 4);
        var motion = new UnitMotion(start.location());
        motion.append(List.of(start.location(), end.location()), EntityMovementType.MOVE_WALK, 0);
        motion.advance(motion.remainingSeconds() * .4, 1);
        var position = motion.position().cpy();
        var ring = new UnitFootprint.Pose(end, position, motion.facing());
        var center = center(ring, end.location().coords());
        assertTrue(center.epsilonEquals(position.cpy().add(0, 0, .5f), .001f));
        assertTrue(center.dst(motion.destination()) > BoardGeometry.HEIGHT);
        position.setZero();
        assertTrue(center.epsilonEquals(center(ring, end.location().coords()), .001f), "The frame pose owns its position");
    }

    @Test
    void multihexSelectionTurnsWithTheSameModelPoseAndPreservesCapturedOccupancy() {
        var origin = new Coords(4, 4);
        var front = origin.translated(0);
        var footprint = List.of(origin, front);
        var unit = new BoardScene.Unit(1, -1, "Large unit", new BoardScene.Waypoint(origin, 0, 0), null, false,
              null, 3, false, null, 0, footprint);
        var position = new Vector3(300, 400, 50);
        var ring = new UnitFootprint.Pose(unit, position, 90);
        assertTrue(center(ring, origin).epsilonEquals(new Vector3(300, 400, 50.5f), .001f));
        assertTrue(center(ring, front).epsilonEquals(new Vector3(300 + BoardGeometry.HEIGHT, 400, 50.5f), .001f));
        assertEquals(footprint, unit.footprint());
        assertEquals(origin, unit.location().coords());
        assertEquals(new Vector3(300, 400, 50), position);
    }

    private static Vector3 center(UnitFootprint.Pose ring, Coords occupied) {
        Vector3 sum = new Vector3();
        for (int corner = 0; corner < 6; corner++) {
            sum.add(ring.outlinePoint(occupied, corner));
        }
        return sum.scl(1f / 6);
    }
}
