/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;

class BoardWaterWakeTest {
    private static final Coords AT = new Coords(0, 0);

    private static BoardScene pool(boolean frozen) {
        var tile = BoardScenes.newTile(AT, 0, 1, frozen, 0, BoardScene.Surface.ROCK, List.of(), List.of());
        return new BoardScene(0, 1, 1, List.of(tile), List.of(), List.of(), -1, "", List.of());
    }

    private static GpuWaders standing() {
        var unit = new GpuWaders();
        unit.count = 1;
        unit.bodies[0] = BoardGeometry.centerX(AT);
        unit.bodies[1] = BoardGeometry.centerY(AT);
        unit.bodies[2] = unit.shapes[0] = unit.shapes[1] = BoardRelief.metres(2);
        unit.shapes[2] = 1;
        return unit;
    }

    @Test
    void largeHullsReserveTheirCutWithoutPaintingAnOvalUnderIt() {
        var field = new BoardWaterWake();
        var unit = standing();
        unit.multiHex = 1;
        field.update(pool(false), Map.of(), unit, 1, 1, 0, 0, 0);
        var data = field.pixels();
        int covered = 0;
        for (int p = 0; p < data.remaining(); p += 4) {
            assertEquals(0, data.get(p), "Only the hull cut supplies windward foam");
            int alpha = Byte.toUnsignedInt(data.get(p + 3));
            if (alpha != 0) { covered++; }
            assertTrue(alpha < .15f * 255, "No analytic waterline");
        }
        assertTrue(covered > 0);
        unit.begin();
        assertEquals(0, unit.multiHex);
    }

    @Test
    void foamFormsUpwindAndShelterDownwindAndAnUnchangedPoseNeedsNoUpload() {
        var field = new BoardWaterWake();
        var scene = pool(false);
        field.update(scene, Map.of(), new GpuWaders(), 1, 1, 0, 0, 0);
        assertEquals(0, field.width());
        assertTrue(field.dirty.isEmpty());
        var unit = standing();
        field.update(scene, Map.of(), unit, 1, 1, 0, 0, 0);
        assertTrue(field.active());
        assertTrue(field.dirty.width < field.width());
        assertTrue(field.dirty.height < field.height());
        var data = field.pixels();
        assertEquals(4 * field.dirty.width * field.dirty.height, data.remaining());
        int upwind = 0, downwind = 0, band = 0;
        float center = (unit.bodies[0] * field.mapping[0] + field.mapping[2]) * field.width();
        for (int p = 0; p < data.remaining(); p += 4) {
            float x = field.dirty.x + p / 4 % field.dirty.width + .5f;
            if (data.get(p) != 0) { assertTrue(x < center); upwind++; }
            assertEquals(0, data.get(p + 1));
            if (data.get(p + 2) != 0) { assertTrue(x > center); downwind++; }
            if (data.get(p + 3) != 0) { band++; }
        }
        assertTrue(upwind > 0 && downwind > 0 && band > 0);
        field.update(scene.withUnits(List.of()), Map.of(), unit, 1, 1, 0, 0, 0);
        assertTrue(field.active());
        assertTrue(field.dirty.isEmpty());
        field.invalidateUpload();
        field.update(pool(false), Map.of(), unit, 1, 1, 0, 0, 0);
        assertFalse(field.dirty.isEmpty());
        field.update(pool(false), Map.of(), unit, 1, 1, 0, 0, 0);
        assertTrue(field.dirty.isEmpty());
        field.update(pool(true), Map.of(), new GpuWaders(), 1, 1, 0, 0, 0);
        assertCleared(field);
    }

    @Test
    void surfTracksStrongGustsAndKeepsItsPhaseWhenAnotherUnitLeaves() {
        var hull = standing();
        System.arraycopy(hull.bodies, 0, hull.bodies, 4, 4);
        System.arraycopy(hull.shapes, 0, hull.shapes, 4, 4);
        var data = new float[8];
        float previous = 0;
        for (float speed : new float[] { .2f, .3f, .5f, .8f, 1 }) {
            hull.cutParameters(1, speed, 1, 0, 3, data, 0, data, 4);
            assertTrue(data[6] > previous);
            previous = data[6];
            hull.cutParameters(0, speed, 1, 0, 3, data, 0, data, 4);
            assertEquals(previous, data[6]);
        }
        hull.cutParameters(0, 0, 1, 0, 3, data, 0, data, 4);
        assertEquals(0, data[6]);
    }

