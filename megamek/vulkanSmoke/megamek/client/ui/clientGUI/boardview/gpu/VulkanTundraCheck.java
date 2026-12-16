/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** A dry board with no crops or marshes must still show the sward when the last blades disappear. */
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
