/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.megamek.render.math.Color;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Vector3;

class GpuWaterCoverageTest {
    @Test
    void adjacentWorkersShareOnlyTheFinishedSurfaceOfThisBuild() {
        var at = new Coords(4, 4);
        var scene = raisedPool();
        var surface = new BoardSurface(scene, scene.tile(at));
        var sampled = Stream.generate(surface::waterTops).limit(7).parallel().toList();
        var tops = sampled.getFirst();
        assertFalse(tops.isEmpty());
        sampled.forEach(borrowed -> assertSame(tops, borrowed));

        var edited = raisedPool(2);
        var deeper = new BoardSurface(edited, edited.tile(at));
        assertTrue(deeper.waterTops().stream().allMatch(top -> top.water() == deeper));
        assertTrue(tops.stream().allMatch(top -> top.water() == surface));
    }

    private static List<TerrainVertex> ground(BoardSurface.Face face) {
        return Stream.of(face.a(), face.b(), face.c())
              .map(p -> new TerrainVertex(p, Vector3.Z, 2, 3, new Color(1, 0, 0, .35f))).toList();
    }

    @Test
    void aBridgePierKeepsItsWholeFaceWithTheSplashBandAtTheWaterline() {
        var scene = BridgeScenes.span(2, true, 1, Set.of(0, 1));
        for (var at : List.of(BridgeScenes.START, BridgeScenes.START.translated(3))) {
            var tile = scene.tile(at);
            float water = BoardGeometry.waterZ(tile);
            var pieces = new ArrayList<List<TerrainVertex>>();
            float original = 0;
            for (var face : BridgeScenes.piers(scene, at)) {
                if (face.finish() != null) { continue; }
                original += area(face.a(), face.b(), face.c());
                TerrainPanels.bridgeSupport(tile, face, pieces::add);
            }
            assertTrue(pieces.stream().flatMap(List::stream).anyMatch(v -> Math.abs(v.position.z - water) < .001f),
                  "Both halves of the pier have a waterline");
            float drawn = 0;
            for (var piece : pieces) {
                drawn += area(piece.get(0).position, piece.get(1).position, piece.get(2).position);
                assertFalse(piece.stream().anyMatch(v -> v.position.z > water + .001f)
                      && piece.stream().anyMatch(v -> v.position.z < water - .001f));
                for (var v : piece) {
                    assertEquals(v.position.z - water, BoardRelief.metres(v.uv.x), .001f);
                }
            }
            assertEquals(original, drawn, original * .0001f);
        }
    }