    @Test
    void aDepartedUnitsWakeCanDriftOutsideItsOriginalFootprintAndClearsOnce() {
        var scene = pool(false);
        var field = new BoardWaterWake();
        var flow = Map.of(AT, new BoardFlow.Current(-BoardRelief.metres(8) / BoardGeometry.width(), 0));
        var unit = standing();
        unit.flows[0] = unit.flows[2] = unit.flows[3] = 1;
        field.update(scene, flow, unit, 0, 1, 0, 0, 0);
        int edge = field.dirty.x + field.dirty.width;
        unit.count = 0;
        // The revision changes after the unit leaves. Advection continues from the old field.
        field.invalidateUpload();
        field.update(pool(false), flow, unit, 0, 1, 0, 1, 1);
        assertTrue(field.active());
        var data = field.pixels();
        int downstream = 0;
        for (int p = 0; p < data.remaining(); p += 4) {
            assertEquals(0, data.get(p + 2));
            assertEquals(0, data.get(p + 3));
            if (data.get(p + 1) != 0 && field.dirty.x + p / 4 % field.dirty.width >= edge) { downstream++; }
        }
        assertTrue(downstream > 0);
        field.update(scene, flow, unit, 0, 1, 0, 31, 30);
        assertCleared(field);
        field.update(scene, flow, unit, 0, 1, 0, 32, 1);
        assertTrue(field.dirty.isEmpty());
    }

    @Test
    void aRewindErasesThePreviousTrailAndMarksTheNewPoseInOneUpload() {
        var scene = pool(false);
        var field = new BoardWaterWake();
        var unit = standing();
        unit.bodies[0] -= BoardRelief.metres(6);
        unit.flows[0] = unit.flows[2] = unit.flows[3] = 1;
        field.update(scene, Map.of(), unit, 0, 1, 0, 50, 0);
        int left = field.dirty.x;
        unit = standing();
        unit.bodies[0] += BoardRelief.metres(6);
        field.clearOnNextUpdate();
        field.update(scene, Map.of(), unit, 0, 1, 0, 0, 0);
        assertTrue(field.active());
        assertTrue(field.dirty.x <= left);
        float center = (BoardGeometry.centerX(AT) * field.mapping[0] + field.mapping[2]) * field.width();
        var data = field.pixels();
        int band = 0;
        for (int p = 0; p < data.remaining(); p += 4) {
            float x = field.dirty.x + p / 4 % field.dirty.width + .5f;
            if (x < center) { assertEquals(0, data.getInt(p)); }
            else if (data.get(p + 3) != 0) { band++; }
        }
        assertTrue(band > 0);
        field.clearOnNextUpdate();
        unit.count = 0;
        field.update(scene, Map.of(), unit, 0, 1, 0, 0, 0);
        assertCleared(field);
    }

    private static void assertCleared(BoardWaterWake field) {
        assertFalse(field.active());
        assertFalse(field.dirty.isEmpty());
        var cleared = field.pixels();
        while (cleared.hasRemaining()) { assertEquals(0, cleared.getInt()); }
    }

    @Test
    void motionFollowsTheUnitAcrossPoseChangesAndIgnoresFullySubmergedModels() {
        var waders = new GpuWaders();
        var scene = pool(false);
        var center = BoardGeometry.center(AT, 0);
        center.z = BoardGeometry.waterZ(scene.tile(AT));
        var first = pose(center);
        waders.begin();
        assertEquals(0, waders.add(scene, Map.of(), 4, first, UnitBounds.world(first), .2f));
        waders.end();
        assertEquals(0, waders.flows[3]);
        var next = pose(center.add(BoardRelief.metres(1), 0, 0));
        waders.begin();
        assertEquals(0, waders.add(scene, Map.of(), 4, next, UnitBounds.world(next), .2f));
        waders.end();
        assertEquals(-1, waders.flows[0], 1e-5f);
        assertEquals(1, waders.flows[3]);
        assertEquals(0, waders.shapes[2], 1e-5f);
        assertEquals(1, waders.shapes[3], 1e-5f);
        assertTrue(waders.shapes[0] > waders.shapes[1]);
        float[] uniforms = new float[12];
        waders.cutParameters(0, .8f, 1, 0, 3, uniforms, 4, uniforms, 8);
        assertEquals(.5f, (center.x - uniforms[4]) * uniforms[6], 1e-5f);
        assertEquals(.5f, (center.y - uniforms[5]) * uniforms[6], 1e-5f);
        assertEquals(1, uniforms[8]);
        assertTrue(uniforms[10] > 0);
        waders.begin();
        assertEquals(0, waders.add(scene, Map.of(), 5, next, UnitBounds.world(next), .05f));
        waders.end();
        assertEquals(0, waders.flows[3]);
        next.transform.setTranslation(center.add(0, 0, -BoardRelief.metres(6)));
        waders.update(scene, Map.of(), List.of(next), List.of(UnitBounds.world(next)), .05f);
        assertEquals(0, waders.count);
    }

    private static GpuUnitInstance pose(Vector3 center) {
        var unit = new GpuUnitInstance(new Model());
        var node = new Node();
        var part = new NodePart();
        part.meshPart = new MeshPart();
        part.meshPart.radius = 16;
        part.meshPart.size = 3;
        part.meshPart.halfExtents.set(10, 4, 3).scl(BoardGeometry.hexScale());
        node.parts.add(part);
        unit.nodes.add(node);
        unit.transform.setToRotation(Vector3.Z, 90).setTranslation(center);
        return unit;
    }
}
