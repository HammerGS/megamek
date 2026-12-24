/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;

import megamek.client.ui.clientGUI.boardview.BoardArtwork;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

class BoardConcreteMeshTest {
    @Test
    void terminalRoadsAndTheirNeighborsCoverTheWholeFittedConcreteFootprint() {
        for (var panel : RoadGradeFixture.Panel.values()) {
            var scene = RoadGradeFixture.scene(RoadGradeFixture.focused(true, panel, "x-mixed", 0, 0));
            var outline = BoardConcrete.of(scene);
            Set<Coords> owners = new HashSet<>();
            for (int direction : new int[] { 0, 1, 4 }) {
                Coords end = RoadGradeFixture.focusedCenter(0).translated(direction, 2);
                owners.add(end);
                for (int d = 0; d < 6; d++) { owners.add(end.translated(d)); }
            }
            for (var lod : List.of(TerrainLod.FULL, TerrainLod.DISTANT)) {
                for (Coords at : owners) {
                    var surface = new BoardSurface(scene, scene.tile(at), lod);
                    assertFittedTop(surface, outline, panel + " " + at + "/" + lod);
                }
            }
        }
    }

    @Test
    void separatePlateausCannotFoldTheirSharedLowerNeighbors() {
        // The first layout has separate contours at one height; the second combines successive height passes.
        for (var rows : List.of(
              List.of("111111111", "111111111", "113111111", "113133311", "131443311",
                    "131443311", "111133111", "111111111", "111111111"),
              List.of("111111111", "111331111", "122331111", "122211111", "122331111",
                    "111114411", "111114411", "111114411", "111111111"))) {
            var scene = scene(at -> at.getX() < 9 ? rows.get(at.getY()).charAt(at.getX()) - '0' : 1, false, 63);
            var outline = BoardConcrete.of(scene);
            assertTrue(scene.tiles().stream().anyMatch(tile -> outline.fit().footprint(tile.coords()) != null),
                  "Safe parts of the plateaus still use fitted boundaries");
            for (var tile : scene.tiles()) {
                for (var lod : List.of(TerrainLod.FULL, TerrainLod.DISTANT)) {
                    assertFittedTop(new BoardSurface(scene, tile, lod), outline, tile.coords() + "/" + lod);
                }
            }
        }
    }

