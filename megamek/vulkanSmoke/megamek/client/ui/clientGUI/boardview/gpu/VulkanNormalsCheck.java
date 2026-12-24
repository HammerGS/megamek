/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.verifyPicks;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.function.IntUnaryOperator;

import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;

/** Toggle surface relief and shadow filters at a fixed pose and time. Only shaded color may change. */
record VulkanNormalsCheck(VulkanBoardSession view, VulkanBuffer readback) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path, String name)
          throws IOException {
        var board = view.board();
        boolean enabled = board.normalMaps(), eid = board.eid();
        var switches = board.switches();
        var option = BoardSwitch.SPECULAR_ANTI_ALIASING;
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
            int pixels = view.target().width() * view.target().height();
            compare(mapped, flat, pixels, 0, "normal maps", covered -> Math.max(1, covered / 1000));
            boolean kozice = name.endsWith("Kozice Valley (CDS).board");
            // A missing helper normal at a cliff or molten bank can move a highlight between identical frames.
            boolean molten = board.scene().tiles().stream().anyMatch(tile -> tile.liquid().molten());
            for (int frame = 0; frame < (kozice || molten ? 12 : 1); frame++) {
                var replay = check.frame(true);
                int mismatch = mapped.mismatch(replay);
                if (mismatch >= 0) {
                    throw new AssertionError("Normal map replay " + frame + " changed "
                          + VulkanBoardPreview.difference(view.target(), mapped, replay, mismatch));
                }
            }
            // A dry, matte board may have no narrow highlight at this scale. Kozice has sunlit wet banks.
            for (boolean simple : new boolean[] { true, false }) {
                var edges = switches.with(BoardSwitch.CONTACT_SHADOWS, !simple);
                board.switches(edges);
                mapped.put(0, check.frame(true), 0, mapped.capacity());
                board.switches(edges.with(option, !edges.on(option)));
                compare(mapped, check.frame(true), pixels, 0, "specular anti-aliasing with "
                      + (simple ? "simple" : "contact") + " shadows", covered -> kozice ? 1 : 0);
                board.switches(edges);
                if (!mapped.equals(check.frame(true))) {
                    throw new AssertionError("Specular anti-aliasing did not restore the original frame");
                }
            }
            board.switches(switches);
            check.shadows(camera, path, name, mapped, pixels, kozice);
            board.eid(true);
            mapped.put(0, check.frame(true), 0, mapped.capacity());
            if (!mapped.equals(check.frame(false))) {
                throw new AssertionError("Normal maps changed EID color, depth or IDs");
            }
            for (var setting : new BoardSwitch[] { option, BoardSwitch.CONTACT_SHADOWS }) {
                board.switches(switches.with(setting, !switches.on(setting)));
                if (!mapped.equals(check.frame(true))) {
                    throw new AssertionError(setting + " changed EID color, depth or IDs");
                }
            }
        } finally {
            board.switches(switches);
            board.normalMaps(enabled);
            board.eid(eid);
        }
    }

    /** Keep the map resolution fixed. Only the shadow filter may change at each comparison. */
    private void shadows(BoardCamera camera, Path path, String name, ByteBuffer reference, int pixels, boolean kozice)
          throws IOException {
        var board = view.board();
        var switches = board.switches();
        var sky = board.backdrop();
        boolean perspective = camera.perspective();
        if (kozice) {
            // At 08:00 the trees at 1810 cast across open ground. The close view engages the near map.
            var woods = new Coords(17, 9);
            var open = new Coords(17, 10);
            var focus = BoardGeometry.center(woods, board.scene().tile(woods).groundLevel())
                  .lerp(BoardGeometry.center(open, board.scene().tile(open).groundLevel()), .5f);
            camera.look(focus, 2.5f * BoardGeometry.width() / Math.min(view.target().width(), view.target().height()));
        }
        try {
            if (kozice) {
                camera.setPerspective(false);
                camera.setIsometric(false);
                board.atmosphere(new BoardAtmosphere.Settings(8, 0, 0, 2, 0, 0));
            }
            for (boolean aa : new boolean[] { false, true }) {
                var simple = switches.with(BoardSwitch.CONTACT_SHADOWS, false)
                      .with(BoardSwitch.SPECULAR_ANTI_ALIASING, aa);
                board.switches(simple);
                reference.put(0, frame(true), 0, reference.capacity());
                board.switches(simple.with(BoardSwitch.CONTACT_SHADOWS, true));
                var filtered = frame(true);
                compare(reference, filtered, pixels, 0, "shadow filter with specular AA " + (aa ? "on" : "off"),
                      covered -> kozice ? 16 : 0);
                if (aa && kozice) {
                    save(reference, path.resolve(name + "-shadows-simple.png"));
                    save(filtered, path.resolve(name + "-shadows-contact.png"));
                }
                board.switches(simple);
                if (!reference.equals(frame(true))) {
                    throw new AssertionError("Shadow filter did not restore the original frame");
                }
            }
        } finally {
            board.switches(switches);
            if (kozice) {
                board.atmosphere(sky);
                camera.setPerspective(perspective);
                camera.endLook(board.scene());
            }
        }
    }

    /** Isolate height displacement on a close-up of an authored road or opaque model. */
    static void verifyRelief(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path, String name,
          Coords at) throws IOException {
        var board = view.board();
        var scene = board.scene();
        var tile = scene.tile(at);
        if (tile == null) { throw new IllegalArgumentException("No relief target at " + at); }
        var check = new VulkanNormalsCheck(view, readback);
        boolean normals = board.normalMaps(), parallax = board.parallax(), eid = board.eid();
        boolean perspective = camera.perspective();
        // A whole-board view can put even the deepest authored displacement below the half-pixel cutoff.
        camera.look(BoardGeometry.center(at, tile.groundLevel()), BoardGeometry.width() / 900f);
        try {
            camera.setPerspective(false);
            if (!camera.isIsometric()) { camera.setIsometric(true); }
            board.eid(false);
            board.parallax(true);
            var first = check.frame(true);
            var raised = ByteBuffer.allocate(first.remaining()).order(first.order()).put(first.duplicate()).flip();
            save(raised, path.resolve(name + "-relief-on.png"));
            board.parallax(false);
            var flat = check.frame(true);
            save(flat, path.resolve(name + "-relief-off.png"));
            compare(raised, flat, view.target().width() * view.target().height(), VulkanScene.id(scene, at),
                  "parallax at " + at.getBoardNum(), covered -> 1);
            board.parallax(true);
            if (!raised.equals(check.frame(true))) {
                throw new AssertionError("Parallax changed the replay at " + at);
            }
            raised.put(0, check.frame(false), 0, raised.capacity());
            board.parallax(false);
            if (!raised.equals(check.frame(false))) {
                throw new AssertionError("Parallax still affects the scene with normal maps disabled");
            }
        } finally {
            board.normalMaps(normals);
            board.parallax(parallax);
            board.eid(eid);
            camera.setPerspective(perspective);
            camera.endLook(scene);
        }
    }

    private ByteBuffer frame(boolean enabled) {
        var board = view.board();
        board.normalMaps(enabled);
        return VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
    }

    private static void compare(ByteBuffer mapped, ByteBuffer flat, int pixels, int owner, String label,
          IntUnaryOperator minimumChanged) {
        int plane = pixels * Integer.BYTES;
        int mismatch = mapped.slice(plane, 2 * plane).mismatch(flat.slice(plane, 2 * plane));
        if (mismatch >= 0) {
            String attachment = mismatch < plane ? "object ID" : "depth";
            throw new AssertionError(label + " changed " + attachment + " at pixel "
                  + (mismatch % plane) / Integer.BYTES);
        }
        int covered = 0, changed = 0;
        long total = 0;
        for (int i = 0; i < plane; i += Integer.BYTES) {
            if (mapped.get(i + 3) != flat.get(i + 3)) { throw new AssertionError("Alpha changed at pixel " + i / 4); }
            int id = mapped.getInt(plane + i);
            if (id == 0 || (owner != 0 && id != owner)) { continue; }
            covered++;
            int delta = 0;
            for (int c = 0; c < 3; c++) {
                delta += Math.abs((mapped.get(i + c) & 255) - (flat.get(i + c) & 255));
            }
            // Ignore single-code rounding noise in all three channels.
            if (delta > 3) { changed++; }
            total += delta;
        }
        if (covered == 0) { throw new AssertionError("No visible surface for " + label); }
        if (changed < minimumChanged.applyAsInt(covered)) {
            throw new AssertionError(label + " affected only " + changed + " of " + covered + " pixels");
        }
        System.out.printf("Verified %s changed %d/%d pixels, mean RGB change %.3f, exact depth and IDs%n",
              label, changed, covered, total / (3.0 * covered));
    }
}
