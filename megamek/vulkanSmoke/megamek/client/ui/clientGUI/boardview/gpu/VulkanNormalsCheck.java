/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.verifyPicks;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import org.megamek.render.vulkan.VulkanBuffer;

/** Toggle fine surface relief at a fixed pose and time. Only the shaded board's color should change. */
record VulkanNormalsCheck(VulkanBoardSession view, VulkanBuffer readback) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path, String name)
          throws IOException {
        var board = view.board();
        boolean enabled = board.normalMaps(), eid = board.eid();
        var check = new VulkanNormalsCheck(view, readback);
        try {
            board.eid(false);
            var first = check.frame(true);
            // The next submission reuses the mapped readback. Retain just one full frame on the heap.
            var mapped = ByteBuffer.allocate(first.remaining()).order(first.order()).put(first.duplicate()).flip();
            var picks = verifyPicks(board, board.scene(), camera, mapped);
            save(mapped, path.resolve(name + "-normals-on.png"));
            var flat = check.frame(false);
            save(flat, path.resolve(name + "-normals-off.png"));
            if (!picks.equals(verifyPicks(board, board.scene(), camera, flat))) {
                throw new AssertionError("Normal maps changed the visible picks");
            }
            compare(mapped, flat, view.target().width() * view.target().height());
            if (!mapped.equals(check.frame(true))) {
                throw new AssertionError("Normal maps did not reproduce the original frame after toggling");
            }
            board.eid(true);
            mapped.put(0, check.frame(true), 0, mapped.capacity());
            if (!mapped.equals(check.frame(false))) {
                throw new AssertionError("Normal maps changed EID color, depth or IDs");
            }
        } finally {
            board.normalMaps(enabled);
            board.eid(eid);
        }
    }

    private ByteBuffer frame(boolean enabled) {
        var board = view.board();
        board.normalMaps(enabled);
        return VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
    }

    private static void compare(ByteBuffer mapped, ByteBuffer flat, int pixels) {
        int plane = pixels * Integer.BYTES;
        int mismatch = mapped.slice(plane, 2 * plane).mismatch(flat.slice(plane, 2 * plane));
        if (mismatch >= 0) {
            String attachment = mismatch < plane ? "object ID" : "depth";
            throw new AssertionError("Normal maps changed " + attachment + " at pixel "
                  + (mismatch % plane) / Integer.BYTES);
        }
        int covered = 0, changed = 0;
        long total = 0;
        for (int i = 0; i < plane; i += Integer.BYTES) {
            if (mapped.get(i + 3) != flat.get(i + 3)) { throw new AssertionError("Alpha changed at pixel " + i / 4); }
            if (mapped.getInt(plane + i) == 0) { continue; }
            covered++;
            int delta = 0;
            for (int c = 0; c < 3; c++) {
                delta += Math.abs((mapped.get(i + c) & 255) - (flat.get(i + c) & 255));
            }
            // Ignore single-code rounding noise in all three channels.
            if (delta > 3) { changed++; }
            total += delta;
        }
        if (changed < Math.max(1, covered / 1000)) {
            throw new AssertionError("Normal maps affected only " + changed + " of " + covered + " board pixels");
        }
        System.out.printf("Verified normal maps changed %d/%d pixels, mean RGB change %.3f, exact depth and IDs%n",
              changed, covered, total / (3.0 * covered));
    }
}
