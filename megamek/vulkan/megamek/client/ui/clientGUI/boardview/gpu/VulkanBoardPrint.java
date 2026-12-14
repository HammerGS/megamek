/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanTarget;

/** Offscreen print jobs own their queue, never the window's camera, swapchain or UI. */
final class VulkanBoardPrint {
    static GpuBoardPrint start(GpuBoardPrint.Request request, BoardAtmosphere.Settings sky, BoardSwitches switches,
          boolean classic, String device) {
        var print = new GpuBoardPrint(request, sky);
        var camera = print.camera();
        camera.resize(GpuBoardPrint.TILE_SIZE, GpuBoardPrint.TILE_SIZE);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.height() / GpuBoardPrint.PIXELS_PER_HEX;
        var load = new VulkanScene.Load(request.scene(), camera, print.lighting(), null, false, switches, classic);
        Thread.ofPlatform().daemon().name("vulkan-board-print").start(() -> {
            try {
                VulkanBoardSession.run(device, null, VulkanTarget.Mode.DISPLAY, camera,
                      empty -> print.cancelled() ? null : load.build(), false, false, null, view -> {
                          if (!print.cancelled()) { draw(print, view); }
                          return false;
                      });
            } catch (IOException | RuntimeException | LinkageError failure) {
                print.fail(failure instanceof Exception error ? error : new IllegalStateException(failure));
            } finally {
                print.dispose();
            }
        });
        return print;
    }

    private static void draw(GpuBoardPrint print, VulkanBoardSession view) {
        var target = view.target();
        var commands = view.commands();
        try (var pixels = new VulkanBuffer(view.gpu(), target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            GpuBoardPrint.Tiles tiles = () -> {
                var board = view.board();
                view.ui().update(board, board.scene(), true, true, "", 1, RulerModel.Snapshot.NONE);
                var cmd = commands.begin();
                view.accept(cmd, target);
                target.copyTo(cmd, pixels.handle(), 0);
                VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                commands.submit();
                commands.await();
                var data = pixels.mapped();
                // Reversed depth clears to zero. Leave empty paper transparent for the shared JPEG compositor.
                int plane = target.width() * target.height() * 4;
                for (int offset = 0; offset < plane; offset += 4) {
                    if (data.getInt(plane + offset) == 0) { data.put(offset + 3, (byte) 0); }
                }
                return data;
            };
            while (!print.update(tiles)) {
                // The next tile overlaps JPEG encoding of the preceding strip.
            }
        }
    }
}