    private static void assertFittedTop(BoardSurface surface, BoardConcrete outline, String label) {
        var at = surface.tile.coords();
        var center = BoardGeometry.center(at, surface.tile.elevation());
        double expected = 0, actual = 0;
        for (int e = 0; e < 6; e++) {
            var a = outline.corner(at, e).sub(center);
            var b = outline.corner(at, (e + 1) % 6).sub(center);
            expected += ((double) a.x * b.y - (double) a.y * b.x) / 2;
            var middle = outline.corner(at, e).lerp(outline.corner(at, (e + 1) % 6), .5f);
            for (float t : new float[] { .5f, .98f }) {
                var p = new Vector3(center).lerp(middle, t);
                float height = BoardSurface.sampleHeight(surface.faces, p.x, p.y, Float.NaN);
                assertTrue(Float.isFinite(height), label + " has no gap inside its fitted edge");
                if (surface.ramps == 0) {
                    assertEquals(center.z, height, .001f, "An ungraded concrete slab stays at its own level");
                }
            }
        }
        for (var face : surface.faces) {
            float area = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).z / 2;
            assertTrue(area > 0, label + " concrete top cannot fold: " + face);
            actual += area;
        }
        assertEquals(Math.abs(expected), actual, .1, label + " includes every part of the fitted footprint exactly once");
    }

    @Test
    void commCenterBorderSlopeUsesItsActualFaceNormals() throws Exception {
        BoardScene scene = commCenter();
        for (TerrainLod lod : TerrainLod.values()) {
            BoardSurface surface = new BoardSurface(scene, scene.tile(new Coords(0, 10)), lod);
            var panels = surface.walls(scene, BoardGeometry.floor(scene)).stream()
                  .filter(face -> face.landEdge() == 4).toList();
            if (lod == TerrainLod.FAR) {
                assertTrue(panels.isEmpty(), "Far hexes in one chunk share their corners: no wall between them");
                continue;
            }
            assertTrue(panels.size() >= 2, "The two-level concrete drop beside 0112 is present");
            for (var face : panels) {
                Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                for (var vertex : List.of(face.a(), face.b(), face.c())) {
                    assertTrue(surface.relief.shade(vertex).normal().epsilonEquals(normal, .0001f),
                          "A concrete face must not inherit its horizontal rim's texture projection: " + lod + " " + face);
                }
            }
        }
    }

    @Test
    void commCenterFittedSlopeKeepsAStraightRimAndConstantWidth() throws Exception {
        BoardScene scene = commCenter();
        BoardConcrete shape = BoardConcrete.of(scene);
        Coords first = new Coords(1, 14), last = new Coords(2, 15);
        Vector3 a = shape.corner(first, 3), direction = shape.corner(last, 5).sub(a).nor();
        float rimDistance = Float.NaN;
        for (Coords at : List.of(new Coords(0, 14), first, last)) {
            BoardSurface surface = new BoardSurface(scene, scene.tile(at));
            // At 0115 edge 3 is the board cut and corner 4 keeps its place on the board's edge; the fitted slope begins
            // at corner 5.
            int start = at.getX() == 0 ? 5 : 3;
            for (int k = start; k <= 5; k++) {
                Vector3 rim = surface.relief.seam(k, k, 0).sub(a);
                float distance = direction.x * rim.y - direction.y * rim.x;
                if (Float.isNaN(rimDistance)) { rimDistance = distance; }
                assertEquals(rimDistance, distance, .003f,
                      "The rim above 0216 follows the fitted straight boundary: " + at + " corner " + k);
            }
            for (var face : surface.walls(scene, BoardGeometry.floor(scene))) {
                if (face.landEdge() < start || face.landEdge() > 4) { continue; }
                for (var vertex : List.of(face.a(), face.b(), face.c())) {
                    Vector3 offset = new Vector3(vertex).sub(a);
                    float distance = direction.x * offset.y - direction.y * offset.x;
                    float expected = rimDistance * (2 * vertex.z / BoardGeometry.level() - 1);
                    assertEquals(expected, distance, .003f,
                          "The entire concrete slope remains planar across former hex edges at " + at);
                }
            }
        }
    }

    @Test
    void commCenterPavingSlopesBackFromTheWholeBuildingEdge() throws Exception {
        BoardScene scene = commCenter();
        int slopes = 0;
        for (var lower : scene.tiles()) {
            if (!lower.slab() || lower.surface() == BoardScene.Surface.CONCRETE) { continue; }
            for (int e = 0; e < 6; e++) {
                var upper = scene.neighbor(lower, BoardGeometry.edgeDirection(e));
                if (upper == null || upper.surface() != BoardScene.Surface.CONCRETE
                      || upper.elevation() <= lower.elevation()) { continue; }
                assertPavedRise(scene, upper, (e + 3) % 6, BoardRelief.stepRoom());
                slopes++;
            }
        }
        assertEquals(10, slopes, "Include both the roadside and riverbank buildings");
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2, 3 })
    void pavingAboveABuildingRespectsCliffExitsAndHeight(int levels) throws Exception {
        BoardScene scene = commCenter();
        Coords at = new Coords(10, 10); // 1111 overlooks the building at 1112 to the south.
        var art = new BoardArtwork.HexImage(at, List.of(), Map.of(), null);
        for (boolean marked : List.of(false, true)) {
            Hex hex = new Hex(scene.tile(new Coords(10, 11)).elevation() + levels);
            hex.addTerrain(new Terrain(Terrains.PAVEMENT, 1));
            hex.addTerrain(new Terrain(Terrains.CLIFF_TOP, 1, true, marked ? 1 << BoardGeometry.edgeDirection(4) : 0));
            var upper = BoardScene.captureTile(hex, art, null, new BoardScene.PixelPool(), neighbour -> null);
            assertPavedRise(BoardScenes.replace(scene, upper), upper, 4, marked || levels > 2 ? 0 : BoardRelief.stepRoom());
        }
    }

    private static void assertPavedRise(BoardScene scene, BoardScene.Tile upper, int edge, float setback) {
        var lower = scene.neighbor(upper, BoardGeometry.edgeDirection(edge));
        float foot = lower.elevation() * BoardGeometry.level();
        float rise = (upper.elevation() - lower.elevation()) * BoardGeometry.level();
        var outline = BoardConcrete.of(scene);
        Vector3 a = outline.corner(upper.coords(), edge);
        Vector3 along = outline.corner(upper.coords(), edge + 1).sub(a).nor();
        for (var lod : List.of(TerrainLod.FULL, TerrainLod.DISTANT)) {
            var surface = new BoardSurface(scene, upper, lod);
            var faces = surface.walls(scene, BoardGeometry.floor(scene)).stream().filter(f -> f.landEdge() == edge).toList();
            assertFalse(faces.isEmpty());
            for (var face : faces) {
                for (var p : List.of(face.a(), face.b(), face.c())) {
                    float inset = along.x * (p.y - a.y) - along.y * (p.x - a.x);
                    assertEquals(setback * (p.z - foot) / rise, inset, .003f,
                          () -> "Keep the foot fixed and the face planar above " + lower.coords() + " at " + lod);
                }
            }
        }
    }

    private static BoardScene commCenter() throws Exception {
        return BoardScenes.capturedScene("GrassLands/16x17 Grasslands River CommCenter.board");
    }

    private static BoardScene dam() throws Exception {
        return BoardScenes.capturedScene("unofficial/Cakefish/General/50x50  A Dam'd Shame.board");
    }

    @Test
    void damRoadBendKeepsItsShoulderOnTheRaisedPavement() throws Exception {
        BoardScene scene = dam();
        // The road turns at 4011. If its shoulder crosses the fitted wall, the meadow below
        // builds a strip of earth up to the road in front of the concrete.
        var fit = BoardConcrete.of(scene);
        // The straight after the next bend also lost a triangle at the joint between 4217 and 4218.
        for (Coords at : List.of(new Coords(39, 9), new Coords(39, 10), new Coords(41, 16), new Coords(41, 17))) {
            var grade = BoardRoadGrade.of(scene, scene.tile(at), true);
            for (var lod : List.of(TerrainLod.FULL, TerrainLod.DISTANT)) {
                assertFittedTop(new BoardSurface(scene, scene.tile(at), lod), fit, at + "/" + lod);
            }
            for (int edge : new int[] { 2, 3 }) {
                var a = fit.corner(at, edge);
                var b = fit.corner(at, edge + 1);
                int steps = (int) Math.ceil(a.dst(b) / BoardGeometry.hexScale());
                for (int i = 0; i <= steps; i++) {
                    var p = new Vector3(a).lerp(b, (float) i / steps);
                    assertFalse(grade.contains(p.x, p.y), "Road crosses the retaining wall at " + p);
                }
            }
        }
        for (Coords at : List.of(new Coords(38, 10), new Coords(38, 11))) {
            var meadow = new BoardSurface(scene, scene.tile(at));
            assertTrue(meadow.walls(scene, BoardGeometry.floor(scene)).isEmpty(), "Raised earth at " + at);
        }
    }

    @Test
    void damSpillwayHasOneQuayAlongTheConnectedBuilding() throws Exception {
        BoardScene scene = dam();
        BoardConcrete outline = BoardConcrete.of(scene);
        // Water drops a level along this building. Overlapping extensions used to draw the same face
        // with different water levels, making the wall flicker at 2520 and 2620.
        Vector3 a = outline.corner(new Coords(23, 19), 1), b = outline.corner(new Coords(26, 21), 0);
        for (Coords at : List.of(new Coords(24, 20), new Coords(25, 20), new Coords(26, 21))) {
            var tile = scene.tile(at);
            assertTrue(outline.extensions(scene, tile).isEmpty(), "Only the fitted quay faces the water at " + at);
            for (int k = 0; k <= 2; k++) {
                assertEquals(0, BoardScenes.distance(outline.corner(at, k), a, b), .003f, "Straight quay at " + at);
            }
        }
        // The south wing turns inland at 4244. Its joined floor must not extend a second wall
        // along 4245 or carry a single extension past the far end of the building.
        assertTrue(outline.extensions(scene, scene.tile(new Coords(41, 44))).isEmpty());
        assertTrue(outline.extensions(scene, scene.tile(new Coords(44, 19))).isEmpty(),
              "The side at 4520 stops where the next building takes over");
        Coords bend = new Coords(41, 43);
        Vector3 center = BoardGeometry.center(bend, 0);
        for (var polygon : outline.extensions(scene, scene.tile(bend))) {
            for (var p : polygon) {
                assertTrue(center.dst(p) < BoardGeometry.width(), "Only the local floor needs support at " + p);
            }
        }
    }

    @Test
    void slopingWaterMeetsTheDamWallWithoutDryStrips() throws Exception {
        BoardScene scene = dam();
        Coords land = new Coords(25, 20), water = new Coords(25, 19);
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; }
            var quay = new BoardSurface(scene, scene.tile(land), lod);
            var pool = new BoardSurface(scene, scene.tile(water), lod);
            var surfaces = new HashMap<>(Map.of(land, quay, water, pool));
            var cover = GpuWaterCover.coveringWaters(scene, quay, surfaces);
            Set<Boolean> observed = new HashSet<>();
            for (var face : quay.walls(scene, BoardGeometry.floor(scene), surfaces)) {
                if (!land.translated(BoardGeometry.edgeDirection(face.landEdge())).equals(water)) { continue; }
                GpuWaterCover.coveredPolygons(quay, face, cover, polygon -> GpuWaterCover.fan(polygon, triangle -> {
                    var middle = new Vector3(triangle.getFirst().position).add(triangle.get(1).position)
                          .add(triangle.get(2).position).scl(1f / 3);
                    float depth = pool.waterHeight(middle.x, middle.y) - middle.z;
                    if (Math.abs(depth) < .003f) { return; }
                    var color = triangle.getFirst().color;
                    boolean wet = color.b < .125f && color.a < .25f;
                    assertEquals(depth > 0, wet, "Wall shading at " + middle + " in " + lod);
                    observed.add(wet);
                }));
            }
            assertEquals(Set.of(false, true), observed, "Both sides of the waterline at 2620 in " + lod);
        }
    }

    @Test
    void pavedSpillwayKeepsItsDepthFromWallToWall() throws Exception {
        BoardScene scene = dam();
        // 2721 descends along the building, 3222 around the lower apron, 3724 past the island.
        int n = BoardSurface.SHORE_SEGMENTS;
        for (var drop : Map.of(new Coords(26, 20), 2, new Coords(31, 21), 2, new Coords(36, 23), 3).entrySet()) {
            Coords high = drop.getKey();
            int edge = drop.getValue(), opposite = (edge + 3) % 6;
            Coords low = high.translated(BoardGeometry.edgeDirection(edge));
            for (TerrainLod lod : TerrainLod.values()) {
                if (lod == TerrainLod.FAR) { continue; }
                var upper = new BoardSurface(scene, scene.tile(high), lod);
                var lower = new BoardSurface(scene, scene.tile(low), lod);
                var upstream = upper.waterGeometry().bedOutline();
                var downstream = lower.waterGeometry().bedOutline();
                float depth = BoardGeometry.waterZ(upper.tile) - BoardGeometry.groundZ(upper.tile);
                for (int i = 0; i <= n; i++) {
                    int a = (edge * n + i) % (6 * n), b = ((opposite + 1) * n - i) % (6 * n);
                    var surface = upper.outline.get(a);
                    assertTrue(surface.epsilonEquals(lower.outline.get(b), .002f), "Shared water at " + surface);
                    assertTrue(upstream[a].epsilonEquals(downstream[b], .002f), "Shared bed at " + upstream[a]);
                    assertEquals(depth, surface.z - upstream[a].z, .002f, "No ridge at " + surface + " in " + lod);
                }
                assertTrue(upper.walls(scene, BoardGeometry.floor(scene), Map.of(low, lower)).stream()
                      .noneMatch(f -> f.landEdge() == edge), "No wall across open water at " + high + " in " + lod);
            }
        }
    }

    @Test
    void damSpillwayMeetsTheLowerApronAroundTheBend() throws Exception {
        BoardScene scene = dam();
        var apron = scene.tile(new Coords(30, 22));
        float rim = BoardGeometry.groundZ(apron);
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; }
            var upper = new BoardSurface(scene, scene.tile(new Coords(31, 21)), lod);
            int edge = 3, n = BoardSurface.SHORE_SEGMENTS;
            Vector3 a = BoardConcrete.of(scene).corner(upper.tile.coords(), edge);
            Vector3 b = BoardConcrete.of(scene).corner(upper.tile.coords(), edge + 1);
            float area = 0;
            for (int i = 0; i <= n; i++) {
                int index = edge * n + i;
                Vector3 water = upper.outline.get(index), bed = upper.waterGeometry().bedOutline()[index];
                assertEquals(0, BoardScenes.distance(water, a, b), .002f, "No beach beside the apron");
                assertEquals(BoardGeometry.waterZ(apron), water.z, .002f);
                assertEquals(rim - BoardGeometry.level(), bed.z, .002f);
            }
            for (var face : upper.faces) {
                if (face.landEdge() != edge || face.finish() != BoardSurface.Finish.WALL) { continue; }
                for (var p : List.of(face.a(), face.b(), face.c())) {
                    assertEquals(0, BoardScenes.distance(p, a, b), .002f, "Vertical quay");
                    assertTrue(p.z <= rim + .002f, "Wall stops at the apron");
                }
                area += new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).len() / 2;
            }
            assertEquals(a.dst(b) * BoardGeometry.level(), area, .05f, "One full panel at " + lod);
            assertTrue(upper.walls(scene, BoardGeometry.floor(scene)).stream().noneMatch(f -> f.landEdge() == edge),
                  "No second wall sticking out of the apron");
        }
    }

    @Test
    void damRetainingWallMeetsBothSlabsFromShoreToShore() throws Exception {
        BoardScene scene = dam();
        BoardConcrete outline = BoardConcrete.of(scene);
        for (Coords quay : List.of(new Coords(47, 22), new Coords(47, 26))) {
            assertNull(outline.fit().footprint(quay), "Keep the full industrial footprint on the outer quay at " + quay);
        }
        // The level 6 buildings face the level 5 industrial apron at 4723–4728. The water meets both ends.
        float x = outline.corner(new Coords(45, 24), 0).x;
        float floor = BoardGeometry.floor(scene);
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; } // The whole-board view has no fitted walls.
            Map<BoardScenes.Segment, Integer> joined = new HashMap<>(), boundary = new HashMap<>();
            float area = 0;
            for (int y = 21; y <= 27; y++) {
                Coords at = new Coords(45, y);
                var upper = new BoardSurface(scene, scene.tile(at), lod);
                if (y > 21 && y < 27) {
                    assertFittedTop(upper, outline, at + "/" + lod);
                }
                BoardScenes.countEdges(joined, upper.faces);
                if (y > 21) {
                    var lower = new BoardSurface(scene, scene.tile(new Coords(46, y)), lod);
                    BoardScenes.countEdges(joined, lower.faces);
                }
                var walls = upper.walls(scene, floor);
                BoardScenes.countEdges(joined, walls);
                for (var face : walls) {
                    var across = scene.tile(at.translated(BoardGeometry.edgeDirection(face.landEdge())));
                    if (across.liquid().present()) { continue; }
                    for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                        assertEquals(x, p.x, .002f, "One vertical plane beside " + at + " at " + lod);
                    }
                    float outward = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).x;
                    assertTrue(outward > 0, "The retaining wall faces the industrial apron");
                    area += outward / 2;
                    BoardScenes.countEdges(boundary, List.of(face));
                }
            }
            assertEquals(6 * BoardGeometry.height() * BoardGeometry.level(), area, .1f, "One complete wall");
            BoardScenes.assertJoined(boundary, joined, "A Dam'd Shame " + lod);
        }
    }

    @Test
    void commCenterCliffToSlopeJunctionsDoNotFoldUnderTheirRims() throws Exception {
        BoardScene scene = commCenter();
        for (Coords at : List.of(new Coords(6, 2), new Coords(8, 13))) {
            for (TerrainLod lod : TerrainLod.values()) {
                if (lod == TerrainLod.FAR) { continue; } // FAR has no poured joins: no walls within a chunk
                var surface = new BoardSurface(scene, scene.tile(at), lod);
                var walls = surface.walls(scene, BoardGeometry.floor(scene));
                assertTrue(walls.size() >= 2);
                for (var face : walls) {
                    Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                    assertTrue(normal.z >= -.001f,
                          "The poured join must not fold back underneath the slab at " + at + ", " + lod + ": " + face);
                }
            }
        }
    }

    @Test
    void commCenterRetainingCornerRunsStraightBetweenLandings() throws Exception {
        BoardScene scene = commCenter();
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; }
            var surface = new BoardSurface(scene, scene.tile(new Coords(8, 12)), lod);
            var walls = surface.walls(scene, BoardGeometry.floor(scene));
            var joint = vertices(walls.stream().filter(face -> face.landEdge() == 4).toList());
            joint.retainAll(vertices(walls.stream().filter(face -> face.landEdge() == 5).toList()));
            var line = joint.stream().sorted(Comparator.comparingDouble(p -> p.z)).toList();
            assertTrue(line.size() >= 2, "Slope and retaining wall share both landings at " + lod);
            Vector3 foot = line.getFirst(), rim = line.getLast();
            assertEquals(2 * BoardGeometry.level(), rim.z - foot.z, .001f);
            for (Vector3 p : line) {
                float t = (p.z - foot.z) / (rim.z - foot.z);
                assertTrue(p.epsilonEquals(new Vector3(foot).lerp(rim, t), .001f),
                      "The return should have no knee between landings at " + lod + " " + p);
            }
        }
    }

    @Test
    void commCenterSlopesShareAnUnbrokenEdgeAcrossDetailLevels() throws Exception {
        BoardScene scene = commCenter();
        float floor = BoardGeometry.floor(scene);
        var left = new BoardSurface(scene, scene.tile(new Coords(7, 12)), TerrainLod.FULL);
        var faces = left.walls(scene, floor).stream().filter(face -> face.landEdge() == 5).toList();
        var end = vertices(faces);
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; }
            var right = new BoardSurface(scene, scene.tile(new Coords(8, 12)), lod);
            var adjoining = right.walls(scene, floor).stream().filter(face -> face.landEdge() == 4).toList();
            var joint = vertices(adjoining);
            joint.retainAll(end);
            assertEquals(2, joint.size(), "0813 and 0913 meet at the rim and the foot");
            for (var side : List.of(faces, adjoining)) {
                assertTrue(side.stream().anyMatch(face -> List.of(face.a(), face.b(), face.c()).containsAll(joint)),
                      "A T junction at " + lod + " exposes the background through the concrete");
            }
        }
    }

    @Test
    void commCenterWarpedSlopeSharesLightingWithinEachPour() throws Exception {
        BoardScene scene = commCenter();
        var surface = new BoardSurface(scene, scene.tile(new Coords(8, 13)));
        var walls = surface.walls(scene, BoardGeometry.floor(scene));
        for (int e : List.of(4, 5)) {
            Map<Vector3, Vector3> normals = new HashMap<>();
            for (var face : walls) {
                if (face.landEdge() != e) { continue; }
                for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                    var shade = surface.relief.shade(p);
                    Vector3 old = normals.putIfAbsent(p, shade.normal());
                    if (old != null) {
                        assertTrue(old.epsilonEquals(shade.normal(), .0001f),
                              "An interior triangle edge must not crease the face at " + p);
                    }
                }
            }
            assertFalse(normals.isEmpty());
        }
    }

    @Test
    void commCenterSlopeEndsInFlatCutFaces() throws Exception {
        BoardScene scene = commCenter();
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; } // FAR's board cut is one wall to the floor, no slope end
            var surface = new BoardSurface(scene, scene.tile(new Coords(0, 14)), lod);
            List<Vector3> normals = new ArrayList<>();
            for (var face : surface.walls(scene, BoardGeometry.floor(scene))) {
                if (face.landEdge() != 3 || Math.min(face.a().z, Math.min(face.b().z, face.c().z)) < -.001f) { continue; }
                Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                if (normals.stream().noneMatch(other -> other.epsilonEquals(normal, .001f))) { normals.add(normal); }
            }
            assertTrue(!normals.isEmpty() && normals.size() <= 2,
                  "The slope ends in a flat cut or two sharp facets, without a fan of bent strips: " + lod + " " + normals);
        }
    }

    @Test
    void wallTextureFrameStaysFixedAcrossConcreteAndEarthCutFacets() throws Exception {
        BoardScene scene = commCenter();
        for (Coords at : List.of(new Coords(0, 10), new Coords(0, 2))) {
            var surface = new BoardSurface(scene, scene.tile(at));
            Map<Byte, Float> projections = new java.util.HashMap<>();
            for (var face : surface.walls(scene, BoardGeometry.floor(scene))) {
                if (scene.tile(at.translated(BoardGeometry.edgeDirection(face.landEdge()))) != null) { continue; }
                for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                    var shade = surface.relief.shade(p);
                    assertTrue(Float.isFinite(shade.projection()), "The cut has an explicit texture frame");
                    Float previous = projections.putIfAbsent(face.landEdge(), shade.projection());
                    if (previous != null) { assertEquals(previous, shade.projection(), .0001f); }
                    var vertex = TerrainSculpt.sculptVertex(p, shade, Float.NaN, surface);
                    int packed = Float.floatToRawIntBits(vertex.color.toFloatBits());
                    float kind = (packed >>> 16 & 255) / 255f;
                    assertTrue(kind >= .375f && kind < .475f, "The shader uses the fixed wall projection");
                    float angle = ((packed >>> 24 & 255) / 254f - .5f) * 2 * (float) Math.PI;
                    assertEquals(shade.projection(), angle, .05f, "The packed frame survives the GPU vertex format");
                }
            }
            assertTrue(!projections.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2, 3, 6 })
    void markedCliffsStayPlanarForTheirFullHeightAtEveryDetail(int levels) {
        BoardScene scene = scene(at -> at.getX() >= 8 ? levels : 0, false, 63);
        BoardConcrete outline = BoardConcrete.of(scene);
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; } // FAR corners stand at the mean ground, without fitted panels
            for (Coords at : List.of(new Coords(2, 2), new Coords(7, 4), new Coords(8, 4))) {
                BoardSurface surface = new BoardSurface(scene, scene.tile(at), lod);
                assertEquals(6, surface.faces.size(), "One center fan, including across chunk boundaries: " + lod);
                float area = 0;
                Vector3 center = BoardGeometry.center(at, scene.tile(at).elevation());
                for (var face : surface.faces) {
                    Vector3 cross = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
                    assertTrue(cross.z > 0, "Slab faces point up");
                    area += cross.z / 2;
                    for (var p : List.of(face.a(), face.b(), face.c())) {
                        assertEquals(center.z, p.z, .001f);
                        assertTrue(surface.relief.shade(p).normal().epsilonEquals(Vector3.Z, .0001f),
                              "Planar tops keep a vertical normal");
                    }
                }
                assertEquals(BoardGeometry.width() * BoardGeometry.height() * .75f, area, .01f);
                for (int e = 0; e < 6; e++) {
                    for (float t : new float[] { .1f, .5f, .99f }) {
                        Vector3 p = new Vector3(center).lerp(outline.corner(at, e).add(0, 0, center.z), t);
                        assertEquals(center.z, surface.height(p.x, p.y), .001f, "Picking/support covers the whole slab");
                    }
                }
                var walls = surface.walls(scene, BoardGeometry.floor(scene));
                if (at.getX() < 8) { assertTrue(walls.isEmpty()); continue; }
                assertEquals(4, walls.size(), "Two exposed rectangular panels: " + lod);
                float wallArea = 0, expectedWallArea = 0;
                for (int e = 0; e < 6; e++) {
                    var neighbor = scene.tile(at.translated(BoardGeometry.edgeDirection(e)));
                    if (neighbor != null && neighbor.elevation() < scene.tile(at).elevation()) {
                        expectedWallArea += outline.corner(at, e).dst(outline.corner(at, (e + 1) % 6))
                              * (scene.tile(at).elevation() - neighbor.elevation()) * BoardGeometry.level();
                    }
                }
                for (var face : walls) {
                    Vector3 cross = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
                    wallArea += cross.len() / 2;
                    assertTrue(cross.dot(new Vector3(face.a()).sub(center)) > 0, "Panels face out");
                    Vector3 a = outline.corner(at, face.landEdge());
                    Vector3 edge = outline.corner(at, (face.landEdge() + 1) % 6).sub(a);
                    for (var p : List.of(face.a(), face.b(), face.c())) {
                        assertEquals(0, (edge.x * (p.y - a.y) - edge.y * (p.x - a.x)) / edge.len(), .001f,
                              "The full-height panel stays on its fitted vertical plane");
                        assertTrue(surface.relief.shade(p).normal().epsilonEquals(new Vector3(cross).nor(), .0001f));
                        assertEquals(p.z / BoardRelief.metres(1), surface.relief.shade(p).rim(), .001f);
                        assertEquals((center.z - p.z) / BoardRelief.metres(1), surface.relief.shade(p).foot(), .001f);
                    }
                }
                assertEquals(expectedWallArea, wallArea, .01f, "Fitted panels have no holes or overlaps");
            }
        }
    }

    @Test
    void sandBlendPreservesTheStraightPavedEdgeOnTheCalibrationBoard() throws Exception {
        BoardScene scene = BoardScenes.capturedScene("Calibration/32x34 Terrain Material Calibration.board");
        var tile = scene.tile(new Coords(15, 21));
        var slab = new BoardSurface(scene, scene.tile(new Coords(16, 21)), TerrainLod.DISTANT);
        for (TerrainLod lod : TerrainLod.values()) {
            if (lod == TerrainLod.FAR) { continue; }
            var sand = new BoardSurface(scene, tile, lod);
            var border = vertices(sand.faces);
            border.retainAll(vertices(slab.faces));
            assertEquals(2, border.size(), "1622 shares a straight edge with 1722");
            var plan = TerrainSculpt.prepare(scene, tile, sand, BoardGeometry.floor(scene), lod,
                  Map.of(tile.coords(), sand));
            assertTrue(plan.blended().values().stream().flatMap(List::stream).anyMatch(t ->
                  List.of(t.a().vertex().position, t.b().vertex().position, t.c().vertex().position).containsAll(border)),
                  "Adaptive cover subdivision must leave the entire concrete edge intact at " + lod);
        }
    }

    @Test
    void naturalNeighborsMeetTheStraightSlabAcrossMixedDetailChunks() {
        BoardScene scene = scene(at -> 0, true);
        Coords at = new Coords(7, 4);
        BoardSurface concrete = new BoardSurface(scene, scene.tile(at), TerrainLod.DISTANT);
        assertEquals(6, concrete.faces.size(), "Adjacent soil must not subdivide the slab");
        int compared = 0;
        for (int e = 0; e < 6; e++) {
            Coords other = at.translated(BoardGeometry.edgeDirection(e));
            if (other.getX() != 8) { continue; }
            BoardSurface natural = new BoardSurface(scene, scene.tile(other), TerrainLod.FULL);
            Set<Vector3> own = vertices(concrete.faces), adjacent = vertices(natural.faces);
            for (int i = 0; i <= 1; i++) {
                Vector3 p = concrete.relief.seam(e, e, i);
                p.z = concrete.relief.groundHeight(p.x, p.y);
                assertTrue(own.stream().anyMatch(q -> q.epsilonEquals(p, .001f)), "Concrete keeps the straight edge");
                assertTrue(adjacent.stream().anyMatch(q -> q.epsilonEquals(p, .001f)), "Both chunk details agree");
                compared++;
            }
            for (int i = 1; i < 10; i++) {
                Vector3 p = concrete.relief.seam(e, e, i / 10f);
                assertEquals(0, concrete.height(p.x, p.y), .001f);
                assertEquals(0, natural.height(p.x, p.y), .001f, "Natural ground meets the whole straight seam");
            }
        }
        assertTrue(compared >= 4, "Exercise both shared edges, including their endpoints");
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2 })
    void unmarkedConcreteStepsHaveSharpPlanarSlopesAndMatchingPicking(int levels) {
        BoardScenes.withTransitions(true, () -> {
            BoardScene scene = scene(at -> at.getX() >= 8 ? levels : 0, false);
            Coords at = new Coords(8, 4);
            for (TerrainLod lod : TerrainLod.values()) {
                if (lod == TerrainLod.FAR) { continue; } // FAR: corners at the mean ground; its walls only skirts
                BoardSurface surface = new BoardSurface(scene, scene.tile(at), lod);
                var walls = surface.walls(scene, BoardGeometry.floor(scene));
                assertEquals(4, walls.size(), "Two planar slopes need two triangles each: " + lod);
                for (var face : walls) {
                    Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                    assertTrue(normal.z > .1f && normal.z < .95f, "The side slopes between the two levels");
                    for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                        assertTrue(surface.relief.shade(p).normal().epsilonEquals(normal, .0001f), "Slopes have sharp arrises");
                    }
                    Vector3 middle = new Vector3(face.a()).add(face.b()).add(face.c()).scl(1f / 3);
                    Ray ray = new Ray(new Vector3(middle.x, middle.y, 500), new Vector3(0, 0, -1));
                    BoardGeometry.Hit hit = BoardGeometry.hit(scene, ray);
                    assertNotNull(hit);
                    assertEquals(middle.z, 500 - Math.sqrt(hit.distance()), .002, "Picking follows the drawn slope");
                }
            }
        });
    }

    private static Set<Vector3> vertices(List<BoardSurface.Face> faces) {
        Set<Vector3> vertices = new HashSet<>();
        for (var face : faces) { vertices.addAll(List.of(face.a(), face.b(), face.c())); }
        return vertices;
    }

    @Test
    void concreteSlopesStayClosedAtTheBoardCut() {
        BoardScene scene = scene(at -> at.getX() >= 8 ? 1 : 0, false);
        float floor = BoardGeometry.floor(scene);
        List<BoardSurface.Face> complete = new ArrayList<>();
        for (var tile : scene.tiles()) {
            var surface = new BoardSurface(scene, tile);
            complete.addAll(surface.faces);
            complete.addAll(surface.walls(scene, floor));
        }
        BoardScenes.assertClosed(complete, floor, "Concrete slope at the board cut");
    }

    private static BoardScene scene(ToIntFunction<Coords> elevation, boolean natural) {
        return scene(elevation, natural, 0);
    }

    private static BoardScene scene(ToIntFunction<Coords> elevation, boolean natural, int cliffs) {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 11; x++) {
            for (int y = 0; y < 9; y++) {
                Coords at = new Coords(x, y);
                Hex hex = new Hex(elevation.applyAsInt(at));
                if (!natural || x < 8) { hex.addTerrain(new Terrain(Terrains.PAVEMENT, 1)); }
                hex.addTerrain(new Terrain(Terrains.CLIFF_TOP, 1, true, cliffs));
                var art = new BoardArtwork.HexImage(at, List.of(), Map.of(), null);
                tiles.add(BoardScene.captureTile(hex, art, null, new BoardScene.PixelPool(), neighbour -> null));
            }
        }
        return new BoardScene(0, 11, 9, tiles, List.of(), List.of(), -1, "", List.of());
    }

    @Test
    void tallConcreteCliffsRemainFlatDownToTheirFeet() {
        float m = BoardRelief.metres(1);
        for (int level : new int[] { 3, 6 }) {
            BoardScene scene = BoardScenes.reliefScene(level, BoardScene.Surface.CONCRETE);
            BoardSurface surface = new BoardSurface(scene, scene.tile(BoardScenes.RELIEF_CENTER));
            Vector3 center = BoardGeometry.center(BoardScenes.RELIEF_CENTER, level);
            int samples = 0;
            for (BoardSurface.Face face : surface.walls(scene, BoardGeometry.floor(scene))) {
                // A rectangular slab needs only corner vertices; also measure inside its triangles.
                Vector3 middle = new Vector3(face.a()).add(face.b()).add(face.c()).scl(1 / 3f);
                for (Vector3 p : List.of(face.a(), face.b(), face.c(), middle)) {
                    // Distance beyond the nearest logical edge; the rounded corners are skipped.
                    float beyond = -Float.MAX_VALUE, along = 0;
                    for (int edge = 0; edge < 6; edge++) {
                        Vector3 a = BoardGeometry.corner(BoardScenes.RELIEF_CENTER, level, edge);
                        Vector3 b = BoardGeometry.corner(BoardScenes.RELIEF_CENTER, level, edge + 1);
                        float ex = b.x - a.x, ey = b.y - a.y, length = (float) Math.hypot(ex, ey);
                        float nx = ey / length, ny = -ex / length;
                        if (nx * (a.x - center.x) + ny * (a.y - center.y) < 0) {
                            nx = -nx;
                            ny = -ny;
                        }
                        float distance = (p.x - a.x) * nx + (p.y - a.y) * ny;
                        if (distance > beyond) {
                            beyond = distance;
                            along = ((p.x - a.x) * ex + (p.y - a.y) * ey) / (length * length);
                        }
                    }
                    if (along < .15f || along > .85f) { continue; }
                    assertEquals(0, beyond, .01f * m, "Cast concrete faces are flat, at " + p);
                    samples++;
                }
            }
            assertTrue(samples > 0, "Every face was measured");
        }
    }

    @Test
    void commCenterBoardCutNormalsStaySeparateFromTheRoadAbove() throws Exception {
        BoardScene scene = BoardScenes.capturedScene("GrassLands/16x17 Grasslands River CommCenter.board");
        for (Coords at : List.of(new Coords(0, 2), new Coords(0, 3))) {
            for (TerrainLod lod : TerrainLod.values()) {
                var surface = new BoardSurface(scene, scene.tile(at), lod);
                int checked = 0;
                for (var face : surface.walls(scene, BoardGeometry.floor(scene))) {
                    if (scene.tile(at.translated(BoardGeometry.edgeDirection(face.landEdge()))) != null) { continue; }
                    Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                    for (Vector3 point : List.of(face.a(), face.b(), face.c())) {
                        // A sliver's own normal rounds off by about .0001; a road's normal differs by far more.
                        assertTrue(surface.relief.shade(point).normal().epsilonEquals(normal, .002f),
                              "The map cut must not inherit upward road normals at " + at + ", " + lod + ": " + point);
                    }
                    checked++;
                }
                assertTrue(checked > 0, "Exercise the exposed board cut beside the road");
            }
        }
    }

    /** AeroBase 1: runway sides run on to the board's edge and move its corners there (ConcreteFit#onBoardEdge). */
    @ParameterizedTest
    @ValueSource(strings = { "GrassLands/16x17 Grasslands River CommCenter.board", "Deserts/16x17 AeroBase 1.board" })
    void boardCutsMeetEverySlope(String board) throws Exception {
        BoardScene scene = BoardScenes.capturedScene(board);
        float floor = BoardGeometry.floor(scene);
        for (TerrainLod lod : TerrainLod.values()) {
            Map<BoardScenes.Segment, Integer> joined = new HashMap<>();
            Map<String, List<BoardSurface.Face>> cuts = new HashMap<>();
            for (var tile : scene.tiles()) {
                Coords at = tile.coords();
                if (at.getX() > 1 && at.getX() < scene.width() - 2 && at.getY() > 1 && at.getY() < scene.height() - 2) { continue; }
                var surface = new BoardSurface(scene, tile, lod);
                BoardScenes.countEdges(joined, surface.faces);
                var walls = surface.walls(scene, floor);
                BoardScenes.countEdges(joined, walls);
                if (!tile.liquid().present()) {
                    for (int edge = 0; edge < 6; edge++) {
                        if (scene.tile(at.translated(BoardGeometry.edgeDirection(edge))) != null) { continue; }
                        int cut = edge;
                        var panels = walls.stream().filter(face -> face.landEdge() == cut).toList();
                        Vector3 outward = BoardGeometry.corner(at, 0, edge).add(BoardGeometry.corner(at, 0, edge + 1))
                              .scl(.5f).sub(BoardGeometry.center(at, 0)).nor();
                        for (var face : panels) {
                            Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
                            assertTrue(normal.dot(outward) > 0,
                                  "The board cut must not fold inward at " + at + ", edge " + edge + ", " + lod);
                        }
                        cuts.put(at + " edge " + edge, panels);
                    }
                }
            }
            long bottom = Math.round(floor * 1000);
            assertFalse(cuts.isEmpty());
            for (var cut : cuts.entrySet()) {
                Map<BoardScenes.Segment, Integer> boundary = new HashMap<>();
                BoardScenes.countEdges(boundary, cut.getValue());
                boundary.keySet().removeIf(edge -> edge.a().z() == bottom && edge.b().z() == bottom);
                BoardScenes.assertJoined(boundary, joined, board + " map-edge slope at " + cut.getKey() + ", " + lod);
            }
        }
    }
}