    @Test
    void aPoolOnlyCutsTheWallBelowItsSurface() {
        var tile = BoardScenes.newTile(new Coords(0, 0), 0, 1, false, 0,
              BoardScene.Surface.GRASS, List.of(), List.of(), BoardLiquid.WATER, null);
        var scene = new BoardScene(0, 1, 1, List.of(tile), List.of(), List.of(), -1, "", List.of());
        var water = new BoardSurface(scene, tile);
        water.waterFaces.clear();
        water.waterFaces.add(new BoardSurface.Face(new Vector3(0, -4, 1), new Vector3(4, -4, 1),
              new Vector3(0, 4, 1), BoardSurface.Finish.TOP));
        var cover = GpuWaterCover.coveringWaters(scene, water, Map.of(tile.coords(), water));
        var wall = new BoardSurface.Face(new Vector3(), new Vector3(4, 0, 0),
              new Vector3(0, 0, 4), BoardSurface.Finish.WALL);
        var pieces = new ArrayList<List<TerrainVertex>>();
        GpuWaterCover.coveredPolygons(water, wall, cover, Integer.MAX_VALUE, ground(wall), pieces::add);
        float wet = 0, total = 0;
        for (var polygon : pieces) {
            for (var v : polygon) {
                assertTrue(v.position.z <= 1 || v.position.equals(wall.c()),
                      "A water boundary must not create a T junction high on a dry cliff");
            }
            for (int i = 1; i + 1 < polygon.size(); i++) {
                float piece = area(polygon.getFirst().position, polygon.get(i).position, polygon.get(i + 1).position);
                total += piece;
                if (polygon.getFirst().color.a < .25f) { wet += piece; }
            }
        }
        assertEquals(8, total, .0001f);
        assertEquals(2, wet, .0001f);

        // Only one vertex on the shore. No area of this face lies under the water.
        var touch = new BoardSurface.Face(new Vector3(), new Vector3(-2, -1, 0),
              new Vector3(-2, 1, 0), BoardSurface.Finish.TOP);
        var original = ground(touch);
        pieces.clear();
        GpuWaterCover.coveredPolygons(water, touch, cover, Integer.MAX_VALUE, original, pieces::add);
        assertEquals(List.of(original), pieces);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void levelWaterClipsAtItsOutlineWithoutFillingAnIsland(boolean island) {
        var tile = BoardScenes.newTile(new Coords(0, 0), 0, 1, false, 0,
              BoardScene.Surface.GRASS, List.of(), List.of(), BoardLiquid.WATER, null);
        var scene = new BoardScene(0, 1, 1, List.of(tile), List.of(), List.of(), -1, "", List.of());
        var water = new BoardSurface(scene, tile);
        water.waterFaces.clear();
        // Many internal diagonals describe one level pool. An island must retain its dry hole.
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                if (island && x >= 3 && x < 5 && y >= 3 && y < 5) { continue; }
                var a = new Vector3(x, y, 1); var b = new Vector3(x + 1, y, 1);
                var c = new Vector3(x + 1, y + 1, 1); var d = new Vector3(x, y + 1, 1);
                water.waterFaces.add(new BoardSurface.Face(a, b, c, BoardSurface.Finish.TOP));
                water.waterFaces.add(new BoardSurface.Face(a, c, d, BoardSurface.Finish.TOP));
            }
        }
        var face = new BoardSurface.Face(new Vector3(-1, -1, 0), new Vector3(18, -1, 0),
              new Vector3(-1, 18, 0), BoardSurface.Finish.TOP);
        var polygons = new ArrayList<List<TerrainVertex>>();
        var cover = GpuWaterCover.coveringWaters(scene, water, Map.of(tile.coords(), water));
        GpuWaterCover.coveredPolygons(water, face, cover, Integer.MAX_VALUE, ground(face), polygons::add);
        float wet = 0, total = 0;
        int wetPieces = 0;
        for (var polygon : polygons) {
            boolean tinted = polygon.getFirst().color.a < .25f;
            if (tinted) { wetPieces++; }
            for (int i = 1; i + 1 < polygon.size(); i++) {
                var a = polygon.getFirst().position; var b = polygon.get(i).position; var c = polygon.get(i + 1).position;
                float piece = area(a, b, c);
                total += piece;
                if (tinted) {
                    wet += piece;
                    var middle = new Vector3(a).add(b).add(c).scl(1f / 3);
                    assertFalse(island && middle.x > 3 && middle.x < 5 && middle.y > 3 && middle.y < 5,
                          "Joining water triangles cannot cover the dry island");
                }
            }
        }
        assertEquals(island ? 60 : 64, wet, .001f);
        assertEquals(area(face.a(), face.b(), face.c()), total, .001f, "No terrain is lost or overlapped");
        if (!island) { assertEquals(1, wetPieces, "Internal water diagonals must not subdivide this flat face"); }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void aSubmergedFaceKeepsOnlyTheCutsWhereTheWaterSlopeChanges(boolean bent) {
        var tile = BoardScenes.tile(new Coords(0, 0), BoardScene.Surface.GRASS, 0, 1, 0);
        var scene = new BoardScene(0, 1, 1, List.of(tile), List.of(), List.of(), -1, "", List.of());
        var water = new BoardSurface(scene, tile);
        water.waterFaces.clear();
        var middle = new Vector3(4, 0, bent ? 6 : 2);
        var tip = new Vector3(4, 8, 2);
        water.waterFaces.add(new BoardSurface.Face(new Vector3(0, 0, 1), middle, tip, BoardSurface.Finish.TOP));
        water.waterFaces.add(new BoardSurface.Face(middle, new Vector3(8, 0, 3), tip, BoardSurface.Finish.TOP));

        var face = new BoardSurface.Face(new Vector3(2, 1, 0), new Vector3(6, 1, 0),
              new Vector3(2, 3, 0), BoardSurface.Finish.BED);
        var cover = GpuWaterCover.coveringWaters(scene, water, Map.of(tile.coords(), water));
        var pieces = new ArrayList<List<TerrainVertex>>();
        GpuWaterCover.coveredPolygons(water, face, cover, Integer.MAX_VALUE, ground(face), pieces::add);

        assertEquals(bent ? 2 : 1, pieces.size());
        // One eighth of the way from the midpoint to the tip, both pieces must encode the ridge's height.
        var seam = pieces.stream().flatMap(List::stream).filter(v -> v.position.epsilonEquals(4, 1, 0, .001f)).toList();
        assertEquals(bent ? 2 : 0, seam.size());
        var expected = TerrainShore.waterColor(1, 5.5f, 0);
        for (var vertex : seam) {
            assertEquals(expected.g, vertex.color.g, .00001f);
            assertEquals(expected.b, vertex.color.b, .00001f);
        }
    }

