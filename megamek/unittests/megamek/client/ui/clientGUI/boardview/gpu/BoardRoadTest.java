/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ForkJoinPool;

import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

class BoardRoadTest {

    /** {@code t} with its road's finish authored as the colony's slabs. */
    private static BoardScene.Tile slabs(BoardScene.Tile t) {
        return BoardScenes.newTile(t.coords(), t.elevation(), t.waterDepth(), t.frozen(), t.roadExits(), t.surface(), t.features(), t.text(), t.liquid(), t.tileset(),
              t.road(), t.fireSmoke(), t.biome(), t.impassable(), t.blackIce(), t.cliffTopExits(), t.bare(), t.groundCover(),
              t.ultraSublevel(), t.tilesetScenery(),
              Map.of("road", new megamek.common.board.HexAppearance(null, null, "colony-slabs", null)), t.cover(), t.barren(),
              t.deckRoad(), t.deckRoadExits(), t.deckMud(), t.railBed(), t.corridor(), t.deckCorridor(), t.backdrop());
    }

    @Test
    void fiveAndSixExitsCirculateAroundAnIslandAndKeepEveryApproachFullWidth() {
        for (int x : new int[] { 3, 4 }) {
            Coords at = new Coords(x, 4);
            for (int absent = -1; absent < 6; absent++) {
                int exits = absent < 0 ? 63 : 63 & ~(1 << absent);
                var road = BoardRoad.clearance(at, exits);
                var shape = road.footprint(0);
                var verge = road.footprint(BoardRoad.SHOULDER);
                var paint = road.markings(at, exits);
                for (int angle = 0; angle < 360; angle += 3) {
                    float nx = (float) Math.cos(Math.toRadians(angle)), ny = (float) Math.sin(Math.toRadians(angle));
                    assertFalse(verge.contains(7.5f * nx, 7.5f * ny), "The central island stays clear of road and shoulders");
                    assertFalse(paint.contains(22 * nx, 22 * ny), "Paint ends before entering the circulating lane");
                    for (float radius : new float[] { 11, 18, 25 }) {
                        assertTrue(shape.contains(radius * nx, radius * ny),
                              "The whole ring keeps one 15-unit circulating lane, including room around the island");
                    }
                    for (float along : new float[] { -9, 9 }) {
                        for (float across : new float[] { -5, 5 }) {
                            assertTrue(shape.contains((18 + across) * nx - along * ny, (18 + across) * ny + along * nx),
                                  "An 18-by-10 vehicle envelope can turn through the entire ring without hitting the island or verge");
                        }
                    }
                }
                for (int d = 0; d < 6; d++) {
                    Vector3 gate = gate(at, d), across = new Vector3(-gate.y, gate.x, 0).nor();
                    for (float offset : new float[] { -14, 0, 14 }) {
                        var p = new Vector3(gate).mulAdd(across, offset);
                        if ((exits & (1 << d)) != 0) {
                            assertTrue(shape.contains(p.x, p.y), "An approach reaches its border at its full width");
                            assertEquals(Math.abs(offset) - BoardRoad.Kind.PAVED.halfWidth, road.distance(p.x, p.y), .001f,
                                  "Clearance and material feathering must use the whole carriageway at a join");
                        } else if (offset == 0) {
                            assertFalse(shape.contains(p.x, p.y), "An absent approach has no invented centre-line entrance");
                        }
                    }
                }
            }
        }
        assertTrue(BoardRoad.clearance(BoardScenes.CENTER, 27).footprint(0).contains(0, 0), "Four exits still use an ordinary junction");
    }

