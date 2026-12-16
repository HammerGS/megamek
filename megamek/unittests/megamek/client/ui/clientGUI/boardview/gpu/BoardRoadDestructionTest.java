/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardFile;
import megamek.common.board.Coords;
import megamek.common.board.RailRoute;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;

class BoardRoadDestructionTest {
    @Test void losingAHillLeavesTheSurvivingHalfRampOnItsOwnGround() throws Exception {
        var at = new Coords(2, 2);
        var settings = TerrainSettings.capture();
        for (int d = 0; d < 6; d++) {
            var board = Board.createEmptyBoard(5, 5);
            var lost = at.translated(d);
            var back = at.translated((d + 3) % 6);
            var state = new GpuBoardState();
            board.setHex(at, new Hex(0, "road:1", ""));
            board.setHex(lost, new Hex(d % 2 == 0 ? 1 : -1, "road:1", ""));
            board.setHex(back, new Hex(0, "road:1", ""));
            var before = state.update(BoardScenes.scene(board), settings);
            var ramp = BoardRoadGrade.of(before, before.tile(at), true);
            assertEquals(1 << d, BoardRoadGrade.ramps(before, before.tile(at)));
            var crater = board.getHex(lost);
            crater.destroyRoad(board::getHex);
            for (int level : List.of(-2, -4)) {
                crater.setLevel(level);
                board.setHex(lost, crater);
                var after = state.update(BoardScenes.scene(board), settings);
                assertEquals(1 << d, after.tile(at).roadCuts());
                assertFalse(BoardRoad.rendered(after.tile(lost)));
                assertFalse(BoardSurface.hasRoadApproach(after.tile(at), after.tile(lost), d));
                assertEquals(1 << d, BoardRoadGrade.ramps(after, after.tile(at)));
                var bed = BoardRoadGrade.of(after, after.tile(at), true);
                float[] border = RailRoute.border(d);
                for (int step = 0; step <= 10; step++) {
                    float t = step * .1f * BoardGeometry.hexScale();
                    float x = BoardGeometry.centerX(at) + t * border[0];
                    float y = BoardGeometry.centerY(at) + t * border[1];
                    assertEquals(ramp.height(x, y), bed.height(x, y), .0001f);
                }
            }
            board.setHex(lost, new Hex(0, "road:1", ""));
            var restored = state.update(BoardScenes.scene(board), settings);
            assertEquals(0, restored.tile(at).roadCuts());
            assertEquals(0, BoardRoadGrade.ramps(restored, restored.tile(at)));
        }
    }

    @Test void cuttingTheFlatEndKeepsTheRampButMovingItsOtherEndRequiresANewFit() throws Exception {
        var board = Board.createEmptyBoard(5, 5);
        var at = new Coords(2, 2);
        var hill = at.translated(0);
        var lost = at.translated(3);
        board.setHex(at, new Hex(0, "road:1:9", ""));
        board.setHex(hill, new Hex(1, "road:1:8", ""));
        board.setHex(lost, new Hex(0, "road:1:1", ""));
        var original = BoardScenes.scene(board);
        var crater = board.getHex(lost);
        crater.destroyRoad(board::getHex);
        crater.setLevel(-2);
        board.setHex(lost, crater);
        var cut = BoardScenes.scene(board);
        assertEquals(8, cut.tile(at).roadCuts());
        assertEquals(1, BoardRoadGrade.ramps(cut, cut.tile(at)));
        assertTrue(BoardRoadGrade.sameRamps(original, original.tile(at), cut, cut.tile(at)));
        board.setHex(hill, new Hex(2, "road:1:8", ""));
        var raised = BoardScenes.scene(board);
        assertEquals(1, BoardRoadGrade.ramps(raised, raised.tile(at)));
        assertFalse(BoardRoadGrade.sameRamps(cut, cut.tile(at), raised, raised.tile(at)));
    }