    @ParameterizedTest
    @MethodSource("riverBankCases")
    void exposedRiverBanksKeepTheWaterlineWithoutChangingTheirGeometry(BoardScene.Surface family, boolean frozen) {
        var geometry = BoardGeometry.tuning();
        var relief = BoardRelief.tuning();
        try {
            BoardGeometry.tune(BoardGeometry.DEFAULTS);
            BoardRelief.tune(BoardRelief.DEFAULTS);
            for (int depth : new int[] { 0, 1 }) {
                List<BoardScene.Tile> tiles = new ArrayList<>();
                for (int x = 0; x < 7; x++) {
                    for (int y = 0; y < 7; y++) {
                        boolean water = x == 3 && y > 0 && y < 6;
                        tiles.add(BoardScenes.newTile(new Coords(x, y), 0, water ? depth : -1, frozen && water, 0,
                              family, List.of(), List.of(),
                              water ? BoardLiquid.WATER : BoardLiquid.NONE, null));
                    }
                }
                var scene = new BoardScene(0, 7, 7, tiles, List.of(), List.of(), -1, "", List.of());
                var river = new BoardSurface(scene, scene.tile(new Coords(3, 3)));
                float waterline = BoardGeometry.waterZ(river.tile);
                int exposed = 0, slopes = 0;
                for (var face : river.faces) {
                    if (face.finish() != BoardSurface.Finish.TOP && face.finish() != BoardSurface.Finish.SHORE) { continue; }
                    var vertices = clipped(river, face, List.of(river));
                    assertEquals(3, vertices.size(), "An exposed bank needs no additional triangles");
                    for (var vertex : vertices) {
                        Vector3 point = vertex.position;
                        Vector3 original = List.of(face.a(), face.b(), face.c()).stream().filter(point::equals).findFirst()
                              .orElseThrow(() -> new AssertionError("The bank shape stays unchanged"));
                        Color color = vertex.color;
                        assertTrue(color.b < .125f && color.a < 16f / 255,
                              "Grass, sand and snow banks retain clear-water ownership above the wet footprint");
                        float encodedWater = groundWaterHeight(vertex.color);
                        assertEquals(waterline, encodedWater, .001f,
                              "The bank transition must use the actual waterline, not its own ground height");
                        var shade = river.relief.shade(original);
                        assertNotNull(shade);
                        assertEquals(depth == 0, vertex.uv.y < 0,
                              "Only depth-zero water carries the shallow material flag");
                        assertEquals(shade.foot(), vertex.uv.x, .001f);
                        assertEquals(shade.rim(), shoreRim(vertex.uv.y), .001f,
                              "The shallow flag preserves the exposed bank's rim distance");
                        assertEquals(shade.normal(), vertex.normal,
                              "The existing lighting normals remain intact");
                        if (point.z > waterline + .001f) { exposed++; }
                        if (point.z > waterline + .001f && point.z < -.001f) { slopes++; }
                    }
                }
                assertTrue(exposed > 0 && slopes > 0, "Exercise the dry shelf and the emerged sloping bank");
                if (frozen) {
                    var waterGeometry = river.waterGeometry();
                    int banks = 0, supports = 0;
                    for (int edge = 0; edge < 6; edge++) {
                        var land = scene.tile(river.tile.coords().translated(BoardGeometry.edgeDirection(edge)));
                        if (land.liquid().present()) { continue; }
                        var outer = new Vector3(waterGeometry.shoreCorners()[edge])
                              .lerp(waterGeometry.shoreCorners()[(edge + 1) % 6], .5f);
                        var inner = waterGeometry.waterline()[edge * BoardSurface.SHORE_SEGMENTS
                              + BoardSurface.SHORE_SEGMENTS / 2];
                        var point = new Vector3(outer).lerp(inner, .25f);
                        assertTrue(river.height(point.x, point.y) < -.05f,
                              "A frozen bank must begin grading across its outer shelf, before the narrow water lip");
                        banks++;
                    }
                    for (var face : river.faces) {
                        if (face.finish() != BoardSurface.Finish.ICE) { continue; }
                        for (var point : List.of(face.a(), face.b(), face.c())) {
                            assertEquals(BoardGeometry.surfaceZ(river.tile), point.z, .00001f,
                                  "The ice support plane stays at its game level");
                            supports++;
                        }
                    }
                    assertTrue(banks > 0 && supports > 0, "Exercise both the frozen bank and the ice support");
                    assertFalse(river.iceSlab.isEmpty());
                    for (var face : river.iceSlab) {
                        for (var point : List.of(face.a(), face.b(), face.c())) {
                            assertEquals(BoardGeometry.surfaceZ(river.tile), point.z, .00001f,
                                  "The visible ice slab retains its original height");
                        }
                    }
                }
            }
        } finally {
            BoardGeometry.tune(geometry);
            BoardRelief.tune(relief);
        }
    }

