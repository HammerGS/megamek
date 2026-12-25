/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardFlowTest.sampledCurrent;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.common.board.Coords;
import megamek.common.board.RailRoute;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/** Sample the rendered current in texel steps about an actual waterline, including both sides of a chunk seam. */
class GpuWaterObstaclesTest {
    private static final Coords AT = new Coords(6, 4);
    private static final Coords NEXT = AT.translated(3);

    private static BoardScene bridge(boolean pillars) {
        return BoardScenes.scene(at -> {
            if (at.equals(AT) || at.equals(NEXT)) {
                var tile = BridgeScenes.deckTile(at, 9, true, 3);
                return pillars && at.equals(NEXT) ? BridgeScenes.pillared(tile) : tile;
            }
            return BoardScenes.tile(at, BoardScene.Surface.GRASS, 0, 1, 0);
        });
    }

    private static BoardScene rocks(BoardScene.Feature... rocks) {
        return BoardScenes.scene(at -> BoardScenes.newTile(at, 0, 1, false, 0, BoardScene.Surface.GRASS,
              at.equals(AT) ? List.of(rocks) : List.of(), List.of()));
    }

    private static BoardScene.Feature boulder(float offset, float turn, float height) {
        return new BoardScene.Feature("rough-boulder", 0, offset, turn, 2.1f, height, 0,
              BoardScene.FeatureKind.BOULDER);
    }

    private static WaterField field(BoardScene scene, Coords at, float flow) {
        var currents = new HashMap<Coords, BoardFlow.Current>();
        if (flow != 0) {
            for (var tile : scene.tiles()) { currents.put(tile.coords(), new BoardFlow.Current(-flow, 0)); }
        }
        return WaterField.prepare(scene, currents, Map.of(at, new BoardSurface(scene, scene.tile(at))));
    }

    private static Vector2 at(WaterField field, Vector3 point, float x, float y) {
        return sampledCurrent(field, point.cpy().add(x * field.spacing(), y * field.spacing(), 0));
    }

    @Test
    void aConnectedHullHasOneExteriorAndOnlyAtTheWaterline() {
        for (int foot : new int[] { 0, 3, 5 }) {
            var scene = BoardScenes.scene(at -> {
                if (!at.equals(AT) && !at.equals(NEXT)) {
                    return BoardScenes.tile(at, BoardScene.Surface.GRASS, 0, 4, 0);
                }
                int exits = at.equals(AT) ? 8 : 1;
                var feature = new BoardScene.Feature(BoardFeatures.MOBILE_STRUCTURE, 0, 0, 0, 1, 3, foot,
                      BoardScene.FeatureKind.BUILDING, exits, false);
                var cover = new BoardScene.Cover(0, false, 2, exits, 40, 0, 2);
                return new BoardScene.Tile(at, BoardScene.Tile.Ground.plain(0, 4, BoardScene.Surface.GRASS),
                      List.of(feature), cover, true, false, List.of(), null, null, BoardFireSmoke.NONE, false, null);
            });
            var pools = new WaterField.Pools(scene, Map.of(), Map.of());
            var middle = BoardGeometry.center(AT, 0).lerp(BoardGeometry.center(NEXT, 0), .5f);
            float[] sample = new float[4];
            for (float offset : new float[] { -.25f, 0, .25f }) {
                pools.sample(middle.x, middle.y + offset * BoardGeometry.height(), sample);
                if (foot == 3) {
                    assertTrue(sample[0] < -.12f, "No water or foam on the shared side");
                } else {
                    assertTrue(sample[0] > .3f, "A submerged or raised body leaves open water");
                }
            }
            pools.sample(middle.x + .48f * BoardGeometry.width(), middle.y, sample);
            assertTrue(sample[0] > 0, "Keep the water in the recess between the two hexes");
            if (foot == 3) { assertTrue(sample[0] < .25f, "Follow the exposed wall"); }
        }
    }

