/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanTarget;

/** The board owns this worker across edits. Each job owns its own commands, camera and render targets. */
final class VulkanBoardPrint implements AutoCloseable {
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("vulkan-board-print").factory());
    private Future<?> task;
    private GpuBoardPrint active;
    private VulkanScene.Load loading;

    GpuBoardPrint current() {
        if (task != null && task.isDone()) {
            task = null;
            active = null;
            loading = null;
        }
        if (active != null && active.cancelled()) { loading.cancel(); }
        return active;
    }

    void start(VulkanBoardSession board, GpuBoardPrint.Request request, BoardAtmosphere.Settings sky,
          GpuAtmosphere.Options options, BoardSwitches switches, boolean classic, boolean editor) {
        var print = new GpuBoardPrint(request, sky);
        var camera = print.camera();
        camera.resize(GpuBoardPrint.TILE_SIZE, GpuBoardPrint.TILE_SIZE);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.height() / GpuBoardPrint.PIXELS_PER_HEX;
        // Printing clears the weather for lighting, but the ground keeps the view's pressure and gravity.
        var terrain = new GpuGroundDamage.Dressing().apply(request.scene(), null);
        var landscape = BoardScene.Landscape.of(terrain, sky, null);
        var load = new VulkanScene.Load(landscape, camera, print.lighting(), null, false, switches, classic);
        // Retain the installed assets on the render thread before a later revision can retire them.
        var assets = new VulkanBoardSession.Assets(board.assets());
        load.palette = assets.palette;
        active = print;
        loading = load;
        try {
            task = worker.submit(() -> {
                try (assets) {
                    VulkanBoardSession.run(assets, null, VulkanTarget.Mode.DISPLAY, camera,
                          empty -> print.cancelled() ? null : load.build(editor ? new VulkanScene.EditCache() : null, true),
                          false, false, null, view -> {
                              if (!print.cancelled()) {
                                  view.board().tuneWeather(options);
                                  draw(print, view);
                              }
                              return false;
                          });
                } catch (IOException | RuntimeException | LinkageError failure) {
                    print.fail(failure instanceof Exception error ? error : new IllegalStateException(failure));
                } finally {
                    print.dispose();
                }
            });
        } catch (RuntimeException | Error failure) {
            assets.close();
            throw failure;
        }
    }

    @Override
    public void close() {
        if (active != null) {
            active.cancel();
            loading.cancel();
        }
        // Cancellation alone does not retire an in-flight tile. Drain before the owner saves the pipeline cache.
        worker.close();
    }

    private static void draw(GpuBoardPrint print, VulkanBoardSession view) {
        var target = view.target();
        var commands = view.commands();
        boolean space = BoardBackdrop.hasSpaceTiles(view.board().scene());
        try (var pixels = new VulkanBuffer(view.gpu(), target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            GpuBoardPrint.Tiles tiles = () -> {
                var board = view.board();
                board.printTile(print.tile());
                view.ui().update(board, board.scene(), true, true, "", 1, RulerModel.Snapshot.NONE);
                var cmd = commands.begin();
                view.accept(cmd, target);
                target.copyTo(cmd, pixels.handle(), 0);
                VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                commands.submit();
                commands.await();
                var data = pixels.mapped();
                // Space has no depth, but its star field is part of the map.
                if (space) { return data; }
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