    private static Stream<Arguments> riverBankCases() {
        return Stream.of(BoardScene.Surface.GRASS, BoardScene.Surface.SAND, BoardScene.Surface.SNOW,
                    BoardScene.Surface.DESERT, BoardScene.Surface.MARS)
              .flatMap(family -> Stream.of(Arguments.of(family, false), Arguments.of(family, true)));
    }

    @ParameterizedTest
    @EnumSource(value = TerrainLod.class, names = "FAR", mode = EnumSource.Mode.EXCLUDE) // FAR draws no cliffs
    void raisedPoolDoesNotTintItsExposedCliffs(TerrainLod lod) {
        var scene = raisedPool();
        var pool = new BoardSurface(scene, scene.tile(new Coords(4, 4)), lod);
        var lower = new BoardSurface(scene, scene.tile(new Coords(4, 3)), lod);
        int exposed = 0;
        var cliff = new ArrayList<>(pool.walls(scene, BoardGeometry.floor(scene)));
        int lip = pool.waterfalls.getFirst().edge();
        pool.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.OUTCROP && f.landEdge() == lip)
              .forEach(cliff::add);
        for (var face : cliff) {
            if (Math.min(face.a().z, Math.min(face.b().z, face.c().z))
                  <= BoardGeometry.waterZ(lower.tile) + BoardGeometry.hexScale()) { continue; }
            var vertices = clipped(pool, face, List.of(pool, lower));
            for (var vertex : vertices) {
                var color = vertex.color;
                assertTrue(color.b >= .125f && color.b < .875f || color.b == 1 || color.a >= .25f,
                      "The pool must not paint water down the outside of its supporting cliff at " + vertex.position);
                exposed++;
            }
        }
        assertTrue(exposed > 0, "The fixture must exercise the exposed cliff above the receiving pool");
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1 })
    void waterMetadataKeepsGroundRimsAndCliffHeightsInTheirShaderChannels(int depth) {
        var scene = raisedPool(depth);
        var surface = new BoardSurface(scene, scene.tile(new Coords(4, 4)));
        Vector3 point = BoardGeometry.center(surface.tile.coords(), surface.tile.elevation());
        for (var kind : new BoardRelief.Kind[] { BoardRelief.Kind.GROUND, BoardRelief.Kind.SUBMERGED_CLIFF }) {
            var shade = new BoardRelief.Shade(Vector3.Z, kind, .6f, surface.tile.elevation(), 2.25f, 7.5f, .4f);
            var dry = TerrainSculpt.sculptVertex(point, shade, Float.NaN, surface);
            var wet = TerrainSculpt.sculptVertex(point, shade, WaterField.palette(surface.tile.liquid()), surface);
            assertEquals(shade.rim(), dry.uv.x, 0);
            assertEquals(shade.foot(), dry.uv.y, 0);
            boolean ground = kind == BoardRelief.Kind.GROUND;
            assertEquals(ground ? shade.foot() : shade.rim(), wet.uv.x, 0,
                  "Water-tagged ground supplies distance to the cliff foot; a wall keeps height above its root");
            assertEquals(depth == 0, wet.uv.y < 0, "Only depth-zero water carries the shallow material flag");
            assertEquals(ground ? shade.rim() : shade.foot(), shoreRim(wet.uv.y), 0,
                  "Water-tagged ground supplies distance to the rim; a wall keeps depth below its top");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1 })
    void clippingGroundIntoWaterPreservesItsRimAndFootDistances(int depth) {
        var scene = raisedPool(depth);
        Coords coords = new Coords(4, 4);
        var water = new BoardSurface(scene, scene.tile(coords));
        var landTile = BoardScenes.newTile(coords, 0, -1, false, 0, BoardScene.Surface.GRASS, List.of(),
              List.of(), BoardLiquid.NONE, null);
        var tiles = scene.tiles().stream().map(tile -> tile.coords().equals(coords) ? landTile : tile).toList();
        var landScene = new BoardScene(0, scene.width(), scene.height(), tiles, List.of(), List.of(), -1, "", List.of());
        var land = new BoardSurface(landScene, landTile);
        int wet = 0, dry = 0, cuts = 0;
        for (var face : land.faces) {
            if (face.finish() != BoardSurface.Finish.TOP) { continue; }
            var a = land.relief.shade(face.a());
            var b = land.relief.shade(face.b());
            var c = land.relief.shade(face.c());
            if (a == null || b == null || c == null || a.kind() != BoardRelief.Kind.GROUND
                  || b.kind() != a.kind() || c.kind() != a.kind() || area(face.a(), face.b(), face.c()) < .001f) { continue; }
            var vertices = clipped(land, face, List.of(water));
            for (var vertex : vertices) {
                Vector3 point = vertex.position, weights = barycentric(face, point);
                float rim = weights.dot(a.rim(), b.rim(), c.rim()), foot = weights.dot(a.foot(), b.foot(), c.foot());
                Color color = vertex.color;
                boolean covered = color.b < .125f && color.a < .25f;
                assertEquals(covered ? foot : rim, vertex.uv.x, .002f,
                      "Clipping must preserve the shader's foot/rim interpretation on both sides of water");
                assertEquals(covered && depth == 0, vertex.uv.y < 0,
                      "The shallow flag comes from the covering water, never the dry ground's tile");
                assertEquals(covered ? rim : foot, shoreRim(vertex.uv.y), .002f);
                if (Math.abs(rim - foot) > .01f) {
                    if (covered) { wet++; } else { dry++; }
                }
                if (List.of(face.a(), face.b(), face.c()).stream().noneMatch(p -> p.epsilonEquals(point, .001f))) { cuts++; }
            }
        }
        assertTrue(wet > 0 && dry > 0 && cuts > 0,
              "Exercise distinct rim/foot distances on dry, submerged and newly clipped ground vertices");
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1 })
    void unshadedBedVerticesKeepTheShallowFlagAndTheirNeutralRim(int depth) {
        var scene = raisedPool(depth);
        var surface = new BoardSurface(scene, scene.tile(new Coords(4, 4)));
        Vector3 point = BoardGeometry.center(surface.tile.coords(), surface.tile.elevation() - depth);
        assertNull(surface.relief.shade(point), "Exercise a bed point without a ground shade");
        var wet = TerrainSculpt.bedVertex(point, surface, Map.of(point, Vector3.Z),
              WaterField.palette(surface.tile.liquid()));
        assertEquals(depth == 0, wet.uv.y < 0);
        assertEquals(99, wet.uv.x, 0);
        assertEquals(99, shoreRim(wet.uv.y), 0, "Encoding depth must not create a rim on the flat bed");
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1 })
    void rockPigmentStaysSeparateFromOcclusionAndWaterOptics(int depth) {
        var scene = raisedPool(depth);
        var surface = new BoardSurface(scene, scene.tile(new Coords(4, 4)));
        Vector3 point = BoardGeometry.center(surface.tile.coords(), surface.tile.elevation());
        Color water = null;
        for (float tint : new float[] { 0, .5f, 1 }) {
            var shade = new BoardRelief.Shade(Vector3.Z, BoardRelief.Kind.ROCK, .6f, 5, 2.25f, 7.5f, tint);
            var dry = TerrainSculpt.sculptVertex(point, shade, Float.NaN, surface);
            var wet = TerrainSculpt.sculptVertex(point, shade, WaterField.palette(surface.tile.liquid()), surface);
            assertEquals(shade.occlusion(), dry.color.r, 0);
            assertEquals(shade.occlusion(), wet.color.r, 0, "Wet rock pigment must not attenuate geometric occlusion");
            assertEquals(tint, dry.color.a, 0);
            assertEquals(shade.rim(), dry.uv.x, 0);
            assertEquals(shade.rim(), wet.uv.x, 0, "Snow caps retain their height above the root");
            assertEquals(shade.foot(), dry.uv.y, 0, "Dry zero-gravity bedrock still needs its depth below the top");
            assertEquals(tint, wet.uv.y, 0, "Only wet rocks move pigment variation into the spare UV channel");
            assertEquals(1, dry.color.b, 0);
            assertTrue(wet.color.b >= .875f && wet.color.b < .999f);
            assertTrue(wet.color.a < .25f);
            if (water == null) { water = new Color(wet.color); }
            else {
                assertEquals(water.g, wet.color.g, 0, "Pigment must not change the water level");
                assertEquals(water.b, wet.color.b, 0, "Pigment must not change the fractional water level");
                assertEquals(water.a, wet.color.a, 0, "Pigment must not change the water palette");
            }
        }
    }

    /**
     * FAR draws no cliff under a raised pool: the receiving hex's bed fan rises toward the pool's waterline instead
     * (BoardSurface#farCorners). The pool's water paints none of that slope above the receiving water.
     */
    @Test
    void farRaisedPoolDoesNotTintTheSlopeBelowIt() {
        var scene = raisedPool();
        var pool = new BoardSurface(scene, scene.tile(new Coords(4, 4)), TerrainLod.FAR);
        var lower = new BoardSurface(scene, scene.tile(new Coords(4, 3)), TerrainLod.FAR);
        assertTrue(pool.farHex() && lower.farHex());
        int exposed = 0;
        // Every fan triangle reaches down to its hex's centre, under the water: only what the cover draws above it is
        // exposed.
        float above = BoardGeometry.waterZ(lower.tile) + BoardGeometry.hexScale();
        for (var face : lower.faces) {
            if (Math.max(face.a().z, Math.max(face.b().z, face.c().z)) <= above) { continue; }
            var vertices = clipped(lower, face, List.of(pool, lower));
            for (var vertex : vertices) {
                if (vertex.position.z <= above) { continue; }
                var color = vertex.color;
                assertTrue(color.b >= .125f && color.b < .875f || color.a >= .25f,
                      "The pool must not paint water down the slope below it at " + vertex.position);
                exposed++;
            }
        }
        assertTrue(exposed > 0, "The fixture must exercise the slope above the receiving pool");
    }

    /** The raised depth-one pool and lower receiving pool at 0505/0504 in test_board2.board. */
    private static BoardScene raisedPool() {
        return raisedPool(1);
    }

    private static BoardScene raisedPool(int depth) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 9; x++) {
            for (int y = 0; y < 9; y++) {
                Coords coords = new Coords(x, y);
                boolean high = x == 4 && y == 4, low = x == 4 && y == 3;
                int level = high ? 5 : low ? -1 : x == 3 && y == 3 ? 2 : y == 4 || y == 5 ? 1 : 0;
                tiles.add(BoardScenes.newTile(coords, level, high || low ? depth : -1, false, 0,
                      BoardScene.Surface.GRASS, List.of(), List.of(),
                      high || low ? BoardLiquid.WATER : BoardLiquid.NONE, null));
            }
        }
        return new BoardScene(0, 9, 9, tiles, List.of(), List.of(), -1, "", List.of());
    }

    @Test
    void verticalWaterbedWallsKeepTheirWaterMaterialAndBlendIntoTheBedAtTheirFoot() {
        var original = BoardRelief.tuning();
        try {
            BoardScenes.tune(true);
            BoardScene scene = BoardScenes.mapScene(BoardScene.Surface.SAND);
            int feet = 0, high = 0, rubble = 0, sheer = 0;
            for (Coords coords : List.of(new Coords(7, 14), new Coords(8, 14), new Coords(9, 13))) {
                var surface = new BoardSurface(scene, scene.tile(coords));
                for (var face : surface.faces) {
                    if (face.finish() == BoardSurface.Finish.OUTCROP
                          && Math.max(face.a().z, Math.max(face.b().z, face.c().z)) < BoardGeometry.waterZ(surface.tile)) {
                        rubble++;
                    }
                    if (!bedBoundary(surface, face)) { continue; }
                    var vertices = clipped(surface, face, List.of(surface));
                    assertEquals(3, vertices.size());
                    for (var vertex : vertices) {
                        assertTrue(List.of(face.a(), face.b(), face.c()).contains(vertex.position),
                              "Shading must preserve the cliff's geometry");
                        Color color = vertex.color;
                        assertTrue(color.b < .125f && color.a < .25f,
                              "Vertical pool boundaries must keep waterbed shading even on the exact shoreline");
                        assertTrue(vertex.uv.x >= 0);
                        if (vertex.uv.x == 0) { feet++; }
                        if (vertex.uv.x > 2) { high++; }
                    }
                    Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                    if (Math.abs(normal.z) < .15f) { sheer++; }
                }
            }
            assertTrue(feet > 0 && high > 0, "The wall supplies a continuous height above its bed for sediment blending");
            assertTrue(rubble > 0, "Fallen rock details should continue below the waterline");
            assertTrue(sheer > 0, "The scene must exercise vertical cliff faces");
        } finally {
            BoardRelief.tune(original);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void clippingPreservesTheWallAndTintsOnlyRockCoveredByTheStream(boolean cliffs) {
        var original = BoardRelief.tuning();
        try {
            BoardScenes.tune(cliffs);
            BoardScene scene = BoardScenes.mapScene(BoardScene.Surface.SAND);
            BoardSurface water = new BoardSurface(scene, scene.tile(new Coords(9, 9)));
            BoardSurface upper = new BoardSurface(scene, scene.tile(new Coords(8, 9)));
            BoardSurface land = new BoardSurface(scene, scene.tile(new Coords(8, 10)));
            List<BoardSurface> waters = List.of(water, upper);
            int wetCount = 0, dryCount = 0, wetRocks = 0, wetCliffs = 0;
            for (BoardSurface surface : List.of(land, water)) {
                List<BoardSurface.Face> faces = new ArrayList<>(surface.walls(scene, -100));
                faces.addAll(surface.faces);
                for (BoardSurface.Face face : faces) {
                    if ((surface == land && face.landEdge() != 0)
                          || face.finish() == BoardSurface.Finish.BED) { continue; }
                    var vertices = clipped(surface, face, waters);
                    int[] channels = clippedRockChannels(surface, face, vertices);
                    wetRocks += channels[0];
                    wetCliffs += channels[1];
                    float area = 0, tintedOutside = 0, dryUnderwater = 0;
                    for (int i = 0; i < vertices.size(); i += 3) {
                        var a = vertices.get(i);
                        var b = vertices.get(i + 1);
                        var c = vertices.get(i + 2);
                        Vector3 p = a.position, q = b.position, r = c.position;
                        float pieceArea = area(p, q, r);
                        area += pieceArea;
                        // Coincident cuts can leave rounding slivers with unstable centroids; their area still counts.
                        if (pieceArea < .001f) { continue; }
                        Vector3 middle = new Vector3(p).add(q).add(r).scl(1f / 3);
                        Color color = a.color;
                        boolean wet = color.b >= .875f && color.b < .999f;
                        if (color.b < .125f && color.a < .25f) {
                            // A bank carries its water-height reference above the wet footprint too. Only its
                            // submerged part gets absorption; clipped rock/cliff tags still require full coverage.
                            float reference = (groundWaterHeight(a.color)
                                  + groundWaterHeight(b.color)
                                  + groundWaterHeight(c.color)) / 3;
                            wet = middle.z < reference - .003f;
                        }
                        float height = Float.NEGATIVE_INFINITY;
                        for (BoardSurface body : waters) {
                            for (BoardSurface.Face top : body.waterFaces) {
                                // The support sampler deliberately accepts points just outside an edge. Shading
                                // coverage needs the actual footprint, without that picking tolerance.
                                if (Intersector.isPointInTriangle(middle.x, middle.y, top.a().x, top.a().y,
                                      top.b().x, top.b().y, top.c().x, top.c().y)) {
                                    height = Math.max(height, top.height(middle.x, middle.y));
                                }
                            }
                        }
                        if (wet) {
                            wetCount++;
                            // The pool's vertical boundary is shaded by height, including undercuts behind the outline.
                            if (!bedBoundary(surface, face) && (!Float.isFinite(height) || height < middle.z - .003f)) {
                                tintedOutside += pieceArea;
                            }
                        } else {
                            dryCount++;
                            if (height > middle.z + .003f) { dryUnderwater += pieceArea; }
                        }
                    }
                    float expected = area(face.a(), face.b(), face.c());
                    assertEquals(expected, area, Math.max(.003f, expected * .0005f),
                          "Clipping must preserve the cliff without missing or overlapping polygons");
                    // World-coordinate float rounding leaves subpixel slivers at coincident boundaries.
                    float tolerance = .005f + expected * .0005f;
                    assertTrue(tintedOutside < tolerance, "Tinted area outside the stream: " + tintedOutside);
                    assertTrue(dryUnderwater < tolerance, "Untinted area below the stream: " + dryUnderwater);
                }
            }
            assertTrue(wetCount > 0 && dryCount > 0);
            assertTrue(wetRocks > 0, "The clipped geometry must exercise real rock pigment");
            if (cliffs) {
                assertTrue(wetCliffs > 0, "Converted cliff faces must keep neutral rock pigment");
                assertFalse(water.cliffWater.isEmpty());
                var pools = new WaterField.Pools(scene, Map.of(), Map.of(water.tile.coords(), water));
                for (var face : water.cliffWater) {
                    Vector3 point = new Vector3(face.a()).add(face.b()).add(face.c()).scl(1f / 3);
                    assertNotNull(pools.sample(point.x, point.y, new float[4]),
                          "The flow and depth field must cover the surface inside cliff recesses");
                }
            }
        } finally {
            BoardRelief.tune(original);
        }
    }

    /** Check the actual clipped vertex channels against the original triangle's affine data. */
    private static int[] clippedRockChannels(BoardSurface surface, BoardSurface.Face face,
          List<TerrainVertex> vertices) {
        var a = surface.relief.shade(face.a());
        var b = surface.relief.shade(face.b());
        var c = surface.relief.shade(face.c());
        if (a == null || b == null || c == null || a.kind() != b.kind() || a.kind() != c.kind()
              || area(face.a(), face.b(), face.c()) < .001f) { return new int[2]; }
        boolean rock = a.kind() == BoardRelief.Kind.ROCK;
        if (!rock && a.kind() != BoardRelief.Kind.CLIFF) { return new int[2]; }
        int wet = 0;
        for (var vertex : vertices) {
            Color color = vertex.color;
            boolean covered = color.b >= .875f && color.b < .999f;
            Vector3 weights = barycentric(face, vertex.position);
            float occlusion = weights.dot(a.occlusion(), b.occlusion(), c.occlusion());
            assertEquals(occlusion, color.r, 1.1f / 255, "Clipping preserves geometric occlusion independently of pigment");
            float rim = weights.dot(a.rim(), b.rim(), c.rim());
            assertEquals(rim, vertex.uv.x, .001f, "Clipping retains the actual height above the root");
            if (covered) {
                float tint = rock ? weights.dot(a.tint(), b.tint(), c.tint()) : 1;
                assertEquals(tint, vertex.uv.y, .001f,
                      "Wet rock keeps its pigment; a converted cliff has no extra population tint");
                wet++;
            } else {
                float foot = weights.dot(a.foot(), b.foot(), c.foot());
                assertEquals(foot, vertex.uv.y, .001f,
                      "Dry pieces retain the below-top coordinate used by bedrock and cliffs");
            }
        }
        return rock ? new int[] { wet, 0 } : new int[] { 0, wet };
    }

    private static Vector3 barycentric(BoardSurface.Face face, Vector3 point) {
        Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
        float denominator = normal.len2();
        float a = new Vector3(face.b()).sub(point).crs(new Vector3(face.c()).sub(point)).dot(normal) / denominator;
        float b = new Vector3(face.c()).sub(point).crs(new Vector3(face.a()).sub(point)).dot(normal) / denominator;
        return new Vector3(a, b, 1 - a - b);
    }

    private static boolean bedBoundary(BoardSurface surface, BoardSurface.Face face) {
        return List.of(face.a(), face.b(), face.c()).stream().allMatch(p -> {
            var shade = surface.relief.shade(p);
            return shade != null && shade.kind() == BoardRelief.Kind.SUBMERGED_CLIFF;
        });
    }

    private static List<TerrainVertex> clipped(BoardSurface surface, BoardSurface.Face face,
          List<BoardSurface> waters) {
        var vertices = new ArrayList<TerrainVertex>();
        GpuWaterCover.coveredPolygons(surface, face, GpuWaterCover.waterTops(waters),
              polygon -> GpuWaterCover.fan(polygon, vertices::addAll));
        return vertices;
    }

    private static float groundWaterHeight(Color color) {
        return (Math.round(color.g * 255) - 64 + color.b * 8) * BoardGeometry.level() - BoardGeometry.hexScale();
    }

    private static float shoreRim(float encoded) {
        return encoded < 0 ? -1 - encoded : encoded;
    }

    private static float area(Vector3 a, Vector3 b, Vector3 c) {
        return new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).len() * .5f;
    }
}
