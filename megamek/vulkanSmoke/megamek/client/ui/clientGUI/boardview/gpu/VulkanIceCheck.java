/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.units.Terrains;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Check visible sheets, their support depth, and the decision to coat paved surfaces only once discovered. */
final class VulkanIceCheck {
    private static final int WIDTH = 840, HEIGHT = 420;

    static void verify(String device, boolean offsets) throws IOException {
        var board = Board.createEmptyBoard(11, 7);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                String terrain = switch (x) {
                    case 1, 9 -> "road:1:9;black_ice:1";
                    case 2, 3 -> "water:2";
                    case 4, 5 -> "water:2;ice:1";
                    case 6, 7 -> "ice:1";
                    default -> "";
                };
                var hex = new Hex(0, terrain, "grass");
                if (x == 9) { hex.getTerrain(Terrains.BLACK_ICE).detectBlackIce(); }
                board.setHex(x, y, hex);
            }
        }
        var scene = GpuEditorTerrainPreviews.scene(board);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        var center = BoardGeometry.center(new Coords(5, 3), 0);
        camera.camera.zoom = BoardGeometry.width() / 94;
        camera.center(center);
        var light = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var revision = new VulkanScene.Load(scene, camera, light).build();
            verifyCoats(revision);
            return revision;
        }, false, offsets, null, view -> {
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                for (int width : new int[] { 94, 44 }) {
                    camera.camera.zoom = BoardGeometry.width() / width;
                    camera.center(center);
                    var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                    verifyPixels(scene, pixels, width);
                }
            }
            return false;
        });
        System.out.println("Verified land and lake ice, open leads, road glaze and support depth");
    }

    private static void verifyCoats(VulkanScene.Revision revision) {
        var plan = revision.ice();
        if (plan == null || plan.firstSheet() >= revision.opaqueDraws()) {
            throw new AssertionError("Missing frozen lake");
        }
        var batch = revision.batch();
        int[] ranges = plan.coats();
        int known = 0, hidden = 0;
        for (int pair = 0; pair < ranges.length; pair += 2) {
            for (int draw = ranges[pair]; draw < ranges[pair + 1]; draw++) {
                int slot = batch.commands()[draw * InstancePass.COMMAND_WORDS + 4] * InstancePass.INSTANCE_FLOATS;
                int column = ((int) batch.instances()[slot + 13] - 1) / revision.picking().scene().height();
                if (column == 1) { hidden++; }
                if (column == 9 && batch.instances()[slot + 15] == 2 && draw >= revision.firstRoad()) { known++; }
            }
        }
        if (hidden != 0 || known == 0) { throw new AssertionError("Road glaze must follow black ice discovery"); }
    }

    private static void verifyPixels(BoardScene scene, ByteBuffer pixels, int width) {
        int[] count = new int[scene.width()], bright = new int[scene.width()];
        double[] depth = new double[scene.width()];
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            int id = pixels.getInt(4 * (WIDTH * HEIGHT + i));
            if (id <= 0 || id > scene.width() * scene.height()) { continue; }
            int x = (id - 1) / scene.height();
            count[x]++;
            depth[x] += pixels.getFloat(4 * (2 * WIDTH * HEIGHT + i));
            int red = pixels.get(i * 4) & 255;
            int b = pixels.get(i * 4 + 2) & 255;
            if (b >= 145 && red >= 110 && b + 5 >= red) { bright[x]++; }
        }
        for (int x = 3; x <= 7; x++) {
            if (count[x] < 1000 || (x == 3 ? bright[x] > count[x] / 4 : bright[x] < count[x] / 2)) {
                throw new AssertionError("Open water, lake or land ice at " + width + " px, column " + x
                      + ", bright pixels " + bright[x] + " of " + count[x]);
            }
        }
        // In reversed depth the continuous frozen surface is above the water and level with the adjacent land.
        double lake = depth[5] / count[5], land = depth[6] / count[6], water = depth[3] / count[3];
        if (lake <= water || Math.abs(lake - land) > (lake - water) * .25) {
            throw new AssertionError("Wrong support depth for lake ice at " + width + " px");
        }
    }
}
