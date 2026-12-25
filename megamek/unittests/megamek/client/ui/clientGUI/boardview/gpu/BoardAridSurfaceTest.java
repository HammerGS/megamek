/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

class BoardAridSurfaceTest {
    @ParameterizedTest
    @CsvSource({ "1,false", "2,false", "1,true", "2,true", "3,false" })
    void sandFollowsSlopesButCliffsExposeTheUnderlyingRock(int drop, boolean marked) throws Exception {
        var board = Board.createEmptyBoard(5, 5);
        var high = new Coords(2, 2);
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                var at = new Coords(x, y);
                String terrain = marked && high.equals(at) ? "sand:1;cliff_top:1:63" : "sand:1";
                board.setHex(at, new Hex(high.equals(at) ? drop : 0, terrain, "rock", at));
            }
        }
        var scene = BoardScenes.capture(board);
        var samples = bankSand(scene, high).values();
        assertFalse(samples.isEmpty(), "The middle of the bank must be sampled");
        float sand = marked || drop >= 3 ? 0 : scene.tile(high).groundCover().sand();
        for (var share : samples) { assertEquals(sand, share, .001f); }
    }

    @Test
    void sandThinsAcrossTheJoinBetweenTwoSlopes() throws Exception {
        var board = Board.createEmptyBoard(5, 5);
        var dune = new Coords(2, 2);
        var rock = dune.translated(2);
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                var at = new Coords(x, y);
                int rise = at.equals(dune) || at.equals(rock) ? 1 : 0;
                board.setHex(at, new Hex(rise, at.equals(dune) ? "sand:1" : "", "rock", at));
            }
        }
        var scene = BoardScenes.capture(board);
        var left = bankSand(scene, dune);
        var right = bankSand(scene, rock);
        left.keySet().retainAll(right.keySet());
        assertFalse(left.isEmpty(), "The slopes must share an edge");
        left.forEach((v, sand) -> {
            assertTrue(sand > 0 && sand < 1, "Sand and rock mix at the boundary");
            assertEquals(sand, right.get(v), .001f, "Both faces must give the same mix at " + v);
        });
    }

    private static Map<Vector3, Float> bankSand(BoardScene scene, Coords coords) {
        var tile = scene.tile(coords);
        var surface = new BoardSurface(scene, tile, TerrainLod.FULL);
        var plan = TerrainSculpt.prepare(scene, tile, surface, BoardGeometry.floor(scene), TerrainLod.FULL,
              new HashMap<>());
        float height = BoardGeometry.groundZ(tile);
        var sand = new HashMap<Vector3, Float>();
        for (var t : BoardScenes.blendedTriangles(plan)) {
            for (var p : List.of(t.a(), t.b(), t.c())) {
                var v = p.vertex().position;
                if (v.z > .35f * height && v.z < .65f * height) { sand.put(v, p.cover().sand()); }
            }
        }
        return sand;
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 2 })
    void looseSandFollowsTheCutAtAWaterStep(int drop) throws Exception {
        var board = Board.createEmptyBoard(5, 5);
        var high = new Coords(2, 2);
        var low = high.translated(4);
        var shelf = high.translated(1);
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                var at = new Coords(x, y);
                int elevation = at.equals(low) ? 0 : at.equals(shelf) ? drop - 1 : drop;
                board.setHex(at, new Hex(elevation, at.equals(high) || at.equals(low) ? "water:1" : "sand:1",
                      "tropical", at));
            }
        }
        var scene = BoardScenes.capture(board);
        var pool = scene.tile(high);
        var dune = scene.tile(high.translated(3));
        var edge = BoardGeometry.center(high, drop).add(-BoardGeometry.width() / 6, -BoardGeometry.height() / 2,
              -BoardRelief.metres(1.8f));
        float step = BoardRelief.metres(.01f);
        var land = BoardSurfaceBlend.sample(scene, dune, edge.x, edge.y - step, edge.z);
        var bank = BoardSurfaceBlend.sample(scene, pool, edge.x, edge.y + step, edge.z);
        assertTrue(land.tropical() > .99f, "The slope cuts through the veneer into its substrate");
        assertEquals(land.sand(), bank.sand(), .001f, "The upstream water level cannot lift sand onto the cut");

        // A different side of the upper pool overlooks a lower sandy shelf.
        var surface = new BoardSurface(scene, pool, TerrainLod.FULL);
        var plan = TerrainSculpt.prepare(scene, pool, surface, BoardGeometry.floor(scene), TerrainLod.FULL,
              new HashMap<>());
        var lip = plan.walls().stream().filter(f -> f.finish() == BoardSurface.Finish.CAP && f.landEdge() >= 0
              && BoardGeometry.edgeDirection(f.landEdge()) == high.direction(shelf))
              .flatMap(f -> List.of(f.a(), f.b(), f.c()).stream())
              .filter(p -> p.z >= BoardGeometry.waterZ(pool)).toList();
        assertFalse(lip.isEmpty());
        assertTrue(BoardScenes.blendedTriangles(plan).stream().flatMap(t -> List.of(t.a(), t.b(), t.c()).stream())
              .anyMatch(p -> lip.contains(p.vertex().position) && p.vertex().color.b == .5f && p.cover().sand() > .9f),
              "The wall carries the same loose sand as its rim");
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 0 })
    void shallowBankMeetsTheExposedLayerOfTheDune(int waterLevel) throws Exception {
        var board = Board.createEmptyBoard(3, 3);
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                var at = new Coords(x, y);
                board.setHex(at, y == 0 ? new Hex(0, "sand:1", "grass", at)
                      : new Hex(waterLevel, "water:0", "grass", at));
            }
        }
        var scene = BoardScenes.capture(board);
        var dune = scene.tile(new Coords(1, 0));
        var water = scene.tile(new Coords(1, 1));
        var center = BoardGeometry.center(water.coords(), waterLevel);
        var toe = center.cpy().add(0, .4f * BoardGeometry.height(), 0);
        var land = BoardSurfaceBlend.sampleCliff(scene, dune, toe.x, toe.y, toe.z);
        var bank = BoardSurfaceBlend.sample(scene, water, toe.x, toe.y, toe.z);
        assertEquals(land.sand(), bank.sand(), .001f, "No material step where the two meshes meet");
        var bed = BoardSurfaceBlend.sample(scene, water, center.x, center.y, BoardGeometry.groundZ(water));
        assertEquals(waterLevel == 0, bed.sand() > .9f, "Only level sand continues over the shallow bed");
    }

    @ParameterizedTest
    @CsvSource({ "desert,sand:1;rough:1,DESERT", "desert,'',DESERT", "mars,sand:1,MARS", "grass,sand:1;swamp:1,GRASS",
          "mars,sand:1;building:1;bldg_cf:50;bldg_elev:1,MARS", "volcano,sand:1;rough:1,VOLCANO",
          "volcano,'',VOLCANO", "lunar,sand:1,LUNAR" })
    void authoredSandCombinesWithTheThemeAndOtherTerrainThroughNativeCapture(
          String theme, String terrains, BoardScene.Surface geology) throws Exception {
        var board = Board.createEmptyBoard(1, 1);
        var at = new Coords(0, 0);
        var hex = new Hex(2, terrains, theme, at);
        board.setHex(at, hex);
        var scene = BoardScenes.capture(board);
        var tile = scene.tile(at);
        boolean sand = hex.containsTerrain(Terrains.SAND);
        assertEquals(geology, tile.surface());
        assertTrue(sand ? tile.groundCover().sand() > .9f : tile.groundCover().sand() == 0);
        assertTrue(tile.groundCover().weight(geology) > 0, "The sand palette must retain its local substrate");
        var top = BoardGeometry.center(at, 2);
        assertEquals(tile.groundCover().sand(), BoardSurfaceBlend.sample(scene, tile, top.x, top.y, top.z).sand());
        if (sand) { assertTrue(BoardSurfaceBlend.boundary(scene, tile), "The renderer must install the sand cover"); }
        // Board-edge cliffs take the fallback path too: loose deposits must not replace their supporting rock.
        var outside = top.cpy().add(BoardGeometry.width(), 0, -BoardRelief.metres(3));
        assertEquals(1, BoardSurfaceBlend.sampleCliff(scene, tile, outside.x, outside.y, outside.z).weight(geology));
        if (hex.containsTerrain(Terrains.ROUGH)) {
            assertTrue(tile.features().stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.BOULDER));
        }
        assertEquals(hex.containsTerrain(Terrains.SWAMP) ? BoardScene.Biome.MARSH : BoardScene.Biome.NONE, tile.biome());
        assertEquals(theme, hex.getTheme());
        assertEquals(sand, hex.containsTerrain(Terrains.SAND), "Capture never rewrites gameplay terrain");
    }

    @ParameterizedTest
    @CsvSource({ "desert,road:1:9,DESERT,false,roads/gravel", "desert,road:1:9;sand:1,DESERT,true,roads/gravel",
          "grass,road:1:9;sand:1,GRASS,true,roads/gravel", "snow,road:1:9,SNOW,false,snow-ground" })
    void pavedShoulderKeepsTheSandCoverDistinctFromTheUnderlyingTerrain(String theme, String terrain,
          BoardScene.Surface geology, boolean sand, String shoulder) throws Exception {
        var board = Board.createEmptyBoard(1, 3);
        for (int y = 0; y < 3; y++) {
            var at = new Coords(0, y);
            board.setHex(at, new Hex(0, terrain, theme, at));
        }
        var scene = BoardScenes.capture(board);
        var tile = scene.tile(new Coords(0, 1));
        assertEquals(geology, tile.surface());
        assertEquals(sand, tile.groundCover().sand() > .9f);
        var patches = GpuRoads.patches(tile, BoardRoad.of(scene, tile));
        assertTrue(patches.stream().anyMatch(patch -> patch.texture().equals(shoulder)));
    }

    @ParameterizedTest
    @ValueSource(strings = { "grass", "desert", "mars", "rock", "lunar", "dirt", "volcano" })
    void applyingSharedSandChangesTheMaterialWithoutAddingFlatTerrainTriangles(String theme) throws Exception {
        var board = Board.createEmptyBoard(3, 3);
        var center = new Coords(1, 1);
        for (int x = 0; x < 3; x++) for (int y = 0; y < 3; y++) {
            board.setHex(new Coords(x, y), new Hex(0, "", theme));
        }
        var before = BoardScenes.capture(board);
        for (int x = 0; x < 3; x++) for (int y = 0; y < 3; y++) {
            board.setHex(new Coords(x, y), new Hex(0, "sand:1", theme));
        }
        var after = BoardScenes.capture(board);
        var tile = after.tile(center);
        assertEquals(before.tile(center).surface(), tile.surface(), "The theme's geology is unchanged");
        assertFalse(before.tile(center).sameGeometry(tile), "Editing SAND must invalidate cached material data");
        for (var lod : TerrainLod.values()) {
            var surface = new BoardSurface(after, tile, lod);
            var tops = surface.faces.stream().filter(f -> f.finish() == BoardSurface.Finish.TOP).toList();
            var ground = TerrainBlend.prepare(after, tile, tops, p ->
                  new TerrainVertex(p, Vector3.Z, 99, 99, new Color(1, 0, 0, .3f)), TerrainBlend.spacing(lod));
            assertEquals(6, ground.values().stream().mapToInt(List::size).sum(), theme + " at " + lod);
            assertEquals(1, ground.size(), "One shared material group for homogeneous SAND");
            assertTrue(ground.values().stream().flatMap(List::stream)
                  .flatMap(t -> List.of(t.a(), t.b(), t.c()).stream())
                  .allMatch(p -> p.cover().sand() > .9f && p.cover().weight(tile.surface()) > 0));
        }
    }

}
