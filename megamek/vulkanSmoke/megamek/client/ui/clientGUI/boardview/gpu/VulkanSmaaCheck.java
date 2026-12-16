/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.verifyPicks;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import org.megamek.render.vulkan.VulkanBuffer;

/** Measure edge smoothing on the real isometric scene. Keep camera, wind and water clocks fixed. */
record VulkanSmaaCheck(VulkanBoardSession view, VulkanBuffer readback) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path, String name)
          throws IOException {
        var board = view.board();
        boolean enabled = board.antiAliasing(), eid = board.eid();
        try {
            board.eid(false);
            var check = new VulkanSmaaCheck(view, readback);
            var raw = copy(check.frame(false));
            var picks = verifyPicks(board, board.scene(), camera, raw);
            save(raw, path.resolve(name + "-smaa-off.png"));
            var filtered = copy(check.frame(true));
            save(filtered, path.resolve(name + "-smaa-on.png"));
            if (!picks.equals(verifyPicks(board, board.scene(), camera, filtered))) {
                throw new AssertionError("SMAA changed the visible picks");
            }
            compare(raw, filtered, view.target().width(), view.target().height());
            if (!filtered.equals(check.frame(true)) || !raw.equals(check.frame(false))
                  || !filtered.equals(check.frame(true))) {
                throw new AssertionError("SMAA drifted across repeated frames or a setting change");
            }
            board.eid(true);
            raw.put(0, check.frame(false), 0, raw.capacity());
            if (!raw.equals(check.frame(true))) { throw new AssertionError("SMAA changed the EID frame"); }
        } finally {
            board.eid(eid);
            board.antiAliasing(enabled);
        }
    }

    private ByteBuffer frame(boolean enabled) throws IOException {
        var board = view.board();
        board.antiAliasing(enabled);
        return VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
    }

    private static ByteBuffer copy(ByteBuffer frame) {
        return ByteBuffer.allocate(frame.remaining()).order(frame.order()).put(frame.duplicate()).flip();
    }

    // Approximate Rec. 709 luma in display codes, matching the SMAA input.
    private static int luma(ByteBuffer image, int i) {
        return (54 * (image.get(i) & 255) + 183 * (image.get(i + 1) & 255) + 19 * (image.get(i + 2) & 255)) >> 8;
    }

    private static int contrast(ByteBuffer image, int i, int row) {
        int center = luma(image, i);
        int horizontal = Math.max(Math.abs(luma(image, i - 4) - center), Math.abs(luma(image, i + 4) - center));
        int vertical = Math.max(Math.abs(luma(image, i - row) - center), Math.abs(luma(image, i + row) - center));
        return Math.max(horizontal, vertical);
    }

    private static void compare(ByteBuffer raw, ByteBuffer filtered, int width, int height) {
        int row = width * Integer.BYTES;
        int bytes = row * height;
        if (!raw.slice(bytes, 2 * bytes).equals(filtered.slice(bytes, 2 * bytes))) {
            throw new AssertionError("SMAA changed object IDs or depth");
        }
        int changed = 0, strong = 0;
        long before = 0, after = 0;
        for (int i = 0; i < bytes; i += Integer.BYTES) {
            if (raw.get(i + 3) != filtered.get(i + 3)) { throw new AssertionError("SMAA changed alpha at " + i / 4); }
            if (i < row || i >= bytes - row || i % row == 0 || i % row == row - 4) { continue; }
            int edge = contrast(raw, i, row);
            // Bracket SMAA's 0.1 luma threshold (25.5 codes) to exclude marginal rounding decisions.
            if (raw.getInt(i) != filtered.getInt(i)) {
                if (edge < 20) { throw new AssertionError("SMAA blurred a low-contrast area at pixel " + i / 4); }
                changed++;
            }
            if (edge >= 32) {
                strong++;
                before += edge;
                after += contrast(filtered, i, row);
            }
        }
        if (changed < width * height / 1000 || after * 100 >= before * 95) {
            throw new AssertionError("Insufficient smoothing on " + strong + " edges, contrast " + before + " to " + after);
        }
        System.out.printf("Verified SMAA changed %d pixels, reduced contrast on %d strong edges by %.1f%%%n",
              changed, strong, 100.0 * (before - after) / before);
    }
}
