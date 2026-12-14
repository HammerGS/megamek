/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;

import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;

/** Exercise live ambient occlusion on the installed board at a fixed wind and water clock. */
record VulkanOcclusionCheck(VulkanBoardSession view, VulkanBuffer readback) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path, String name)
          throws IOException {
        var board = view.board();
        var original = board.switches();
        var sky = board.backdrop();
        boolean eid = board.eid(), perspective = camera.perspective();
        boolean kozice = name.endsWith("Kozice Valley (CDS).board");
        int width = view.target().width(), height = view.target().height();
        var focus = camera.focus.cpy();
        float zoom = camera.camera.zoom;
        if (kozice) {
            // Frame the pillar on the left and the drop from 2404 into 2505 on the right.
            var bank = new Coords(23, 4);
            focus = BoardGeometry.center(bank, board.scene().tile(bank).groundLevel());
            zoom = 2.1f * BoardGeometry.width() / Math.min(width, height);
        }
        camera.look(focus, zoom);
        try {
            board.eid(false);
            if (kozice) {
                camera.setPerspective(false);
                if (!camera.isIsometric()) { camera.setIsometric(true); }
                board.atmosphere(new BoardAtmosphere.Settings(14, 0, 0, 2, 0, 0));
            }
            var check = new VulkanOcclusionCheck(view, readback);
            var off = original.with(BoardSwitch.AMBIENT_OCCLUSION, false);
            var on = original.with(BoardSwitch.AMBIENT_OCCLUSION, true);
            var first = check.frame(off);
            var reference = ByteBuffer.allocate(first.remaining()).order(first.order()).put(first.duplicate()).flip();
            var picks = check.picks(width, height);
            var shaded = check.frame(on);
            if (!Arrays.equals(picks, check.picks(width, height))) {
                throw new AssertionError("Ambient occlusion changed board picks");
            }
            int plane = width * height * Integer.BYTES;
            compare(reference, shaded, plane, kozice);
            if (kozice) {
                save(reference, path.resolve(name + "-2405-ao-off.png"), width, height);
                save(shaded, path.resolve(name + "-2405-ao-on.png"), width, height);
            }
            if (!reference.equals(check.frame(off))) {
                throw new AssertionError("Disabling ambient occlusion did not restore the original frame");
            }

            // Reuse the same heap copy. The very first frame back must match, without settling frames.
            reference.put(0, check.frame(on), 0, reference.capacity());
            var pivot = camera.focus.cpy();
            camera.center(pivot.cpy().add(Math.min(96, width * .12f) * zoom, 0, 0));
            var moved = check.frame(on);
            if (kozice && reference.slice(2 * plane, plane).equals(moved.slice(2 * plane, plane))) {
                throw new AssertionError("The waterfall pan did not change scene depth");
            }
            camera.center(pivot);
            if (!reference.equals(check.frame(on))) {
                throw new AssertionError("Ambient occlusion retained history after a pan");
            }
            board.eid(true);
            reference.put(0, check.frame(off), 0, reference.capacity());
            if (!reference.equals(check.frame(on))) {
                throw new AssertionError("Ambient occlusion changed EID color, depth or IDs");
            }
        } finally {
            board.switches(original);
            board.eid(eid);
            if (kozice) { board.atmosphere(sky); }
            camera.setPerspective(perspective);
            camera.endLook(board.scene());
        }
    }

    private ByteBuffer frame(BoardSwitches switches) {
        view.board().switches(switches);
        return VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
    }

    private BoardGeometry.Hit[] picks(int width, int height) {
        var hits = new BoardGeometry.Hit[9];
        for (int i = 0; i < hits.length; i++) {
            hits[i] = view.board().pick((1 + i % 3) * width / 4, (1 + i / 3) * height / 4, width, height);
        }
        return hits;
    }

    private static int luma(ByteBuffer image, int i) {
        return (54 * (image.get(i) & 255) + 183 * (image.get(i + 1) & 255) + 19 * (image.get(i + 2) & 255)) >> 8;
    }

    private static void compare(ByteBuffer off, ByteBuffer on, int plane, boolean kozice) {
        if (!off.slice(plane, 2 * plane).equals(on.slice(plane, 2 * plane))) {
            throw new AssertionError("Ambient occlusion changed object IDs or depth");
        }
        int covered = 0, darker = 0;
        long total = 0;
        for (int i = 0; i < plane; i += Integer.BYTES) {
            if (off.get(i + 3) != on.get(i + 3)) { throw new AssertionError("Alpha changed at pixel " + i / 4); }
            if (off.getInt(plane + i) == 0) { continue; }
            covered++;
            int delta = luma(off, i) - luma(on, i);
            if (delta > 1) { darker++; }
            total += delta;
        }
        // A flat board can have no nearby occluders. The waterfall has both rock contacts and steep walls.
        if (kozice && (total <= 0 || darker < Math.max(16, covered / 1000))) {
            throw new AssertionError("Expected occlusion at 2405, darkened " + darker + " of " + covered + " pixels");
        }
        System.out.printf("Ambient occlusion darkened %d/%d pixels, mean luma drop %.3f, exact depth, IDs and picks%n",
              darker, covered, (double) total / Math.max(1, covered));
    }
}
