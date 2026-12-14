/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.HEIGHT;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.WIDTH;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.badlogic.gdx.math.Matrix4;
import megamek.common.board.Coords;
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
            if (!reference.slice(BYTES, 2 * BYTES).equals(frame(5).slice(BYTES, 2 * BYTES))) {
                throw new AssertionError("Calm wind changed depth or ownership");
            }
            board.atmosphere(new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
                  new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .8f, 90)));
            reference.put(0, frame(5), 0, reference.capacity());
            if (!reference.equals(frame(5))) { throw new AssertionError("Tree motion continued while paused"); }
            int moved = compare(reference, frame(10));
            board.eid(true);
            reference.put(0, frame(10), 0, reference.capacity());
            if (!reference.equals(frame(15))) { throw new AssertionError("Wind moved EID wireframe"); }
            System.out.printf("Verified tree gusts at 1810, %d moving crown pixels, steady ground, picks and EID%n", moved);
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

    private int compare(ByteBuffer first, ByteBuffer later) {
        var board = view.board();
        var scene = board.scene();
        var projection = new Matrix4().set(board.projection());
        var threshold = BoardGeometry.center(WOODS, 0).add(0, 0, BoardRelief.metres(2)).prj(projection);
        var control = BoardGeometry.center(OPEN, 0).prj(projection);
        int tree = VulkanScene.id(scene, WOODS), ground = VulkanScene.id(scene, OPEN);
        int row = (int) ((1 - control.y) * .5f * HEIGHT);
        for (int y = row - 4; y <= row + 4; y++) {
            for (int x = WIDTH / 2 - 4; x <= WIDTH / 2 + 4; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                if (first.getInt(BYTES + i) != ground || later.getInt(BYTES + i) != ground
                      || first.getInt(2 * BYTES + i) != later.getInt(2 * BYTES + i)) {
                    throw new AssertionError("Wind moved open ground at " + x + "," + y);
                }
            }
        }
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
