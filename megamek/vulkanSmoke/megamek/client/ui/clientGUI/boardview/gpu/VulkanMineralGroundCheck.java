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

/** A flat board has no cliffs to install the cap textures as a side effect. */
final class VulkanMineralGroundCheck {
    private static final int WIDTH = 960, HEIGHT = 480, HEX = 120;
    // The fine ground repeats every twelve metres in both material definitions.
    private static final int PERIOD = HEX * 12 / 30;

    static void verify(String device, boolean offsets) throws IOException {
        var board = Board.createEmptyBoard(13, 9);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                board.setHex(x, y, new Hex(0, "", x < 6 ? "volcano" : "mars"));
            }
        }
        var scene = GpuEditorTerrainPreviews.scene(board);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / HEX;
        camera.center(BoardGeometry.center(new Coords(6, 4), 0));
        var light = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, light).build(), false, offsets, null, view -> {
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                      verifyGrain(pixels, 16, WIDTH / 2 - HEX, false);
                      verifyGrain(pixels, WIDTH / 2 + HEX, WIDTH - 16, true);
                  }
                  return false;
              });
        System.out.println("Verified distinct volcanic and Martian ground without a repeating grain");
    }

    private static void verifyGrain(ByteBuffer pixels, int left, int right, boolean mars) {
        long tint = 0, energy = 0, alignment = 0;
        int count = 0;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = left; x < right - PERIOD; x++) {
                int i = 4 * (y * WIDTH + x);
                int a = detail(pixels, i), b = detail(pixels, i + 4 * PERIOD);
                tint += (pixels.get(i) & 255) - (pixels.get(i + 2) & 255);
                energy += a * a + b * b;
                alignment += 2 * a * b;
                count++;
            }
        }
        // Local contrast rejects a flat fill, and removes broad variations in lighting before
        // comparing the same point one material repeat away. Leave room for driver filtering.
        if (energy < 4L * count || alignment > .5 * energy || (tint > 20L * count) != mars) {
            throw new AssertionError((mars ? "Mars" : "Volcano") + " ground contrast " + (double) energy / count
                  + ", repetition " + (double) alignment / energy + ", red bias " + (double) tint / count);
        }
    }

    private static int detail(ByteBuffer pixels, int i) {
        int green = i + 1;
        int neighbours = (pixels.get(green - 8) & 255) + (pixels.get(green + 8) & 255);
        return Math.clamp(2 * (pixels.get(green) & 255) - neighbours, -16, 16);
    }
}
