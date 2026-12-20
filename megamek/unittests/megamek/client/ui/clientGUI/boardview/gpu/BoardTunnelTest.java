/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.List;

import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.Configuration;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class BoardTunnelTest {

    @ParameterizedTest
    @ValueSource(strings = { BoardTunnel.ASSET, BoardTunnel.BRIDGE_ASSET })
    void lowPolyPortalCarriesAFullWidthRoadInsideWithoutADarkStripAtTheMouth(String asset) {
        File root = new File(Configuration.dataDir(), "models/board");
        var model = RigidGlb.loadLods(new File(root, asset + ".glb"), root.toPath()).getFirst();
        int floorTriangles = 0, total = 0;
        float start = Float.POSITIVE_INFINITY, end = Float.NEGATIVE_INFINITY;
        for (var mesh : model.meshes) {
            for (var part : mesh.parts) {
                total += part.indices.length / 3;
                if (!part.id.contains("tunnel-floor")) { continue; }
                floorTriangles += part.indices.length / 3;
                for (short index : part.indices) {
                    int i = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                    float x = mesh.vertices[i], y = mesh.vertices[i + 1], z = mesh.vertices[i + 2];
                    assertEquals(BoardTunnel.ASSET_ROAD_HALF, Math.abs(x), .001f, "The authored floor is stretched with the route");
                    assertEquals(y < 3 ? -.02f : 0, z, .001f, "Only the hidden underlap is recessed below the approach");
                    if (y <= 6) { assertEquals(1, mesh.vertices[i + 6], .001f, "No dark threshold at the mouth"); }
                    start = Math.min(start, y);
                    end = Math.max(end, y);
                }
            }
        }
        assertEquals(8, floorTriangles, "Only four flat quads are needed for the interior light fade");
        assertEquals(2.75f, start, .001f, "A quarter-unit underlap seals the lattice's slightly oblique hex edges");
        assertEquals(BoardTunnel.DEPTH, end, .001f);
        assertTrue(total < 320,
              "A single inexpensive LOD0 is sufficient (309 since the headwall and cap of 2026-11-16: the portal 88 to 108)");
        boolean wings = false;
        for (var material : model.materials) { wings |= material.id.equals("tunnel-wings"); }
        assertEquals(asset.equals(BoardTunnel.ASSET), wings);
    }

    @Test
    void centeredAndBesideRailsHaveAFullCarrierInsideThePortal() throws Exception {
        var board = RoadJunctionFixture.create();
        var scene = BoardScenes.scene(board);
        for (var sample : RoadJunctionFixture.widthCases()) {
            if (!sample.id().startsWith("tunnel-")) { continue; }
            var entrance = BoardTunnel.entrances(scene, scene.tile(sample.at())).getFirst();
            Vector3 left = new Vector3(-BoardTunnel.ASSET_ROAD_HALF, 4, 0).mul(entrance.transform());
            Vector3 right = new Vector3(BoardTunnel.ASSET_ROAD_HALF, 4, 0).mul(entrance.transform());
            assertEquals(2 * BoardRoad.CORRIDOR_HALF * BoardGeometry.hexScale(), left.dst(right), .001f);
            assertEquals(BoardTunnel.SPRING + BoardTunnel.HALF_WIDTH,
                  (new Vector3(0, 0, BoardTunnel.SPRING + BoardTunnel.HALF_WIDTH).mul(entrance.transform()).z
                        - entrance.origin().z) / BoardGeometry.hexScale(), .001f, "Wider tunnels retain their height");
        }
    }

    @Test
    void lavaTubesNaturalBridgesDoNotReceiveRoadPortals() throws Exception {
        var scene = BoardScenes.installedScene("Map Pack Volcanic/16x17 Lava Tubes 1.board");
        int bridges = 0;
        for (var tile : scene.tiles()) {
            assertTrue(BoardTunnel.entrances(scene, tile).isEmpty(), tile.coords().getBoardNum());
            if (BoardBridge.feature(tile) != null) {
                assertTrue(BoardBridge.deck(scene, tile).natural());
                bridges++;
            }
        }
        assertEquals(4, bridges);
    }

    @ParameterizedTest
    @EnumSource(BoardScene.Surface.class)
    void groundAndBridgePortalsOpenNativeWallsInEveryTerrainFamily(BoardScene.Surface family) {
        var at = BoardScenes.CENTER;
        for (boolean bridge : new boolean[] { false, true }) {
            for (int direction = 0; direction < 6; direction++) {
                int d = direction;
                var scene = BoardScenes.scene(c -> {
                    boolean approach = bridge && c.equals(at.translated((d + 3) % 6));
                    boolean road = approach || (c.equals(at) && !bridge);
                    var tile = BoardScenes.tile(c, road ? BoardRoad.Kind.GRAVEL : BoardRoad.Kind.NONE,
                          road ? 1 << d : 0,
                          c.equals(at.translated(d)) ? bridge ? 2 : 4 : bridge && !approach ? -2 : 0, family);
                    return bridge && c.equals(at) ? bridge(tile, (1 << d) | (1 << ((d + 3) % 6))) : tile;
                });
                var entrances = BoardTunnel.entrances(scene, scene.tile(at));
                assertEquals(1, entrances.size(), family + " direction " + d + " bridge=" + bridge);
                var tunnel = entrances.getFirst();
                assertEquals(bridge ? BoardTunnel.BRIDGE_ASSET : BoardTunnel.ASSET, tunnel.asset());
                assertEquals(BoardRoad.Kind.GRAVEL, tunnel.kind());
                assertEquals(GpuRoads.SURFACE_LIFT * BoardGeometry.hexScale(), tunnel.origin().z, .0001f);
                var upper = new BoardSurface(scene, scene.tile(at.translated(d)));
                var walls = upper.walls(scene, BoardGeometry.floor(scene));
                var classic = GpuTilesetTerrain.column(scene, scene.tile(at.translated(d)), BoardGeometry.floor(scene));
                float scale = BoardGeometry.hexScale();
                for (float across : new float[] { -7, 0, 7 }) {
                    Vector3 eye = new Vector3(across, -5, 4).mul(tunnel.transform());
                    assertFalse(hit(walls, new Ray(eye, tunnel.along()), 22 * scale),
                          "Cliff still blocks the carriageway: " + family + " exit " + d + " bridge=" + bridge);
                    assertFalse(hit(classic.walls(), new Ray(eye, tunnel.along()), 22 * scale),
                          "Classic closes the tunnel mouth: " + family + " exit " + d + " bridge=" + bridge);
                }
                Vector3 above = new Vector3(0, -5, 25).mul(tunnel.transform());
                Ray roof = new Ray(above, tunnel.along());
                assertTrue(hit(walls, roof, BoardGeometry.width()) || hit(upper.groundFaces(), roof, BoardGeometry.width()),
                      "Natural cliff/cap above the arch remains: " + family + " exit " + d + " bridge=" + bridge);
                assertTrue(hit(classic.walls(), roof, BoardGeometry.width()) || hit(classic.faces(), roof, BoardGeometry.width()),
                      "Classic retains the cliff/cap above the arch: " + family + " exit " + d + " bridge=" + bridge);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { -4, -2, -1, 0, 1 })
    void bridgeExitsIntoOpenAirOrGroundWithoutHeadroomDoNotAcquirePortals(int rise) {
        var at = BoardScenes.CENTER;
        var scene = BoardScenes.scene(c -> {
            boolean approach = c.equals(at.translated(3));
            var tile = BoardScenes.tile(c, approach ? BoardRoad.Kind.PAVED : BoardRoad.Kind.NONE, approach ? 1 : 0,
                  c.equals(at.translated(0)) ? rise : approach ? 0 : -2,
                  BoardScene.Surface.ROCK);
            return c.equals(at) ? bridge(tile, 9) : tile;
        });
        assertFalse(BoardBridge.deck(scene, scene.tile(at)).natural());
        assertTrue(BoardTunnel.entrances(scene, scene.tile(at)).isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = BoardRoad.Kind.class, names = { "PAVED", "ALLEY", "GRAVEL", "DIRT" })
    void aDeckRoadOpensTheBridgePortalInItsMaterial(BoardRoad.Kind kind) {
        var at = BoardScenes.CENTER;
        var scene = BridgeScenes.straight(at, 0, 3, kind, BoardRoad.Kind.NONE, kind);
        var end = at.translated(0, 2);
        var wall = BoardScenes.tile(end.translated(0), BoardRoad.Kind.NONE, 0, 3, BoardScene.Surface.ROCK);
        scene = BoardScenes.replace(scene, wall);
        var entrances = BoardTunnel.entrances(scene, scene.tile(end));
        assertEquals(1, entrances.size());
        assertEquals(kind, entrances.getFirst().kind());
        assertEquals(BoardTunnel.BRIDGE_ASSET, entrances.getFirst().asset());
        assertTrue(BoardTunnel.entrances(scene, scene.tile(at.translated(0))).isEmpty(),
              "Connected bridge decks stay open");

        scene = BridgeScenes.typed(scene, HexAppearance.NATURAL_BRIDGE);
        assertTrue(BoardTunnel.entrances(scene, scene.tile(end)).isEmpty(),
              "A bare rock arch opens no portal, even with a road attached");
    }

    /** {@code t} with a bridge two levels up whose deck carries a gravel road over its exits. */
    private static BoardScene.Tile bridge(BoardScene.Tile t, int exits) {
        return BridgeScenes.withDeckRoad(BoardScenes.newTile(t.coords(), t.elevation(), t.waterDepth(),
              t.frozen(), t.roadExits(), t.surface(), List.of(new BoardScene.Feature("bridge", 0, 0, 0, 1, 1, 2, BoardScene.FeatureKind.PROP, exits)),
              t.text(), t.liquid(), t.tileset(), t.road()), BoardRoad.Kind.GRAVEL, exits);
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3, 4, 5 })
    void facingPortalsMeetUnderOneOrTwoHexesWithoutChangingRoadExits(int direction) {
        var near = BoardScenes.CENTER;
        int reverse = (direction + 3) % 6;
        for (int distance : new int[] { 2, 3 }) {
            var far = near.translated(direction, distance);
            var scene = BoardScenes.scene(c -> {
                int exit = c.equals(near) ? 1 << direction : c.equals(far) ? 1 << reverse : 0;
                return BoardScenes.tile(c, exit == 0 ? BoardRoad.Kind.NONE : BoardRoad.Kind.PAVED, exit,
                      exit == 0 ? 5 : c.equals(near) ? 0 : 1, BoardScene.Surface.ROCK);
            });
            var a = BoardTunnel.entrances(scene, scene.tile(near)).getFirst();
            var b = BoardTunnel.entrances(scene, scene.tile(far)).getFirst();
            assertTrue(a.bore().open() && b.bore().open());
            for (float x : new float[] { -BoardTunnel.HALF_WIDTH, 0, BoardTunnel.HALF_WIDTH }) {
                var left = new Vector3(x * a.bore().endWidth(), a.bore().depth(), a.bore().rise()).mul(a.transform());
                var right = new Vector3(-x * b.bore().endWidth(), b.bore().depth(), b.bore().rise()).mul(b.transform());
                assertTrue(left.epsilonEquals(right, .002f), "A seam would show daylight between the halves");
            }
            assertEquals(0, scene.tile(near.translated(direction)).roadExits());
            assertEquals(1 << direction, scene.tile(near).roadExits());
        }
    }

    @Test
    void anUnrelatedExitOrThreeInterveningHexesLeaveTheBackWallInPlace() {
        var near = BoardScenes.CENTER;
        for (int distance : new int[] { 2, 4 }) {
            var far = near.translated(0, distance);
            var scene = BoardScenes.scene(c -> {
                int exit = c.equals(near) ? 1 : c.equals(far) ? distance == 2 ? 4 : 8 : 0;
                return BoardScenes.tile(c, exit == 0 ? BoardRoad.Kind.NONE : BoardRoad.Kind.PAVED, exit,
                      exit == 0 ? 5 : 0, BoardScene.Surface.ROCK);
            });
            var entrance = BoardTunnel.entrances(scene, scene.tile(near)).getFirst();
            assertFalse(entrance.bore().open());
            assertEquals(0, entrance.bore().light(BoardTunnel.DEPTH));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { BoardTunnel.ASSET, BoardTunnel.BRIDGE_ASSET })
    void onlyPairedMeshesHaveAClearSightlinePastTheOriginalBackWall(String asset) {
        File root = new File(Configuration.dataDir(), "models/board");
        for (var bore : List.of(BoardTunnel.Bore.CLOSED, new BoardTunnel.Bore(75, 0, 1, false))) {
            var model = bore.model(root, asset);
            var sight = new Ray(new Vector3(2, -1, 5), Vector3.Y);
            boolean blocked = false;
            Vector3[] vertex = { new Vector3(), new Vector3(), new Vector3() };
            for (var mesh : model.meshes) {
                for (var part : mesh.parts) {
                    for (int i = 0; i < part.indices.length; i += 3) {
                        for (int k = 0; k < 3; k++) {
                            int base = Short.toUnsignedInt(part.indices[i + k]) * RigidGlb.STRIDE;
                            vertex[k].set(mesh.vertices[base], mesh.vertices[base + 1], mesh.vertices[base + 2]);
                        }
                        blocked |= Intersector.intersectRayTriangle(sight, vertex[0], vertex[1], vertex[2], null);
                    }
                }
            }
            assertEquals(!bore.open(), blocked);
        }
    }

    @Test
    void minesBouldersLeaveBothTunnelMouthsAndTheirApproachesClear() throws Exception {
        var scene = BoardScenes.minesScene();
        var tunnels = scene.tiles().stream().flatMap(t -> BoardTunnel.entrances(scene, t).stream()).toList();
        assertEquals(2, tunnels.size());
        int retained = 0;
        for (var tunnel : tunnels) {
            for (var tile : scene.tiles()) {
                if (tile.coords().distance(tunnel.road()) > 1) { continue; }
                for (var face : new BoardSurface(scene, tile).groundFaces()) {
                    if (face.finish() != BoardSurface.Finish.OUTCROP) { continue; }
                    var center = new Vector3(face.a()).add(face.b()).add(face.c()).scl(1f / 3);
                    assertFalse(tunnel.obstructs(center, 0, 0), "Decorative rock blocks the portal at " + tunnel.road());
                    retained++;
                }
            }
        }
        assertTrue(retained > 0, "The surrounding cliff formations remain");
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2, 3, 4, 5 })
    void tallRoadEndsHaveAnOpenArchAndRetainTheSurroundingCliff(int direction) {
        var at = BoardScenes.CENTER;
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c,
              c.equals(at) ? BoardRoad.Kind.PAVED : BoardRoad.Kind.NONE, c.equals(at) ? 1 << direction : 0,
              c.equals(at.translated(direction)) ? 4 : 0, BoardScene.Surface.GRASS));
        var entrances = BoardTunnel.entrances(scene, scene.tile(at));
        assertEquals(1, entrances.size());
        var tunnel = entrances.getFirst();
        Vector3 floorLeft = new Vector3(-BoardTunnel.ASSET_ROAD_HALF, 4, 0).mul(tunnel.transform());
        Vector3 floorRight = new Vector3(BoardTunnel.ASSET_ROAD_HALF, 4, 0).mul(tunnel.transform());
        assertEquals(2 * BoardRoad.Kind.PAVED.halfWidth * BoardGeometry.hexScale(), floorLeft.dst(floorRight), .001f,
              "The portal floor carries the entire doubled carriageway");
        var upper = new BoardSurface(scene, scene.tile(at.translated(direction)));
        var walls = upper.walls(scene, BoardGeometry.floor(scene));
        float scale = BoardGeometry.hexScale();
        Vector3 rayStart = new Vector3(tunnel.origin()).mulAdd(tunnel.along(), -5 * scale).add(0, 0, 5 * scale);
        assertFalse(hit(walls, new Ray(rayStart, tunnel.along()), 24 * scale), "The entrance is an actual hole in the wall");
        Vector3 lateral = new Vector3(tunnel.along().y, -tunnel.along().x, 0);
        for (int side : new int[] { -1, 1 }) {
            assertFalse(hit(walls, new Ray(new Vector3(rayStart).mulAdd(lateral, side * 14 * scale), tunnel.along()), 24 * scale),
                  "Both widened lanes enter the actual cliff opening");
        }
        rayStart.z += 20 * scale;
        assertTrue(hit(walls, new Ray(rayStart, tunnel.along()), 30 * scale), "The cliff above the opening remains");
        assertEquals(1 << direction, scene.tile(at).roadExits(), "Portals never invent another road exit");
        Vector3 forward = new Vector3(0, 1, 0).rot(tunnel.transform()).nor();
        assertTrue(forward.epsilonEquals(tunnel.along(), .0001f));
    }

    @Test
    void parkDistrictCliffStaysClosedAboveTheTunnel() throws Exception {
        var scene = BoardScenes.installedScene("Map Pack City/City Districts/16x17 Park District.board");
        var tunnel = BoardTunnel.entrances(scene, scene.tile(new Coords(12, 10))).getFirst();
        var upper = scene.tile(tunnel.road().translated(tunnel.direction()));
        var transform = tunnel.transform();
        float scale = BoardGeometry.hexScale(), top = upper.elevation() * BoardGeometry.level();
        for (var detail : List.of(TerrainLod.FULL, TerrainLod.DISTANT)) {
            var walls = new BoardSurface(scene, upper, detail).walls(scene, BoardGeometry.floor(scene));
            // The left shoulder folded across the adjacent wall, exposing three layers of rock.
            Vector3 left = new Vector3(-18.25f, -5, 0).mul(transform);
            left.z = top - 20 * scale;
            Ray ray = new Ray(left, tunnel.along());
            Vector3 point = new Vector3();
            assertEquals(1, walls.stream().filter(face ->
                  Intersector.intersectRayTriangle(ray, face.a(), face.b(), face.c(), point)
                        && point.dst(left) < 32 * scale).count(), detail + " folded cliff at the left wing");
            // The right lip projects out over the road. Rays here used to pass right through it.
            for (float x = 9.25f; x < BoardTunnel.HALF_WIDTH; x += .5f) {
                Vector3 start = new Vector3(x, -5, 0).mul(transform);
                for (float below : new float[] { 2, 8, 24 }) {
                    start.z = top - below * scale;
                    assertTrue(hit(walls, new Ray(start, tunnel.along()), 32 * scale),
                          detail + " missing cliff above the arch at " + start);
                }
            }
        }
    }

    private static boolean hit(List<BoardSurface.Face> faces, Ray ray, float reach) {
        Vector3 point = new Vector3();
        for (var face : faces) {
            if (Intersector.intersectRayTriangle(ray, face.a(), face.b(), face.c(), point)
                  && point.dst(ray.origin) < reach) { return true; }
        }
        return false;
    }

    @ParameterizedTest
    @ValueSource(ints = { -4, -2, -1, 0, 1, 2 })
    void slopesAndDownwardExitsDoNotBecomeTunnels(int rise) {
        var at = BoardScenes.CENTER;
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c,
              c.equals(at) ? BoardRoad.Kind.PAVED : BoardRoad.Kind.NONE, c.equals(at) ? 1 : 0,
              c.equals(at.translated(0)) ? rise : 0, BoardScene.Surface.SAND));
        assertTrue(BoardTunnel.entrances(scene, scene.tile(at)).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = { 3, 4 })
    void connectedRoadsKeepTheirExistingApproach(int rise) {
        var at = BoardScenes.CENTER;
        var scene = BoardScenes.scene(c -> BoardScenes.tile(c, BoardRoad.Kind.PAVED,
              c.equals(at) ? 1 : 8, c.equals(at.translated(0)) ? rise : 0, BoardScene.Surface.ROCK));
        assertTrue(BoardTunnel.entrances(scene, scene.tile(at)).isEmpty());
    }
}