    @Test
    void theOutsideOfABendStaysFasterEvenWhenTheRiverReverses() {
        for (int sign : new int[] { -1, 1 }) {
            for (int turn : new int[] { -1, 0, 1 }) {
                var channel = new GpuWaterObstacles(31, 31);
                byte[] water = new byte[31 * 31 * 4];
                for (int y = -15; y <= 15; y++) {
                    for (int x = -15; x <= 15; x++) {
                        int i = (y + 15) * 31 + x + 15;
                        water[4 * i] = (byte) (255 - 17 * Math.abs(y));
                        water[4 * i + 1] = 64;
                        water[4 * i + 2] = (byte) (128 + 16 * sign);
                        water[4 * i + 3] = (byte) (128 + sign * turn * x);
                        if (x == 1) { channel.drain[i] = 1; }
                    }
                }
                channel.route(water);
                for (int side : new int[] { -1, 0, 1 }) {
                    int p = ((15 + side * 3) * 31 + 15) * 4;
                    int forward = sign * (Byte.toUnsignedInt(water[p + 2]) - 128);
                    if (turn * side < 0) { assertTrue(forward > 17, "Faster outside"); }
                    else if (turn * side > 0) { assertTrue(forward < 15, "Quieter inside"); }
                    else { assertEquals(16, forward, "Straight reach or centreline"); }
                    assertEquals(128, Byte.toUnsignedInt(water[p + 3]));
                    assertEquals(128 + 16 * sign, Byte.toUnsignedInt(water[p + 6]), "Leave the lip alone");
                }
            }
        }
    }

    @Test
    void flowSpeedsUpOverASubmergedBarAndRecoversInDeepWater() {
        var channel = new GpuWaterObstacles(31, 15);
        byte[] water = new byte[31 * 15 * 4];
        for (int i = 0; i < water.length / 4; i++) {
            water[i * 4] = (byte) 255;
            water[i * 4 + 1] = (byte) (Math.abs(i % 31 - 15) <= 2 ? 32 : 96);
            water[i * 4 + 2] = (byte) 148;
            water[i * 4 + 3] = (byte) 128;
        }
        channel.route(water);
        int center = (7 * 31 + 15) * 4;
        assertTrue(Byte.toUnsignedInt(water[center + 2]) > 150);
        for (int side : new int[] { -1, 1 }) {
            assertEquals(148, Byte.toUnsignedInt(water[center + side * 9 * 4 + 2]));
        }
        assertEquals(32, water[center + 1], "Keep the optical depth");
    }

    @Test
    void aShaftSplitsTheStreamAndShedsOpposingEddiesWhicheverWayItRuns() {
        var scene = bridge(true);
        var center = BoardGeometry.center(AT, 0).lerp(BoardGeometry.center(NEXT, 0), .5f);
        // The shaft is a wall along the stream, its noses four texels up and down from the joint.
        int nose = 4;
        for (int sign : new int[] { -1, 1 }) {
            var water = field(scene, AT, sign * .11f);
            float free = sign * at(water, center, -(nose + 9) * sign, 0).x;
            assertEquals(14, free, 1);
            for (int along = 1 - nose; along < nose; along++) {
                assertEquals(0, at(water, center, along, 0).len(), .01, "No current through the shaft");
            }
            for (int side : new int[] { -1, 1 }) {
                assertTrue(at(water, center, -(nose + 2) * sign, side).y * side > 1, "Split on approach");
                assertTrue(at(water, center, 0, 2 * side).x * sign > free * 1.1f, "Speed up on both flanks");
                assertTrue(at(water, center, (nose + 2) * sign, .65f * side).y * side > 1, "Roll back out");
                assertTrue(at(water, center, (nose + 5) * sign, 1.5f * side).y * side < 0, "Turn in downstream");
            }
            assertTrue(at(water, center, (nose + 2) * sign, 0).x * sign < -1, "Return flow in the lee");
            assertEquals(free, at(water, center, (nose + 9) * sign, 0).x * sign, 1, "Rejoin the river");
        }
    }