    @Test
    void everyExitPatternReachesOnlyItsAuthoritativeSides() {
        for (int mask = 0; mask < 64; mask++) {
            int exits = mask;
            var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED,
                  c.equals(BoardScenes.CENTER) ? exits : 0, 0, BoardScene.Surface.GRASS));
            var road = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
            var shape = road.footprint(0);
            for (int d = 0; d < 6; d++) {
                Vector3 gate = gate(BoardScenes.CENTER, d);
                assertEquals((mask & 1 << d) != 0, shape.contains(gate.x, gate.y), "mask " + mask + ", side " + d);
            }
        }
    }

    @Test
    void connectedMaterialsMeetAcrossEveryOrientationAndColumnParity() {
        for (int x : new int[] { 3, 4 }) {
            Coords at = new Coords(x, 4);
            for (int d = 0; d < 6; d++) {
                int direction = d, reverse = (d + 3) % 6;
                Coords next = at.translated(d);
                var scene = BoardScenes.scene(c -> BoardScenes.tile(c,
                      c.equals(at) ? BoardRoad.Kind.ALLEY : BoardRoad.Kind.PAVED,
                      c.equals(at) ? 1 << direction : c.equals(next) ? 1 << reverse : 0, 0, BoardScene.Surface.GRASS));
                var first = BoardRoad.of(scene, scene.tile(at));
                var second = BoardRoad.of(scene, scene.tile(next));
                Vector3 gate = gate(at, d), normal = new Vector3(-gate.y, gate.x, 0).nor();
                for (float offset = -10; offset <= 10; offset += .5f) {
                    Vector3 a = new Vector3(gate).mulAdd(normal, offset);
                    Vector3 b = new Vector3(gate).scl(-1).mulAdd(normal, offset);
                    assertEquals(first.distance(a.x, a.y), second.distance(b.x, b.y), .002f,
                          "Changing material must not open a crack at a shared edge");
                }
            }
        }
    }

    @Test
    void deadEndsContinuePastTheCentreWithFlatCutsAndLeaveTheNextHexUnconnected() {
        for (int x : new int[] { 3, 4 }) {
            Coords at = new Coords(x, 4);
            for (var kind : List.of(BoardRoad.Kind.PAVED, BoardRoad.Kind.ALLEY, BoardRoad.Kind.DIRT, BoardRoad.Kind.GRAVEL)) {
                for (int d = 0; d < 6; d++) {
                    int exits = 1 << d;
                    var scene = BoardScenes.scene(c -> BoardScenes.tile(c, kind, exits, 0, BoardScene.Surface.GRASS));
                    var road = BoardRoad.of(scene, scene.tile(at));
                    var shape = road.footprint(0);
                    Vector3 outward = gate(at, d).scl(-1), across = new Vector3(-outward.y, outward.x, 0).nor();
                    for (float lateral : new float[] { -.9f, 0, .9f }) {
                        Vector3 inside = new Vector3(outward).scl(.78f).mulAdd(across, lateral * kind.halfWidth);
                        Vector3 outside = new Vector3(outward).scl(.82f).mulAdd(across, lateral * kind.halfWidth);
                        assertTrue(shape.contains(inside.x, inside.y), "Full width should reach close to the far edge");
                        assertTrue(road.distance(inside.x, inside.y) < 0, "Clearance must include the extended end");
                        assertFalse(shape.contains(outside.x, outside.y), "No round cap beyond the terminal plane");
                        assertTrue(road.distance(outside.x, outside.y) > 0);
                    }
                    assertFalse(road.footprint(BoardRoad.SHOULDER).contains(outward.x, outward.y),
                          "A dead end must leave ground before the opposite hex");
                }
            }
        }
    }

    @Test
    void cliffEndsKeepOneTyreProfileAsTheAsphaltBreaksIntoGravel() {
        for (int d = 0; d < 6; d++) {
            var scene = BoardScenes.roadScene(false, d, true, false, 3);
            var tile = scene.tile(BoardScenes.FIRST);
            var road = BoardRoad.of(scene, tile);
            var painted = GpuRoads.painted(scene, tile, road);
            var patches = GpuRoads.patches(scene, tile, painted, road);
            var asphalt = patches.stream()
                  .filter(p -> p.texture().equals("roads/asphalt") && p.lift() == GpuRoads.SURFACE_LIFT).toList();
            assertEquals(1, asphalt.size(), "Splitting the mask leaves a line of grass across the wheel paths");
            var coat = asphalt.getFirst();
            assertTrue(coat.fade().wheels() && coat.fade().landing());
            var mask = GpuRoads.mask(painted, coat);
            var rim = gate(tile.coords(), d);
            float join = rim.len() - painted.endDistance(rim.x, rim.y) - BoardBridgeFooting.apronLength();
            var along = rim.cpy().nor();
            var across = new Vector3(-rim.y, rim.x, 0).nor();
            for (float side : new float[] { -1, 0, 1 }) {
                for (float offset = -1; offset <= 1; offset += .125f) {
                    var p = along.cpy().scl(join + offset).mulAdd(across, side * BoardRoad.WHEEL_OFFSET);
                    assertTrue(BoardScenes.maskAlpha(mask, p.x, p.y) > .94f, "Solid pavement through the apron join");
                }
            }
            float cover = BoardScenes.maskAlpha(mask, rim.x, rim.y);
            assertTrue(cover > 0 && cover < .5f, "Only fragments of pavement reach the cliff edge");
            assertTrue(patches.stream().anyMatch(p -> p.texture().equals("roads/gravel") && p.fade().landing()
                  && p.shape().contains(rim.x, rim.y) && GpuRoads.coverage(painted, p, rim.x, rim.y) > cover));
        }
    }

    @Test
    void riverCoastRoadWearsOutOnLandBeforeTheBeach() {
        var scene = BoardScenes.scene("unofficial/SimonLandmine/River+Coast/16x17 River+Coast-river+coast-2.board");
        var at = new Coords(5, 7);
        var tile = scene.tile(at);
        var road = BoardRoad.of(scene, tile);
        var grade = BoardRoadGrade.of(scene, tile, true);
        var out = gate(at, at.direction(new Coords(6, 8)));
        var across = new Vector3(-out.y, out.x, 0).nor();
        for (float side : new float[] { -1, 0, 1 }) {
            var beach = out.cpy().scl(.75f).mulAdd(across, side * tile.road().halfWidth);
            assertTrue(road.distance(beach.x, beach.y) > BoardRoad.SHOULDER);
            var world = BoardGeometry.center(at, 0).mulAdd(beach, BoardGeometry.hexScale());
            assertFalse(grade.contains(world.x, world.y), "No shelf of level road bed over the bank");
        }
        var patches = GpuRoads.patches(scene, tile, GpuRoads.painted(scene, tile, road), road);
        var asphalt = patches.stream().filter(p -> p.texture().equals("roads/asphalt"))
              .map(p -> GpuRoads.mask(road, p)).toList();
        for (float t = -.1f; t < .06f; t += .005f) {
            var p = out.cpy().scl(t);
            assertTrue(asphalt.stream().anyMatch(mask -> BoardScenes.maskAlpha(mask, p.x, p.y) > .95f),
                  "No gap between the worn approach and the apron");
        }
        var gravel = out.cpy().scl(.4f);
        assertTrue(asphalt.stream().allMatch(mask -> BoardScenes.maskAlpha(mask, gravel.x, gravel.y) == 0));
        assertTrue(patches.stream().anyMatch(p -> p.texture().equals("roads/gravel") && p.shape().contains(gravel.x, gravel.y)
              && GpuRoads.coverage(road, p, gravel.x, gravel.y) > 0));
        var divider = patches.stream().filter(p -> p.texture().equals(GpuRoads.MARKINGS)).findFirst().orElseThrow();
        var apron = road.endZone(BoardBridgeFooting.apronLength());
        apron.intersect(divider.shape());
        assertTrue(apron.isEmpty(), "Lane paint stops before the worn end");
        BoardRoadSlopeTest.assertClosed(scene, at, TerrainLod.FULL);
    }

    @Test
    void unsealedEndsExposeTheGround() {
        for (var kind : List.of(BoardRoad.Kind.DIRT, BoardRoad.Kind.GRAVEL)) {
            var scene = BoardScenes.scene(c -> BoardScenes.tile(c, kind, 1, 0, BoardScene.Surface.GRASS));
            var tile = scene.tile(BoardScenes.CENTER);
            var road = BoardRoad.of(scene, tile);
            var patches = GpuRoads.patches(tile, road);
            var tail = patches.stream().filter(p -> p.endFade() > 0 && p.fade().outer() == p.fade().inner() && p.lift() < .05f)
                  .findFirst().orElseThrow();
            Vector3 outward = gate(BoardScenes.CENTER, 0).scl(-1);
            Vector3 nearEnd = new Vector3(outward).scl(.76f);
            assertEquals(1, GpuRoads.coverage(road, tail, 0, 0));
            assertTrue(GpuRoads.coverage(road, tail, nearEnd.x, nearEnd.y) < .5f,
                  "The unsealed surface should dissolve before its final extent");
            assertEquals(0, GpuRoads.coverage(road, tail, outward.x, outward.y));
            assertTrue(patches.stream().noneMatch(p -> !p.blended() && p.shape().contains(nearEnd.x, nearEnd.y)),
                  "An opaque road underneath the fade would hide the original ground");
        }
    }

    @Test
    void aLooseRoadIsOneTrackCoatWhoseMaskCarriesItsProfileEverywhere() {
        for (var kind : List.of(BoardRoad.Kind.DIRT, BoardRoad.Kind.GRAVEL)) {
            var scene = BoardScenes.scene(c -> BoardScenes.tile(c, kind, 9, 0, BoardScene.Surface.GRASS));
            var tile = scene.tile(BoardScenes.CENTER);
            var road = BoardRoad.of(scene, tile);
            var patches = GpuRoads.patches(tile, road);
            assertEquals(1, patches.size(), "The shader builds the wheel tracks, crown and shoulder of one coat");
            var coat = patches.getFirst();
            assertEquals(-5, GpuRoads.finish(coat));
            // A dirt track's coat ends where its ruts' loose soil can reach; its B measures its ruts (BoardRoad#ruts), which
            // for one course runs as a gravel road's does across its whole width.
            float edge = kind == BoardRoad.Kind.DIRT ? BoardRoad.RUT_OFFSET + BoardRoad.RUT_REACH
                  : kind.halfWidth + BoardRoad.SHOULDER;
            assertTrue(coat.shape().contains(edge - .2f, 0) && !coat.shape().contains(edge + .2f, 0));
            var mask = GpuRoads.mask(road, coat);
            int heading = BoardScenes.maskTexel(mask, 0, 0) & 0xFFFF0000;
            // Linear filtering reads a texel past the coat's edge too (the atlas has no mipmaps).
            for (float x = -edge - .2f; x <= edge + .2f; x += .1f) {
                int texel = BoardScenes.maskTexel(mask, x, 0);
                assertEquals(Math.min(1, Math.abs(x) / edge), (texel >>> 8 & 255) / 255f, .03f,
                      "B runs across the whole road and the texel past it: filtering never blends a tint into it");
                if (kind == BoardRoad.Kind.GRAVEL) {
                    assertEquals(heading, texel & 0xFFFF0000, "Gravel's heading holds past its edge");
                }
            }
            if (kind == BoardRoad.Kind.DIRT) {
                for (int shift : new int[] { 16, 24 }) {
                    int min = 255, max = 0;
                    for (float y = -12; y < 12; y += .25f) {
                        int lug = BoardScenes.maskTexel(mask, BoardRoad.RUT_OFFSET, y) >>> shift & 255;
                        min = Math.min(min, lug);
                        max = Math.max(max, lug);
                        assertEquals(0, BoardScenes.maskTexel(mask, 0, y) >>> shift & 255, "No tread between the ruts");
                    }
                    assertTrue(max - min > 200, "Both directions leave distinct lug impressions");
                }
            }
            assertEquals(1, BoardScenes.maskAlpha(mask, BoardRoad.WHEEL_OFFSET, 0), .01f, "The coat itself is solid: the shader opens it");
        }
    }

    @Test
    void neighbouringLooseTracksMeetAtTheirBorderWithOneProfile() {
        // A straight road into a straight neighbour, a broad bend and a tight one; dirt, gravel, and gravel into dirt.
        for (int turn = 0; turn < 9; turn++) {
            var kind = turn < 3 ? BoardRoad.Kind.DIRT : BoardRoad.Kind.GRAVEL;
            var onwardKind = turn < 6 ? kind : BoardRoad.Kind.DIRT;
            for (int d = 0; d < 6; d++) {
                int direction = d, reverse = (d + 3) % 6, onward = (d + turn % 3) % 6;
                Coords next = BoardScenes.CENTER.translated(d);
                var scene = BoardScenes.scene(c -> BoardScenes.tile(c, c.equals(next) ? onwardKind : kind,
                      c.equals(BoardScenes.CENTER) ? 1 << direction | 1 << reverse : c.equals(next) ? 1 << onward | 1 << reverse : 0,
                      0, BoardScene.Surface.GRASS));
                var here = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
                var there = BoardRoad.of(scene, scene.tile(next));
                var mine = track(GpuRoads.patches(scene.tile(BoardScenes.CENTER), here));
                var theirs = track(GpuRoads.patches(scene.tile(next), there));
                // A dirt coat's mask carries its ruts, a gravel coat's where across the road a point lies; a dirt coat
                // reaches only as far as its ruts' loose soil.
                float reach = kind == BoardRoad.Kind.DIRT || onwardKind == BoardRoad.Kind.DIRT
                      ? BoardRoad.RUT_OFFSET + BoardRoad.RUT_REACH - 1 : 14;
                float dx = (BoardGeometry.centerX(BoardScenes.CENTER) - BoardGeometry.centerX(next)) / BoardGeometry.hexScale();
                float dy = (BoardGeometry.centerY(BoardScenes.CENTER) - BoardGeometry.centerY(next)) / BoardGeometry.hexScale();
                Vector3 gate = gate(BoardScenes.CENTER, d), along = new Vector3(gate).nor(), across = new Vector3(-along.y, along.x, 0);
                for (float offset = -16; offset <= 16; offset += 2) {
                    Vector3 inside = new Vector3(gate).mulAdd(along, -.25f).mulAdd(across, offset);
                    Vector3 beyond = new Vector3(gate).mulAdd(along, .25f).mulAdd(across, offset);
                    if (kind == onwardKind) {
                        assertEquals(measure(there, kind, beyond.x + dx, beyond.y + dy), measure(here, kind, inside.x, inside.y),
                              .02f, "Both coats measure one track where they meet: turn " + turn);
                    }
                    if (Math.abs(offset) < reach) {
                        assertTrue(mine.contains(inside.x, inside.y) && theirs.contains(beyond.x + dx, beyond.y + dy),
                              "Each coat reaches the border");
                    }
                    for (float past = .5f; past <= 18; past += 2.5f) {
                        Vector3 p = new Vector3(gate).mulAdd(along, past).mulAdd(across, offset);
                        Vector3 q = new Vector3(gate).mulAdd(along, -past).mulAdd(across, offset);
                        assertFalse(mine.contains(p.x, p.y) || theirs.contains(q.x + dx, q.y + dy),
                              "Neither coat draws over the other's hex, with its own measure: turn " + turn);
                    }
                }
            }
        }
    }

    private static float measure(BoardRoad road, BoardRoad.Kind kind, float x, float y) {
        return (kind == BoardRoad.Kind.DIRT ? road.ruts(x, y) : road.track(x, y)).across();
    }

    private static Area track(List<GpuRoads.Patch> patches) {
        return patches.stream().filter(p -> GpuRoads.finish(p) == -5).findFirst().orElseThrow().shape();
    }

    @Test
    void colonySlabRoadsMeetOnOnePhaseOnAnyGround() {
        // A straight road into a straight neighbour, a broad bend and a tight one; the finish authored on Earth's ground.
        for (int turn = 0; turn < 3; turn++) {
            for (int d = 0; d < 6; d++) {
                int direction = d, reverse = (d + 3) % 6, onward = (d + turn) % 6;
                Coords next = BoardScenes.CENTER.translated(d);
                var scene = BoardScenes.scene(c -> slabs(BoardScenes.tile(c, BoardRoad.Kind.PAVED,
                      c.equals(BoardScenes.CENTER) ? 1 << direction | 1 << reverse : c.equals(next) ? 1 << onward | 1 << reverse : 0,
                      0, BoardScene.Surface.GRASS)));
                var here = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
                var there = BoardRoad.of(scene, scene.tile(next));
                var patches = GpuRoads.patches(scene.tile(BoardScenes.CENTER), here);
                assertTrue(patches.stream().allMatch(p -> p.texture().equals(GpuRoads.SLABS)),
                      () -> "The slabs' own maps carry kerbs, joints and lamps: no verge or paint: "
                            + patches.stream().map(GpuRoads.Patch::texture).toList());
                assertTrue(patches.stream().allMatch(p -> GpuRoads.finish(p) == -8));
                // Its mask carries the phase along the road (RG, a unit vector), not a heading.
                int texel = BoardScenes.maskTexel(GpuRoads.mask(here, patches.getFirst()), 0, 0);
                double angle = Math.atan2(((texel >>> 16 & 255) - 128) / 127.0, ((texel >>> 24 & 255) - 128) / 127.0);
                assertEquals(0, Math.IEEEremainder(angle / (2 * Math.PI) - here.slab(0, 0)[0], 1), .02);
                float dx = (BoardGeometry.centerX(BoardScenes.CENTER) - BoardGeometry.centerX(next)) / BoardGeometry.hexScale();
                float dy = (BoardGeometry.centerY(BoardScenes.CENTER) - BoardGeometry.centerY(next)) / BoardGeometry.hexScale();
                Vector3 gate = gate(BoardScenes.CENTER, d), along = new Vector3(gate).nor(), across = new Vector3(-along.y, along.x, 0);
                for (float offset = -14; offset <= 14; offset += 2) {
                    Vector3 inside = new Vector3(gate).mulAdd(along, -.05f).mulAdd(across, offset);
                    Vector3 beyond = new Vector3(gate).mulAdd(along, .05f).mulAdd(across, offset);
                    float[] mine = here.slab(inside.x, inside.y), theirs = there.slab(beyond.x + dx, beyond.y + dy);
                    for (float phase : new float[] { mine[0], theirs[0] }) {
                        assertEquals(0, phase - Math.round(phase), .01f, "Whole periods end on the border: turn " + turn);
                    }
                    assertEquals(Math.abs(mine[1]), Math.abs(theirs[1]), .02f,
                          "Both hexes measure one place across the road: turn " + turn);
                }
            }
        }
        // The finish is the map's choice (a legacy lunar or Martian road is given it when converted): unauthored, a paved
        // road is asphalt on any ground.
        var mars = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.MARS));
        assertFalse(GpuRoads.slabs(mars.tile(BoardScenes.CENTER), false));
    }

    @Test
    void aLooseRoadRunsOnBrieflyOverThePavedRoadItMeetsAndLeavesTheGroundBetweenItsArms() {
        Coords north = BoardScenes.CENTER.translated(0), northEast = BoardScenes.CENTER.translated(1);
        for (var kind : List.of(BoardRoad.Kind.DIRT, BoardRoad.Kind.GRAVEL)) {
            // Hex 1303 of Nebraska Farmhouse: two arms into one paved road, which runs on past them.
            var scene = BoardScenes.scene(c -> c.equals(BoardScenes.CENTER) ? BoardScenes.tile(c, kind, 1 | 2 | 8, 0, BoardScene.Surface.GRASS)
                  : c.equals(north) ? BoardScenes.tile(c, BoardRoad.Kind.PAVED, 8 | 4 | 32, 0, BoardScene.Surface.GRASS)
                  : c.equals(northEast) ? BoardScenes.tile(c, BoardRoad.Kind.PAVED, 16 | 32 | 4, 0, BoardScene.Surface.GRASS)
                  : BoardScenes.tile(c, BoardRoad.Kind.NONE, 0, 0, BoardScene.Surface.GRASS));
            var loose = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
            for (Coords at : List.of(north, northEast)) {
                var paved = BoardRoad.of(scene, scene.tile(at));
                var pavedPatches = GpuRoads.patches(scene.tile(at), paved);
                assertTrue(pavedPatches.stream().noneMatch(p -> p.fade() != null && p.fade().join() != null),
                      "The paved road stays whole, under nothing of the loose one's");
                // Its arm into the loose hex ends square on their border: a construction edge, not a rounded tongue.
                int back = (at.equals(north) ? 0 : 1) + 3;
                Vector3 border = gate(at, back % 6), across = new Vector3(-border.y, border.x, 0).nor();
                for (float offset : new float[] { -10, 0, 10 }) {
                    Vector3 before = new Vector3(border).scl(.97f).mulAdd(across, offset);
                    Vector3 past = new Vector3(border).scl(1.03f).mulAdd(across, offset);
                    assertTrue(pavedPatches.stream().anyMatch(p -> p.shape().contains(before.x, before.y)));
                    assertTrue(pavedPatches.stream().noneMatch(p -> p.shape().contains(past.x, past.y)));
                }
            }
            var patches = GpuRoads.patches(scene.tile(BoardScenes.CENTER), loose);
            Area way = loose.pavedCarriageway(0), deep = loose.pavedCarriageway(0), farther = loose.pavedCarriageway(0);
            deep.subtract(loose.pastMeetings(1.05f * GpuRoads.runOn(), 128));
            farther.subtract(loose.pastMeetings(1.05f * GpuRoads.carry(), 128));
            Area paint = new Area();
            for (var patch : patches) {
                Area shape = new Area(patch.shape());
                // Only its faint grit reaches farther, along the paved road's wheel paths (GpuRoads#carry).
                shape.intersect(patch.fade() != null && patch.fade().deposit() == GpuRoads.Deposit.CARRIED ? farther : deep);
                // Rectangles sharing the border's edge leave rounding slivers: only covered ground counts.
                assertFalse(covers(shape), "Only its run-on and grit reach onto the paved road: " + patch.texture());
                paint.add(patch.shape());
            }
            // The gore between the arms, out to the corner the three hexes share, stays ground.
            Vector3 corner = new Vector3(gate(BoardScenes.CENTER, 0)).add(gate(BoardScenes.CENTER, 1)).scl(.5f);
            for (float t = 1.15f; t <= 1.3f; t += .05f) {
                Vector3 p = new Vector3(corner).scl(t);
                assertFalse(paint.contains(p.x, p.y) && !way.contains(p.x, p.y), "Loose paint in the gore at " + t);
            }
        }
    }

    @Test
    void isolatedRoadHasTwoProperEndsWithoutCreatingAnyExits() {
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.DIRT, 0, 0, BoardScene.Surface.GRASS));
        var road = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
        var shape = road.footprint(0);
        assertTrue(shape.contains(0, -20) && shape.contains(0, 20));
        assertFalse(shape.contains(0, -32) || shape.contains(0, 32));
        assertTrue(road.markings(BoardScenes.CENTER, 0).isEmpty());
        for (int d = 0; d < 6; d++) {
            Vector3 gate = gate(BoardScenes.CENTER, d);
            assertFalse(shape.contains(gate.x, gate.y));
        }
    }

    @Test
    void gravelSpreadsOnOverTheDirtRoadItJoinsAndEachDrawsItsOwnTrack() {
        for (int d = 0; d < 6; d++) {
            int direction = d, reverse = (d + 3) % 6;
            Coords next = BoardScenes.CENTER.translated(d);
            var scene = BoardScenes.scene(c -> BoardScenes.tile(c,
                  c.equals(BoardScenes.CENTER) ? BoardRoad.Kind.DIRT : BoardRoad.Kind.GRAVEL,
                  c.equals(BoardScenes.CENTER) ? 1 << direction : 1 << reverse, 0, BoardScene.Surface.GRASS));
            Vector3 gate = gate(BoardScenes.CENTER, d), along = new Vector3(gate).nor(), across = new Vector3(-along.y, along.x, 0);
            var dirt = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
            var gravel = BoardRoad.of(scene, scene.tile(next));
            var dirtPatches = GpuRoads.patches(scene.tile(BoardScenes.CENTER), dirt);
            var gravelPatches = GpuRoads.patches(scene.tile(next), gravel);
            assertEquals(1, gravelPatches.size(), "The gravel draws its own track only, up to the border");
            assertEquals(3, dirtPatches.size(), "The dirt draws its track, the gravel spread and soil on that gravel");
            var spread = dirtPatches.stream().filter(p -> p.texture().equals("roads/gravel")).findFirst().orElseThrow();
            var prints = dirtPatches.stream().filter(p -> p.fade().deposit() == GpuRoads.Deposit.PRINTS).findFirst().orElseThrow();
            assertTrue(prints.lift() > spread.lift());
            var wheel = new Vector3(gate).mulAdd(along, 2).mulAdd(across, BoardRoad.RUT_OFFSET);
            assertTrue(prints.shape().contains(wheel.x, wheel.y));
            assertTrue(GpuRoads.coverage(dirt, prints, wheel.x, wheel.y) > .01f, "The tyres carry dirt onto the gravel");
            wheel.mulAdd(across, BoardRoad.RUT_REACH);
            assertEquals(0, GpuRoads.coverage(dirt, prints, wheel.x, wheel.y), "The shoulder stays clean");
            assertEquals(-5, GpuRoads.finish(spread), "The gravel spreads on as a track, not a transition coat");
            float dx = (BoardGeometry.centerX(BoardScenes.CENTER) - BoardGeometry.centerX(next)) / BoardGeometry.hexScale();
            float dy = (BoardGeometry.centerY(BoardScenes.CENTER) - BoardGeometry.centerY(next)) / BoardGeometry.hexScale();
            for (float offset = -12; offset <= 12; offset += 4) {
                Vector3 p = new Vector3(gate).mulAdd(along, -.25f).mulAdd(across, offset);
                assertEquals(1, GpuRoads.coverage(dirt, spread, p.x, p.y), .04f, "As whole at the border as the gravel's own");
                assertTrue(gravelPatches.getFirst().shape().contains(p.x + dx + along.x * .5f, p.y + dy + along.y * .5f));
                Vector3 deep = new Vector3(gate).mulAdd(along, -BoardRoad.JOIN_REACH - 1).mulAdd(across, offset);
                assertFalse(spread.shape().contains(deep.x, deep.y), "The spread thins out within the join's reach");
                assertEquals(gravel.track(p.x + dx + along.x * .5f, p.y + dy + along.y * .5f).across(),
                      dirt.track(p.x, p.y).across(), .02f, "Both measure one track across the join");
            }
        }
    }

    @Test
    void wheelSpacingStaysConstantThroughMaterialChangesAndRoadEndFades() {
        for (int d = 0; d < 6; d++) {
            int direction = d;
            Coords neighbor = BoardScenes.CENTER.translated(d);
            var scene = BoardScenes.scene(c -> BoardScenes.tile(c,
                  c.equals(neighbor) ? BoardRoad.Kind.ALLEY : BoardRoad.Kind.DIRT,
                  c.equals(neighbor) ? 1 << ((direction + 3) % 6) : 1 << direction, 0, BoardScene.Surface.GRASS));
            var road = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
            Vector3 along = gate(BoardScenes.CENTER, d).nor(), across = new Vector3(-along.y, along.x, 0);
            for (float progress = -23; progress <= 34; progress += 3) {
                for (int lane : new int[] { -1, 1 }) {
                    for (int side : new int[] { -1, 1 }) {
                        Vector3 centre = new Vector3(along).scl(progress).mulAdd(across,
                              lane * BoardRoad.Kind.DIRT.halfWidth / 2 + side * BoardRoad.WHEEL_OFFSET);
                        var heading = road.wheelDirection(centre.x, centre.y);
                        assertEquals(1, heading.len(), .001f);
                        assertEquals(1, Math.abs(heading.x * along.x + heading.y * along.y), .001f,
                              "Compacted scuffs follow the road, including reversed paths");

                    }
                }
            }
        }
    }

    @Test
    void mixedMaterialsAgreeAtTheirSharedEdgeInEveryDirection() {
        for (var pair : List.of(List.of(BoardRoad.Kind.ALLEY, BoardRoad.Kind.GRAVEL),
              List.of(BoardRoad.Kind.DIRT, BoardRoad.Kind.GRAVEL), List.of(BoardRoad.Kind.DIRT, BoardRoad.Kind.PAVED))) {
            for (int d = 0; d < 6; d++) {
                int direction = d, reverse = (d + 3) % 6;
                Coords next = BoardScenes.CENTER.translated(d);
                var scene = BoardScenes.scene(c -> BoardScenes.tile(c,
                      c.equals(BoardScenes.CENTER) ? pair.getFirst() : pair.getLast(),
                      c.equals(BoardScenes.CENTER) ? 1 << direction : 1 << reverse, 0, BoardScene.Surface.GRASS));
                var first = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
                var second = BoardRoad.of(scene, scene.tile(next));
                Vector3 gate = gate(BoardScenes.CENTER, d), across = new Vector3(-gate.y, gate.x, 0).nor();
                var a = first.joins().getFirst();
                var b = second.joins().getFirst();
                for (float offset = -4; offset <= 4; offset++) {
                    Vector3 p = new Vector3(gate).mulAdd(across, offset);
                    Vector3 q = new Vector3(gate).scl(-1).mulAdd(across, offset);
                    assertEquals(.5f, a.coverage(p.x, p.y), .001f);
                    assertEquals(.5f, b.coverage(q.x, q.y), .001f);
                }
                Vector3 along = new Vector3(gate).nor();
                for (float progress = -20; progress < 35; progress += 2) {
                    Vector3 edgePoint = new Vector3(along).scl(progress).mulAdd(across, BoardRoad.Kind.PAVED.halfWidth);
                    assertEquals(0, first.distance(edgePoint.x, edgePoint.y), .001f,
                          "The material transition must not squeeze the carriageway");
                }
            }
        }
    }

    @Test
    void junctionPaintFollowsThePavedRouteAndDoesNotSpillOntoAnAlley() {
        Coords alley = BoardScenes.CENTER.translated(2);
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c,
              c.equals(alley) ? BoardRoad.Kind.ALLEY : BoardRoad.Kind.PAVED,
              c.equals(BoardScenes.CENTER) ? 13 : c.equals(alley) ? 32 : 9, 0, BoardScene.Surface.GRASS));
        var road = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
        var paint = road.markings(BoardScenes.CENTER, 13);
        Vector3 branch = gate(BoardScenes.CENTER, 2).nor();
        for (float at = 14; at < 36; at += .5f) {
            assertFalse(paint.contains(branch.x * at, branch.y * at), "No stranded lane dashes on an unmarked branch");
        }
        var straightScene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.GRASS));
        var straight = BoardRoad.of(straightScene, straightScene.tile(BoardScenes.CENTER)).markings(BoardScenes.CENTER, 9);
        // Priority affects stop bars, not the clear space needed for turns across the divider.
        for (float y = -8; y <= 8; y += .25f) {
            assertFalse(paint.contains(0, y), "The junction leaves the through divider clear for turning traffic");
        }
        for (float y = 31; y <= 34; y += .25f) {
            assertTrue(paint.contains(0, y) && paint.contains(0, -y), "Both priority approaches channel traffic with solid lines");
        }
        assertFalse(straight.contains(0, 35), "A separate straight road retains the gap at its border");
    }

    @Test
    void allRoadLayersLieOnTheExistingRampAndDoNotChangeSupport() {
        for (int d = 0; d < 6; d++) {
            int direction = d;
            Coords next = BoardScenes.CENTER.translated(d);
            var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED,
                  c.equals(BoardScenes.CENTER) ? 1 << direction : c.equals(next) ? 1 << ((direction + 3) % 6) : 0,
                  c.equals(BoardScenes.CENTER) ? 2 : 0, BoardScene.Surface.GRASS));
            var tile = scene.tile(BoardScenes.CENTER);
            var surface = new BoardSurface(scene, tile);
            var road = BoardRoad.of(scene, tile);
            int triangles = 0;
            for (var patch : GpuRoads.patches(tile, road)) {
                for (var triangle : GpuRoads.drape(tile, surface, patch)) {
                    Vector3 p = new Vector3(triangle.a()).add(triangle.b()).add(triangle.c()).scl(1f / 3);
                    // A splat borrows whole faces; fragments outside its mask never appear.
                    if (!patch.shape().contains((p.x - BoardGeometry.centerX(BoardScenes.CENTER)) / BoardGeometry.hexScale(),
                          (p.y - BoardGeometry.centerY(BoardScenes.CENTER)) / BoardGeometry.hexScale())) { continue; }
                    // Rounding the centroid's XY can change its height on a steep, narrow triangle. Compare both
                    // planes at that same point instead of comparing the sampled ground to averaged vertex Z.
                    float painted = new BoardSurface.Face(triangle.a(), triangle.b(), triangle.c(), BoardSurface.Finish.TOP)
                          .height(p.x, p.y);
                    assertEquals(surface.height(p.x, p.y) + patch.lift() * BoardGeometry.hexScale(), painted, .002f,
                          "Carrier " + triangle + " direction " + direction + " patch " + patch.texture());
                    triangles++;
                }
            }
            assertTrue(triangles > 10);
            Vector3 shared = BoardGeometry.center(BoardScenes.CENTER, 0).lerp(BoardGeometry.center(next, 0), .5f);
            assertEquals(BoardGeometry.level(), surface.height(shared.x, shared.y), .01f);
        }
    }

    @Test
    void flatRoadsKeepTheHexMeshAndUseMasksForEdgesAndMarkings() {
        for (var kind : List.of(BoardRoad.Kind.PAVED, BoardRoad.Kind.DIRT, BoardRoad.Kind.GRAVEL)) {
            var scene = BoardScenes.scene(c -> BoardScenes.tile(c, kind, 9, 0, BoardScene.Surface.GRASS));
            var tile = scene.tile(BoardScenes.CENTER);
            var surface = new BoardSurface(scene, tile);
            var road = BoardRoad.of(scene, tile);
            assertEquals(6, surface.faces.size(), "A flat road must not subdivide the terrain");
            float inside = 0, outside = 0;
            for (var patch : GpuRoads.patches(tile, road)) {
                assertTrue(GpuRoads.drape(tile, surface, patch).size() <= surface.faces.size(),
                      "A dash, shoulder or tyre mark must not split terrain triangles");
                var mask = GpuRoads.mask(road, patch);
                float half = kind == BoardRoad.Kind.DIRT ? BoardRoad.RUT_OFFSET + BoardRoad.RUT_REACH : kind.halfWidth;
                inside = Math.max(inside, BoardScenes.maskAlpha(mask, half - 1.5f, 8));
                outside = Math.max(outside, BoardScenes.maskAlpha(mask, half + 3.5f, 8));
            }
            assertTrue(inside > .4f, "The mask preserves the road's width for " + kind);
            assertEquals(0, outside, "Borrowing terrain faces must not paint the surrounding hex");
        }
    }

    @Test
    void repeatedRoadsShareCoverageWithoutSharingWorldCoordinates() {
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.GRASS));
        var road = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
        var patch = GpuRoads.patches(scene.tile(BoardScenes.CENTER), road).stream()
              .filter(p -> p.texture().equals("roads/asphalt") && p.lift() == GpuRoads.SURFACE_LIFT).findFirst().orElseThrow();
        var data = GpuRoads.mask(road, patch);
        var masks = new GpuRoads.Masks();
        assertSame(data, masks.share(data));
        assertSame(data, masks.share(GpuRoads.mask(road, patch)), "Identical roads in different chunks share mask storage");
        float[] previous = null;
        for (var coords : List.of(BoardScenes.CENTER, BoardScenes.CENTER.translated(0))) {
            var tile = scene.tile(coords);
            var surface = new BoardSurface(scene, tile);
            var mesh = new VulkanMeshWriter(GpuRoads.COAT_FLOATS);
            var triangles = GpuRoads.drape(tile, surface, patch);
            var coat = new TerrainRoutes.RoadPatch(patch, data, triangles, false, tile, surface);
            GpuRoads.write(() -> mesh, coat, new GpuRoads.Normals(), new float[mesh.stride()], patch.textureRepeat(1));
            assertEquals(triangles.size() * 3, mesh.indices.size, "Mask UVs do not require additional geometry");
            int stride = mesh.stride(), maskOffset = 8;
            float[] vertices = mesh.vertices.toArray();
            if (previous != null) {
                assertEquals(previous.length, vertices.length);
                assertNotEquals(previous[1], vertices[1], "The two carriers occupy different hexes");
                for (int i = 0; i < vertices.length; i += stride) {
                    assertEquals(previous[i + maskOffset], vertices[i + maskOffset], .00001f);
                    assertEquals(previous[i + maskOffset + 1], vertices[i + maskOffset + 1], .00001f,
                          "A shared atlas slot still maps the road onto each hex's own terrain");
                }
            }
            previous = vertices;
        }
    }

    @Test
    void packedCoatsKeepTheirAppearanceAndGeometryWhenTheStreetIsReused() {
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED, 9, 0, BoardScene.Surface.GRASS));
        var road = BoardRoad.of(scene, scene.tile(BoardScenes.CENTER));
        var at = BoardScenes.CENTER;
        var tile = scene.tile(at);
        var surface = new BoardSurface(scene, tile);
        var patches = GpuRoads.patches(tile, road).stream().map(p -> new TerrainRoutes.RoadPatch(
              p, GpuRoads.mask(road, p), GpuRoads.drape(tile, surface, p), false, tile, surface)).toList();
        var terrain = new PreparedTerrain(Map.of(at, surface), null, null, Map.of(), Map.of(), Map.of(),
              Map.of(), Map.of(at, patches), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
        var assets = new GpuAssets();
        var roads = new VulkanRoads(assets, scene, null, null);
        var run = roads.queueMasks(terrain, List.of(at), ForkJoinPool.commonPool()).getFirst();
        var section = roads.collect(run, true);
        var finishes = new ArrayList<Integer>();
        var packed = new ArrayList<float[]>();
        var triangles = new ArrayList<short[]>();
        var atlas = roads.pack((owner, material, vertices, count, indices, size) -> {
            assertEquals(at, owner);
            assertTrue(count > 0);
            assertEquals(0, size % 3);
            for (short index : indices) { assertTrue(Short.toUnsignedInt(index) < count); }
            int tag = Math.round((-1 - vertices[14]) * 64);
            finishes.add((tag & 15) - 8);
            for (int i = 0; i < count; i++) { assertEquals(vertices[14], vertices[i * 16 + 14]); }
            packed.add(Arrays.copyOf(vertices, count * 16));
            triangles.add(indices);
        }, Map.of());
        assertEquals(1, atlas.layers());
        assertEquals(atlas.width() * atlas.height() / 2, atlas.blocks().get().remaining(), "One BC4 mask layer");
        assertTrue(finishes.stream().distinct().count() > 2);
        assertEquals(run.patches().stream().map(p -> GpuRoads.finish(p.patch())).toList(), finishes);

        var edited = new VulkanRoads(assets, scene, null, null);
        var masks = new HashMap<BoardScene.Pixels, VulkanRoads.Encoded>();
        section.index(masks);
        edited.retain(scene, Map.of(at, section), masks, Set.of());
        var cached = edited.queueMasks(null, List.of(at), ForkJoinPool.commonPool()).getFirst();
        assertSame(section, edited.collect(cached, true), "A surviving street needs no refitting");
        var repacked = edited.pack((owner, material, vertices, count, indices, size) -> {
            assertSame(triangles.removeFirst(), indices);
            assertArrayEquals(packed.removeFirst(), Arrays.copyOf(vertices, count * 16));
        }, Map.of());
        assertTrue(packed.isEmpty());
        assertEquals(atlas.blocks().get(), repacked.blocks().get());
    }

    @Test
    void roadTerrainSelectsItsNativeKind() {
        Hex hex = new Hex(0);
        for (int level = 1; level <= 4; level++) {
            hex.addTerrain(new Terrain(Terrains.ROAD, level, true, 9));
            assertNotEquals(BoardRoad.Kind.NONE, BoardRoad.capture(hex));
        }
        hex.addTerrain(new Terrain(Terrains.ROAD, 17, true, 9));
        assertEquals(BoardRoad.Kind.PAVED, BoardRoad.capture(hex));
        hex.removeTerrain(Terrains.ROAD);
        hex.addTerrain(new Terrain(Terrains.ROAD_FLUFF, 1));
        assertEquals(BoardRoad.Kind.NONE, BoardRoad.capture(hex));
    }

    @Test
    void changingRoadKindInvalidatesGeometryAndSurroundingGroundStillBlends() {
        var before = BoardScenes.scene(c -> BoardScenes.tile(c, c.equals(BoardScenes.CENTER) ? BoardRoad.Kind.PAVED : BoardRoad.Kind.NONE,
              c.equals(BoardScenes.CENTER) ? 9 : 0, 0, c.getX() < 5 ? BoardScene.Surface.GRASS : BoardScene.Surface.SAND));
        var after = BoardScenes.scene(c -> BoardScenes.tile(c, c.equals(BoardScenes.CENTER) ? BoardRoad.Kind.ALLEY : BoardRoad.Kind.NONE,
              c.equals(BoardScenes.CENTER) ? 9 : 0, 0, c.getX() < 5 ? BoardScene.Surface.GRASS : BoardScene.Surface.SAND));
        assertFalse(before.tile(BoardScenes.CENTER).sameGeometry(after.tile(BoardScenes.CENTER)));
        assertNotEquals(BoardSurface.geometryKey(before, before.tile(BoardScenes.CENTER)), BoardSurface.geometryKey(after, after.tile(BoardScenes.CENTER)));
        Vector3 edge = BoardGeometry.center(BoardScenes.CENTER, 0).lerp(BoardGeometry.center(BoardScenes.CENTER.translated(1), 0), .5f);
        var cover = BoardSurfaceBlend.sample(before, before.tile(BoardScenes.CENTER), edge.x, edge.y, edge.z);
        assertTrue(cover.grass() > .1f && cover.sand() > .1f, "Natural verges still blend across the road tile's border");
    }

    @Test
    void plainRoadsRunStraightThroughAZigzagOfHexesAndBothSidesAgreeOnEveryCrossing() {
        // A road running east on this lattice alternates north-east and south-east exits.
        Map<Coords, Integer> chain = Map.of(new Coords(2, 4), 18, new Coords(3, 3), 20, new Coords(4, 4), 34,
              new Coords(5, 3), 20, new Coords(6, 4), 34);
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, chain.containsKey(c) ? BoardRoad.Kind.PAVED : BoardRoad.Kind.NONE,
              chain.getOrDefault(c, 0), 0, BoardScene.Surface.GRASS));
        int crossings = 0;
        for (var at : chain.keySet()) {
            var bends = BoardRoad.bends(at, c -> BoardRoad.Node.of(scene.tile(c)));
            for (int d = 0; d < 6; d++) {
                var next = at.translated(d);
                if (!chain.containsKey(next) || (chain.get(at) & 1 << d) == 0) { continue; }
                var out = bends.apply(d);
                var in = BoardRoad.bends(next, c -> BoardRoad.Node.of(scene.tile(c))).apply((d + 3) % 6);
                assertTrue(out != null && in != null, "Plain roads at one level bend through their shared border");
                assertTrue(out.epsilonEquals(new Vector2(in).scl(-1), 1e-5f),
                      "Both hexes cross their border along one direction: " + out + " / " + in);
                int before = Integer.numberOfTrailingZeros(chain.get(at) & ~(1 << d));
                int after = Integer.numberOfTrailingZeros(chain.get(next) & ~(1 << (d + 3) % 6));
                if (chain.containsKey(at.translated(before)) && chain.containsKey(next.translated(after))) {
                    assertEquals(0, out.y, 1e-4f, "An eastward zigzag of hexes is one straight road");
                }
                crossings++;
            }
        }
        assertEquals(8, crossings);
    }

    @Test
    void oppositeExitsStayStraightBesideTurnsAndGradesInEveryOrientation() {
        for (int x : new int[] { 3, 4 }) {
            Coords at = new Coords(x, 4);
            for (int axis = 0; axis < 3; axis++) {
                int forward = axis, reverse = axis + 3;
                Coords before = at.translated(forward), after = at.translated(reverse);
                for (boolean graded : new boolean[] { false, true }) {
                    var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED,
                          c.equals(at) ? (1 << forward) | (1 << reverse)
                                : c.equals(before) ? (1 << reverse) | (1 << ((forward + 1) % 6))
                                : c.equals(after) ? (1 << forward) | (1 << ((reverse + 1) % 6)) : 0,
                          graded && c.equals(after) ? 2 : 3, BoardScene.Surface.GRASS));
                    var road = BoardRoad.of(scene, scene.tile(at));
                    Vector3 gate = gate(at, forward), across = new Vector3(-gate.y, gate.x, 0).nor();
                    for (float along = -1; along <= 1; along += .125f) {
                        for (float offset : new float[] { -8, -4, 0, 4, 8 }) {
                            Vector3 point = new Vector3(gate).scl(along).mulAdd(across, offset);
                            assertEquals(Math.abs(offset) - BoardRoad.Kind.PAVED.halfWidth,
                                  road.distance(point.x, point.y), .002f,
                                  "Opposite exits must keep their straight centre and width beside another hex's turn");
                            assertEquals(1, Math.abs(road.wheelDirection(point.x, point.y).dot(
                                  new Vector2(gate.x, gate.y).nor())), .0001f);
                        }
                    }
                    for (int d : new int[] { forward, reverse }) {
                        var neighbor = at.translated(d);
                        var out = BoardRoad.bends(at, c -> BoardRoad.Node.of(scene.tile(c))).apply(d);
                        var in = BoardRoad.bends(neighbor, c -> BoardRoad.Node.of(scene.tile(c))).apply((d + 3) % 6);
                        if (graded && d == reverse) {
                            assertTrue(out == null && in == null, "A grade retains both straight ramp corridors");
                        } else {
                            assertTrue(out != null && in != null, "A level turn may approach from the whole neighbouring hex");
                            assertTrue(out.epsilonEquals(new Vector2(in).scl(-1), .00001f),
                                  "Both road halves must retain one shared tangent");
                        }
                    }
                }
            }
        }
    }

    @Test
    void theLastHexBeforeASquareCrossingTurnsIntoItsCorridorAlongOneWideArc() {
        // As before the Fire and Ice 2 bridge: a plain road turns in its last hex towards a crossing that stays square,
        // here a junction. Its turn must not be left until the mouth of that crossing's straight corridor.
        Map<Coords, Integer> chain = Map.of(new Coords(2, 4), 18, new Coords(3, 3), 20, new Coords(4, 4), 34,
              new Coords(5, 3), 21);
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, chain.containsKey(c) ? BoardRoad.Kind.PAVED : BoardRoad.Kind.NONE,
              chain.getOrDefault(c, 0), 0, BoardScene.Surface.GRASS));
        var at = new Coords(4, 4);
        var road = BoardRoad.of(scene, scene.tile(at));
        float west = gate(at, 5).x + 1, east = gate(at, 1).x - 1, apothem = gate(at, 0).len();
        int samples = (int) (east - west);
        float[] y = new float[samples + 1];
        for (int i = 0; i <= samples; i++) {
            // The centre line crosses each vertical line once; the edge distance is smallest on it.
            float x = west + i, low = -apothem, high = apothem;
            for (int step = 0; step < 60; step++) {
                float a = high - .618f * (high - low), b = low + .618f * (high - low);
                if (road.distance(x, a) < road.distance(x, b)) { high = b; } else { low = a; }
            }
            y[i] = (low + high) / 2;
        }
        float sharpest = Float.POSITIVE_INFINITY;
        int window = 8;
        for (int i = 0; i + window < samples; i++) {
            float turn = Math.abs((float) (Math.atan2(y[i + window + 1] - y[i + window], 1) - Math.atan2(y[i + 1] - y[i], 1)));
            float length = 0;
            for (int j = i; j < i + window; j++) { length += (float) Math.hypot(1, y[j + 1] - y[j]); }
            sharpest = Math.min(sharpest, length / Math.max(turn, 1e-6f));
        }
        assertTrue(sharpest > apothem / 2, "The road turns along a wide arc, not a kink: radius " + sharpest);
    }

    /** Whether an area covers any point of a half-pixel grid over its bounds: more than a rounding sliver. */
    private static boolean covers(Area area) {
        var bounds = area.getBounds2D();
        for (double x = Math.floor(bounds.getMinX()); x <= bounds.getMaxX(); x += .5) {
            for (double y = Math.floor(bounds.getMinY()); y <= bounds.getMaxY(); y += .5) {
                if (area.contains(x, y)) { return true; }
            }
        }
        return false;
    }

    private static Vector3 gate(Coords at, int d) {
        return BoardGeometry.center(at.translated(d), 0).sub(BoardGeometry.center(at, 0)).scl(.5f / BoardGeometry.hexScale());
    }

    @Test
    void constantWidthCurvesJunctionsAndFlatEndCapsMatchTheirSharedClearance() {
        for (int exits : new int[] { 0, 1, 3, 5, 9, 18, 21, 27 }) {
            var road = BoardRoad.clearance(BoardScenes.CENTER, exits);
            for (float margin : new float[] { -3, 0, BoardRoad.SHOULDER }) {
                var footprint = road.footprint(margin);
                for (float x = -48.37f; x <= 48; x += 1) {
                    for (float y = -48.21f; y <= 48; y += 1) {
                        float distance = road.distance(x, y) - margin;
                        // AWT rounds circular arcs to cubic segments. Allow only a small fraction of a mask texel
                        // at the boundary; preserve the whole interior, shoulders, joins and flat terminal cuts.
                        if (Math.abs(distance) <= .015f) { continue; }
                        assertTrue(footprint.contains(x, y) == (distance < 0),
                              "Footprint and clearance disagree: exits=" + exits + " margin=" + margin + " at " + x + "," + y);
                    }
                }
            }
        }
    }

    @Test
    void callersCanTrimACachedFootprintWithoutChangingAnotherPatchOrMargin() {
        var road = BoardRoad.clearance(BoardScenes.CENTER, 21);
        Area original = road.footprint(0), shoulder = road.footprint(BoardRoad.SHOULDER);
        var trimmed = road.footprint(0);
        trimmed.reset();
        var widened = road.footprint(BoardRoad.SHOULDER);
        widened.add(new Area(new Rectangle2D.Float(-100, -100, 200, 200)));

        assertFalse(road.footprint(0).isEmpty());
        original.exclusiveOr(road.footprint(0));
        shoulder.exclusiveOr(road.footprint(BoardRoad.SHOULDER));
        assertTrue(original.isEmpty(), "An individual patch may not mutate the cached road core");
        assertTrue(shoulder.isEmpty(), "An individual patch may not mutate a cached shoulder");
    }

    private record Point(float x, float y, float width) { }

    @Test
    void boundedSamplingMatchesExhaustiveProjectionIncludingOpenEndsAndVaryingWidths() throws Exception {
        Class<?> pointType = Class.forName(BoardRoad.class.getName() + "$Point");
        Constructor<?> constructor = pointType.getDeclaredConstructor(float.class, float.class, float.class);
        constructor.setAccessible(true);
        Method bounds = BoardRoad.class.getDeclaredMethod("sampleBounds", List.class);
        bounds.setAccessible(true);
        Method sample = BoardRoad.class.getDeclaredMethod("pathSample", float.class, float.class, List.class,
              byte[].class, int.class, int.class, bounds.getReturnType());
        sample.setAccessible(true);
        List<Method> fields = new ArrayList<>();
        for (String field : List.of("distance", "edge", "dx", "dy", "width")) {
            Method method = sample.getReturnType().getDeclaredMethod(field);
            method.setAccessible(true);
            fields.add(method);
        }
        Random random = new Random(0x71DE);
        for (int fixture = 0; fixture < 12; fixture++) {
            List<List<Point>> paths = new ArrayList<>();
            List<List<Object>> actualPaths = new ArrayList<>();
            byte[] ends = new byte[5];
            for (int p = 0; p < ends.length; p++) {
                List<Point> path = new ArrayList<>();
                List<Object> actual = new ArrayList<>();
                float cx = random.nextFloat(-80, 80), cy = random.nextFloat(-80, 80);
                if (fixture == 0) { cx = cy = 0; }
                int points = fixture == 8 ? 2 : fixture == 9 ? 7 : fixture == 10 ? 1 : 129;
                for (int i = 0; i < points; i++) {
                    double angle = i * Math.PI / 64;
                    Point point = new Point(cx + 40 * (float) Math.cos(angle), cy + 40 * (float) Math.sin(angle),
                          random.nextFloat(1, 24));
                    // Exercise the old degenerate-segment behavior too; bounds must not skip its NaN edge.
                    if (fixture == 11 && i == 64) { point = path.getLast(); }
                    path.add(point);
                    actual.add(constructor.newInstance(point.x, point.y, point.width));
                }
                paths.add(path);
                actualPaths.add(actual);
                ends[p] = (byte) random.nextInt(16);
            }
            Object index = bounds.invoke(null, actualPaths);
            for (int i = 0; i < 500; i++) {
                float x = random.nextFloat(-150, 150), y = random.nextFloat(-150, 150);
                if (i < paths.getFirst().size()) { x = paths.getFirst().get(i).x; y = paths.getFirst().get(i).y; }
                int open = i % 3 == 0 ? 0 : i % 3 == 1 ? 1 : 4, only = i % 6 - 1;
                Object value = sample.invoke(null, x, y, actualPaths, ends, open, only, i % 2 == 0 ? index : null);
                float[] actual = new float[fields.size()];
                for (int field = 0; field < actual.length; field++) { actual[field] = (float) fields.get(field).invoke(value); }
                assertArrayEquals(exhaustive(x, y, paths, ends, open, only), actual,
                      "All results retain the original segment order and exact projection arithmetic");
            }
        }
    }

    @Test
    void combinedWearRetainsHeadingAndLanePositionAcrossEveryExitPattern() {
        Random random = new Random(0xCAFE);
        for (int exits = 1; exits < 64; exits++) {
            var road = BoardRoad.clearance(BoardScenes.CENTER, exits);
            var sampler = road.new MaskSampler();
            for (int i = 0; i < 128; i++) {
                float x = random.nextFloat(-100, 100), y = random.nextFloat(-100, 100);
                assertEquals(road.distance(x, y), sampler.distance(x, y));
                float across = sampler.pavedWear(x, y);
                assertEquals(road.wheelDirection(x, y), sampler.heading);
                assertEquals(road.wearLane(x, y), across);
            }
        }
    }

    /** The previous exhaustive calculation, without bounds or shortcuts, is the numerical reference. */
    private static float[] exhaustive(float x, float y, List<List<Point>> paths, byte[] ends, int open, int only) {
        float distance = Float.POSITIVE_INFINITY, edge = Float.POSITIVE_INFINITY, alongX = 0, alongY = 1, width = 0;
        for (int p = Math.max(0, only); p < (only < 0 ? paths.size() : only + 1); p++) {
            var path = paths.get(p);
            boolean first = (ends[p] & open) != 0, last = (ends[p] & open << 1) != 0;
            for (int i = 1; i < path.size(); i++) {
                Point a = path.get(i - 1), b = path.get(i);
                float dx = b.x - a.x, dy = b.y - a.y;
                float along = ((x - a.x) * dx + (y - a.y) * dy) / (dx * dx + dy * dy);
                float t = Math.clamp(along, first && i == 1 ? Float.NEGATIVE_INFINITY : 0,
                      last && i == path.size() - 1 ? Float.POSITIVE_INFINITY : 1);
                float ex = x - a.x - t * dx, ey = y - a.y - t * dy;
                float near = (float) Math.sqrt((double) ex * ex + (double) ey * ey);
                t = Math.clamp(t, 0, 1);
                edge = Math.min(edge, near - a.width - t * (b.width - a.width));
                if (near < distance) { distance = near; alongX = dx; alongY = dy; width = a.width + t * (b.width - a.width); }
            }
        }
        return new float[] { distance, edge, alongX, alongY, width };
    }
}
