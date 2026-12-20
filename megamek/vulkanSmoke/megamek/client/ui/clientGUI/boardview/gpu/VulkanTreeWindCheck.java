/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.HEIGHT;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.WIDTH;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import megamek.common.board.Coords;
import org.megamek.render.math.Matrix4;
import org.megamek.render.vulkan.VulkanBuffer;

/** Isolated woods at 1810 in Kozice Valley and the open ground immediately south. */
record VulkanTreeWindCheck(VulkanBoardSession view, VulkanBuffer readback) {
    private static final Coords WOODS = new Coords(17, 9), OPEN = new Coords(17, 10);
    private static final int BYTES = WIDTH * HEIGHT * Integer.BYTES;

    void verify(BoardCamera camera) {
        var board = view.board();
        var scene = board.scene();
        camera.setTactical(false, scene);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = 2 * BoardGeometry.width() / Math.min(WIDTH, HEIGHT);
        camera.center(BoardGeometry.center(WOODS, 0).lerp(BoardGeometry.center(OPEN, 0), .5f));
        board.setGrass(false, 1);
        var reference = ByteBuffer.allocate(3 * BYTES).order(ByteOrder.nativeOrder());
        try {
            board.atmosphere(BoardAtmosphere.DEFAULTS);
            frame(0); // Finish the camera cut before the first comparison.
            reference.put(0, frame(1), 0, reference.capacity());
            var calm = frame(5);
            if (meadow(reference, calm) != 0) { throw new AssertionError("Calm turf changed colour"); }
            if (!reference.slice(BYTES, 2 * BYTES).equals(calm.slice(BYTES, 2 * BYTES))) {
                throw new AssertionError("Calm wind changed depth or ownership");
            }
            board.atmosphere(new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
                  new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .8f, 90)));
            reference.put(0, frame(5), 0, reference.capacity());
            // The new atmosphere refreshes the water reflection once. Reusing that reflection must
            // leave even the blended leaf edges in the same pose, with the same depth and owner.
            if (!reference.equals(frame(5))) { throw new AssertionError("Tree motion continued while paused"); }
            var later = frame(10);
            int changed = meadow(reference, later);
            if (changed < 64) { throw new AssertionError("Static turf without blades, changed pixels " + changed); }
            int moved = compare(reference, later);
            board.eid(true);
            reference.put(0, frame(10), 0, reference.capacity());
            if (!reference.equals(frame(15))) { throw new AssertionError("Wind moved EID wireframe"); }
            System.out.printf("Verified gusts at 1810 and 1811, %d crown and %d turf pixels, fixed depth on grass and EID%n",
                  moved, changed);
        } finally {
            board.eid(false);
            board.setGrass(true, 1);
            board.atmosphere(BoardAtmosphere.DEFAULTS);
            camera.reset(scene);
        }
    }

    private ByteBuffer frame(float seconds) {
        // Keep the nearby stream on a fixed simulation clock.
        return VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, seconds, 0)
              .slice(0, 3 * BYTES).order(ByteOrder.nativeOrder());
    }

    /** Blades are disabled. Only the normal of the sunlit meadow should respond to gusts. */
    private int meadow(ByteBuffer first, ByteBuffer later) {
        var projection = new Matrix4().set(view.board().projection());
        var control = BoardGeometry.center(OPEN, 0).prj(projection);
        int ground = VulkanScene.id(view.board().scene(), OPEN);
        int row = (int) ((1 - control.y) * .5f * HEIGHT);
        int changed = 0;
        for (int y = row - 16; y <= row + 16; y++) {
            for (int x = WIDTH / 2 - 16; x <= WIDTH / 2 + 16; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                if (first.getInt(i) != later.getInt(i)) { changed++; }
                if (first.getInt(BYTES + i) != ground || later.getInt(BYTES + i) != ground
                      || first.getInt(2 * BYTES + i) != later.getInt(2 * BYTES + i)) {
                    throw new AssertionError("Wind moved open ground at " + x + "," + y);
                }
            }
        }
        return changed;
    }

    private int compare(ByteBuffer first, ByteBuffer later) {
        var board = view.board();
        var scene = board.scene();
        var projection = new Matrix4().set(board.projection());
        var threshold = BoardGeometry.center(WOODS, 0).add(0, 0, BoardRelief.metres(2)).prj(projection);
        int tree = VulkanScene.id(scene, WOODS);
        int moved = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            if (first.getInt(BYTES + i) != tree) { continue; }
            float a = first.getFloat(2 * BYTES + i), b = later.getFloat(2 * BYTES + i);
            // Reversed depth. Only count matching crown samples above two metres in both frames.
            if (a <= threshold.z || b <= threshold.z || Math.abs(a - b) <= 4 * Math.ulp(1f)) { continue; }
            if (later.getInt(BYTES + i) != tree) { throw new AssertionError("Tree lost its owner"); }
            if (moved == 0) {
                int pixel = i / Integer.BYTES;
                var hit = board.pick(pixel % WIDTH, pixel / WIDTH, WIDTH, HEIGHT);
                if (hit == null || hit.face() == null || !WOODS.equals(hit.coords())) { continue; }
            }
            moved++;
        }
        if (moved < 32) { throw new AssertionError("No moving tree crown over pickable woods at 1810"); }
        return moved;
    }
}
