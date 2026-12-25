/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

class BoardWaterSlopeTest {
    @Test
    void boardEdgeCutsCloseToTheDrawnGradedLavaAndWater() {
        BoardScene lava = BoardScenes.scene(new File("data/boards/Map Pack Volcanic/16x17 Dome Vent 1.board"));
        int checked = 0;
        for (BoardScene scene : List.of(lava, BoardWaterfallTest.withWater(lava))) {
            for (var tile : scene.tiles()) {
                if (!tile.liquid().present()) { continue; }
                BoardSurface surface = new BoardSurface(scene, tile);
                Vector3[] bed = surface.waterGeometry().bedOutline();
                for (int edge = 0; edge < 6; edge++) {
                    if (scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(edge))) != null) { continue; }
                    int side = edge;
                    var cut = surface.cutFaces.stream().filter(face -> face.landEdge() == side).toList();
                    for (int i = 0; i < BoardSurface.SHORE_SEGMENTS; i++) {
                        int at = edge * BoardSurface.SHORE_SEGMENTS + i, next = (at + 1) % bed.length;
                        for (float t : new float[] { 0, .5f, 1 }) {
                            Vector3 top = new Vector3(surface.water.get(at)).lerp(surface.water.get(next), t);
                            Vector3 bottom = new Vector3(bed[at]).lerp(bed[next], t);
                            if (top.z - bottom.z < .01f) { continue; }
                            for (Vector3 point : List.of(top, bottom)) {
                                float gap = Float.POSITIVE_INFINITY;
                                for (var face : cut) { gap = Math.min(gap, distanceToFace(point, face)); }
                                assertTrue(gap < .003f, "Board-edge cut must join its actual graded rim and bed: "
                                      + tile.coords() + ", " + tile.liquid().kind() + ", " + point + ", gap=" + gap);
                            }
                            checked++;
                        }
                    }
                    for (var face : cut) {
                        for (Vector3 point : List.of(face.a(), face.b(), face.c())) {
                            assertTrue(point.z <= surface.waterHeight(point.x, point.y) + .003f,
                                  "The cut must not protrude above the liquid at " + tile.coords() + ": " + point);
                        }
                    }
                }
            }
        }
        assertTrue(checked > 100, "Exercise both ends of several graded board-edge cuts");
    }

    @ParameterizedTest
    @EnumSource(value = TerrainLod.class, names = "FAR", mode = EnumSource.Mode.EXCLUDE)
    void frozenBoardEdgesMeetTheBedWithoutClosingSharedMouths(TerrainLod lod) {
        for (boolean vacuum : new boolean[] { false, true }) {
            List<BoardScene.Tile> tiles = new ArrayList<>();
            for (int x = 0; x < 3; x++) {
                for (int y = 0; y < 3; y++) {
                    tiles.add(BoardScenes.newTile(new Coords(x, y), vacuum ? y : 0, x + 1, !vacuum, 0,
                          BoardScene.Surface.SAND, List.of(), List.of()));
                }
            }
            var scene = new BoardScene(0, 3, 3, tiles, List.of(), List.of(), -1, "", List.of());
            if (vacuum) { scene = BoardScene.Landscape.of(scene, BoardScene.Environment.VACUUM, null).shown(); }
            boolean graded = false;
            for (var tile : scene.tiles()) {
                var surface = new BoardSurface(scene, tile, lod);
                var geometry = surface.waterGeometry();
                graded |= geometry.graded();
                assertTrue(surface.waterFaces.isEmpty() && surface.cutFaces.isEmpty());
                int exposed = 0;
                for (int edge = 0; edge < 6; edge++) {
                    if (scene.neighbor(tile, BoardGeometry.edgeDirection(edge)) != null) { continue; }
                    exposed++;
                    for (int j = 0; j < BoardSurface.SHORE_SEGMENTS; j++) {
                        int i = edge * BoardSurface.SHORE_SEGMENTS + j;
                        var bed = geometry.bedOutline()[i];
                        var rim = new Vector3(geometry.waterline()[i]).add(0, 0, BoardGeometry.hexScale());
                        for (var point : List.of(bed, new Vector3(bed).lerp(rim, .5f), rim)) {
                            assertTrue(geometry.iceBroken().stream().anyMatch(f -> distanceToFace(point, f) < .003f),
                                  "Missing ice section at " + tile.coords() + " edge " + edge + " point " + point);
                        }
                    }
                }
                assertEquals(2 * exposed * BoardSurface.SHORE_SEGMENTS, geometry.iceBroken().size(),
                      "Close only the outside of the board");
            }
            assertEquals(vacuum, graded);
        }
    }

    @ParameterizedTest
    @EnumSource(value = TerrainLod.class, names = "FAR", mode = EnumSource.Mode.EXCLUDE) // FAR has no bank walls
    void descendingDomeVentBanksMeetAcrossGradedStripsAndRemainingWalls(TerrainLod lod) {
        BoardScene lava = BoardScenes.scene(new File("data/boards/Map Pack Volcanic/16x17 Dome Vent 2.board"));
        for (BoardScene scene : List.of(lava, BoardWaterfallTest.withWater(lava))) {
            for (boolean transitions : new boolean[] { false, true }) {
                BoardScenes.withTransitions(transitions, () -> checkDescendingBankContacts(scene, lod));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = TerrainLod.class, names = "FAR", mode = EnumSource.Mode.EXCLUDE)
    void descendingLavaSharesTheBankOfTheSameWaterStream(TerrainLod lod) {
        BoardScene lava = BoardScenes.scene(new File("data/boards/Map Pack Volcanic/16x17 Lava Fall.board"));
        var upper = new Coords(5, 9);
        var lower = new Coords(4, 9);
        int edge = Math.floorMod(1 - upper.direction(lower), 6);
        for (BoardScene scene : List.of(lava, BoardWaterfallTest.withWater(lava))) {
            var high = new BoardSurface(scene, scene.tile(upper), lod);
            var low = new BoardSurface(scene, scene.tile(lower), lod);
            assertTrue(BoardSurface.waterSlope(high.tile, low.tile));
            int shared = 0;
            for (int k : new int[] { edge, (edge + 1) % 6 }) {
                if (!high.relief.sharedStreamBank(k)) { continue; }
                assertSharedBank(high, low, edge, k);
                shared++;
            }
            assertTrue(shared > 0, high.tile.liquid().kind() + " must slope down to the ground of hex 0609");
        }
    }

    private static void checkDescendingBankContacts(BoardScene scene, TerrainLod lod) {
        float floor = BoardGeometry.floor(scene);
        int checked = 0;
        for (var tile : scene.tiles()) {
            if (!tile.liquid().present()) { continue; }
            BoardSurface surface = new BoardSurface(scene, tile, lod);
            var walls = surface.walls(scene, floor);
            for (int edge = 0; edge < 6; edge++) {
                var lower = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(edge)));
                if (!BoardSurface.waterSlope(tile, lower) || lower.elevation() >= tile.elevation()) { continue; }
                for (int k : new int[] { edge, (edge + 1) % 6 }) {
                    if (!surface.relief.sharedStreamBank(k)) { continue; }
                    assertSharedBank(surface, new BoardSurface(scene, lower, lod), edge, k);
                    checked++;
                }
            }
            for (var side : surface.sides(scene, floor)) {
                var lower = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(side.edge())));
                if (!BoardSurface.waterSlope(tile, lower) || lower.elevation() >= tile.elevation()) { continue; }
                for (var point : List.of(side.a(), side.b(), new Vector3(side.a().x, side.a().y, side.lowA()),
                      new Vector3(side.b().x, side.b().y, side.lowB()))) {
                    float distance = Float.POSITIVE_INFINITY;
                    for (var face : walls) { distance = Math.min(distance, distanceToFace(point, face)); }
                    assertTrue(distance < .004f, "A descending bank's wall must reach its rim and foot: "
                          + tile.coords() + ", " + tile.liquid().kind() + ", " + lod + ", transitions="
                          + BoardGeometry.tuning().transitions() + ", point=" + point + ", gap=" + distance);
                }
                checked++;
            }
        }
        assertTrue(checked >= 4, "Exercise several narrow banks on Dome Vent 2");
    }

    private static void assertSharedBank(BoardSurface high, BoardSurface low, int edge, int k) {
        Vector3 end = high.outline.get(k * BoardSurface.SHORE_SEGMENTS);
        Vector3 rim = high.relief.seam(edge, k, 0);
        rim.z = (high.tile.elevation() + low.tile.elevation()) * .5f * BoardGeometry.level();
        for (float t : new float[] { 0, .25f, .5f, .75f, 1 }) {
            Vector3 p = new Vector3(end).lerp(rim, t);
            for (var surface : List.of(high, low)) {
                float gap = Float.POSITIVE_INFINITY;
                for (var face : surface.faces) {
                    if (face.finish() == BoardSurface.Finish.TOP || face.finish() == BoardSurface.Finish.SHORE) {
                        gap = Math.min(gap, distanceToFace(p, face));
                    }
                }
                assertTrue(gap < .005f, "Both banks must reach the shared strip at " + surface.tile.coords()
                      + ", sample=" + p + ", gap=" + gap);
            }
        }
    }

    @Test
    void mountainLakeHasContinuousBanksAtEachShortDescent() {
        var scene = BoardScenes.scene(new File("data/boards/Map Set 2/16x17 Mountain Lake.board"));
        for (var step : List.of(List.of(new Coords(6, 7), new Coords(7, 6)),
              List.of(new Coords(7, 6), new Coords(8, 6)), List.of(new Coords(8, 9), new Coords(9, 9)))) {
            var high = new BoardSurface(scene, scene.tile(step.getFirst()));
            var low = new BoardSurface(scene, scene.tile(step.getLast()));
            int edge = Math.floorMod(1 - step.getFirst().direction(step.getLast()), 6);
            assertTrue(high.sides(scene, BoardGeometry.floor(scene)).stream().noneMatch(side -> side.edge() == edge),
                  "No vertical wall may cut across the descent at " + step);
            assertSharedBank(high, low, edge, edge);
            assertSharedBank(high, low, edge, (edge + 1) % 6);
            assertBankLighting(scene, high, low);
        }
        // The toe of the hillside at 1009 used to fold the dry ground back into a vertical wedge.
        var opposite = new BoardSurface(scene, scene.tile(new Coords(8, 10)));
        for (var bank : List.of(new BoardSurface(scene, scene.tile(new Coords(9, 8))), opposite)) {
            for (var face : bank.faces) {
                if (face.finish() != BoardSurface.Finish.TOP) { continue; }
                Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                assertTrue(normal.z > .3f, "Sharp or inverted grass triangle beside the stream: " + face);
            }
        }
        // The cliff recedes towards the water at 0911. Its inland end must still meet the level plateau.
        Vector3 far = opposite.relief.seam(0, 0, 0);
        assertTrue(opposite.faces.stream().filter(face -> face.finish() == BoardSurface.Finish.TOP)
              .anyMatch(face -> face.a().epsilonEquals(far, .005f) || face.b().epsilonEquals(far, .005f)
                    || face.c().epsilonEquals(far, .005f)), "Detached inland end at " + far);
    }

    @Test
    void mountainLakeDoesNotPaintAnotherWaterlineOnTheDryBank() {
        var scene = BoardScenes.scene(new File("data/boards/Map Set 2/16x17 Mountain Lake.board"));
        for (var at : List.of(new Coords(8, 9), new Coords(9, 9))) {
            var surface = new BoardSurface(scene, scene.tile(at));
            boolean damp = false;
            boolean dry = false;
            for (var face : surface.faces) {
                if (face.finish() != BoardSurface.Finish.TOP) { continue; }
                for (var p : List.of(face.a(), face.b(), face.c())) {
                    var shade = surface.relief.shade(p);
                    if (shade == null || shade.kind() != BoardRelief.Kind.GROUND) { continue; }
                    var data = TerrainSculpt.sculptVertex(p, shade, 0, surface).color;
                    float water = (data.g * 255 - 64 + data.b * 8) * BoardGeometry.level() - BoardGeometry.hexScale();
                    assertTrue(water <= p.z + .001f, "Detached water on " + at + " near " + p);
                    damp |= Math.abs(p.z - water) < .01f;
                    dry |= p.z - water > BoardGeometry.hexScale() * .9f;
                }
            }
            assertTrue(damp && dry, "The margin grades from wet gravel to dry ground on " + at);
        }
    }

    @Test
    void mountainLakeShoreKeepsItsWaterlineWhereTheRapidsMeetTheLake() {
        var scene = mountainLake(BoardScene.Surface.SNOW);
        // 1010 receives a two-level drop. 1110 is flat, but the two shores are continuous.
        var pool = new BoardSurface(scene, scene.tile(new Coords(9, 9)));
        var lake = new BoardSurface(scene, scene.tile(new Coords(10, 9)));
        var contact = new HashMap<Vector3, Float>();
        for (var face : pool.faces) {
            if (face.finish() != BoardSurface.Finish.TOP) { continue; }
            for (var p : List.of(face.a(), face.b(), face.c())) {
                contact.put(p, pool.bankWaterHeight(p));
            }
        }
        int shared = 0;
        for (var face : lake.faces) {
            if (face.finish() != BoardSurface.Finish.TOP) { continue; }
            for (var p : List.of(face.a(), face.b(), face.c())) {
                var height = contact.remove(p);
                if (height == null) { continue; }
                assertEquals(height, lake.bankWaterHeight(p), .001f, "Shore wetness changes at " + p);
                if (p.z > height + .001f) { shared++; }
            }
        }
        assertTrue(shared > 0, "No shared bank above the waterline");
    }

    @ParameterizedTest
    @EnumSource(value = TerrainLod.class, names = { "FULL", "MEDIUM", "COARSE" })
    void descendingWaterReachesTheCliffFaceAboveItsBed(TerrainLod lod) {
        var original = BoardRelief.tuning();
        try {
            BoardScenes.tune(true);
            Coords high = new Coords(3, 3);
            for (int direction = 0; direction < 6; direction++) {
                Coords low = high.translated(direction);
                BoardScene scene = scene(Map.of(high, 2, low, 0), Map.of(high, 1, low, 1));
                assertCliffContact(scene, low, lod);
            }
            assertCliffContact(BoardScenes.mapScene(BoardScene.Surface.SAND), new Coords(9, 9), lod);
            BoardScene pools = BoardScenes.mixedDepthScene();
            for (var tile : pools.tiles()) {
                if (tile.liquid().present()) { assertCliffContact(pools, tile.coords(), lod); }
            }
        } finally {
            BoardRelief.tune(original);
        }
    }

    private static void assertCliffContact(BoardScene scene, Coords coords, TerrainLod lod) {
        BoardSurface surface = new BoardSurface(scene, scene.tile(coords), lod);
        for (var face : surface.waterFaces) {
            Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
            assertTrue(normal.z >= -.001f, "Extending the water to the cliff must not fold the surface: " + coords
                  + ", normal=" + normal + ", face=" + face);
        }
        for (int edge = 0; edge < 6; edge++) {
            if (!surface.relief.wetCliff(edge)) { continue; }
            var land = scene.tile(coords.translated(BoardGeometry.edgeDirection(edge)));
            var cliff = new BoardSurface(scene, land, lod);
            int opposite = (edge + 3) % 6;
            var walls = new ArrayList<>(cliff.walls(scene, -100).stream()
                  .filter(f -> f.landEdge() == opposite).toList());
            final int cliffEdge = edge;
            walls.addAll(surface.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.WALL
                  && f.landEdge() == cliffEdge).toList());
            List<Vector3> boundary = surface.waterBoundary(edge);
            List<Vector3> samples = new ArrayList<>(boundary.subList(1, boundary.size() - 1));
            for (int i = 0; i < boundary.size() - 1; i++) {
                Vector3 a = boundary.get(i), b = boundary.get(i + 1);
                if (a.z < surface.tile.elevation() * BoardGeometry.LEVEL && Math.abs(a.z - b.z) < .0001f) {
                    samples.add(new Vector3(a).lerp(b, .5f));
                }
            }
            for (Vector3 p : samples) {
                float distance = Float.POSITIVE_INFINITY;
                for (var face : walls) {
                    distance = Math.min(distance, distanceToFace(p, face));
                }
                assertTrue(distance < .04f, "Water must touch the drawn cliff, not stop at the bed's inset: "
                      + coords + ", edge=" + edge + ", sample=" + p + ", gap=" + distance);
            }
        }
    }

    /** A normal projection avoids grazing-ray misses at the refined contour's wall-edge vertices. */
    private static float distanceToFace(Vector3 point, BoardSurface.Face face) {
        float boundary = Float.POSITIVE_INFINITY;
        Vector3[] vertices = { face.a(), face.b(), face.c() };
        for (int i = 0; i < 3; i++) {
            Vector3 a = vertices[i], edge = new Vector3(vertices[(i + 1) % 3]).sub(a);
            float t = edge.len2() == 0 ? 0 : Math.clamp(new Vector3(point).sub(a).dot(edge) / edge.len2(), 0, 1);
            boundary = Math.min(boundary, new Vector3(a).mulAdd(edge, t).dst(point));
        }
        Vector3 ab = new Vector3(face.b()).sub(face.a()), ac = new Vector3(face.c()).sub(face.a());
        Vector3 ap = new Vector3(point).sub(face.a());
        float aa = ab.dot(ab), bb = ac.dot(ac), cross = ab.dot(ac), pa = ap.dot(ab), pb = ap.dot(ac);
        float determinant = aa * bb - cross * cross;
        if (determinant < 1e-8f) { return boundary; }
        float u = (bb * pa - cross * pb) / determinant, v = (aa * pb - cross * pa) / determinant;
        if (u < 0 || v < 0 || u + v > 1) { return boundary; }
        return Math.min(boundary, Math.abs(ab.crs(ac).nor().dot(ap)));
    }

    /** Easing a bank over only a third of its length tilted the water sideways; sky reflections traced its sides. */
    @Test
    void aDescendingStreamLiesAboutLevelAcrossItsChannel() {
        Coords high = new Coords(3, 3);
        for (int drop : new int[] { 1, 2 }) {
            for (int direction = 0; direction < 6; direction++) {
                Coords low = high.translated(direction), upstream = high.translated((direction + 3) % 6);
                Coords downstream = low.translated(direction);
                BoardScene scene = scene(Map.of(upstream, drop, high, drop, low, 0, downstream, 0),
                      Map.of(upstream, 1, high, 1, low, 1, downstream, 1));
                BoardSurface a = new BoardSurface(scene, scene.tile(high)), b = new BoardSurface(scene, scene.tile(low));
                Vector3 from = BoardGeometry.center(high, 0), to = BoardGeometry.center(low, 0);
                Vector3 across = new Vector3(-(to.y - from.y), to.x - from.x, 0).scl(.2f);
                for (float along : new float[] { .3f, .4f, .6f, .7f }) {
                    BoardSurface surface = along < .5f ? a : b;
                    Vector3 middle = new Vector3(from).lerp(to, along);
                    float level = surface.waterHeight(middle.x, middle.y);
                    for (int side : new int[] { -1, 1 }) {
                        Vector3 point = new Vector3(middle).mulAdd(across, side);
                        float height = BoardSurface.sampleHeight(surface.waterFaces, point.x, point.y, Float.NaN);
                        assertTrue(Float.isFinite(height), "The sample must be inside the channel");
                        assertEquals(level, height, .08f * drop * BoardGeometry.LEVEL,
                              "Level across the channel: drop=" + drop + ", direction=" + direction + ", at=" + along);
                    }
                }
            }
        }
    }

    @Test
    void oneAndTwoLevelStreamsShareSlopingWaterAndBedsRegardlessOfDepth() {
        Coords high = new Coords(3, 3);
        for (int drop : new int[] { 1, 2 }) {
            for (int direction = 0; direction < 6; direction++) {
                for (int[] depths : List.of(new int[] { 1, 1 }, new int[] { 0, 3 }, new int[] { 3, 0 })) {
                    Coords low = high.translated(direction);
                    BoardScene scene = scene(Map.of(high, drop, low, 0), Map.of(high, depths[0], low, depths[1]));
                    BoardSurface a = new BoardSurface(scene, scene.tile(high)), b = new BoardSurface(scene, scene.tile(low));
                    String label = "Drop " + drop + ", direction " + direction + ", depths " + depths[0] + "/" + depths[1];
                    assertTrue(a.waterfalls.isEmpty() && b.waterfalls.isEmpty(), label);
                    int edge = Math.floorMod(1 - direction, 6), opposite = (edge + 3) % 6, n = BoardSurface.SHORE_SEGMENTS;
                    for (int i = 0; i <= n; i++) {
                        Vector3 p = a.outline.get((edge * n + i) % (6 * n));
                        Vector3 q = b.outline.get(((opposite + 1) * n - i) % (6 * n));
                        assertTrue(p.epsilonEquals(q, .002f), "Shared water: " + label + ": " + p + " / " + q);
                        // Cliff rocks can overhang this seam; compare the bed itself beneath those rocks.
                        assertEquals(BoardSurface.sampleHeight(a.faces.stream()
                                    .filter(f -> f.finish() == BoardSurface.Finish.BED).toList(), p.x, p.y, Float.NaN),
                              BoardSurface.sampleHeight(b.faces.stream()
                                    .filter(f -> f.finish() == BoardSurface.Finish.BED).toList(), p.x, p.y, Float.NaN),
                              .02f, "Shared bed: " + label + ", sample " + i + ", " + p);
                    }
                    for (BoardSurface surface : List.of(a, b)) {
                        Vector3 p = BoardGeometry.center(surface.tile.coords(), 0);
                        assertEquals(BoardGeometry.waterZ(surface.tile), surface.waterHeight(p.x, p.y), .001f, label);
                        assertEquals(BoardGeometry.groundZ(surface.tile), surface.height(p.x, p.y), .001f, label);
                        for (var face : surface.waterFaces) {
                            Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
                            assertTrue(normal.z >= 0, "The stream does not fold: " + label);
                        }
                    }
                    Vector3 from = BoardGeometry.center(high, 0), to = BoardGeometry.center(low, 0);
                    float previous = Float.POSITIVE_INFINITY;
                    BoardSurface.Cache cache = new BoardSurface.Cache();
                    for (int i = 0; i <= 20; i++) {
                        Vector3 p = new Vector3(from).lerp(to, i / 20f);
                        BoardSurface own = i < 10 ? a : b;
                        float water = own.waterHeight(p.x, p.y);
                        assertTrue(water <= previous + .01f, "The water descends continuously: " + label);
                        if (i % 5 == 0) {
                            assertEquals(water, UnitLandingSupports.surface(scene, p.x, p.y, cache), .02f,
                                  "Markers follow the drawn water: " + label);
                        }
                        if (i == 0 && direction == 0 && depths[0] == 1) {
                            assertEquals(high, BoardGeometry.pick(scene,
                                  new Ray(new Vector3(p.x, p.y, 500), new Vector3(0, 0, -1))));
                        }
                        previous = water;
                    }
                }
            }
        }
    }

    @Test
    void aDeepReceivingPoolDoesNotTurnTheOneLevelInletIntoAnOverhang() {
        var source = new Coords(3, 3);
        for (int direction = 0; direction < 6; direction++) {
            var pool = source.translated(direction);
            var left = source.translated((direction + 5) % 6);
            var right = source.translated((direction + 1) % 6);
            var levels = Map.of(source, 1, pool, 0, left, 1, right, 1,
                  left.translated(direction), 0, right.translated(direction), 0);
            var scene = scene(levels, Map.of(source, 1, pool, 2));
            for (var at : List.of(left, right)) {
                var bank = new BoardSurface(scene, scene.tile(at));
                var center = BoardGeometry.center(at, 1);
                assertEquals(center.z, bank.height(center.x, center.y), .003f);
                int edge = Math.floorMod(1 - at.direction(pool), 6);
                int faces = 0;
                for (var face : bank.walls(scene, BoardGeometry.floor(scene))) {
                    if (face.landEdge() != edge || face.finish() != BoardSurface.Finish.WALL) { continue; }
                    var n = face.b().cpy().sub(face.a()).crs(face.c().cpy().sub(face.a())).nor();
                    assertTrue(n.z > .25f, "Pinched inlet at " + at + " towards " + pool + " on " + face);
                    faces++;
                }
                assertTrue(faces > 0);
            }
        }
    }

    @Test
    void wallsBesideSlopingWaterMeetTheDrawnBank() {
        Coords high = new Coords(3, 3);
        for (int drop : new int[] { 1, 2 }) {
            for (int direction = 0; direction < 6; direction++) {
                Coords low = high.translated(direction);
                BoardScene scene = scene(Map.of(high, drop, low, 0), Map.of(high, 1, low, 1));
                BoardSurface surface = new BoardSurface(scene, scene.tile(high));
                List<BoardSurface.Face> ground = surface.faces.stream()
                      .filter(f -> f.finish() != BoardSurface.Finish.OUTCROP && f.finish() != BoardSurface.Finish.DRESSING)
                      .toList();
                int edge = Math.floorMod(1 - direction, 6);
                Vector3 center = BoardGeometry.center(high, 0);
                Vector3 a = surface.outline.get(edge * BoardSurface.SHORE_SEGMENTS);
                Vector3 b = surface.outline.get((edge + 1) % 6 * BoardSurface.SHORE_SEGMENTS);
                for (Vector3 end : List.of(a, b)) {
                    Vector3 intoBank = new Vector3(end).sub(end == a ? b : a).nor().scl(.1f * BoardGeometry.HEX_SCALE);
                    Vector3 p = new Vector3(end).add(intoBank);
                    assertEquals(end.z, surface.waterHeight(p.x, p.y), .5f * BoardGeometry.HEX_SCALE,
                          "Bank wetness follows the sloping shore, not the hex's nominal water level");
                }
                for (var side : surface.sides(scene, -200)) {
                    if (side.edge() != edge) { continue; }
                    for (float t : new float[] { .2f, .5f, .8f }) {
                        Vector3 p = new Vector3(side.a()).lerp(side.b(), t);
                        // Just inside the bank, clear of triangle-edge rounding in the point sampler.
                        Vector3 sample = new Vector3(p).lerp(center, .00001f);
                        assertEquals(p.z, BoardSurface.sampleHeight(ground, sample.x, sample.y, Float.NaN), .04f,
                              "No gouge above the wall: drop=" + drop + ", direction=" + direction + ", at " + p);
                    }
                }
            }
        }
    }

    @Test
    void threeLevelsStillFallAndDepthChangesAloneNeverCreateAFall() {
        Coords high = new Coords(3, 3), low = high.translated(0);
        BoardScene deep = scene(Map.of(high, 0, low, 0), Map.of(high, 0, low, 3));
        BoardSurface flat = new BoardSurface(deep, deep.tile(high));
        assertTrue(flat.waterfalls.isEmpty());
        for (Vector3 p : flat.outline) { assertEquals(BoardGeometry.waterZ(deep.tile(high)), p.z, .001f); }
        BoardScene drop = scene(Map.of(high, 3, low, 0), Map.of(high, 0, low, 0));
        assertEquals(1, new BoardSurface(drop, drop.tile(high)).waterfalls.size());
        BoardScene gentle = scene(Map.of(high, 1, low, 0), Map.of(high, 1, low, 1));
        BoardScene chute = scene(Map.of(high, 2, low, 0), Map.of(high, 1, low, 1));
        Vector3 middle = BoardGeometry.center(high, 0).lerp(BoardGeometry.center(low, 0), .5f);
        BoardSurface a = new BoardSurface(chute, chute.tile(high)), b = new BoardSurface(gentle, gentle.tile(high));
        assertTrue(a.slopeAgitation(new Vector3(middle.x, middle.y, a.waterHeight(middle.x, middle.y)))
              > b.slopeAgitation(new Vector3(middle.x, middle.y, b.waterHeight(middle.x, middle.y))));
    }

    @Test
    void koziceStreamWallsContinueTheHighDesertAboveTheMeadow() throws Exception {
        var board = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM, TerrainLod.COARSE, TerrainLod.DISTANT)) {
            for (var at : List.of(new Coords(23, 3), new Coords(23, 2))) {
                var stream = new BoardSurface(board, board.tile(at), lod);
                var walls = stream.walls(board, BoardGeometry.floor(board));
                for (var below : List.of(new Coords(24, 3), new Coords(23, 4))) {
                    if (at.distance(below) != 1) { continue; }
                    assertEquals(BoardScene.Surface.GRASS, board.tile(below).surface());
                    int edge = Math.floorMod(1 - at.direction(below), 6);
                    var side = walls.stream().filter(face -> face.landEdge() == edge).toList();
                    assertFalse(side.isEmpty(), at + " toward " + below + " at " + lod);
                    for (var face : side) {
                        assertEquals(BoardScene.Surface.DESERT, stream.family(face), at + " toward " + below);
                    }
                }
            }
        }
    }

    @Test
    void koziceStreamKeepsThePlateauCapOffTheSlopeAndShedsSandstoneIntoThePool() throws Exception {
        var board = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        var stream = new BoardSurface(board, board.tile(new Coords(23, 3)));
        float crest = BoardGeometry.level() * stream.tile.elevation();
        int checked = 0;
        for (var face : stream.walls(board, BoardGeometry.floor(board))) {
            if (face.landEdge() != 0 && face.landEdge() != 4) { continue; }
            for (var p : List.of(face.a(), face.b(), face.c())) {
                float below = (crest - p.z) / BoardRelief.metres(1);
                if (below < 2) { continue; }
                assertTrue(stream.relief.shade(p).foot() > 1, "Pale cap continued down the slope at " + p);
                checked++;
            }
        }
        assertTrue(checked > 0);
        var pool = new BoardSurface(board, board.tile(new Coords(24, 4)));
        var blocks = pool.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.OUTCROP
              && (f.landEdge() == 1 || f.landEdge() == 3)).toList();
        assertFalse(blocks.isEmpty());
        for (var block : blocks) { assertEquals(BoardScene.Surface.DESERT, pool.family(block)); }
    }

    @Test
    void koziceInletsMeetUnderwaterWithoutARidgeAcrossTheJunction() throws Exception {
        var scene = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        // 2202 and 2302 feed the same shallow reach at 2303. Follow both sides of their shared corner.
        var at = new Coords(22, 2);
        int n = BoardSurface.SHORE_SEGMENTS;
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM, TerrainLod.COARSE, TerrainLod.DISTANT)) {
            var pool = new BoardSurface(scene, scene.tile(at), lod);
            var rim = pool.waterGeometry().bedOutline();
            var bed = pool.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.BED).toList();
            float depth = pool.outline.get(2 * n).z - rim[2 * n].z;
            for (int side : new int[] { -1, 1 }) {
                int sample = 2 * n + side;
                var entry = pool.outline.get(sample);
                int edge = sample / n;
                var source = at.translated(BoardGeometry.edgeDirection(edge));
                var upstream = new BoardSurface(scene, scene.tile(source), lod);
                int opposite = (edge + 3) % 6;
                var shared = upstream.waterGeometry().bedOutline()[(opposite + 1) * n - sample % n];
                assertTrue(shared.epsilonEquals(rim[sample], .002f), "Shared bed at " + source + " / " + lod);
                assertTrue(entry.z - rim[sample].z > depth * .5f, "Open junction narrowed to a film at " + entry);
                var interior = new Vector3(entry).lerp(BoardGeometry.center(at, 0), BoardSurface.PLATEAU * .5f);
                float bottom = BoardSurface.sampleHeight(bed, interior.x, interior.y, Float.NaN);
                assertTrue(bottom < pool.waterHeight(interior.x, interior.y), "Exposed ridge at " + interior);
            }
        }
    }

    @Test
    void koziceRapidsMeetOnTheGradeAndBreakInTheLowerPool() throws Exception {
        var scene = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        var upper = new Coords(8, 12);
        var lower = new Coords(7, 11);
        var a = new BoardSurface(scene, scene.tile(upper), TerrainLod.FULL);
        var b = new BoardSurface(scene, scene.tile(lower), TerrainLod.MEDIUM);
        var above = a.streamNormals(GpuWaterWaves.faces(a.waterFaces, a.lod()), 0);
        var below = b.streamNormals(b.waterFaces, 0);
        int joined = 0;
        for (var point : above.keySet()) {
            if (!below.containsKey(point)) { continue; }
            assertTrue(above.get(point).epsilonEquals(below.get(point), .001f), "Shared tangent at " + point);
            joined++;
        }
        assertEquals(BoardSurface.SHORE_SEGMENTS + 1, joined, "Whole mouth including the two corners at 0913/0812");
        var pools = new WaterField.Pools(scene, BoardFlow.calculate(scene), Map.of(upper, a, lower, b));
        var jumps = WaterField.impacts(scene, b.tile, pools).stream().filter(WaterField.Impact::jump).toList();
        assertEquals(1, jumps.size());
        var hit = jumps.getFirst();
        assertTrue(hit.radius() > BoardRelief.metres(1), "A two-level drop carries air down into the pool");
        for (var p : List.of(hit.from(), hit.to())) {
            assertTrue(BoardGeometry.contains(lower, p.x, p.y));
            assertEquals(b.waterHeight(p.x, p.y), p.z, .01f);
            assertTrue(p.z < BoardGeometry.waterZ(b.tile) + BoardGeometry.level() * .2f);
        }
        assertTrue(WaterField.impacts(scene, a.tile, pools).stream().noneMatch(WaterField.Impact::jump));
    }

    @Test
    void koziceFeederNarrowsBetweenDryShouldersBeforeTheFirstDrop() throws Exception {
        var scene = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        var upper = new Coords(8, 12);
        var lower = new Coords(7, 11);
        var middle = BoardGeometry.center(upper, 0).lerp(BoardGeometry.center(lower, 0), .5f);
        var flow = BoardFlow.direction(upper, lower);
        float m = BoardRelief.metres(1);
        // Just below the first lip. A level feeder used to extend a thin film of
        // water far across the left shoulder, with the gravel poking through it.
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM, TerrainLod.COARSE, TerrainLod.DISTANT)) {
            var pool = new BoardSurface(scene, scene.tile(upper), lod);
            var bed = pool.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.BED).toList();
            boolean breaker = false;
            for (int i = -36; i <= 36; i++) {
                float across = i * .25f;
                float x = middle.x - m * (6 * flow.x + across * flow.y);
                float y = middle.y - m * (6 * flow.y - across * flow.x);
                float water = BoardSurface.sampleHeight(pool.waterFaces, x, y, Float.NaN);
                if (Math.abs(across) >= 8) {
                    assertTrue(Float.isNaN(water), "Flooded shoulder at " + across + " m / " + lod);
                } else if (Math.abs(across) <= 5) {
                    float floor = BoardSurface.sampleHeight(bed, x, y, Float.NaN);
                    assertTrue(water > floor + .3f * m, "Exposed riverbed at " + across + " m / " + lod);
                    breaker |= pool.height(x, y) > water + .08f * m;
                }
            }
            if (lod == TerrainLod.FULL || lod == TerrainLod.MEDIUM) {
                assertTrue(breaker, "A rock must split the current at the lip / " + lod);
            }
        }
    }

    @Test
    void koziceCutBanksJoinTheBedAndDryCliffsAcrossDetailChanges() throws Exception {
        var scene = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        assertCutBanks(scene, new Coords(8, 12), new Coords(7, 11));
    }

    @ParameterizedTest
    @EnumSource(value = BoardScene.Surface.class, names = "CONCRETE", mode = EnumSource.Mode.EXCLUDE)
    void mountainLakeBanksFollowTheirOwnTerrainOnBothSides(BoardScene.Surface family) {
        // Keep the real shore, depth and elevation pattern. At 0910 the left bank stands at
        // the crest, while 1009 on the other side is level with the receiving pool.
        assertCutBanks(mountainLake(family), new Coords(8, 9), new Coords(9, 9));
    }

    @Test
    void naturalStreamMeetsPavedLandingAroundTheBend() {
        var scene = mountainLake(BoardScene.Surface.CONCRETE);
        var concrete = BoardConcrete.of(scene);
        // Each low bank meets both pools. The uphill water mesh must reach the quay too.
        var landings = Map.of(new Coords(6, 7), new Coords(6, 6), new Coords(7, 6), new Coords(7, 5),
              new Coords(8, 9), new Coords(9, 8));
        for (var entry : landings.entrySet()) {
            var upper = entry.getKey();
            int edge = Math.floorMod(1 - upper.direction(entry.getValue()), 6);
            var a = concrete.corner(upper, edge);
            var b = concrete.corner(upper, edge + 1);
            float rim = BoardGeometry.groundZ(scene.tile(entry.getValue()));
            for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM, TerrainLod.COARSE, TerrainLod.DISTANT)) {
                var high = new BoardSurface(scene, scene.tile(upper), lod);
                assertTrue(high.relief.wetCliff(edge), "Missing quay at " + upper);
                for (var p : high.waterBoundary(edge)) {
                    assertEquals(0, BoardScenes.distance(p, a, b), .002f, "Gap at " + upper + " / " + lod);
                    assertTrue(p.z <= rim + .002f, "Water above the apron at " + upper);
                }
            }
        }
    }

    private static BoardScene mountainLake(BoardScene.Surface land) {
        var lake = BoardScenes.scene(new File("data/boards/Map Set 2/16x17 Mountain Lake.board"));
        var tiles = lake.tiles().stream().map(t -> BoardScenes.newTile(t.coords(), t.elevation(),
              t.waterDepth(), false, 0, t.liquid().present() ? t.surface() : land, List.of(), List.of())).toList();
        return new BoardScene(0, lake.width(), lake.height(), tiles, List.of(), List.of(), -1, "", List.of());
    }

    private static void assertCutBanks(BoardScene scene, Coords upper, Coords lower) {
        var middle = BoardGeometry.center(upper, 0).lerp(BoardGeometry.center(lower, 0), .5f);
        var flow = BoardFlow.direction(upper, lower);
        int direction = upper.direction(lower);
        var left = upper.translated((direction + 5) % 6);
        var right = upper.translated((direction + 1) % 6);
        float m = BoardRelief.metres(1);
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM, TerrainLod.COARSE, TerrainLod.DISTANT)) {
            Map<Set<Vector3>, Integer> joins = new HashMap<>();
            for (var at : List.of(upper, lower, left, right)) {
                // Exercise a full/medium chunk boundary through the mouth too.
                var detail = lod == TerrainLod.MEDIUM && at.getX() == upper.getX() ? TerrainLod.FULL : lod;
                var surface = new BoardSurface(scene, scene.tile(at), detail);
                var faces = new ArrayList<>(surface.faces);
                faces.addAll(surface.walls(scene, BoardGeometry.floor(scene)));
                var outward = BoardGeometry.center(lower, 0).sub(BoardGeometry.center(at, 0)).nor();
                int bankEdge = Math.floorMod(1 - at.direction(lower), 6);
                for (var face : faces) {
                    if (face.finish() == BoardSurface.Finish.OUTCROP || face.finish() == BoardSurface.Finish.DRESSING) {
                        if (!surface.tile.liquid().present() && face.landEdge() >= 0) {
                            var across = at.translated(BoardGeometry.edgeDirection(face.landEdge()));
                            assertFalse(across.equals(upper) || across.equals(lower),
                                  "Loose boulders on an open bank should be confined to the waterline at " + at);
                        }
                        continue;
                    }
                    if (!surface.tile.liquid().present() && face.finish() == BoardSurface.Finish.WALL) {
                        // The foot rises sharply near the mouth. A complete set of shared
                        // edges can still fold back through itself if the columns slide sideways.
                        var p = face.a().cpy().sub(middle);
                        float along = Math.abs(p.x * flow.x + p.y * flow.y) / m;
                        float across = Math.abs(p.y * flow.x - p.x * flow.y) / m;
                        var normal = face.b().cpy().sub(face.a()).crs(face.c().cpy().sub(face.a()));
                        if (along < 2.5f && across < 11) {
                            assertTrue(normal.dot(outward) >= -.001f, () -> "Inverted wall at " + at + " / " + lod);
                        }
                        // Follow the entire wall out to the dry cliff. A fold at the far corner of
                        // 0912 used to draw a thin black line even when the mouth itself was clean.
                        if (face.landEdge() == bankEdge || detail == TerrainLod.FULL && along < 8 && across < 14) {
                            var shade = surface.relief.shade(face.a()).normal().cpy()
                                  .add(surface.relief.shade(face.b()).normal()).add(surface.relief.shade(face.c()).normal());
                            assertTrue(normal.dot(shade) > 0, () -> "Reversed lighting on " + at + " at " + face.a());
                        }
                    }
                    Vector3 previous = face.c();
                    for (var p : List.of(face.a(), face.b(), face.c())) {
                        var mid = previous.cpy().lerp(p, .5f);
                        float x = (mid.x - middle.x) / m, y = (mid.y - middle.y) / m;
                        // The four hexes enclose the entire cut, from the two shoulders down to the pool.
                        if (Math.abs(x * flow.x + y * flow.y) < 8 && Math.abs(y * flow.x - x * flow.y) < 14) {
                            joins.merge(Set.of(previous, p), 1, Integer::sum);
                            if (!surface.tile.liquid().present() && detail == TerrainLod.FULL
                                  && face.finish() == BoardSurface.Finish.TOP) {
                                assertEquals(surface.relief.groundHeight(mid.x, mid.y), mid.z, m * .25f,
                                      "A long triangle stretched across the cut at " + mid);
                            }
                        }
                        previous = p;
                    }
                }
            }
            assertFalse(joins.isEmpty());
            joins.forEach((edge, count) -> assertEquals(2, count, () -> "Unmatched bank edge " + edge + " at " + lod));
        }
    }

    @Test
    void koziceBanksShareLightingAtTheUpperShoreAndBothEndsOfTheCliff() throws Exception {
        var scene = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        var upper = new Coords(8, 12);
        var lower = new Coords(7, 11);
        // The bank can belong to a different chunk and detail tier from the cliff above it.
        assertBankLighting(scene, new BoardSurface(scene, scene.tile(upper), TerrainLod.MEDIUM),
              new BoardSurface(scene, scene.tile(lower), TerrainLod.MEDIUM));
    }

    private static void assertBankLighting(BoardScene scene, BoardSurface high, BoardSurface low) {
        var upper = high.tile.coords();
        var lower = low.tile.coords();
        var middle = BoardGeometry.center(upper, 0).lerp(BoardGeometry.center(lower, 0), .5f);
        var flow = BoardFlow.direction(upper, lower);
        float m = BoardRelief.metres(1);
        var mouth = bankShades(scene, high, null);
        int matched = 0;
        for (var entry : bankShades(scene, low, null).entrySet()) {
            var p = entry.getKey();
            var across = mouth.get(p);
            if (across == null) { continue; }
            assertSameLight(p, across, entry.getValue());
            matched++;
        }
        assertTrue(matched >= 6, "Each bank must share the waterline, lip and shoulder at " + upper);
        for (int turn : new int[] { 5, 1 }) {
            var at = upper.translated((upper.direction(lower) + turn) % 6);
            var land = new BoardSurface(scene, scene.tile(at), TerrainLod.FULL);
            for (var water : List.of(high, low)) {
                // Both the crest and the toe must agree with the adjoining ground. On a
                // low bank the water tile owns the wall, on a high bank the land owns it.
                int rise = land.tile.elevation() - water.tile.elevation();
                var cliff = rise < 0 ? water : land;
                var across = rise < 0 ? at : water.tile.coords();
                var bank = bankShades(scene, cliff, rise == 0 ? null : across);
                for (var side : rise == 0 ? List.of(water) : List.of(water, land)) {
                    int shared = 0;
                    for (var entry : bankShades(scene, side, null).entrySet()) {
                        var p = entry.getKey();
                        var shade = bank.get(p);
                        if (shade == null) { continue; }
                        float x = (p.x - middle.x) / m, y = (p.y - middle.y) / m;
                        float along = Math.abs(x * flow.x + y * flow.y);
                        float offset = Math.abs(y * flow.x - x * flow.y);
                        // Stop before the third cliff at either end of the sculpted slope.
                        if (along < .1f || along > 8 || offset > 14) { continue; }
                        assertSameLight(p, shade, entry.getValue());
                        if (rise == 0 && water == high && high.tile.elevation() - low.tile.elevation() >= 2 && offset > 10) {
                            assertTrue(p.z - high.bankWaterHeight(p) >= 1.65f * m,
                                  "The dry shoulder must clear the splash tint at " + p);
                        }
                        shared++;
                    }
                    assertTrue(shared > 5, "Missing contact between " + at + " and " + water.tile.coords()
                          + " from " + side.tile.coords() + ", count=" + shared);
                }
            }
        }
    }

    private static void assertSameLight(Vector3 p, BoardRelief.Shade shade, BoardRelief.Shade adjacent) {
        assertEquals(1, adjacent.normal().dot(shade.normal()), .0001f, "Lighting seam at " + p);
        assertEquals(adjacent.occlusion(), shade.occlusion(), .001f, "Contact shadow at " + p);
    }

    /** Light at the ground vertices, or on the wall facing the specified neighbor. */
    private static Map<Vector3, BoardRelief.Shade> bankShades(BoardScene scene, BoardSurface surface, Coords neighbor) {
        Map<Vector3, BoardRelief.Shade> result = new HashMap<>();
        var faces = neighbor == null ? surface.faces : surface.walls(scene, BoardGeometry.floor(scene));
        for (var face : faces) {
            if (neighbor == null ? face.finish() != BoardSurface.Finish.TOP : face.landEdge() < 0
                  || !surface.tile.coords().translated(BoardGeometry.edgeDirection(face.landEdge())).equals(neighbor)) {
                continue;
            }
            for (var p : List.of(face.a(), face.b(), face.c())) {
                result.put(p, surface.relief.shade(p));
            }
        }
        return result;
    }

    @Test
    void koziceWaterDropsOverFourLedgesWithSprayBelowEachOne() throws Exception {
        var scene = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        var upper = new Coords(8, 12);
        var lower = new Coords(7, 11);
        var middle = BoardGeometry.center(upper, 0).lerp(BoardGeometry.center(lower, 0), .5f);
        var flow = BoardFlow.direction(upper, lower);
        float m = BoardRelief.metres(1);
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM)) {
            var a = new BoardSurface(scene, scene.tile(upper), lod);
            var b = new BoardSurface(scene, scene.tile(lower), lod);
            // Count separate runs steeper than 0.7 m per metre, with calmer reaches in between.
            int drops = 0;
            boolean falling = false;
            float previous = BoardGeometry.waterZ(a.tile);
            for (int i = -19; i <= 19; i++) {
                float along = i * .5f * m;
                float water = (i < 0 ? a : b).waterHeight(middle.x + along * flow.x, middle.y + along * flow.y);
                assertTrue(water <= previous + .001f, "The channel turned uphill at " + along / m);
                boolean steep = previous - water > .35f * m;
                if (steep && !falling) { drops++; }
                falling = steep;
                previous = water;
            }
            assertEquals(4, drops, "Two distinct falls per half at " + lod);
            for (var surface : List.of(a, b)) {
                int edge = surface == a ? 2 : 5;
                List<Float> stations = new ArrayList<>();
                GpuWaterfall.cascadeSpray(surface, edge, surface.cascade(edge), (hit, aim, data) -> {
                    var p = hit.point();
                    assertEquals(surface.waterHeight(p.x, p.y), p.z, .01f);
                    assertTrue(p.z > surface.height(p.x, p.y), "Splash inside rock");
                    assertTrue(aim.z > 0 && aim.x * flow.x + aim.y * flow.y > 0 && data.b > 0);
                    float distance = ((p.x - middle.x) * flow.x + (p.y - middle.y) * flow.y) / m;
                    stations.add(surface == a ? -distance : distance);
                });
                assertTrue(stations.stream().anyMatch(d -> d > 0 && d < 3.5f), "Inner shelf spray at " + lod);
                assertTrue(stations.stream().anyMatch(d -> d > 4.5f), "Outer shelf spray at " + lod);
            }
        }
    }

    @Test
    void koziceCurrentSplitsAroundTheRocksAndSpraysOnTheirUpstreamFaces() throws Exception {
        var scene = BoardScenes.installedScene("Battle of Tukayyid Pack/32x17 Kozice Valley (CDS).board");
        var upper = new Coords(8, 12);
        var lower = new Coords(7, 11);
        var flow = BoardFlow.direction(upper, lower);
        var currents = WaterField.surfaceCurrents(scene, BoardFlow.calculate(scene));
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.MEDIUM)) {
            var a = new BoardSurface(scene, scene.tile(upper), lod);
            var b = new BoardSurface(scene, scene.tile(lower), lod);
            var field = WaterField.prepare(scene, currents, Map.of(upper, a, lower, b));
            for (var surface : List.of(a, b)) {
                var at = surface.tile.coords();
                var anchor = BoardGeometry.center(at, surface.tile.elevation());
                for (var face : surface.faces) {
                    if (face.finish() != BoardSurface.Finish.OUTCROP || face.landEdge() < 0
                          || !surface.mouth(face.landEdge())) { continue; }
                    assertEquals(BoardScene.Surface.DESERT, surface.family(face));
                    for (var p : List.of(face.a(), face.b(), face.c())) {
                        assertTrue(Math.hypot(p.x - anchor.x, p.y - anchor.y) > BoardGeometry.width() * .2f);
                        assertTrue(p.z <= anchor.z + BoardRelief.headroom(surface.tile) + .001f);
                    }
                }
                List<Vector3> jets = new ArrayList<>();
                for (var rock : field.pools().breakers(at)) {
                    assertTrue(rock.outward().dot(flow) < 0, "The sheltered side cannot take a direct hit");
                    var p = rock.point();
                    assertTrue(p.z > surface.height(p.x, p.y), "Spray must start in open water");
                    assertEquals(surface.waterHeight(p.x, p.y), p.z, .01f);
                    GpuWaterfall.spray(surface, rock, (hit, aim, data) -> {
                        assertEquals(p, hit.point());
                        assertTrue(aim.z > 0 && data.b > 0);
                        jets.add(aim.cpy());
                    });
                }
                for (int side : new int[] { -1, 1 }) {
                    assertTrue(jets.stream().anyMatch(jet -> side * (flow.x * jet.y - flow.y * jet.x) > .3f));
                }
            }
            // Sample the same filtered field the shader uses, on opposite shoulders of the lower block.
            var middle = BoardGeometry.center(upper, 0).lerp(BoardGeometry.center(lower, 0), .5f);
            for (float cross : new float[] { -3.8f, 1.9f }) {
                var p = middle.cpy().add(BoardRelief.metres(4 * flow.x - cross * flow.y),
                      BoardRelief.metres(4 * flow.y + cross * flow.x), 0);
                var jet = BoardFlowTest.sampledCurrent(field, p);
                assertTrue(flow.dot(jet) > 0 && flow.crs(jet) * Math.signum(cross) > 1,
                      "Downstream and out around the rock at " + cross + " m: " + jet);
            }
        }
    }

    @Test
    void flatWaterTricklesGentleGradesAndFreeFallsHaveNoRapidRockSpray() {
        var high = new Coords(3, 3);
        var low = high.translated(0);
        for (int drop = 0; drop <= 3; drop++) {
            var scene = scene(Map.of(high, drop, low, 0), Map.of(high, drop == 2 ? 0 : 1, low, 2));
            var field = new WaterField.Pools(scene, BoardFlow.calculate(scene), Map.of());
            assertTrue(field.breakers(high).isEmpty());
            assertTrue(field.breakers(low).isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2 })
    void sprayFollowsTheDownhillCurrentInEveryDirection(int drop) {
        var upper = new Coords(3, 3);
        for (int direction = 0; direction < 6; direction++) {
            var lower = upper.translated(direction);
            var scene = scene(Map.of(upper, drop, lower, 0), Map.of(upper, 1, lower, 2));
            var surface = new BoardSurface(scene, scene.tile(lower), TerrainLod.FULL);
            var pools = new WaterField.Pools(scene, BoardFlow.calculate(scene), Map.of(lower, surface));
            var downstream = BoardFlow.direction(upper, lower);
            var impacts = WaterField.impacts(scene, scene.tile(lower), pools);
            assertEquals(1, impacts.size());
            var jump = impacts.getFirst();
            assertTrue(jump.jump());
            assertEquals(0, jump.advance(0));
            assertEquals(0, jump.advance(1));
            assertTrue(jump.advance(.5f) > 0);
            List<GpuWaterfall.Landing> launches = new ArrayList<>();
            GpuWaterfall.spray(surface, jump, (hit, aim, data) -> {
                assertTrue(BoardGeometry.contains(lower, hit.point().x, hit.point().y));
                assertEquals(surface.waterHeight(hit.point().x, hit.point().y), hit.point().z, .01f);
                assertTrue(aim.x * downstream.x + aim.y * downstream.y > 0 && aim.z > 0);
                if (hit.delay() == 0) {
                    var start = jump.from().cpy().lerp(jump.to(), hit.across());
                    float travel = (hit.point().x - start.x) * downstream.x + (hit.point().y - start.y) * downstream.y;
                    assertEquals(jump.advance(hit.across()), travel, .002f);
                    assertTrue(travel <= jump.radius() + .002f);
                }
                launches.add(hit);
            });
            assertTrue(launches.stream().anyMatch(hit -> hit.delay() == 0));
            assertTrue(launches.stream().anyMatch(hit -> hit.delay() < 0));
        }
    }

    @Test
    void upstreamDepthSetsTheWidthAndWhitewaterOfEachDescent() {
        var high = new Coords(3, 3);
        for (int drop : new int[] { 1, 2 }) {
            for (int direction = 0; direction < 6; direction++) {
                var low = high.translated(direction);
                var middle = BoardGeometry.center(high, 0).lerp(BoardGeometry.center(low, 0), .5f);
                int edge = Math.floorMod(1 - direction, 6);
                float previous = 0;
                for (int depth = 0; depth <= 2; depth++) {
                    var levels = Map.of(high, drop, low, 0);
                    var river = scene(levels, Map.of(high, depth, low, 2));
                    var stream = new BoardSurface(river, river.tile(high));
                    middle.z = stream.waterHeight(middle.x, middle.y);
                    float churn = stream.slopeAgitation(middle);
                    assertTrue(churn > previous, "A fuller source carries more whitewater");
                    previous = churn;
                    var lake = scene(levels, Map.of(high, depth, low, 4));
                    var other = new BoardSurface(lake, lake.tile(high));
                    assertEquals(churn, other.slopeAgitation(middle), .001f, "The receiving lake cannot feed the stream");
                    int n = BoardSurface.SHORE_SEGMENTS;
                    int side = edge * n + n / 4;
                    var bed = stream.waterGeometry().bedOutline();
                    float margin = stream.outline.get(side).z - bed[side].z;
                    int center = edge * n + n / 2;
                    float channel = stream.outline.get(center).z - bed[center].z;
                    if (depth == 0) {
                        assertTrue(margin < channel * .25f, "A trickle leaves a thin film at its edges");
                    } else if (depth == 2) {
                        assertTrue(margin > channel * .25f, "A deep source can fill the mouth");
                    }
                }
            }
        }
    }

    @Test
    void slopeWhitewaterBuildsDuringTheDescentAndLeavesTheLevelApproachClear() {
        Coords high = new Coords(3, 3);
        for (int drop : new int[] { 1, 2 }) {
            for (int direction = 0; direction < 6; direction++) {
                Coords low = high.translated(direction), upstream = high.translated((direction + 3) % 6);
                BoardScene scene = scene(Map.of(high, drop, low, 0, upstream, drop),
                      Map.of(high, 1, low, 1, upstream, 1));
                BoardSurface a = new BoardSurface(scene, scene.tile(high)), b = new BoardSurface(scene, scene.tile(low));
                Vector3 from = BoardGeometry.center(high, 0), to = BoardGeometry.center(low, 0);
                float middle = 0;
                for (int i = 0; i <= 20; i++) {
                    Vector3 p = new Vector3(from).lerp(to, i / 20f);
                    p.z = (i <= 10 ? a : b).waterHeight(p.x, p.y);
                    float agitation = a.slopeAgitation(p);
                    if (i <= 5 || i == 20) {
                        assertEquals(0, agitation, .001f, "Level water stays clear, direction " + direction);
                    }
                    if (i == 10) { middle = agitation; }
                    if (i == 12) { assertTrue(agitation > middle, "Whitewater builds downstream of the mouth"); }
                }
                assertTrue(middle > .1f, "The descending water still churns");
                Vector3 p = BoardGeometry.center(upstream, BoardGeometry.waterZ(scene.tile(upstream)));
                assertEquals(0, a.slopeAgitation(p));
            }
        }
    }

    @Test
    void slopesAtAThreeWayWaterCornerShareTheirHeightsEvenBesideAFall() {
        Coords a = new Coords(3, 3), b = a.translated(0), c = a.translated(1);
        for (int high : new int[] { 2, 3 }) {
            BoardScene scene = scene(Map.of(a, 0, b, 1, c, high), Map.of(a, 1, b, 1, c, 1));
            for (Coords coords : List.of(a, b, c)) {
                BoardSurface surface = new BoardSurface(scene, scene.tile(coords));
                for (int d = 0; d < 6; d++) {
                    var other = scene.tile(coords.translated(d));
                    if (!BoardSurface.waterSlope(surface.tile, other)) { continue; }
                    BoardSurface next = new BoardSurface(scene, other);
                    int edge = Math.floorMod(1 - d, 6), opposite = (edge + 3) % 6, n = BoardSurface.SHORE_SEGMENTS;
                    for (int i = 0; i <= n; i++) {
                        Vector3 p = surface.outline.get((edge * n + i) % (6 * n));
                        Vector3 q = next.outline.get(((opposite + 1) * n - i) % (6 * n));
                        assertTrue(p.epsilonEquals(q, .003f), "Continuous corner at " + coords + ": " + p + " / " + q);
                    }
                }
                for (var fall : surface.waterfalls) {
                    Vector3[][] sheet = GpuWaterfall.grid(surface, fall);
                    for (int i = 0; i < sheet.length; i += 2) {
                        Vector3 top = sheet[i][0];
                        assertTrue(surface.water.stream().anyMatch(p -> p.epsilonEquals(top, .003f)),
                              "The waterfall starts on its sloping upper pool: " + top);
                        for (Vector3 point : sheet[i]) {
                            assertTrue(Float.isFinite(point.x) && Float.isFinite(point.y) && Float.isFinite(point.z));
                        }
                    }
                }
            }
        }
    }

    @Test
    void aSlopingChannelBesideTwoFallsNeverRisesAboveItsSource() {
        Coords high = new Coords(3, 3);
        Coords low = high.translated(0), left = high.translated(5), right = high.translated(1);
        var scene = scene(Map.of(high, 3, low, 1, left, 0, right, -1),
              Map.of(high, 1, low, 2, left, 3, right, 4));
        var source = new BoardSurface(scene, scene.tile(high));
        assertEquals(2, source.waterfalls.size());
        for (var face : source.waterFaces) {
            for (var p : List.of(face.a(), face.b(), face.c())) {
                assertTrue(p.z <= BoardGeometry.waterZ(source.tile) + .001f, "Uphill ridge at " + p);
            }
        }
    }

    @Test
    void indexedWaterHeightsMatchTheDrawnSlopeIncludingEdgesAndCopiedGeometry() {
        Coords high = new Coords(3, 3), low = high.translated(0);
        BoardScene scene = scene(Map.of(high, 1, low, 0), Map.of(high, 2, low, 2));
        for (TerrainLod lod : TerrainLod.values()) {
            BoardSurface surface = new BoardSurface(scene, scene.tile(high), lod);
            assertTrue(surface.waterGeometry().graded(), "A gentle step slopes at every level, FAR's fan too: " + lod);
            BoardSurface copied = surface.waterGeometry().surface(scene);
            for (var face : surface.waterFaces) {
                for (Vector3 point : List.of(face.a(), face.b(), face.c(),
                      new Vector3(face.a()).add(face.b()).add(face.c()).scl(1f / 3))) {
                    float expected = BoardSurface.sampleHeight(surface.waterFaces, point.x, point.y, Float.NaN);
                    assertTrue(Float.isFinite(expected));
                    assertEquals(expected, surface.waterHeight(point.x, point.y), .0001f);
                    assertEquals(expected, copied.waterHeight(point.x, point.y), .0001f);
                }
            }
            // Dry banks extend the nearest shore height rather than falling back to the hex level.
            for (var point : surface.outline) {
                assertEquals(surface.waterHeight(point.x, point.y), copied.waterHeight(point.x, point.y), .0001f);
            }
        }
    }

    private static BoardScene scene(Map<Coords, Integer> levels, Map<Coords, Integer> depths) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 7; x++) {
            for (int y = 0; y < 7; y++) {
                Coords coords = new Coords(x, y);
                int depth = depths.getOrDefault(coords, -1);
                tiles.add(BoardScenes.newTile(coords, levels.getOrDefault(coords, 2), depth, false, 0,
                      BoardScene.Surface.SAND, List.of(), List.of(),
                      depth >= 0 ? BoardLiquid.WATER : BoardLiquid.NONE, null));
            }
        }
        return new BoardScene(0, 7, 7, tiles, List.of(), List.of(), -1, "", List.of());
    }

    @Test
    void sculptedBedsDescendWithoutFoldingAndMeetBedsOfTheirLevelWithoutAStep() {
        var random = new java.util.Random(7);
        var art = new BoardScene.Pixels(new BufferedImage(84, 72, BufferedImage.TYPE_INT_ARGB));
        for (int trial = 0; trial < 12; trial++) {
            List<BoardScene.Tile> tiles = new ArrayList<>();
            for (int x = 0; x < 7; x++) {
                for (int y = 0; y < 7; y++) {
                    tiles.add(BoardScenes.newTile(new Coords(x, y), random.nextInt(3) == 0 ? 1 : 0,
                          random.nextInt(5) == 0 ? -1 : random.nextInt(4), false, 0, BoardScene.Surface.GRASS, List.of(), List.of()));
                }
            }
            BoardScene scene = new BoardScene(0, 7, 7, tiles, List.of(), List.of(), -1, "", List.of());
            for (BoardScene.Tile tile : tiles) {
                if (!tile.liquid().present()) { continue; }
                BoardSurface surface = new BoardSurface(scene, tile);
                for (BoardSurface.Face face : surface.faces) {
                    if (face.finish() == BoardSurface.Finish.BED) {
                        Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
                        assertTrue(normal.z > 0, "A sculpted bed must never fold over at " + tile.coords());
                    }
                }
                Vector3 center = BoardGeometry.center(tile.coords(), tile.elevation());
                assertEquals(BoardGeometry.groundZ(tile), surface.height(center.x, center.y), 0.01f,
                      "A unit at the centre stands on the full-depth bed");
                for (int edge = 0; edge < 6; edge++) {
                    BoardScene.Tile other = scene.tile(tile.coords().translated(BoardGeometry.edgeDirection(edge)));
                    if (other == null || !other.liquid().present() || other.elevation() != tile.elevation()) { continue; }
                    BoardSurface neighbor = new BoardSurface(scene, other);
                    Vector3 a = BoardGeometry.corner(tile.coords(), 0, edge);
                    Vector3 b = BoardGeometry.corner(tile.coords(), 0, edge + 1);
                    for (int sample = 1; sample < 60; sample++) {
                        Vector3 point = new Vector3(a).lerp(b, sample / 60f);
                        float own = BoardSurface.sampleHeight(surface.faces, point.x, point.y, Float.NaN);
                        float theirs = BoardSurface.sampleHeight(neighbor.faces, point.x, point.y, Float.NaN);
                        // A natural shore moves the outline, so a spot on the hex edge may belong to one hex only.
                        if (Float.isFinite(own) && Float.isFinite(theirs)) {
                            assertEquals(own, theirs, 0.01f,
                                  "Beds of one level meet without a step: " + tile.coords() + " edge " + edge);
                        } else if (!Float.isFinite(own) && !Float.isFinite(theirs)) {
                            assertTrue(covered(scene, tile.coords(), point),
                                  "No hole between beds of one level: " + tile.coords() + " edge " + edge);
                        }
                    }
                }
            }
        }
    }

    /** Whether a hex near {@code at} draws ground over the point: one of its faces, or a slope between two levels. */
    private static boolean covered(BoardScene scene, Coords at, Vector3 point) {
        float floor = BoardGeometry.floor(scene);
        for (Coords near : at.allAtDistanceOrLess(2)) {
            BoardScene.Tile owner = scene.tile(near);
            if (owner == null) { continue; }
            BoardSurface surface = new BoardSurface(scene, owner);
            if (Float.isFinite(BoardSurface.sampleHeight(surface.faces, point.x, point.y, Float.NaN))) { return true; }
            for (BoardSurface.Face slope : surface.walls(scene, floor)) {
                if (Float.isFinite(slope.height(point.x, point.y, 0))) { return true; }
            }
        }
        return false;
    }
}
