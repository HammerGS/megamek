/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Check the sward across zoom thresholds and the snowline where several ground families meet. */
final class VulkanTundraCheck {
    private static final int WIDTH = 768, HEIGHT = 420;
    private static final int MID = 5;

    static void verify(String device, boolean offsets) throws IOException {
        var board = Board.createEmptyBoard(2 * MID, 7);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                board.setHex(x, y, new Hex(0, x < MID ? "tundra:1" : "", ""));
            }
        }
        var scene = GpuEditorTerrainPreviews.scene(board);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        var center = BoardGeometry.center(new Coords(MID - 1, 3), 0).lerp(BoardGeometry.center(new Coords(MID, 3), 0), .5f);
        var light = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var revision = new VulkanScene.Load(scene, camera, light).build();
            if (revision.planting().needsSoil() || !revision.planting().has(GroundCoverPlan.Kind.TUSSOCK)) {
                throw new AssertionError("Expected a dry tundra and meadow board");
            }
            return revision;
        }, false, offsets, null, view -> {
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                for (int width : new int[] { 150, 80, 38 }) {
                    camera.camera.zoom = BoardGeometry.width() / width;
                    camera.center(center);
                    view.board().setGrass(width < GroundCoverPlan.TUFT_START_PIXELS, 1);
                    var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                    verifySward(scene, pixels, width);
                }
                // A fresh ground map and the same map reused next frame must grow the same blades.
                camera.camera.zoom = BoardGeometry.width() / 420;
                camera.center(center);
                view.board().setGrass(true, 1);
                int maps = view.board().coverRedraws();
                int bytes = WIDTH * HEIGHT * Integer.BYTES;
                var first = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                var surface = ByteBuffer.allocate(2 * bytes).put(0, first, bytes, 2 * bytes);
                if (view.board().coverRedraws() != maps + 1) { throw new AssertionError("Expected fresh cover"); }
                var next = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                if (view.board().coverRedraws() != maps + 1 || !surface.equals(next.slice(bytes, 2 * bytes))) {
                    throw new AssertionError("Tundra or meadow depth and IDs changed after building the cover map");
                }
            }
            return false;
        });
        System.out.println("Verified tundra stands and adjacent meadow across grass zoom thresholds");
        verifySnowline(device, offsets);
    }

    private static void verifySnowline(String device, boolean offsets) throws IOException {
        // The Tundra BattleMat places snow above equal parts grass and lunar rock.
        // Blend another family into the right half of the crest to exercise all four slots.
        var board = Board.createEmptyBoard(14, 8);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                var hex = y < 4 ? new Hex(3, "", "snow") : new Hex(2, "", "grass");
                if (y >= 4) {
                    hex.setAppearance(Map.of("ground", new HexAppearance("ground/blend/lunar", null, null, .5)));
                } else if (x >= 7) {
                    hex.setAppearance(Map.of("ground", new HexAppearance("ground/blend/desert", null, null, 1.0 / 6)));
                }
                board.setHex(x, y, hex);
            }
        }
        var scene = GpuEditorTerrainPreviews.scene(board);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / WIDTH;
        var light = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, light).build(), false, offsets, null, view -> {
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      view.board().setGrass(false, 1);
                      for (int x : new int[] { 5, 9 }) {
                          var top = BoardGeometry.center(new Coords(x, 3), 3);
                          camera.center(top.lerp(BoardGeometry.center(new Coords(x, 4), 2), .5f));
                          var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                          checkSnowline(pixels, x);
                      }
                  }
                  return false;
              });
    }

    private static void checkSnowline(ByteBuffer pixels, int column) {
        // Scan downhill. Rocks and individual tufts can produce a large one-pixel drop.
        // Dropping the third family at one third coverage produces a line across most of the bank.
        int snowy = 0, abrupt = 0;
        for (int x = WIDTH / 8; x < 7 * WIDTH / 8; x++) {
            if (brightness(pixels, x, HEIGHT / 6) - brightness(pixels, x, 9 * HEIGHT / 10) > 3 * 45) {
                snowy++;
            }
            int previous = brightness(pixels, x, HEIGHT / 2);
            for (int y = HEIGHT / 2 + 1; y < 5 * HEIGHT / 6; y++) {
                int current = brightness(pixels, x, y);
                if (previous - current > 3 * 55) {
                    abrupt++;
                    break;
                }
                previous = current;
            }
        }
        if (snowy < WIDTH / 3 || abrupt > WIDTH / 6) {
            throw new AssertionError("Snowline at column " + column + " has " + snowy + " snowy and "
                  + abrupt + " abrupt profiles");
        }
        System.out.println("Verified snowline at column " + column + " (" + abrupt + " abrupt of "
              + (3 * WIDTH / 4) + " profiles)");
    }

    private static int brightness(ByteBuffer pixels, int x, int y) {
        int i = 4 * (y * WIDTH + x);
        return (pixels.get(i) & 255) + (pixels.get(i + 1) & 255) + (pixels.get(i + 2) & 255);
    }

    private static void verifySward(BoardScene scene, ByteBuffer pixels, int width) {
        int heath = 0, straw = 0, rust = 0, turf = 0, green = 0;
        int firstEdge = VulkanScene.id(scene, new Coords(MID - 1, 0));
        int afterEdge = VulkanScene.id(scene, new Coords(MID + 1, 0));
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            int id = pixels.getInt(4 * (WIDTH * HEIGHT + i));
            if (id == 0) { continue; }
            int r = pixels.get(4 * i) & 255;
            int g = pixels.get(4 * i + 1) & 255;
            int b = pixels.get(4 * i + 2) & 255;
            // Ignore both columns along the biome boundary. Their colours blend over several metres.
            if (id < firstEdge) {
                heath++;
                if (r > g + 10 && g > b + 24) { straw++; }
                if (r > g + 35 && g > b + 10) { rust++; }
            } else if (id >= afterEdge) {
                turf++;
                if (g > r && g > b + 12) { green++; }
            }
        }
        if (heath < 10000 || turf < 10000 || straw < heath / 2 || rust < heath / 100 || green < turf / 2) {
            throw new AssertionError("Tundra at " + width + " px, straw " + straw + ", rust " + rust + " of " + heath
                  + ", green meadow " + green + " of " + turf);
        }
    }
}