    @Test
    void theWakeReturnsAtMostAQuarterOfTheIncomingSpeed() {
        var center = BoardGeometry.center(AT, 0);
        for (int angle : new int[] { 0, 24, 90 }) {
            var scene = rocks(boulder(0, angle, 1.85f));
            for (float speed : new float[] { .11f, -.18f }) {
                var water = field(scene, AT, speed);
                float sign = Math.signum(speed);
                float free = sign * at(water, center, -10 * sign, 0).x;
                float peakReturn = 0, centerReturn = 0;
                for (int x = 1; x <= 9; x++) {
                    for (int y = -4; y <= 4; y++) {
                        float along = sign * at(water, center, x * sign, y).x;
                        peakReturn = Math.max(peakReturn, -along);
                        // The exposed outline moves the pocket along the centreline as the rock turns.
                        if (y == 0 && x <= 6) { centerReturn = Math.max(centerReturn, -along); }
                    }
                }
                assertTrue(centerReturn > 1, "Missing return flow directly behind the rock at " + angle);
                assertEquals(free, sign * at(water, center, 12 * sign, 0).x, 1, "Rejoin the river");
                // Allow one velocity code for quantization and filtering at the waterline.
                assertTrue(peakReturn <= free * .25f + 1,
                      "Return speed " + peakReturn + " in a current of " + free + " past a rock at " + angle);
            }
        }
    }

    @Test
    void aThinMaglevPierBetweenTexelCentresStillDivertsTheCurrent() {
        var scene = BoardScenes.scene(at -> at.equals(AT) || at.equals(NEXT)
              ? BridgeScenes.routeTile(at, true, RailRoute.Kind.MAGLEV, 3, 9, true, 0)
              : BoardScenes.tile(at, BoardScene.Surface.GRASS, 0, 1, 0));
        var center = BoardGeometry.center(AT, 0).lerp(BoardGeometry.center(NEXT, 0), .5f);
        var water = field(scene, AT, .11f);
        assertTrue(at(water, center, 0, 0).len() < 3);
        assertTrue(at(water, center, 0, 2).x > 15);
        assertTrue(at(water, center, 3, 0).x < 0);
    }

    @Test
    void theJointAgreesAcrossChunksAndRemovingThePierClearsItsWake() {
        var scene = bridge(true);
        var center = BoardGeometry.center(AT, 0).lerp(BoardGeometry.center(NEXT, 0), .5f);
        var north = field(scene, AT, .11f);
        var south = field(scene, NEXT, .11f);
        var deck = field(bridge(false), AT, .11f);
        var lake = field(scene, AT, 0);
        for (int x = -8; x <= 8; x++) {
            for (int y = -3; y <= 3; y++) {
                assertEquals(at(north, center, x, y), at(south, center, x, y));
                assertEquals(14, at(deck, center, x, y).x, .01, "An unsupported deck leaves the stream open");
                assertEquals(0, at(lake, center, x, y).len(), .01, "Still water must stay still");
            }
        }
    }

    @Test
    void onlyExposedRockDivertsTheSurfaceAndAClosePairAcceleratesTheGap() {
        var center = BoardGeometry.center(AT, 0);
        var under = field(rocks(boulder(0, 24, .35f)), AT, .11f);
        var single = field(rocks(boulder(0, 24, 1.85f)), AT, .11f);
        var pair = field(rocks(boulder(-15, 24, 1.85f), boulder(16, 105, 1.8f)), AT, .11f);
        assertEquals(14, at(under, center, 0, 0).x, .01, "A submerged rock leaves the surface open");
        assertEquals(0, at(single, center, 0, 0).len(), .01);
        for (int side : new int[] { -1, 1 }) {
            assertTrue(at(single, center, -4, side).y * side > 1);
            assertTrue(at(single, center, 0, 3 * side).x > 15);
        }
        float inlet = at(pair, center, -10, 0).x;
        float throat = at(pair, center, 0, 0).x;
        assertTrue(throat > 1.25f * inlet && throat <= 2 * inlet, "Bounded jet through the opening");
        assertEquals(inlet, at(pair, center, 10, 0).x, 1);
    }
}
