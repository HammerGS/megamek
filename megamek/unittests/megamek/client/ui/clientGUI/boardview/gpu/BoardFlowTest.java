/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.junit.jupiter.api.Test;

class BoardFlowTest {
    @Test
    void aFlatLakeStaysStillAndALevelEdgeRiverRunsToItsEndOnTheLowestGround() {
        Map<Coords, Integer> water = new HashMap<>();
        for (int y = 0; y < 12; y++) { water.put(new Coords(2, y), 0); }
        Coords lake = new Coords(8, 6);
        for (int x = 6; x <= 10; x++) {
            for (int y = 4; y <= 8; y++) {
                if (lake.distance(new Coords(x, y)) <= 2) { water.put(new Coords(x, y), 0); }
            }
        }
        var level = BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of()));
        assertTrue(level.keySet().stream().allMatch(coords -> coords.getX() == 2), "A closed lake must not drift");
        for (int y = 1; y < 11; y++) {
            assertDownstream(level.get(new Coords(2, y)), new Coords(2, y), new Coords(2, y + 1));
        }
        Map<Coords, Integer> land = new HashMap<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 9; y < 12; y++) { land.put(new Coords(x, y), 2); }
        }
        var north = BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of(), land));
        for (int y = 1; y < 11; y++) {
            assertDownstream(north.get(new Coords(2, y)), new Coords(2, y), new Coords(2, y - 1));
        }
    }

    @Test
    void aDryEditTwoHexesFromTheMouthInvalidatesTheWholeRiversCurrent() {
        Map<Coords, Integer> water = new HashMap<>();
        for (int y = 0; y < 12; y++) { water.put(new Coords(2, y), 0); }
        var before = scene(12, 12, water, Map.of(), Set.of());
        Coords bank = new Coords(4, 11), beyond = new Coords(5, 11), inland = new Coords(3, 6);
        var raised = scene(12, 12, water, Map.of(), Set.of(), Map.of(bank, 2));
        Coords middle = new Coords(2, 5);
        assertDownstream(BoardFlow.calculate(before).get(middle), middle, new Coords(2, 6));
        assertDownstream(BoardFlow.calculate(raised).get(middle), middle, new Coords(2, 4));
        assertTrue(TerrainEdits.changesFlow(raised, before.tile(bank), raised.tile(bank)));
        assertTrue(TerrainEdits.changesFlow(before, raised.tile(bank), before.tile(bank)));

        var other = scene(12, 12, water, Map.of(), Set.of(), Map.of(beyond, 2, inland, 2));
        assertFalse(TerrainEdits.changesFlow(other, before.tile(beyond), other.tile(beyond)));
        assertFalse(TerrainEdits.changesFlow(other, before.tile(inland), other.tile(inland)));
    }

    @Test
    void anAuthorsCurrentTurnsALevelRiverTowardsTheMouthDownstreamOfIt() {
        Map<Coords, Integer> water = new HashMap<>();
        for (int y = 0; y < 12; y++) { water.put(new Coords(2, y), 0); }
        // Left to itself this river runs south (the tie rule). One hex's current leaving by its north side turns it.
        var north = BoardFlow.calculate(
              scene(12, 12, water, Map.of(), Set.of(), Map.of(), Map.of(new Coords(2, 7), 0)));
        for (int y = 1; y < 11; y++) {
            assertDownstream(north.get(new Coords(2, y)), new Coords(2, y), new Coords(2, y - 1));
        }
    }

    @Test
    void aWideLevelRiverRunsThroughFromMouthToMouthAndWaterFiveHexesWideIsALake() {
        Map<Coords, Integer> water = new HashMap<>();
        for (int y = 0; y < 12; y++) {
            for (int x = 4; x <= 6; x++) { water.put(new Coords(x, y), 0); }
        }
        var river = BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of()));
        for (int y = 1; y < 11; y++) {
            for (int x = 4; x <= 6; x++) {
                Coords coords = new Coords(x, y);
                assertTrue(river.containsKey(coords), "The river's middle runs too at " + coords);
                assertTrue(velocity(river.get(coords)).dot(direction(coords, new Coords(x, y + 2))) > .3f,
                      "Every hex heads for the southern mouth at " + coords);
            }
        }
        for (int y = 0; y < 12; y++) {
            water.put(new Coords(3, y), 0);
            water.put(new Coords(7, y), 0);
        }
        assertTrue(BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of())).isEmpty(),
              "Water five hexes wide keeps a lake's waves");
    }

    @Test
    void aCoastClippedToOneRowStaysStillWhileANarrowInletFeedsTheSameBasin() {
        Map<Coords, Integer> water = new HashMap<>();
        for (int x = 5; x < 12; x++) {
            for (int y = 5; y < 12; y++) { water.put(new Coords(x, y), 0); }
        }
        for (int x = 1; x < 5; x++) { water.put(new Coords(x, 11), 0); }
        for (int y = 0; y < 5; y++) { water.put(new Coords(8, y), 0); }

        var currents = BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of()));
        assertDownstream(currents.get(new Coords(8, 1)), new Coords(8, 1), new Coords(8, 2));
        for (int x = 1; x < 12; x++) {
            assertFalse(currents.containsKey(new Coords(x, 11)), "The southern edge opens to the sea at " + x);
        }
    }

    @Test
    void aLevelEdgeRiverFeedsTheWiderLakeButElevationTakesPriority() {
        Map<Coords, Integer> water = new HashMap<>();
        Coords center = new Coords(6, 8);
        for (int x = 3; x <= 9; x++) {
            for (int y = 5; y <= 11; y++) {
                Coords coords = new Coords(x, y);
                if (center.distance(coords) <= 2) { water.put(coords, 0); }
            }
        }
        for (int y = 0; y < 6; y++) { water.put(new Coords(6, y), 0); }
        // A bay on the lake's far side, two hexes long: no part of the river that enters at the edge.
        Coords bay = new Coords(6, 12);
        water.put(new Coords(6, 11), 0);
        water.put(bay, 0);
        for (BoardLiquid liquid : List.of(BoardLiquid.WATER, new BoardLiquid(BoardLiquid.Kind.MAGMA, "", 0))) {
            Map<Coords, BoardLiquid> types = new HashMap<>();
            water.keySet().forEach(coords -> types.put(coords, liquid));
            var towardLake = BoardFlow.calculate(scene(13, 14, water, types, Set.of()));
            for (int y = 0; y < 5; y++) {
                assertDownstream(towardLake.get(new Coords(6, y)), new Coords(6, y), new Coords(6, y + 1));
            }
            assertFalse(towardLake.containsKey(center), "An incoming river must not translate the whole lake");
            assertFalse(towardLake.containsKey(bay), "Only the river runs: the lake's bay stays still");
            water.put(new Coords(6, 0), -2);
            var downhill = BoardFlow.calculate(scene(13, 14, water, types, Set.of()));
            for (int y = 1; y < 5; y++) {
                assertDownstream(downhill.get(new Coords(6, y)), new Coords(6, y), new Coords(6, y - 1));
            }
            water.put(new Coords(6, 0), 0);
        }
    }

    @Test
    void domeVentInletsFeedAllThreeBranchesForLavaAndWater() {
        BoardScene lava = BoardScenes.scene(new File("data/boards/Map Pack Volcanic/16x17 Dome Vent 1.board"));
        assertEquals(59, lava.tiles().stream().filter(tile -> tile.liquid().molten()).count());
        for (BoardScene scene : List.of(lava, BoardWaterfallTest.withWater(lava))) {
            var currents = BoardFlow.calculate(scene);
            var field = new GpuWaterShader.Pools(scene, currents, new HashMap<>(), scene.tile(new Coords(14, 8)).liquid().molten());
            // User-marked arms: 1509 -> 1608, 1305 -> 1404 -> 1403, and 0805 -> 0706 -> 0606.
            for (Coords[] reach : List.of(
                  new Coords[] { new Coords(14, 8), new Coords(15, 7) },
                  new Coords[] { new Coords(13, 3), new Coords(13, 2) },
                  new Coords[] { new Coords(7, 4), new Coords(6, 5) },
                  new Coords[] { new Coords(6, 5), new Coords(5, 5) })) {
                assertDownstream(currents.get(reach[0]), reach[0], reach[1]);
                var at = BoardGeometry.center(reach[0], scene.tile(reach[0]).elevation());
                float[] sample = new float[4];
                field.sample(at.x, at.y, sample);
                assertTrue(new Vector2(sample[1], sample[2]).nor().dot(direction(reach[0], reach[1])) > .7f,
                      "The continuous render field must preserve the branch direction at " + reach[0]);
            }
            // The main descents still travel from their higher hex into the lower one.
            for (Coords[] reach : List.of(
                  new Coords[] { new Coords(13, 10), new Coords(13, 9) },
                  new Coords[] { new Coords(11, 6), new Coords(11, 5) },
                  new Coords[] { new Coords(14, 12), new Coords(14, 11) })) {
                assertTrue(scene.tile(reach[0]).elevation() > scene.tile(reach[1]).elevation());
                assertDownstream(currents.get(reach[0]), reach[0], reach[1]);
            }
        }
    }

    @Test
    void bothLiquidsCrossTheWideDomeVentJunctionAndFeedBothArms() {
        BoardScene scene = BoardScenes.scene(new File("data/boards/Map Pack Volcanic/16x17 Dome Vent 1.board"));
        assertJunctionFlow(scene, true, .025f);
        assertJunctionFlow(BoardWaterfallTest.withWater(scene), false, .1f);
    }

    private static void assertJunctionFlow(BoardScene scene, boolean molten, float speed) {
        var currents = BoardFlow.calculate(scene);
        var field = new GpuWaterShader.Pools(scene, currents, Map.of(), molten);
        // Both sides of the fork used to stop completely in the level-3 basin.
        for (List<Coords> path : List.of(
              List.of(new Coords(12, 10), new Coords(12, 9), new Coords(11, 9), new Coords(10, 9)),
              List.of(new Coords(13, 9), new Coords(13, 8), new Coords(14, 8), new Coords(15, 7)))) {
            for (int i = 1; i < path.size(); i++) {
                Coords from = path.get(i - 1), to = path.get(i);
                Vector2 heading = direction(from, to);
                var a = BoardGeometry.center(from, scene.tile(from).elevation());
                var b = BoardGeometry.center(to, scene.tile(to).elevation());
                var values = new float[4];
                var previous = new Vector2();
                // A shallow feeder tapers across one metre at the foot of its drop. Sample every 5 cm
                // to distinguish that smooth deceleration from a step at a section boundary.
                int intervals = molten ? 32 : 512;
                for (int step = 0; step <= intervals; step++) {
                    var at = a.cpy().lerp(b, step / (float) intervals);
                    field.sample(at.x, at.y, values);
                    var current = new Vector2(values[1], values[2]);
                    assertTrue(current.dot(heading) > .2f * speed, "Stalled branch at " + from + " toward " + to);
                    if (step > 0) {
                        assertTrue(previous.dst(current) < .16f * speed,
                              "Abrupt current change at " + from + " toward " + to);
                    }
                    previous = current;
                }
            }
        }
    }

    @Test
    void aLavaParcelCanTraceAcrossTheJunctionFromEitherChunk() {
        BoardScene scene = BoardScenes.scene(new File("data/boards/Map Pack Volcanic/16x17 Dome Vent 1.board"));
        var currents = BoardFlow.calculate(scene);
        Coords upper = new Coords(12, 9), lower = new Coords(12, 10);
        var a = GpuWaterShader.Field.prepare(scene, currents,
              Map.of(upper, new BoardSurface(scene, scene.tile(upper))), true);
        var b = GpuWaterShader.Field.prepare(scene, currents,
              Map.of(lower, new BoardSurface(scene, scene.tile(lower))), true);
        // Trace at the common edge, including the far taps needed by bilinear interpolation.
        float x = BoardGeometry.centerX(upper), y = (BoardGeometry.centerY(upper) + BoardGeometry.centerY(lower)) / 2;
        float reach = BoardRelief.metres(16.2f);
        for (int row = (int) Math.floor((y - reach) / a.spacing() - .5f);
              row <= Math.ceil((y + reach) / a.spacing() - .5f); row++) {
            for (int col = (int) Math.floor(x / a.spacing()) - 4; col <= Math.floor(x / a.spacing()) + 4; col++) {
                int first = fieldIndex(a, col, row), second = fieldIndex(b, col, row);
                assertTrue(Arrays.equals(a.pixels(), first, first + 4, b.pixels(), second, second + 4),
                      "The sampled river must continue identically on either side of the edge");
            }
        }
    }

    private static int fieldIndex(GpuWaterShader.Field.Prepared field, int col, int row) {
        int x = col - field.firstX(), y = row - field.firstY();
        assertTrue(x >= 0 && x < field.width() && y >= 0 && y < field.height(), "Trace left the current field");
        return 4 * (y * field.width() + x);
    }

    @Test
    void theWaterfallRiverRunsFromTheNorthEdgePastTheBridgeToTheSouthEdge() throws Exception {
        var scene = BoardScenes.capturedScene("unofficial/Lanceman/16x17 Waterfall.board");
        var currents = BoardFlow.calculate(scene);
        var surfaces = new HashMap<Coords, BoardSurface>();
        for (var tile : scene.tiles()) {
            if (!tile.liquid().present()) { continue; }
            var at = tile.coords();
            var flow = currents.get(at);
            assertTrue(flow != null && flow.v() < 0, "Missing southward current at " + at);
            surfaces.put(at, new BoardSurface(scene, tile));
        }
        // Check the rendered field too, including the wide pools beyond the local pull of the falls.
        var field = GpuWaterShader.Field.prepare(scene, GpuWaterShader.surfaceCurrents(scene, currents), surfaces);
        for (int row : new int[] { 1, 2, 3, 7, 9, 12, 14, 16, 17 }) {
            var at = new Coords(7, row - 1);
            var flow = sampledCurrent(field, BoardGeometry.center(at, 0));
            assertTrue(flow.y < -6 && -flow.y > Math.abs(flow.x), "Lost the channel at " + at + ": " + flow);
        }
        var exit = velocity(currents.get(new Coords(7, 16)));
        assertTrue(Math.abs(exit.x) < .2f, "The last row must not turn toward a missing diagonal: " + exit);
    }

    @Test
    void anInletAtTheMapEdgeCannotDoubleAsTheLakesOutlet() {
        Map<Coords, Integer> water = new HashMap<>();
        var center = new Coords(6, 2);
        for (Coords at : center.allAtDistanceOrLess(2)) {
            if (at.getY() > 0 || at.getX() == center.getX()) { water.put(at, 0); }
        }
        var upstream = new Coords(5, 0);
        water.put(upstream, 1);
        assertEquals(Set.of(upstream), BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of())).keySet());
    }

    @Test
    void aThreeWayFallSplitsWithoutSwingingTheApproachTowardsOneLip() throws Exception {
        var scene = BoardScenes.capturedScene("unofficial/Lanceman/16x17 Waterfall.board");
        var at = new Coords(6, 4);
        var surface = new BoardSurface(scene, scene.tile(at));
        assertEquals(3, surface.waterfalls.size());
        var field = GpuWaterShader.Field.prepare(scene, GpuWaterShader.surfaceCurrents(scene, BoardFlow.calculate(scene)),
              Map.of(at, surface));
        var center = BoardGeometry.center(at, 5);
        float step = field.spacing();
        // 0705 is fed from the north. Its left and right arms must separate gradually on the way south.
        for (int row = 0; row <= 5; row++) {
            var approach = sampledCurrent(field, center.cpy().add(0, row * step, 0));
            assertTrue(-approach.y > 2 * Math.abs(approach.x), "Sideways approach at row " + row + ": " + approach);
        }
        for (int side : new int[] { -1, 1 }) {
            var shoulder = center.cpy().add(side * 3 * step, 0, 0);
            var flow = sampledCurrent(field, shoulder);
            assertTrue(flow.x * side > 3 && flow.y < -8, "The near branch draws its own shoulder: " + flow);
            for (int row = 1; row <= 6; row++) {
                var upstream = sampledCurrent(field, shoulder.add(0, step, 0));
                assertTrue(upstream.dst(flow) < 10, "Sharp turn between " + upstream + " and " + flow);
                flow = upstream;
            }
        }
    }

    @Test
    void lagomortisDrawsWaterTowardsEveryNearbyDropEvenWithinOneHex() throws Exception {
        var scene = BoardScenes.capturedScene("buildingsnobasement/lagomortis.board");
        var currents = GpuWaterShader.surfaceCurrents(scene, BoardFlow.calculate(scene));
        // 4037 spills on five sides. 4336 also feeds the steep chute to 4235 between two falls.
        // 4243 and 4344 put grades and free falls in competition around a single source.
        for (var at : List.of(new Coords(39, 36), new Coords(42, 35), new Coords(41, 42), new Coords(42, 43))) {
            var source = new BoardSurface(scene, scene.tile(at));
            var field = GpuWaterShader.Field.prepare(scene, currents, Map.of(at, source));
            var center = BoardGeometry.center(at, 0);
            int outlets = 0;
            for (int edge = 0; edge < 6; edge++) {
                var to = at.translated(BoardGeometry.edgeDirection(edge));
                if (!source.mouth(edge) || scene.tile(to).elevation() >= source.tile.elevation()) { continue; }
                outlets++;
                var rim = source.waterBoundary(edge);
                var downhill = BoardGeometry.center(to, 0).sub(center).nor();
                BoardSurface.Crest lip = null;
                for (var side : source.waterfalls) {
                    if (side.edge() == edge) { lip = source.crest(side); }
                }
                for (float s : new float[] { .12f, .25f, .5f, .75f, .88f }) {
                    var target = lip == null ? new Vector3(rim.getFirst()).lerp(rim.getLast(), s) : lip.point(s);
                    var normal = lip == null ? downhill : lip.normal(s);
                    for (float t : new float[] { .5f, .6875f, .875f, 1 }) {
                        var p = new Vector3(center).lerp(target, t);
                        var flow = sampledCurrent(field, p);
                        assertTrue(flow.dot(normal.x, normal.y) > 0,
                              "Reversed current from " + at + " to " + to + " at " + p + " along " + flow);
                    }
                }
            }
            assertTrue(outlets >= 5);
            if (at.equals(new Coords(42, 35))) {
                // Both shoulders bend away from the centreline. Project onto the actual local
                // descent, since an apparently downstream arrow can still climb one of these faces.
                var step = BoardGeometry.center(new Coords(41, 34), 0).sub(center).scl(.25f);
                for (int sign : new int[] { -1, 1 }) {
                    var p = new Vector3(center).add(step).add(sign * step.y, -sign * step.x, 0);
                    float d = field.spacing();
                    float dx = source.waterHeight(p.x - d, p.y) - source.waterHeight(p.x + d, p.y);
                    float dy = source.waterHeight(p.x, p.y - d) - source.waterHeight(p.x, p.y + d);
                    assertTrue(sampledCurrent(field, p).dot(dx, dy) > 0, "Uphill on the shoulder at " + p);
                }
            }
        }
    }

    /** Bilinear filtering of the two signed bytes, including slope steering and bank drag. */
    static Vector2 sampledCurrent(GpuWaterShader.Field.Prepared field, Vector3 p) {
        float x = p.x / field.spacing() - .5f, y = p.y / field.spacing() - .5f;
        int col = (int) Math.floor(x), row = (int) Math.floor(y);
        Vector2 velocity = new Vector2();
        for (int r = row; r <= row + 1; r++) {
            for (int c = col; c <= col + 1; c++) {
                int i = fieldIndex(field, c, r);
                float weight = (1 - Math.abs(c - x)) * (1 - Math.abs(r - y));
                velocity.x += weight * (Byte.toUnsignedInt(field.pixels()[i + 2]) - 128);
                velocity.y += weight * (Byte.toUnsignedInt(field.pixels()[i + 3]) - 128);
            }
        }
        return velocity;
    }

    @Test
    void waterSlidesAlongTheDamEvenWhereTheChannelDescends() throws Exception {
        var scene = BoardScenes.capturedScene("unofficial/Cakefish/General/50x50  A Dam'd Shame.board");
        Coords high = new Coords(26, 20), low = new Coords(25, 19);
        var upper = new BoardSurface(scene, scene.tile(high));
        var lower = new BoardSurface(scene, scene.tile(low));
        var field = GpuWaterShader.Field.prepare(scene, GpuWaterShader.surfaceCurrents(scene, BoardFlow.calculate(scene)),
              Map.of(high, upper, low, lower));
        // Follow the fitted wall across the one-level drop from 2721 to 2620, including
        // texels just inside the concrete. They contribute to filtering at the waterline.
        var a = upper.waterBoundary(4).getLast();
        var b = lower.waterBoundary(3).getFirst();
        var along = new Vector2(b.x - a.x, b.y - a.y);
        float length = along.len();
        along.nor();
        for (float step = 0; step < length; step += field.spacing() * .5f) {
            int x = (int) Math.floor((a.x + step * along.x) / field.spacing());
            int y = (int) Math.floor((a.y + step * along.y) / field.spacing());
            int at = fieldIndex(field, x, y);
            float distance = along.y * ((x + .5f) * field.spacing() - a.x)
                  - along.x * ((y + .5f) * field.spacing() - a.y);
            int shore = Byte.toUnsignedInt(field.pixels()[at]);
            assertEquals(distance / BoardGeometry.width(), (shore / 255f - .5f) * .8f, .002,
                  "The wall separates wet and dry even beside the slope");
            var current = new Vector2(Byte.toUnsignedInt(field.pixels()[at + 2]) - 128,
                  Byte.toUnsignedInt(field.pixels()[at + 3]) - 128);
            assertTrue(along.dot(current) > 8, "The current must keep moving downstream");
            assertEquals(0, along.crs(current), 1.1, "Wall-normal flow stays within one quantisation step");
        }
    }

    @Test
    void lavaFlowsFromTheOpenChannelToBothCoolingFronts() {
        int contacts = 0;
        for (int map : new int[] { 1, 2 }) {
            var scene = BoardScenes.scene("Map Pack Volcanic/16x17 Laze Plumes " + map + ".board");
            var surfaces = new HashMap<Coords, BoardSurface>();
            for (var tile : scene.tiles()) {
                if (tile.liquid().molten()) { surfaces.put(tile.coords(), new BoardSurface(scene, tile)); }
            }
            var currents = BoardFlow.calculate(scene);
            var field = GpuWaterShader.Field.prepare(scene, currents, surfaces, true);
            for (var surface : surfaces.values()) {
                var at = surface.tile.coords();
                var center = BoardGeometry.center(at, 0);
                for (int e = 0; e < 6; e++) {
                    if (!surface.quenches(e)) { continue; }
                    var other = at.translated(BoardGeometry.edgeDirection(e));
                    var normal = direction(at, other);
                    var rim = surface.waterBoundary(e);
                    var middle = rim.get(rim.size() / 2);
                    for (float fraction : new float[] { 0, .5f, .85f, .95f }) {
                        var p = center.cpy().lerp(middle, fraction);
                        assertTrue(sampledCurrent(field, p).dot(normal) > 0, "Reversed lava at " + at + " toward " + other);
                    }
                    contacts++;
                }
            }
            if (map == 2) {
                // The north opening supplies two unequal arms. Check their bends well beyond the local rim pull.
                for (int[] step : new int[][] { { 7, 1, 7, 2 }, { 6, 3, 6, 4 }, { 5, 6, 4, 5 }, { 3, 5, 2, 4 },
                      { 8, 2, 9, 3 }, { 9, 5, 8, 5 }, { 9, 7, 10, 7 }, { 12, 9, 12, 10 }, { 14, 13, 15, 14 } }) {
                    var from = new Coords(step[0] - 1, step[1] - 1);
                    var to = new Coords(step[2] - 1, step[3] - 1);
                    var v = sampledCurrent(field, BoardGeometry.center(from, 0));
                    assertTrue(v.dot(direction(from, to)) > 5, "Missing feed at " + from + " to " + to);
                }
            }
        }
        assertEquals(12, contacts);
    }

    @Test
    void quenchingDoesNotPullWaterThroughTheBankOrAttractLavaThroughIceOrWalls() {
        var lava = new BoardLiquid(BoardLiquid.Kind.MAGMA, "", 0);
        var a = new Coords(3, 2);
        var b = a.translated(3);
        var water = b.translated(3);
        var levels = Map.of(a, 1, b, 1, water, 1);
        var liquids = new HashMap<>(Map.of(a, lava, b, lava));
        var currents = BoardFlow.calculate(scene(8, 8, levels, liquids, Set.of()));
        assertEquals(Set.of(a, b), currents.keySet());
        assertDownstream(currents.get(a), a, b);
        assertDownstream(currents.get(b), b, water);
        assertTrue(BoardFlow.calculate(scene(8, 8, levels, liquids, Set.of(water))).isEmpty());
        liquids.put(water, new BoardLiquid(BoardLiquid.Kind.WATER, "", 0, 1));
        assertTrue(BoardFlow.calculate(scene(8, 8, levels, liquids, Set.of())).isEmpty());
    }

    @Test
    void fastBendAboveDomeVentFallsKeepsNeighbouringLavaMovingTogether() {
        var scene = BoardScenes.scene(new File("data/boards/Map Pack Volcanic/16x17 Dome Vent 2.board"));
        var bend = new Coords(9, 1);
        var field = GpuWaterShader.Field.prepare(scene, BoardFlow.calculate(scene),
              Map.of(bend, new BoardSurface(scene, scene.tile(bend))), true);
        var center = BoardGeometry.center(bend, scene.tile(bend).elevation());
        int x = (int) Math.floor(center.x / field.spacing()), y = (int) Math.floor(center.y / field.spacing());
        byte[] pixels = field.pixels();
        // Decode the two signed current channels just as magmaCurrent and magmaDrift do.
        float metresPerSecond = 30 * 3.2f / (127 * 16);
        double fastest = 0;
        for (int row = y - 6; row <= y + 6; row++) {
            for (int col = x - 6; col <= x + 6; col++) {
                int at = fieldIndex(field, col, row);
                if (Byte.toUnsignedInt(pixels[at]) < 128) { continue; }
                int u = Byte.toUnsignedInt(pixels[at + 2]), v = Byte.toUnsignedInt(pixels[at + 3]);
                fastest = Math.max(fastest, Math.hypot(u - 128, v - 128) * metresPerSecond);
                for (int next : new int[] { at + 4, at + field.width() * 4 }) {
                    int dx = Byte.toUnsignedInt(pixels[next + 2]) - u;
                    int dy = Byte.toUnsignedInt(pixels[next + 3]) - v;
                    // Even in a three-second half step neighbours must not cross over each other.
                    float slip = (float) Math.hypot(dx, dy) * metresPerSecond * 3;
                    assertTrue(BoardRelief.metres(slip) < field.spacing(), "Folded crust at " + col + "," + row);
                }
            }
        }
        assertTrue(fastest > 3, "Smooth the shear while keeping the fast approach to the drop");
    }

    @Test
    void bothLiquidsSlowAsTheChannelWidensAndGatherSpeedWhenItNarrows() {
        Map<Coords, Integer> levels = new HashMap<>();
        for (int y = 1; y <= 13; y++) { levels.put(new Coords(5, y), y == 1 ? 2 : y == 13 ? 0 : 1); }
        for (int x : List.of(4, 6)) {
            for (int y = 5; y <= 10; y++) { levels.put(new Coords(x, y), 1); }
        }
        Map<Coords, BoardLiquid> lava = new HashMap<>();
        levels.keySet().forEach(at -> lava.put(at, new BoardLiquid(BoardLiquid.Kind.MAGMA, "", 0)));
        var molten = scene(11, 15, levels, lava, Set.of());
        for (var reach : List.of(molten, BoardWaterfallTest.withWater(molten))) {
            var currents = BoardFlow.calculate(reach);
            float middle = speed(currents.get(new Coords(5, 7)));
            assertTrue(middle > .005f);
            for (int y : List.of(3, 12)) {
                assertTrue(speed(currents.get(new Coords(5, y))) > 1.15f * middle,
                      "The same flow should travel faster in the narrow channel");
            }
        }
    }

    @Test
    void currentsFollowAFlatBendTowardItsLowerOutletAndReverseWhenTheOutletChanges() {
        List<Coords> river = new ArrayList<>(List.of(new Coords(3, 1)));
        for (int direction : new int[] { 3, 3, 2, 2, 3 }) { river.add(river.getLast().translated(direction)); }
        Map<Coords, Integer> water = new HashMap<>();
        river.forEach(coords -> water.put(coords, 2));
        water.put(river.getLast(), 0);
        Map<Coords, BoardFlow.Current> forward = BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of()));
        for (int index = 0; index < river.size() - 1; index++) {
            assertDownstream(forward.get(river.get(index)), river.get(index), river.get(index + 1));
        }
        assertFalse(forward.containsKey(river.getLast()), "The closed lower pool has no assumed outlet");
        water.put(river.getLast(), 2);
        water.put(river.getFirst(), 0);
        Map<Coords, BoardFlow.Current> reverse = BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of()));
        for (int index = 1; index < river.size(); index++) {
            assertDownstream(reverse.get(river.get(index)), river.get(index), river.get(index - 1));
        }
    }

    @Test
    void aHigherInletDoesNotMakeTheLakeBodyDrift() {
        Map<Coords, Integer> water = new HashMap<>();
        Coords center = new Coords(6, 6), inlet = new Coords(6, 3);
        for (int x = 3; x <= 9; x++) {
            for (int y = 3; y <= 9; y++) {
                Coords coords = new Coords(x, y);
                if (center.distance(coords) <= 2) { water.put(coords, 0); }
            }
        }
        water.put(inlet, 2);
        Map<Coords, BoardFlow.Current> currents = BoardFlow.calculate(scene(12, 12, water, Map.of(), Set.of()));
        assertEquals(Set.of(inlet), currents.keySet());
    }

    @Test
    void aRiverKeepsItsCurrentWhereItWidensThroughAShallow() {
        // As on Mountain Lake (Savannah): the reach widens to two hexes, open on three or four sides at its own level.
        // Only water open on five or more sides is a lake's still body.
        Map<Coords, Integer> water = new HashMap<>();
        for (int y = 1; y <= 9; y++) { water.put(new Coords(3, y), 1); }
        List<Coords> widening = List.of(new Coords(3, 4), new Coords(3, 5), new Coords(4, 4), new Coords(4, 5));
        widening.forEach(coords -> water.put(coords, 1));
        Coords outlet = new Coords(3, 10);
        water.put(outlet, 0);
        var currents = BoardFlow.calculate(scene(8, 12, water, Map.of(), Set.of()));
        for (Coords coords : widening) {
            assertTrue(currents.containsKey(coords), "The widened reach keeps its current at " + coords);
            assertTrue(velocity(currents.get(coords)).dot(direction(coords, outlet)) > 0, "Downstream at " + coords);
        }
    }

    @Test
    void iceAndIncompatibleLiquidsStopTheCurrentButToxicWaterSharesIt() {
        Map<Coords, Integer> water = Map.of(new Coords(3, 2), 2, new Coords(3, 3), 2, new Coords(3, 4), 0);
        assertTrue(BoardFlow.calculate(scene(8, 8, water, Map.of(), Set.of(new Coords(3, 3)))).isEmpty());
        var lava = new BoardLiquid(BoardLiquid.Kind.MAGMA, "", 0);
        assertTrue(BoardFlow.calculate(scene(8, 8, water, Map.of(new Coords(3, 4), lava), Set.of())).isEmpty());
        var toxic = new BoardLiquid(BoardLiquid.Kind.HAZARDOUS, "", 0);
        assertDownstream(BoardFlow.calculate(scene(8, 8, water, Map.of(new Coords(3, 4), toxic), Set.of()))
              .get(new Coords(3, 2)), new Coords(3, 2), new Coords(3, 3));
    }

    @Test
    void flowAcceleratesNearTheConnectedWaterfallAndRespondsToItsDropHeight() {
        Map<Coords, Integer> water = new HashMap<>();
        for (int y = 1; y <= 8; y++) { water.put(new Coords(3, y), 2); }
        Coords outlet = new Coords(3, 8), lip = new Coords(3, 7);
        water.put(outlet, -1);
        var currents = BoardFlow.calculate(scene(8, 10, water, Map.of(), Set.of()));
        // The river's head at (3, 1) runs slow of its own accord.
        assertEquals(speed(currents.get(new Coords(3, 2))), speed(currents.get(new Coords(3, 4))), 0.0001f,
              "A waterfall must not accelerate the whole river");
        for (int y = 4; y < 7; y++) {
            assertTrue(speed(currents.get(new Coords(3, y + 1))) > speed(currents.get(new Coords(3, y))),
                  "Each approach hex must flow faster toward the lip");
        }
        water.put(outlet, -2);
        var largerDrop = BoardFlow.calculate(scene(8, 10, water, Map.of(), Set.of()));
        assertTrue(speed(largerDrop.get(lip)) > speed(currents.get(lip)), "Larger drops pull a faster current");
        water.put(outlet, -100);
        var extremeDrop = BoardFlow.calculate(scene(8, 10, water, Map.of(), Set.of()));
        assertEquals(speed(largerDrop.get(lip)), speed(extremeDrop.get(lip)), 0.0001f,
              "Extreme map elevations must not create unbounded animation speeds");
        assertFalse(extremeDrop.containsKey(outlet), "The closed receiving pool remains in place");
    }

    @Test
    void slopingOutletsKeepTheirLevelApproachAtOrdinaryStreamSpeed() {
        for (int drop : new int[] { 1, 2 }) {
            Map<Coords, Integer> water = new HashMap<>();
            for (int y = 1; y <= 8; y++) { water.put(new Coords(3, y), drop); }
            water.put(new Coords(3, 8), 0);
            var currents = BoardFlow.calculate(scene(8, 10, water, Map.of(), Set.of()));
            for (int y = 4; y <= 7; y++) {
                assertEquals(speed(currents.get(new Coords(3, 2))), speed(currents.get(new Coords(3, y))), .0001f,
                      "A sloping outlet must not churn the flat reach before it");
                assertDownstream(currents.get(new Coords(3, y)), new Coords(3, y), new Coords(3, y + 1));
            }
        }
    }

    private static float speed(BoardFlow.Current current) {
        return new Vector2(current.u(), current.v() * BoardGeometry.HEIGHT / BoardGeometry.WIDTH).len();
    }

    @Test
    void distantOutletEditsReverseAnUnchangedReachAcrossChunkBoundaries() {
        Map<Coords, Integer> water = new HashMap<>();
        for (int y = 1; y <= 63; y++) { water.put(new Coords(3, y), 1); }
        water.put(new Coords(3, 63), 0);
        var south = BoardFlow.calculate(scene(8, 65, water, Map.of(), Set.of()));
        water.put(new Coords(3, 63), 1);
        water.put(new Coords(3, 1), 0);
        var north = BoardFlow.calculate(scene(8, 65, water, Map.of(), Set.of()));
        assertDownstream(south.get(new Coords(3, 32)), new Coords(3, 32), new Coords(3, 33));
        assertDownstream(north.get(new Coords(3, 32)), new Coords(3, 32), new Coords(3, 31));
    }

    private static void assertDownstream(BoardFlow.Current current, Coords from, Coords to) {
        assertTrue(current != null, "Missing current at " + from);
        assertTrue(velocity(current).dot(direction(from, to)) > 0.7f, "Stream must head toward its outlet at " + from);
    }

    private static Vector2 velocity(BoardFlow.Current current) {
        return new Vector2(-current.u() * BoardGeometry.WIDTH, current.v() * BoardGeometry.HEIGHT).nor();
    }

    private static Vector2 direction(Coords from, Coords to) {
        return new Vector2(BoardGeometry.centerX(to) - BoardGeometry.centerX(from),
              BoardGeometry.centerY(to) - BoardGeometry.centerY(from)).nor();
    }

    private static BoardScene scene(int width, int height, Map<Coords, Integer> water, Map<Coords, BoardLiquid> types,
          Set<Coords> frozen) {
        return scene(width, height, water, types, frozen, Map.of());
    }

    private static BoardScene scene(int width, int height, Map<Coords, Integer> water, Map<Coords, BoardLiquid> types,
          Set<Coords> frozen, Map<Coords, Integer> land) {
        return scene(width, height, water, types, frozen, land, Map.of());
    }

    /** {@code currents}: the side each listed water hex's authored current leaves by. */
    private static BoardScene scene(int width, int height, Map<Coords, Integer> water, Map<Coords, BoardLiquid> types,
          Set<Coords> frozen, Map<Coords, Integer> land, Map<Coords, Integer> currents) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                Coords coords = new Coords(x, y);
                boolean wet = water.containsKey(coords);
                int elevation = water.getOrDefault(coords, land.getOrDefault(coords, 0));
                Map<String, HexAppearance> appearance = currents.containsKey(coords)
                      ? Map.of("water", HexAppearance.withCurrent(null, currents.get(coords))) : Map.of();
                tiles.add(BoardScenes.newTile(coords, elevation, wet ? 1 : -1, frozen.contains(coords),
                      0, BoardScene.Surface.ROCK, List.of(), List.of(),
                      wet ? types.getOrDefault(coords, BoardLiquid.WATER) : BoardLiquid.NONE, null, BoardRoad.Kind.NONE,
                      BoardFireSmoke.NONE, BoardScene.Biome.NONE, false, false, 0, false,
                      BoardSurfaceBlend.solid(BoardScene.Surface.ROCK), false, null, appearance));
            }
        }
        return new BoardScene(0, width, height, tiles, List.of(), List.of(), -1, "", List.of());
    }
}
