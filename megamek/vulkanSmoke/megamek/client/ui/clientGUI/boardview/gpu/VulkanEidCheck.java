/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanTarget;

/** Check hidden lines against the first frame at each pose, including the frame that interrupts a shaded dissolve. */
record VulkanEidCheck(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands, VulkanBuffer readback) {
    static void verify(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands, VulkanBuffer readback,
          BoardScene scene, BoardCamera camera, Path path, String name) throws IOException {
        var check = new VulkanEidCheck(board, target, commands, readback);
        var reference = ByteBuffer.allocate(12 * target.width() * target.height());
        try {
            board.eid(true);
            check.steady(reference, scene, path.resolve(name + "-eid.png"), 1);
            var picks = VulkanBoardPreview.verifyPicks(board, scene, camera, readback.mapped());
            System.out.println("EID verified " + picks.ground() + " ground picks");
            camera.orbit(30, 0);
            if (reference.mismatch(check.frame(1.5f)) < 0) { throw new AssertionError("EID ignored camera orbit"); }
            camera.orbit(-30, 0);
            check.same(reference, 1.75f);

            // Reproduce GpuWireframeSmokeTest's modular roof and wall regression on its original board.
            boolean river = name.endsWith("Grasslands River CommCenter.board");
            var tile = river ? scene.tile(4, 8) : scene.tile(scene.width() / 2, scene.height() / 2);
            camera.camera.zoom = .42f;
            camera.center(BoardGeometry.center(tile.coords(), river ? 1 : tile.groundLevel()));
            check.steady(reference, scene, path.resolve(name + "-eid-near.png"), 2);

            // Cross the 80 px structure threshold in shaded mode. EID must be stable from the toggle onward.
            board.eid(false);
            camera.camera.zoom = BoardGeometry.width() / 95;
            camera.update();
            render(board, target, commands, readback, 3);
            camera.camera.zoom = BoardGeometry.width() / 65;
            camera.update();
            render(board, target, commands, readback, 4);
            float halfway = 4 + TreeLod.DISSOLVE * .5f;
            render(board, target, commands, readback, halfway);
            board.eid(true);
            check.steady(reference, scene, path.resolve(name + "-eid-switch.png"), halfway);
        } finally {
            board.eid(false);
            camera.reset(scene);
        }
    }

    private ByteBuffer frame(float seconds) {
        var pixels = render(board, target, commands, readback, seconds);
        if (board.snapshotPixels() != 0) { throw new AssertionError("EID copied a water snapshot"); }
        return pixels;
    }

    private void steady(ByteBuffer reference, BoardScene scene, Path path, float start) throws IOException {
        var pixels = frame(start);
        int count = target.width() * target.height();
        int edges = 0, dark = 0;
        for (int p = 0; p < count; p++) {
            int id = pixels.getInt(4 * (count + p));
            float z = pixels.getFloat(4 * (2 * count + p));
            if (id < 0 || id > scene.tiles().size() || (id == 0 ? z != 1 : !(z > 0 && z < 1))) {
                throw new AssertionError("Invalid EID ID/depth at pixel " + p + ": " + id + ", " + z);
            }
            if (id == 0) { continue; }
            int r = pixels.get(4 * p) & 255, g = pixels.get(4 * p + 1) & 255, b = pixels.get(4 * p + 2) & 255;
            if (g <= b || b <= r) { throw new AssertionError("Unexpected EID colour at pixel " + p); }
            if (g >= 48) { edges++; }
            if (g <= 24) { dark++; }
        }
        if (edges == 0 || dark == 0) { throw new AssertionError("Missing EID lines or dark interiors in " + path); }
        save(pixels, path);
        reference.clear().put(pixels.duplicate()).flip();
        for (int i = 1; i <= 8; i++) { same(reference, start + TreeLod.DISSOLVE * i / 8); }
        System.out.printf("EID %s, %d edge pixels, %d dark, 8 identical colour/ID/depth frames%n", path, edges, dark);
    }

    private void same(ByteBuffer reference, float seconds) {
        int at = reference.mismatch(frame(seconds));
        if (at < 0) { return; }
        int count = target.width() * target.height(), pixel = at / 4 % count;
        String plane = at < 4 * count ? "colour" : at < 8 * count ? "ID" : "depth";
        throw new AssertionError("EID " + plane + " changed at " + pixel % target.width() + ","
              + pixel / target.width() + " at " + seconds + " s");
    }
}
