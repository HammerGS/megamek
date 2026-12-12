/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.TilesetScenery;
import megamek.common.units.BipedMek;
import megamek.common.units.ConvInfantry;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BoardIndustrialTest {
    static final Coords CENTER = new Coords(4, 4);

    static BoardScene scene(Map<Coords, Integer> sites, int height, int neighborGround) {
        return scene(sites, height, coords -> coords.equals(CENTER) ? 0 : neighborGround);
    }

    /** As {@link #scene(Map, int, int)}, each hex's ground at the level {@code ground} gives it. */
    static BoardScene scene(Map<Coords, Integer> sites, int height, java.util.function.ToIntFunction<Coords> ground) {
        return BoardScenes.scene(coords -> {
            int elevation = ground.applyAsInt(coords);
            var tile = BoardScenes.tile(coords, BoardScene.Surface.CONCRETE, elevation, -1, 0);
            Hex hex = new Hex(elevation);
            hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, height));
            String asset = "buildings/saxarba/misc/heavy_industrial_" + (char) ('a' + sites.getOrDefault(coords, 0));
            return BoardScenes.newTile(coords, elevation, -1, false, 0, tile.surface(),
                  sites.containsKey(coords) ? BoardFeatures.capture(hex, coords, Map.of(Terrains.INDUSTRIAL, asset)) : List.of(),
                  List.of(), BoardLiquid.NONE, null);
        });
    }

    static BoardIndustrial.Layout layout(BoardScene scene, Coords coords) {
        var tile = scene.tile(coords);
        return BoardIndustrial.layout(scene, tile);
    }

    /** A plant's near drawing as triangles' corners in its hex's frame (model units about the hex middle). */
    private static List<Vector3> vertices(BoardIndustrial.Layout layout, int lod) {
        List<Vector3> out = new ArrayList<>();
        for (var mesh : BoardIndustrial.model(layout, lod).meshes) {
            for (int i = 0; i + 2 < mesh.vertices.length; i += RigidGlb.STRIDE) {
                out.add(new Vector3(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2]));
            }
        }
        return out;
    }

    private static int triangles(BoardIndustrial.Layout layout, int lod) {
        int count = 0;
        for (var mesh : BoardIndustrial.model(layout, lod).meshes) { count += mesh.vertices.length / RigidGlb.STRIDE / 3; }
        return count;
    }

    /**
     * The rules' height of the hex: a plant tops out at exactly its hex's industrial level (its tallest machine; nothing
     * higher), at every level of detail, from where it stands: the ground, or its building's roof, where none of it
     * shows when the roof is as high.
     */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void everyPlantTopsOutAtItsHexsIndustrialLevel(int family) {
        for (int height = 1; height <= 16; height++) {
            int levels = height == 16 ? 100 : height;
            var layout = layout(scene(Map.of(CENTER, family), levels, 0), CENTER);
            assertEquals(levels, layout.levels());
            assertTop(layout, levels, "family " + family + ", ground, " + levels + " levels");
        }
        for (int height : new int[] { 1, 3, 4, 9 }) {
            var layout = layout(roofScene(family, height, 3), CENTER);
            assertTrue(layout.roof());
            if (height <= 3) {
                assertTrue(vertices(layout, 0).isEmpty(), "family " + family + ": nothing over a roof as high as the hex");
            } else {
                assertTop(layout, height - 3, "family " + family + ", on a roof 3 levels up, " + height + " levels");
            }
        }
    }

    private static void assertTop(BoardIndustrial.Layout layout, int levels, String where) {
        for (int lod = 0; lod < BoardIndustrial.LODS; lod++) {
            double top = vertices(layout, lod).stream().mapToDouble(v -> v.z).max().orElseThrow();
            assertEquals(levels * BoardGeometry.MODEL_LEVEL_HEIGHT, top, .001, where + ", level of detail " + lod);
        }
    }

    /** A plant on a building's roof {@code roof} levels up (its hex's industrial level {@code height}). */
    private static BoardScene roofScene(int family, int height, int roof) {
        return BoardScenes.scene(coords -> {
            var tile = BoardScenes.tile(coords, BoardScene.Surface.CONCRETE, 0, -1, 0);
            Hex hex = new Hex(0);
            hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, height));
            hex.addTerrain(new Terrain(Terrains.BUILDING, 2));
            hex.addTerrain(new Terrain(Terrains.BLDG_ELEV, roof));
            String asset = "buildings/saxarba/misc/heavy_industrial_" + (char) ('a' + family);
            return BoardScenes.newTile(coords, 0, -1, false, 0, tile.surface(),
                  coords.equals(CENTER) ? BoardFeatures.capture(hex, coords, Map.of(Terrains.INDUSTRIAL, asset)) : List.of(),
                  List.of(), BoardLiquid.NONE, null);
        });
    }

    /** The tileset's heavy industry names the generated plant, which needs no model file (BoardGenerator). */
    @Test
    void theTilesetsHeavyIndustryIsTheGeneratedPlant() {
        Hex hex = new Hex(0);
        hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, 3));
        String asset = TilesetScenery.structureModels(hex).get(Terrains.INDUSTRIAL);
        assertNotNull(asset, "A heavy industrial hex keeps its plant");
        assertEquals(megamek.common.board.BoardGenerator.HEAVY_INDUSTRIAL, megamek.common.board.BoardGenerator.of(asset), asset);
        assertTrue(BoardIndustrial.supports(BoardFeatures.capture(hex, CENTER, Map.of(Terrains.INDUSTRIAL, asset)).getFirst()));
    }

    /** A unit entering the hex stands at its middle: no part of a plant below unit height within 6 of it; all of it on its top. */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void everyPlantKeepsTheHexMiddleClearAndStaysOnItsTop(int family) {
        for (int height : new int[] { 1, 3, 7, 13 }) {
            var scene = scene(Map.of(CENTER, family), height, 0);
            var layout = layout(scene, CENTER);
            assertEquals(layout, layout(scene(Map.of(CENTER, family), height, 0), CENTER), "A layout comes from the board alone");
            assertTrue(layout.set() >= 0, "Every plant hex stands a plant");
            for (Vector3 v : vertices(layout, 0)) {
                if (v.z < 36) {
                    assertTrue(Math.hypot(v.x, v.y) >= BoardIndustrial.CENTRE_CLEAR - .05f,
                          "Family " + family + ", height " + height + ": " + v + " stands in the unit's place");
                }
                for (int k = 0; k < 6; k++) {
                    double angle = Math.toRadians(30 + 60 * k);
                    assertTrue(v.x * Math.cos(angle) + v.y * Math.sin(angle) <= layout.top().get(k) + .05f,
                          "Family " + family + ", height " + height + ": " + v + " stands past side " + k);
                }
            }
        }
    }

    /**
     * Two plants sharing a side lay a half each to its middle: every pipe of one half ends where a pipe of the other
     * does, their last legs on one straight line; a plant whose neighbour goes keeps its other sides.
     */
    @Test
    void neighboursHalvesMeetAtTheSharedSideAndRemovingOneRetiresThatSideOnly() {
        int shared = 0;
        for (int direction = 0; direction < 6; direction++) {
            Coords next = CENTER.translated(direction), other = CENTER.translated((direction + 2) % 6);
            var sites = new HashMap<Coords, Integer>(Map.of(CENTER, 1, next, 2, other, 3));
            var scene = scene(sites, 3, 0);
            var first = layout(scene, CENTER);
            int d = direction;
            var port = first.ports().stream().filter(p -> p.direction() == d).findFirst().orElse(null);
            if (port == null) {
                assertTrue(layout(scene, next).ports().stream().noneMatch(p -> p.direction() == (d + 3) % 6), "Neither plant lays the side");
                continue;
            }
            shared++;
            var second = layout(scene, next);
            assertTrue(second.ports().stream().anyMatch(p -> p.direction() == (d + 3) % 6), "Both plants lay the side or neither");
            List<BoardIndustrial.Pipe> mine = half(first, port.x(), port.y()), theirs = half(second, -port.x(), -port.y());
            assertFalse(mine.isEmpty());
            assertEquals(mine.size(), theirs.size(), "One pipe each a member of the side's bundle");
            Vector3 offset = new Vector3(BoardGeometry.center(next, 0)).sub(BoardGeometry.center(CENTER, 0)).scl(1 / BoardGeometry.hexScale());
            for (var pipe : mine) {
                Vector3 end = pipe.path().getLast();
                var match = theirs.stream().min(java.util.Comparator.comparingDouble(o -> new Vector3(o.path().getLast()).add(offset).dst(end)))
                      .orElseThrow();
                assertEquals(0, new Vector3(match.path().getLast()).add(offset).dst(end), .001f, "The halves' pipe ends meet");
                Vector3 a = new Vector3(end).sub(pipe.path().get(pipe.path().size() - 2)).nor();
                Vector3 b = new Vector3(match.path().getLast()).sub(match.path().get(match.path().size() - 2)).nor();
                assertEquals(-1, a.dot(b), .0001f, "The last legs run on one straight line");
                assertEquals(pipe.radius(), match.radius(), .0001f);
            }
            sites.remove(next);
            var without = layout(scene(sites, 3, 0), CENTER);
            assertTrue(without.ports().stream().noneMatch(p -> p.direction() == d), "The side to the removed neighbour goes");
            for (var kept : first.ports()) {
                if (kept.direction() == d) { continue; }
                assertTrue(without.ports().stream().anyMatch(p -> p.direction() == kept.direction()), "Its other sides stay");
            }
        }
        assertTrue(shared >= 3, "Neighbouring plants share most sides: " + shared + " of 6");
    }

    /** The pipes of a plant's half ending at the side middle (x, y), in its hex's frame. */
    private static List<BoardIndustrial.Pipe> half(BoardIndustrial.Layout layout, float x, float y) {
        List<BoardIndustrial.Pipe> out = new ArrayList<>();
        for (var run : BoardIndustrial.runs(layout)) {
            if (run.to() != null || run.climb()) { continue; }
            Vector3 last = run.path().getLast();
            if (Math.abs(last.x - x) > 1e-3f || Math.abs(last.y - y) > 1e-3f) { continue; }
            out.addAll(BoardIndustrial.pipes(run));
        }
        return out;
    }

    /** Nothing of a plant is scaled; each level draws fewer triangles than the one before, within its ceiling. */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void nothingIsScaledAndEveryLevelIsLighter(int family) {
        var sites = new HashMap<Coords, Integer>();
        sites.put(CENTER, family);
        for (int direction = 0; direction < 6; direction++) { sites.put(CENTER.translated(direction), (family + direction) % 4); }
        int far3 = 0;
        for (int height : new int[] { 1, 3, 7, 13 }) {
            var layout = layout(scene(sites, height, 0), CENTER);
            int[] counts = new int[BoardIndustrial.LODS];
            for (int lod = 0; lod < BoardIndustrial.LODS; lod++) {
                for (var piece : BoardIndustrial.machines(layout, lod).pieces) {
                    Vector3 scale = piece.frame().getScale(new Vector3());
                    assertEquals(1, scale.x, 1e-4f, piece.name());
                    assertEquals(1, scale.y, 1e-4f, piece.name());
                    assertEquals(1, scale.z, 1e-4f, piece.name());
                }
                counts[lod] = triangles(layout, lod);
            }
            String where = "family " + family + ", height " + height + ": " + java.util.Arrays.toString(counts);
            assertTrue(counts[1] < counts[0] && counts[2] < counts[1] && counts[3] <= counts[2], "Each level is lighter: " + where);
            assertTrue(counts[1] <= counts[0] * .6, "The middle level: " + where);
            assertTrue(counts[2] <= counts[1] / 4, "The far level, a quarter of the middle at most: " + where);
            if (height == 3) { far3 = counts[2]; }
            if (height > 3) {
                assertTrue(counts[2] <= far3, "A taller plant's far level costs no more (its courses are one shaft): " + where);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2, 3, 4 })
    void tankFarmDesignsUseFuelTankFeaturesWithoutBuildingInteriors(int weight) {
        Hex hex = new Hex(0, "fuel_tank:" + weight + ":4;fuel_tank_cf:15;fuel_tank_elev:3;fuel_tank_magn:100", "");
        hex.setAppearance(Map.of("fuelTank", new HexAppearance("building/tank-farm", null, null, null)));
        var models = TilesetScenery.structureModels(hex);
        assertEquals(java.util.Set.of(Terrains.FUEL_TANK), models.keySet());
        var features = BoardFeatures.capture(hex, new Coords(1, 1), models);
        assertEquals(1, features.size());
        assertEquals(BoardScene.FeatureKind.FUEL_TANK, features.getFirst().kind(),
              "Only BUILDING features generate interior floors and struts");
        assertEquals(3, features.getFirst().height());
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 3, 7, 10 })
    void industrialHeightProvidesCoverWithoutOccupiableStoreys(int height) {
        Hex hex = new Hex(2);
        hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, height));
        Coords coords = new Coords(2, 3);
        for (String suffix : new String[] { "a", "b", "c", "d" }) {
            String asset = "buildings/saxarba/misc/heavy_industrial_" + suffix;
            var features = BoardFeatures.capture(hex, coords, Map.of(Terrains.INDUSTRIAL, asset));
            assertEquals(1, features.size());
            assertEquals(BoardScene.FeatureKind.INDUSTRIAL, features.getFirst().kind());
            assertEquals(height, features.getFirst().height());
            assertEquals(0, features.getFirst().elevation());
            assertEquals(asset, features.getFirst().asset());
        }
        BipedMek unit = new BipedMek();
        assertTrue(unit.isElevationValid(0, hex));
        for (int elevation = 1; elevation <= height; elevation++) {
            assertFalse(unit.isElevationValid(elevation, hex), "Industrial height is cover, not a building floor");
        }
        hex.addTerrain(new Terrain(Terrains.BUILDING, 2));
        hex.addTerrain(new Terrain(Terrains.BLDG_ELEV, 3));
        assertTrue(unit.isElevationValid(3, hex), "A coexisting real building retains its roof");
        assertTrue(new ConvInfantry().isElevationValid(1, hex),
              "Infantry can occupy the coexisting building's interior floors");
        var mixed = BoardFeatures.capture(hex, coords, Map.of(Terrains.BUILDING, "building",
              Terrains.INDUSTRIAL, "industry"));
        assertTrue(mixed.stream().anyMatch(feature -> feature.kind() == BoardScene.FeatureKind.BUILDING
              && feature.height() == 3));
        // The plant keeps the hex's industrial level as its height and stands on the building's roof.
        assertTrue(mixed.stream().anyMatch(feature -> feature.kind() == BoardScene.FeatureKind.INDUSTRIAL
              && feature.height() == height && feature.elevation() == 3));
    }

    /** No pipe bridges a steep ground difference: plants on grounds levels apart share no side. */
    @Test
    void connectionsNeverBridgeASteepGroundDifference() {
        for (int direction = 0; direction < 6; direction++) {
            var scene = scene(Map.of(CENTER, 1, CENTER.translated(direction), 2), 1, 3);
            assertTrue(layout(scene, CENTER).ports().isEmpty(), "direction " + direction);
            assertTrue(layout(scene, CENTER).sides().isEmpty(), "direction " + direction);
        }
    }

    /** A plant stands on its ground: nothing below it but its plinths, sunk at most 0.6 (they show no foot). */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void everyPlantStandsOnItsGround(int family) {
        for (int height : new int[] { 1, 7 }) {
            double low = vertices(layout(scene(Map.of(CENTER, family), height, 0), CENTER), 0).stream().mapToDouble(v -> v.z).min().orElseThrow();
            assertTrue(low >= -.6f - 1e-4f && low <= 0, "family " + family + ", height " + height + ": lowest " + low);
        }
    }

    /** Each point of a plant seen from above shows one top surface: no coplanar faces over each other (they flicker). */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void equipmentTopsHaveOneVisibleSurfaceWithoutCoplanarOverlays(int family) {
        for (int height : new int[] { 1, 7 }) {
            List<float[]> meshes = new ArrayList<>();
            for (var mesh : BoardIndustrial.model(layout(scene(Map.of(CENTER, family), height, 0), CENTER), 0).meshes) { meshes.add(mesh.vertices); }
            // Jitter avoids triangulation edges.
            for (float x = -34.713f; x < 34; x += 1.31f) {
                for (float y = -30.319f; y < 31; y += 1.27f) {
                    float top = Float.NEGATIVE_INFINITY;
                    int count = 0;
                    for (float[] v : meshes) {
                        for (int i = 0; i + 3 * RigidGlb.STRIDE <= v.length; i += 3 * RigidGlb.STRIDE) {
                            int b = i + RigidGlb.STRIDE, c = i + 2 * RigidGlb.STRIDE;
                            float area = (v[b + 1] - v[c + 1]) * (v[i] - v[c]) + (v[c] - v[b]) * (v[i + 1] - v[c + 1]);
                            if (area <= .00001f) { continue; }     // upward faces only, as seen from above
                            float wa = ((v[b + 1] - v[c + 1]) * (x - v[c]) + (v[c] - v[b]) * (y - v[c + 1])) / area;
                            float wb = ((v[c + 1] - v[i + 1]) * (x - v[c]) + (v[i] - v[c]) * (y - v[c + 1])) / area;
                            if (wa <= .00001f || wb <= .00001f || wa + wb >= .99999f) { continue; }
                            float z = wa * v[i + 2] + wb * v[b + 2] + (1 - wa - wb) * v[c + 2];
                            if (z > top + .005f) { top = z; count = 1; }
                            else if (Math.abs(z - top) < .005f) { count++; }
                        }
                    }
                    assertTrue(count <= 1, "Overlapping visible top faces: family " + family + ", height " + height
                          + ", position " + x + "," + y + ", z " + top + ", count " + count);
                }
            }
        }
    }

    /**
     * A roof plant keeps inside its roof: on a building of its own (a real building feature, the tileset's kit) its top
     * stops short of every side; on a block of two the shared side runs on (the tiles' cover links them); its near
     * drawing stays inside its top.
     */
    @Test
    void aRoofPlantKeepsInsideItsRoofsOutline() {
        for (boolean block : new boolean[] { false, true }) {
            Coords next = CENTER.translated(1);
            var scene = BoardScenes.scene(coords -> {
                boolean built = coords.equals(CENTER) || block && coords.equals(next);
                int exits = !block || !built ? 0 : coords.equals(CENTER) ? 1 << 1 : 1 << 4;
                return roofTile(coords, built, exits);
            });
            var tile = scene.tile(CENTER);
            assertTrue(tile.features().stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.BUILDING), "A real building feature");
            float[] top = BoardIndustrial.roofTop(scene, tile);
            assertNotNull(BoardIndustrial.roofOutline(scene, tile), "The building has a generated outline");
            Vector3 toNext = offset(next);
            int sharedSide = Math.floorMod(Math.round(((float) Math.toDegrees(Math.atan2(toNext.y, toNext.x)) - 30) / 60), 6);
            for (int k = 0; k < 6; k++) {
                if (block && k == sharedSide) {
                    assertEquals(36, top[k], .01f, "The roof runs on over the shared side: " + java.util.Arrays.toString(top));
                    continue;
                }
                assertTrue(top[k] < 36, "block " + block + ": the roof stops short of side " + k + ": " + java.util.Arrays.toString(top));
            }
            var plant = tile.features().stream().filter(BoardIndustrial::supports).findFirst().orElseThrow();
            var layout = BoardIndustrial.layout(scene, tile);
            for (Vector3 v : vertices(layout, 0)) {
                for (int k = 0; k < 6; k++) {
                    double angle = Math.toRadians(30 + 60 * k);
                    assertTrue(v.x * Math.cos(angle) + v.y * Math.sin(angle) <= layout.top().get(k) + 1.05f,
                          "block " + block + ": " + v + " stands past the roof's side " + k);
                }
            }
        }
    }

    /**
     * A roof plant ringed by roof plants at its ground: hidden (shade 2, no pipes) where none is lower, interior (shade 1)
     * where one is; any neighbour off the roof leaves it seen (0).
     */
    @Test
    void aRoofPlantsShadeFollowsItsNeighbours() {
        for (int lower = 0; lower < 3; lower++) {
            int ring = lower;
            var scene = BoardScenes.scene(coords -> {
                var tile = BoardScenes.tile(coords, BoardScene.Surface.CONCRETE, 0, -1, 0);
                if (CENTER.distance(coords) > 1 || ring == 2 && coords.equals(CENTER.translated(0))) {
                    return BoardScenes.newTile(coords, 0, -1, false, 0, tile.surface(), List.of(), List.of(), BoardLiquid.NONE, null);
                }
                Hex hex = new Hex(0);
                hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, ring == 1 && coords.equals(CENTER.translated(3)) ? 4 : 6));
                hex.addTerrain(new Terrain(Terrains.BUILDING, 2));
                hex.addTerrain(new Terrain(Terrains.BLDG_ELEV, 2));
                return BoardScenes.newTile(coords, 0, -1, false, 0, tile.surface(), BoardFeatures.capture(hex, coords,
                      Map.of(Terrains.INDUSTRIAL, "buildings/saxarba/misc/heavy_industrial_b")), List.of(), BoardLiquid.NONE, null);
            });
            var tile = scene.tile(CENTER);
            var plant = tile.features().stream().filter(BoardIndustrial::supports).findFirst().orElseThrow();
            int expected = lower == 0 ? 2 : lower == 1 ? 1 : 0;
            assertEquals(expected, BoardIndustrial.shade(scene, tile, plant), "case " + lower);
            if (expected == 2) { assertTrue(BoardIndustrial.runs(BoardIndustrial.layout(scene, tile)).isEmpty(), "A hidden plant lays no pipes"); }
        }
    }

    /**
     * A plant's footprint for cosmetic placement (BoardObstacles): its machines alone where nothing grows (no routing),
     * its routed pipe runs too where a biome's plants grow on its hex, so that no crop or reed grows through them.
     */
    @Test
    void cropsAndReedsKeepOffAPlantsPipeRuns() {
        for (var biome : List.of(BoardScene.Biome.NONE, BoardScene.Biome.FIELD)) {
            var scene = BoardScenes.scene(coords -> {
                Hex hex = new Hex(0);
                hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, 2));
                boolean plant = coords.equals(CENTER) || coords.equals(CENTER.translated(1));
                return BoardScenes.newTile(coords, 0, -1, false, 0, BoardScene.Surface.GRASS,
                      plant ? BoardFeatures.capture(hex, coords, Map.of(Terrains.INDUSTRIAL, "buildings/saxarba/misc/heavy_industrial_b")) : List.of(),
                      List.of(), BoardLiquid.NONE, null, BoardRoad.Kind.NONE, BoardFireSmoke.NONE, biome);
            });
            var tile = scene.tile(CENTER);
            var feature = tile.features().stream().filter(BoardIndustrial::supports).findFirst().orElseThrow();
            var routed = BoardIndustrial.layout(scene, tile);
            assertFalse(routed.ports().isEmpty(), "The two plants share a run");
            var layout = BoardIndustrial.placement(scene, tile, feature);
            var machines = BoardIndustrial.machineTriangles(layout);
            var drawn = BoardIndustrial.machines(layout, 0);
            for (var piece : drawn.pieces) {
                GeneratedKit.piece(drawn.mesh, BoardIndustrial.kit(), drawn.lod, piece.name(), piece.frame(), 0);
            }
            var expected = new ArrayList<Vector3>();
            for (var mesh : drawn.mesh.data("clearance", false).meshes) {
                for (var part : mesh.parts) {
                    for (short index : part.indices) {
                        int i = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                        expected.add(new Vector3(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2]));
                    }
                }
            }
            assertEquals(expected, machines, "Clearance matches the rendered opaque machine surfaces");
            var whole = BoardIndustrial.triangles(routed);
            assertTrue(whole.size() > machines.size(), "The routed plant has pipe runs");
            int footprint = BoardObstacles.structures(scene, tile).stream().mapToInt(f -> f.triangles().size()).sum();
            assertEquals(biome == BoardScene.Biome.NONE ? machines.size() : whole.size(), footprint, biome.toString());
        }
    }

    /**
     * A test tile with, where {@code built}, a heavy industrial plant (level 6) on a building two levels high: its features
     * as the tileset gives them, and its cover (structure, {@code exits}, height) as ConnectedKit reads a building's links.
     */
    private static BoardScene.Tile roofTile(Coords coords, boolean built, int exits) {
        var base = BoardScenes.tile(coords, BoardScene.Surface.CONCRETE, 0, -1, 0);
        List<BoardScene.Feature> features = List.of();
        var cover = BoardScene.Cover.NONE;
        if (built) {
            Hex hex = new Hex(0);
            hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, 6));
            hex.addTerrain(new Terrain(Terrains.BUILDING, 2, true, exits));
            hex.addTerrain(new Terrain(Terrains.BLDG_ELEV, 2));
            features = BoardFeatures.capture(hex, coords, TilesetScenery.structureModels(hex));
            cover = new BoardScene.Cover(0, false, 2, exits, 40, 0, 2);
        }
        return BoardScenes.newTile(coords, 0, -1, false, 0, base.surface(), features, List.of(), BoardLiquid.NONE, null, base.road(),
              base.fireSmoke(), base.biome(), false, false, 0, false, base.groundCover(), false, null, Map.of(), cover, false,
              BoardRoad.Kind.NONE, 0, false, 0);
    }

    /**
     * The thinning: in a ring of six tall plants some side takes one pipe where its pair's bundle has more (a plant there
     * cannot lay every side whole), and both halves of every side carry the same pipes.
     */
    @Test
    void crowdedSidesThinToOnePipeOnBothHalves() {
        int thinned = 0;
        for (long seed = 0; seed < 4; seed++) {
            var sites = block(1, seed);
            var scene = scene(sites, 9, 0);
            for (Coords c : sites.keySet()) {
                for (var port : layout(scene, c).ports()) {
                    var theirs = port(layout(scene, c.translated(port.direction())), (port.direction() + 3) % 6);
                    assertNotNull(theirs, "Both halves of a port: " + c + " direction " + port.direction());
                    assertEquals(port.pipes(), theirs.pipes(), "Both halves carry the same pipes");
                    if (port.pipes() == 1 && BoardIndustrial.bundle(port.pair()).size() > 1) { thinned++; }
                }
            }
        }
        assertTrue(thinned > 0, "A crowded ring thins some side to one pipe");
    }

    /** Plants of seeded families on every hex within {@code radius} of CENTER. */
    private static Map<Coords, Integer> block(int radius, long seed) {
        var random = new java.util.SplittableRandom(seed);
        Map<Coords, Integer> sites = new HashMap<>();
        for (int x = CENTER.getX() - radius; x <= CENTER.getX() + radius; x++) {
            for (int y = CENTER.getY() - radius - 1; y <= CENTER.getY() + radius + 1; y++) {
                if (CENTER.distance(x, y) <= radius) { sites.put(new Coords(x, y), random.nextInt(4)); }
            }
        }
        return sites;
    }

    /**
     * A plant's memoised top, placement and sides follow the terrain settings in scope: beside a level step, hex padding
     * gives the step room inside the hex, so the plant's top moves in; under each settings the memo answers what a fresh
     * board of the same tiles computes, and the first settings keep their own values.
     */
    @Test
    void aPlantsLayoutFollowsTheTerrainSettingsInScope() {
        TerrainSettings plain = TerrainSettings.capture();
        BoardGeometry.Tuning g = plain.geometry();
        TerrainSettings padded = new TerrainSettings(new BoardGeometry.Tuning(g.hexScale(), g.unitScale(), g.unitHeightScale(),
              g.levelHeight(), g.gridShade(), g.multiHexUnitScale(), g.transitions(), 4f), plain.relief(), plain.revision() + 1000,
              plain.terrainRevision() + 1000, plain.switches());
        Map<Coords, Integer> sites = Map.of(CENTER, 0, CENTER.translated(1), 0);
        BoardScene scene = scene(sites, 3, 1);
        var tile = scene.tile(CENTER);
        var plant = tile.features().stream().filter(BoardIndustrial::supports).findFirst().orElseThrow();
        var before = plain.call(() -> BoardIndustrial.placement(scene, tile, plant));
        var after = padded.call(() -> BoardIndustrial.placement(scene, tile, plant));
        assertNotEquals(before.top(), after.top(), "Padding gives the step room inside the plant's hex");
        for (TerrainSettings settings : List.of(plain, padded, plain)) {
            BoardScene fresh = scene(sites, 3, 1);
            assertEquals(settings.call(() -> BoardIndustrial.placement(fresh, fresh.tile(CENTER), plant)),
                  settings.call(() -> BoardIndustrial.placement(scene, tile, plant)), "Placement under " + settings.geometry().padding());
            assertEquals(settings.call(() -> BoardIndustrial.layout(fresh, fresh.tile(CENTER))),
                  settings.call(() -> BoardIndustrial.layout(scene, tile)), "Sides under " + settings.geometry().padding());
        }
    }

    /** Neighbour edits do not rearrange machinery: where a plant's machines stand comes from its own hex alone. */
    @Test
    void neighbourEditsDoNotRearrangeMachinery() {
        var sites = block(2, 7);
        var scene = scene(sites, 4, 0);
        Map<Coords, BoardIndustrial.Layout> before = new HashMap<>();
        for (Coords c : sites.keySet()) { before.put(c, layout(scene, c)); }
        for (Coords gone : sites.keySet()) {
            var fewer = new HashMap<>(sites);
            fewer.remove(gone);
            var after = scene(fewer, 4, 0);
            for (Coords c : fewer.keySet()) {
                var a = before.get(c);
                var b = layout(after, c);
                assertEquals(List.of(a.px(), a.py(), a.turn(), a.set(), a.frame()), List.of(b.px(), b.py(), b.turn(), b.set(), b.frame()),
                      "Removing the plant at " + gone + " moved the machines at " + c);
            }
        }
    }

    /**
     * A row of plants whose end plant goes: the plants within BoardIndustrial#REACH of it are rebuilt (as the terrain
     * rebuilds them), the others keep their layouts; every pair of neighbours still lays a side's halves both or
     * neither, with the same pipes, their joint faces meeting vertex to vertex in the drawn meshes.
     */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3, 4, 5 })
    void aRowKeepsItsHalvesMatchedWhenItsEndPlantGoes(int direction) {
        for (long seed = 0; seed < 3; seed++) {
            var random = new java.util.SplittableRandom(seed * 31 + direction);
            List<Coords> row = new ArrayList<>();
            Map<Coords, Integer> sites = new HashMap<>();
            for (int i = -3; i <= 3; i++) {
                Coords c = i < 0 ? CENTER.translated((direction + 3) % 6, -i) : CENTER.translated(direction, i);
                row.add(c);
                sites.put(c, random.nextInt(4));
            }
            var whole = scene(sites, 3 + (int) seed, 0);
            Coords gone = row.getFirst();
            sites.remove(gone);
            var after = scene(sites, 3 + (int) seed, 0);
            Map<Coords, BoardIndustrial.Layout> drawn = new HashMap<>();
            for (Coords c : sites.keySet()) {
                drawn.put(c, gone.distance(c) <= BoardIndustrial.REACH ? layout(after, c) : layout(whole, c));
            }
            for (int i = 1; i + 1 < row.size(); i++) {
                Coords a = row.get(i), b = row.get(i + 1);
                String where = "direction " + direction + ", seed " + seed + ", " + a + "-" + b;
                var pa = port(drawn.get(a), a.direction(b));
                var pb = port(drawn.get(b), b.direction(a));
                assertEquals(pa == null, pb == null, "Both plants lay the side or neither: " + where);
                if (pa == null) { continue; }
                assertEquals(pa.pipes(), pb.pipes(), "The same pipes on both halves: " + where);
                Vector3 ca = offset(a), cb = offset(b);
                Vector3 joint = new Vector3(ca).add(cb).scl(.5f), normal = new Vector3(cb).sub(ca).nor();
                List<Vector3> faceA = jointFace(drawn.get(a), a, joint, normal), faceB = jointFace(drawn.get(b), b, joint, normal);
                assertFalse(faceA.isEmpty(), "The half reaches the joint: " + where);
                for (Vector3 v : faceA) {
                    assertTrue(faceB.stream().anyMatch(w -> w.dst(v) < 2e-3f), "The joint faces meet vertex to vertex: " + where + " " + v);
                }
                for (Vector3 v : faceB) {
                    assertTrue(faceA.stream().anyMatch(w -> w.dst(v) < 2e-3f), "The joint faces meet vertex to vertex: " + where + " " + v);
                }
            }
        }
    }

    /**
     * Any plant of a block goes: the plants within BoardIndustrial#REACH - 1 of it are rebuilt, the others keep their
     * layouts, and every pair of neighbours still agrees on each shared side: both lay it or neither, with the same pipes.
     */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void aPlantsRemovalLeavesEveryPairOfHalvesMatched(int seed) {
        var sites = block(2, seed);
        int height = 3 + seed;
        var whole = scene(sites, height, 0);
        Map<Coords, BoardIndustrial.Layout> stale = new HashMap<>();
        for (Coords c : sites.keySet()) { stale.put(c, layout(whole, c)); }
        for (Coords gone : sites.keySet()) {
            var fewer = new HashMap<>(sites);
            fewer.remove(gone);
            var after = scene(fewer, height, 0);
            Map<Coords, BoardIndustrial.Layout> drawn = new HashMap<>();
            // A plant's removal reaches one hex less than a change that moves a plant (BoardIndustrial#REACH).
            for (Coords c : fewer.keySet()) { drawn.put(c, gone.distance(c) <= BoardIndustrial.REACH - 1 ? layout(after, c) : stale.get(c)); }
            assertPairsAgree(drawn, "seed " + seed + ", without " + gone);
        }
    }

    /**
     * A level edit among and beside plants (each hex of a block and its ring raised a level in turn): the plants within
     * BoardIndustrial#REACH of it are rebuilt (as the terrain rebuilds them round a change by a plant), the others keep
     * their layouts, and every pair of neighbours still agrees on each shared side.
     */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3 })
    void aLevelEditBesidePlantsLeavesEveryPairOfHalvesMatched(int seed) {
        var sites = block(2, seed);
        int height = 3 + seed;
        var whole = scene(sites, height, 0);
        Map<Coords, BoardIndustrial.Layout> stale = new HashMap<>();
        for (Coords c : sites.keySet()) { stale.put(c, layout(whole, c)); }
        int changed = 0;
        for (Coords edited : block(3, seed).keySet()) {
            var after = scene(sites, height, coords -> coords.equals(edited) ? 1 : 0);
            Map<Coords, BoardIndustrial.Layout> drawn = new HashMap<>();
            for (Coords c : sites.keySet()) {
                drawn.put(c, edited.distance(c) <= BoardIndustrial.REACH ? layout(after, c) : stale.get(c));
                if (!drawn.get(c).ports().equals(stale.get(c).ports())) { changed++; }
            }
            assertPairsAgree(drawn, "seed " + seed + ", " + edited + " raised");
        }
        assertTrue(changed > 0, "A level edit changes some plant's sides");
    }

    /** Every pair of neighbouring plants of {@code drawn} lays a shared side both or neither, with the same pipes. */
    private static void assertPairsAgree(Map<Coords, BoardIndustrial.Layout> drawn, String where) {
        for (Coords a : drawn.keySet()) {
            for (int direction = 0; direction < 6; direction++) {
                Coords b = a.translated(direction);
                if (!drawn.containsKey(b)) { continue; }
                var pa = port(drawn.get(a), direction);
                var pb = port(drawn.get(b), (direction + 3) % 6);
                assertEquals(pa == null, pb == null, "Both plants lay the side or neither: " + where + ": " + a + "-" + b);
                if (pa != null) { assertEquals(pa.pipes(), pb.pipes(), "The same pipes on both halves: " + where + ": " + a + "-" + b); }
            }
        }
    }

    private static BoardIndustrial.Port port(BoardIndustrial.Layout layout, int direction) {
        return layout.ports().stream().filter(p -> p.direction() == direction).findFirst().orElse(null);
    }

    /** A hex's middle from CENTER's, model units. */
    private static Vector3 offset(Coords at) {
        return new Vector3(BoardGeometry.center(at, 0)).sub(BoardGeometry.center(CENTER, 0)).scl(1 / BoardGeometry.hexScale());
    }

    /** The plant's near drawing's vertices in the plane through a joint square to its side, near the joint (world model units). */
    private static List<Vector3> jointFace(BoardIndustrial.Layout layout, Coords at, Vector3 joint, Vector3 normal) {
        Vector3 offset = offset(at);
        List<Vector3> out = new ArrayList<>();
        for (Vector3 v : vertices(layout, 0)) {
            Vector3 w = new Vector3(v).add(offset);
            if (Math.abs(new Vector3(w).sub(joint).dot(normal)) < 1e-3f && Math.hypot(w.x - joint.x, w.y - joint.y) < 4 && w.z < 8) {
                out.add(w);
            }
        }
        return out;
    }

    /** A plant's pipework comes out the same however many threads build plants at once (no shared scratch). */
    @Test
    void pipeworkBuildsAlikeOnManyThreadsAtOnce() throws Exception {
        var scene = scene(block(1, 3), 5, 0);
        List<BoardIndustrial.Layout> layouts = new ArrayList<>();
        for (int direction = -1; direction < 6; direction++) {
            layouts.add(layout(scene, direction < 0 ? CENTER : CENTER.translated(direction)));
        }
        List<List<float[]>> once = new ArrayList<>();
        for (var layout : layouts) { once.add(arrays(layout)); }
        var pool = java.util.concurrent.Executors.newFixedThreadPool(12);
        try {
            List<java.util.concurrent.Future<List<float[]>>> builds = new ArrayList<>();
            for (int i = 0; i < 168; i++) {
                var layout = layouts.get(i % layouts.size());
                builds.add(pool.submit(() -> arrays(layout)));
            }
            for (int i = 0; i < builds.size(); i++) {
                List<float[]> expected = once.get(i % layouts.size()), again = builds.get(i).get();
                assertEquals(expected.size(), again.size());
                for (int m = 0; m < expected.size(); m++) {
                    assertArrayEquals(expected.get(m), again.get(m), "build " + i + ", mesh " + m);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static List<float[]> arrays(BoardIndustrial.Layout layout) {
        List<float[]> out = new ArrayList<>();
        for (var mesh : BoardIndustrial.model(layout, 0).meshes) { out.add(mesh.vertices.clone()); }
        return out;
    }

    /**
     * The vertex budget: pipework past one 16-bit mesh comes in slices, every index within its slice and every node
     * part naming its mesh part and the kit's material (GpuAssets#industrialPipes reads them so: no slice loses it).
     */
    @Test
    void pipeworkPastOneMeshKeepsItsMaterialsInSlices() {
        var mesh = new GeneratedMesh();
        String material = "structures/industrial/plant-pipes";
        for (int i = 0; i < 30_000; i++) {
            float x = i % 200, y = i / 200f;
            mesh.polygon(material, List.of(corner(x, y), corner(x + .5f, y), corner(x + .5f, y + .5f), corner(x, y + .5f)));
        }
        var data = BoardIndustrial.welded(mesh, "plant-pipes");
        assertTrue(data.meshes.size > 1, "Past 65,536 vertices the pipework comes in slices");
        java.util.Set<String> partIds = new java.util.HashSet<>();
        for (var slice : data.meshes) {
            int vertices = slice.vertices.length / RigidGlb.STRIDE;
            assertTrue(vertices <= 65_536);
            for (var part : slice.parts) {
                partIds.add(part.id);
                for (short index : part.indices) { assertTrue(Short.toUnsignedInt(index) < vertices); }
            }
        }
        int nodeParts = 0;
        for (var node : data.nodes) {
            for (var part : node.parts) {
                assertEquals(material, part.materialId, "A slice keeps its material");
                assertTrue(partIds.contains(part.meshPartId), part.meshPartId);
                nodeParts++;
            }
        }
        assertEquals(partIds.size(), nodeParts);
    }

    static float[] corner(float x, float y) {
        return new float[] { x, y, 0, 0, 0, 1, 1, 1, 1, 1, x / 8, y / 8 };
    }

    /** A plant stands as on a vaulted hall only where its building draws the vaulted roof (TilesetScenery#VAULTED). */
    @Test
    void aVaultedHallIsTheVaultMarkerNotTheHangarsName() {
        for (String building : new String[] { "buildings/kit/hangar-bays@hall" + TilesetScenery.VAULTED, "buildings/kit/hangar-bays@hall",
              "buildings/kit/warehouse@hall" + TilesetScenery.VAULTED }) {
            var scene = BoardScenes.scene(coords -> {
                var tile = BoardScenes.tile(coords, BoardScene.Surface.CONCRETE, 0, -1, 0);
                Hex hex = new Hex(0);
                hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, 5));
                hex.addTerrain(new Terrain(Terrains.BUILDING, 2));
                hex.addTerrain(new Terrain(Terrains.BLDG_ELEV, 2));
                return BoardScenes.newTile(coords, 0, -1, false, 0, tile.surface(),
                      coords.equals(CENTER) ? BoardFeatures.capture(hex, coords, Map.of(Terrains.BUILDING, building,
                            Terrains.INDUSTRIAL, "buildings/saxarba/misc/heavy_industrial_c")) : List.of(),
                      List.of(), BoardLiquid.NONE, null);
            });
            var tile = scene.tile(CENTER);
            var plant = tile.features().stream().filter(BoardIndustrial::supports).findFirst().orElseThrow();
            assertEquals(building.endsWith(TilesetScenery.VAULTED), BoardIndustrial.layout(scene, tile).vault(), building);
        }
    }
}