    @Test void everyRoadSurfaceEndsAcrossItsFullWidthAtTheDestroyedBorder() throws Exception {
        var at = new Coords(2, 2);
        for (int kind : List.of(1, 2, 3, 4)) {
            for (int direction = 0; direction < 6; direction++) {
                Board board = Board.createEmptyBoard(5, 5);
                var lost = at.translated(direction);
                board.setHex(at, new Hex(0, "road:" + kind, ""));
                board.setHex(at.translated((direction + 3) % 6), new Hex(0, "road:" + kind, ""));
                board.setHex(lost, new Hex(0, "road:" + kind, ""));
                Hex destroyed = board.getHex(lost);
                destroyed.destroyRoad(board::getHex);
                for (int level : List.of(0, -1, -2, -3)) {
                    destroyed.setLevel(level);
                    board.setHex(lost, destroyed);
                    var scene = BoardScenes.scene(board);
                    var tile = scene.tile(at);
                    assertEquals(1 << direction, tile.roadCuts());
                    var pit = scene.tile(lost);
                    assertFalse(BoardSurface.hasRoadApproach(tile, pit, direction));
                    assertFalse(BoardSurface.hasRoadApproach(pit, tile, (direction + 3) % 6));
                    assertEquals(0, BoardRoadGrade.edgeLevel(tile, pit, direction));
                    assertEquals(0, BoardRoadGrade.ramps(scene, tile) & (1 << direction));
                    var road = GpuRoads.painted(scene, tile, BoardRoad.of(scene, tile));
                    var shape = road.footprint(0);
                    assertTrue(shape.equals(GpuRoads.painted(scene, tile, BoardRoad.of(scene, tile), true).footprint(0)),
                          "Classic and Enhanced share the same destroyed road edge");
                    float[] border = RailRoute.border(direction);
                    float length = (float) Math.hypot(border[0], border[1]);
                    float nx = border[0] / length, ny = border[1] / length;
                    for (float across : new float[] { -.8f * tile.road().halfWidth, 0, .8f * tile.road().halfWidth }) {
                        assertTrue(shape.contains(nx * (length - .05f) - ny * across, ny * (length - .05f) + nx * across));
                        assertFalse(shape.contains(nx * (length + .05f) - ny * across, ny * (length + .05f) + nx * across));
                    }
                    assertEquals(tile.roadCuts(), tile.withText(List.of()).withoutGroundCover(false).roadCuts());
                    var patches = GpuRoads.patches(scene, tile, road, BoardRoad.of(scene, tile));
                    var scorch = patches.stream().filter(p -> p.texture().equals("ground-scorch")).findFirst().orElseThrow();
                    assertTrue(GpuRoads.coverage(road, scorch, nx * (length - 3), ny * (length - 3)) > .5f);
                    assertEquals(0, GpuRoads.coverage(road, scorch, nx * (length + 1), ny * (length + 1)));
                    assertEquals(0, GpuRoads.coverage(road, scorch, 0, 0));
                }
                // A new road at the same location is an editor repair, not another damaged end.
                board.setHex(lost, new Hex(0, "road:" + kind, ""));
                assertEquals(0, BoardScenes.scene(board).tile(at).roadCuts());
            }
        }
    }

    @Test void ordinaryDeadEndsAndUnconnectedExplicitRoadsKeepTheirOriginalEnds() throws Exception {
        Board board = Board.createEmptyBoard(5, 5);
        var at = new Coords(2, 2);
        board.setHex(at, new Hex(0, "road:1:8", ""));
        board.setHex(at.translated(3), new Hex(0, "road:1:1", ""));
        var scene = BoardScenes.scene(board);
        var original = BoardRoad.of(scene, scene.tile(at));
        assertSame(original, GpuRoads.painted(scene, scene.tile(at), original));
        assertTrue(GpuRoads.patches(scene, scene.tile(at), original, original).stream()
              .noneMatch(p -> p.texture().equals("ground-scorch")));
        // The north hex points south, but the original dead end never joined it back.
        var north = at.translated(0);
        board.setHex(north, new Hex(0, "road:1:8", ""));
        board.getHex(north).destroyRoad(board::getHex);
        board.setHex(north, board.getHex(north));
        var after = BoardScenes.scene(board);
        assertEquals(0, after.tile(at).roadCuts());
        assertTrue(original.footprint(0).equals(BoardRoad.of(after, after.tile(at)).footprint(0)));
    }

    @Test void reauthoringTheSurvivingRoadRemovesItsOldDamageBranchIncludingAfterNativeReload() throws Exception {
        for (boolean automatic : List.of(false, true)) {
            Board board = Board.createEmptyBoard(5, 5);
            var at = new Coords(2, 2); var lost = at.translated(0);
            String road = automatic ? "road:1" : "road:1:9";
            board.setHex(at, new Hex(0, road, ""));
            board.setHex(lost, new Hex(0, road, ""));
            board.getHex(lost).destroyRoad(board::getHex);
            board.setHex(lost, board.getHex(lost));
            assertEquals(1, board.getHex(at).roadCuts(board::getHex));
            var bytes = new ByteArrayOutputStream(); BoardFile.write(board, bytes);
            Board loaded = BoardFile.readNative(bytes.toString(StandardCharsets.UTF_8));
            assertEquals(!automatic, loaded.getHex(at).getTerrain(Terrains.ROAD).hasExitsSpecified());
            assertEquals(1, loaded.getHex(at).roadCuts(loaded::getHex), "Automatic roads retain their destroyed approach after reload");
            for (Board edited : List.of(board, loaded)) {
                edited.setHex(at, new Hex(0, "road:1:18", ""));
                var scene = BoardScenes.scene(edited);
                assertEquals(0, scene.tile(at).roadCuts());
                assertEquals(18, scene.tile(at).roadExits(), "The destroyed north neighbour cannot add an explicitly removed branch");
            }
        }
    }
}
