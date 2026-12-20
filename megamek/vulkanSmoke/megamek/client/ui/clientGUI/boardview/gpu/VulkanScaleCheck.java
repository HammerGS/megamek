/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.verifyPicks;
import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;

/** Exercise the live resolution path on a fixed camera and clock, including restoration of native depth and IDs. */
record VulkanScaleCheck(VulkanBoardSession view, VulkanBuffer readback) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path, String name)
          throws IOException {
        var board = view.board();
        boolean enabled = board.antiAliasing(), eid = board.eid();
        try {
            board.eid(true);
            var test = new VulkanScaleCheck(view, readback);
            int bytes = view.target().readbackBytes();
            var original = ByteBuffer.allocate(bytes).order(readback.mapped().order());
            var output = ByteBuffer.allocate(bytes).order(original.order());
            original.put(0, test.frame(false), 0, bytes);
            view.resolution(.5f);
            if (!original.equals(test.frame(true)) || camera.camera.sceneScale != 1) {
                throw new AssertionError("Resolution changed native EID color, depth, IDs or detail level");
            }
            view.resolution(1);
            board.eid(false);
            original.put(0, test.frame(false), 0, bytes);
            var picks = verifyPicks(board, board.scene(), camera, original);
            for (int percent : new int[] { 50, 70 }) {
                float fraction = percent / 100f;
                view.resolution(fraction);
                output.put(0, test.frame(false), 0, bytes);
                var scene = view.sceneTarget();
                if (scene == view.target() || scene.width() != GpuAtmosphere.scaled(view.target().width(), fraction)
                      || scene.height() != GpuAtmosphere.scaled(view.target().height(), fraction)) {
                    throw new AssertionError("Incorrect scene size at " + percent + "%");
                }
                float scale = (float) scene.height() / view.target().height();
                if (camera.camera.sceneScale != scale) {
                    throw new AssertionError("Detail level ignored scene resolution at " + percent + "%");
                }
                // CPU rays still intersect native pixel centres. The scaled depth samples use a different grid.
                if (!picks.equals(verifyPicks(board, board.scene(), camera, original))) {
                    throw new AssertionError("Resolution changed the board picks");
                }
                var source = test.source();
                test.compare(source, output);
                if (percent == 70) {
                    save(source, path.resolve(name + "-fsr-source.png"), scene.width(), scene.height());
                    save(output, path.resolve(name + "-fsr-output.png"));
                }
                var filtered = test.frame(true);
                int color = bytes / 3;
                if (output.slice(0, color).equals(filtered.slice(0, color))
                      || !output.slice(color, 2 * color).equals(filtered.slice(color, 2 * color))) {
                    throw new AssertionError("Expected SMAA to affect only the scaled color plane");
                }
                if (!output.equals(test.frame(false))) { throw new AssertionError("SMAA toggle changed FSR replay"); }
            }
            view.resolution(1);
            if (view.sceneTarget() != view.target() || !original.equals(test.frame(false))
                  || camera.camera.sceneScale != 1) {
                throw new AssertionError("Native frame changed after resolution switches");
            }
        } finally {
            view.resolution(1);
            board.eid(eid);
            board.antiAliasing(enabled);
        }
    }

    private ByteBuffer frame(boolean smaa) throws IOException {
        view.board().antiAliasing(smaa);
        return VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
    }

    private ByteBuffer source() {
        var commands = view.commands();
        var cmd = commands.begin();
        view.sceneTarget().copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        return readback.mapped();
    }

    private void compare(ByteBuffer source, ByteBuffer output) {
        int w = view.sceneTarget().width(), h = view.sceneTarget().height(), plane = w * h * 4;
        int width = view.target().width(), height = view.target().height(), bytes = width * height * 4;
        if (view.sceneTarget().readbackBytes() != plane * 3) { throw new AssertionError("Missing ID or depth plane"); }
        long error = 0;
        int changed = 0;
        for (int y = 0; y < height; y++) {
            int row = (int) ((y + .5) * h / height);
            for (int x = 0; x < width; x++) {
                int src = 4 * (row * w + (int) ((x + .5) * w / width)), dst = 4 * (y * width + x);
                if (source.getInt(src + plane) != output.getInt(dst + bytes)
                      || source.getInt(src + 2 * plane) != output.getInt(dst + 2 * bytes)) {
                    throw new AssertionError("Wrong nearest ID or depth at " + x + ", " + y + " from " + w + "x" + h);
                }
                if (output.get(dst + 3) != (byte) 255) { throw new AssertionError("FSR lost opacity"); }
                int difference = 0;
                for (int c = 0; c < 3; c++) {
                    difference += Math.abs((source.get(src + c) & 255) - (output.get(dst + c) & 255));
                }
                if (difference > 3) { changed++; }
                error += difference;
            }
        }
        // A blank, flipped or nearest-only display can still preserve every depth and ID sample.
        double mean = error / (3.0 * width * height);
        if (changed < width * height / 1000 || mean > 15) {
            throw new AssertionError("Unexpected FSR output, " + changed + " changed pixels, mean error " + mean);
        }
        System.out.printf("Verified FSR %dx%d to %dx%d, %d filtered pixels, mean RGB change %.3f, exact depth and IDs%n",
              w, h, width, height, changed, mean);
    }
}
