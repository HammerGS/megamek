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
import megamek.common.units.Terrains;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Check floor, ground and coating detail on a flat board without cliffs to install extra textures. */
final class VulkanMineralGroundCheck {
    private static final int WIDTH = 960, HEIGHT = 480, HEX = 120;

    static void verify(String device, boolean offsets) throws IOException {
        // Check both the former six-metre floor pattern and the full twelve-metre repeats.
        verify(device, offsets, new Hex(0, "", "volcano"), new Hex(0, "", "mars"), 6, 12, 24);
        verify(device, offsets, new Hex(0, "", ""), new Hex(-1, "", "dirt"), 6, 12, 24);
        var ash = new Hex(0, "", "");
        ash.setAppearance(Map.of("scorch", new HexAppearance(HexAppearance.Scorch.ASH.variant(), null, null, null)));
        verify(device, offsets, ash, new Hex(0, "mud:1", ""), 64);
        System.out.println("Verified volcanic and Martian ground, grassland, sunken dirt, ash and mud"
              + " without repeating grain");
    }

    private static void verify(String device, boolean offsets, Hex left, Hex right, int... metres) throws IOException {
        var board = Board.createEmptyBoard(13, 9);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                board.setHex(x, y, (x < 6 ? left : right).duplicate());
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
                      for (int distance : metres) {
                          int step = HEX * distance / 30;
                          verifyGrain(pixels, 16, WIDTH / 2 - HEX, left, step);
                          verifyGrain(pixels, WIDTH / 2 + HEX, WIDTH - 16, right, step);
                      }
                  }
                  return false;
              });
    }

    private static void verifyGrain(ByteBuffer pixels, int left, int right, Hex hex, int step) {
        String theme = hex.getTheme();
        if (hex.containsTerrain(Terrains.MUD)) { theme = "mud"; }
        if (HexAppearance.scorch(hex.getAppearance()) > 0) { theme = "scorch"; }
        verifyGrain(pixels, left, right, theme, step, 0);
        verifyGrain(pixels, left, right, theme, 0, step);
    }

    private static void verifyGrain(ByteBuffer pixels, int left, int right, String theme, int dx, int dy) {
        long tint = 0, energy = 0, alignment = 0;
        int count = 0;
        int stride = 4 * (dy == 0 ? 1 : WIDTH);
        for (int y = 2; y < HEIGHT - 2 - dy; y++) {
            for (int x = left; x < right - dx; x++) {
                int i = 4 * (y * WIDTH + x);
                int a = detail(pixels, i, stride), b = detail(pixels, i + 4 * (dy * WIDTH + dx), stride);
                tint += (pixels.get(i) & 255) - (pixels.get(i + 2) & 255);
                energy += a * a + b * b;
                alignment += 2 * a * b;
                count++;
            }
        }
        // Local contrast rejects a flat fill, and removes broad variations in lighting before
        // comparing samples on the same axis. The old two-offset mud crossed 0.14 on both axes
        // while the varied patches stayed below 0.02. Leave room for driver filtering.
        boolean red = tint > 20L * count;
        if (energy < 4L * count || Math.abs(alignment) > .10 * energy
              || ("mars".equals(theme) && !red) || ("volcano".equals(theme) && red)) {
            throw new AssertionError((theme == null ? "grassland" : theme) + " at (" + dx + ", " + dy
                  + ") ground contrast " + (double) energy / count
                  + ", repetition " + (double) alignment / energy + ", red bias " + (double) tint / count);
        }
    }

    private static int detail(ByteBuffer pixels, int i, int stride) {
        int green = i + 1;
        int neighbours = (pixels.get(green - 2 * stride) & 255) + (pixels.get(green + 2 * stride) & 255);
        return Math.clamp(2 * (pixels.get(green) & 255) - neighbours, -16, 16);
    }
}
