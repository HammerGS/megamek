/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardFlag;
import megamek.common.board.Coords;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** A flag and steel pole from the editor. Measure the cloth above the flat ground independently of its paint. */
record VulkanFlagCheck(VulkanBoardSession view, BoardCamera camera, VulkanBuffer readback) {
    private static final int WIDTH = 960, HEIGHT = 720;
    private static final int BYTES = WIDTH * HEIGHT * Integer.BYTES;
    private static final Coords CENTER = new Coords(1, 1);

    static void verify(String device, boolean offsets) throws Exception {
        var capture = new FutureTask<>(VulkanFlagCheck::scene);
        SwingUtilities.invokeAndWait(capture);
        var scene = capture.get();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.orbit(0, 70);
        camera.camera.zoom = 130 * BoardGeometry.hexScale() / HEIGHT;
        camera.center(BoardGeometry.center(CENTER, 3));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, wind(1, 90)).build(new VulkanScene.EditCache()),
              true, offsets, null, view -> {
                  try (var print = new VulkanBoardSession.Assets(view.assets());
                        var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      if (print.geometry.sharedBytes() != 0 || print.textures.sharedBytes() == 0
                            || print.palette != view.assets().palette || print.palette.board() == null) {
                          throw new AssertionError("A print must share the textures and leave the animated mesh private");
                      }
                      new VulkanFlagCheck(view, camera, readback).check();
                  }
                  return false;
              });
    }

    private static BoardScene scene() {
        var board = Board.createEmptyBoard(3, 3);
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) { board.setHex(x, y, new Hex(0, "", "lunar")); }
        }
        var flag = new BoardDecoration("flag", "prop", BoardFlag.ASSET, null, 0, 0, 0, false, 3,
              BoardDecoration.Placement.surface("ground", "top", 4), 0)
              .withFlag(new BoardFlag("horizontal-3", "decal/emblems/star-league", 0, 0, 1, 0));
        // The pole is 24 units tall. Its top reaches the cloth's upper corner at 4 levels + 36 units.
        var pole = new BoardDecoration("pole", "prop", "scenery/steel-stick", null, -.019, 0, 0, false, 4.5,
              BoardDecoration.Placement.ground(), 0);
        board.getHex(CENTER).setDecorations(List.of(flag, pole));
        var editor = new BoardEditorSession();
        editor.game().setBoard(board);
        try (var source = new GpuMapSource(editor.game(), null, editor)) {
            return source.takeFrame().scene();
        }
    }

    private static BoardAtmosphere.Settings wind(float strength, float direction) {
        return new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, strength, direction));
    }

    private void check() throws IOException {
        var board = view.board();
        var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
        Files.createDirectories(path);
        frame(0);
        var first = frame(1);
        var reference = ByteBuffer.allocate(3 * BYTES).order(first.order()).put(0, first, 0, 3 * BYTES);
        double east = measure(first, reference, false);
        VulkanBoardPreview.save(first, path.resolve("flag-east.png"), WIDTH, HEIGHT);
        if (!reference.equals(frame(1))) { throw new AssertionError("Paused flag kept moving"); }
        var later = frame(2);
        measure(later, reference, false);
        if (reference.slice(2 * BYTES, BYTES).equals(later.slice(2 * BYTES, BYTES))) {
            throw new AssertionError("Wind did not deform the flag");
        }
        board.atmosphere(wind(0, 90));
        var still = frame(1);
        double calm = measure(still, reference, false);
        VulkanBoardPreview.save(still, path.resolve("flag-calm.png"), WIDTH, HEIGHT);
        var settled = ByteBuffer.allocate(BYTES).put(0, still, 2 * BYTES, BYTES);
        board.atmosphere(wind(0, 270));
        if (!settled.equals(frame(4).slice(2 * BYTES, BYTES))) {
            throw new AssertionError("Calm flag responded to the clock or bearing");
        }
        camera.setTactical(true, board.scene());
        var tactical = ByteBuffer.allocate(BYTES).put(0, frame(4), 2 * BYTES, BYTES);
        camera.setTactical(false, board.scene());
        board.atmosphere(wind(1, 270));
        var reversed = frame(1);
        double west = measure(reversed, reference, false);
        int shaded = changedShadow(reference, reversed);
        VulkanBoardPreview.save(reversed, path.resolve("flag-west.png"), WIDTH, HEIGHT);
        if (!(east > 40 && west < -40 && Math.abs(calm) < .85 * east)) {
            throw new AssertionError("Unexpected flag centres west/calm/east " + west + "/" + calm + "/" + east);
        }
        camera.setTactical(true, board.scene());
        if (!tactical.equals(frame(1).slice(2 * BYTES, BYTES))) {
            throw new AssertionError("Tactical cloth retained the previous wind pose");
        }
        camera.setTactical(false, board.scene());
        board.atmosphere(wind(1, 90));
        if (!reference.equals(frame(1))) { throw new AssertionError("Flag replay changed colour, IDs or depth"); }
        board.eid(true);
        var held = frame(1);
        measure(held, reference, true);
        VulkanBoardPreview.save(held, path.resolve("flag-eid.png"), WIDTH, HEIGHT);
        reference.put(0, held, 0, 3 * BYTES);
        if (!reference.equals(frame(6))) { throw new AssertionError("Wind moved the EID flag"); }
        System.out.printf("Verified editor flag west/calm/east %.1f/%.1f/%.1f px, %d shadow pixels, picks, pole, replay and EID%n",
              west, calm, east, shaded);
    }

    /** The fixture has fixed light, no atmosphere and no vegetation. Only the flag can move a shadow. */
    private static int changedShadow(ByteBuffer east, ByteBuffer west) {
        int changed = 0;
        for (int i = BYTES * 2 / 3; i < BYTES; i += Integer.BYTES) {
            float z = east.getFloat(2 * BYTES + i);
            if (z <= 0 || z != west.getFloat(2 * BYTES + i) || east.getInt(BYTES + i) != west.getInt(BYTES + i)) {
                continue;
            }
            if (Math.abs((east.get(i + 1) & 255) - (west.get(i + 1) & 255)) > 12) { changed++; }
        }
        if (changed < 100) { throw new AssertionError("Missing moving flag shadow: " + changed); }
        return changed;
    }

    private ByteBuffer frame(float seconds) {
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, seconds);
        return pixels.slice(0, 3 * BYTES).order(pixels.order());
    }

    /** Only the pole occupies the low central strip. Only the cloth can rise beyond it on this flat board. */
    private double measure(ByteBuffer pixels, ByteBuffer reference, boolean eid) {
        var board = view.board();
        int owner = VulkanScene.id(board.scene(), CENTER);
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, board.projection(), WIDTH, HEIGHT);
        var point = new Vector3();
        int cloth = 0, pole = 0, picks = 0;
        long moment = 0;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                float depth = pixels.getFloat(2 * BYTES + i);
                if (depth <= 0) { continue; }
                float levels = point.set(x + .5f, y + .5f, depth).prj(inverse).z / BoardGeometry.level();
                if (levels < .5f) { continue; }
                if (pixels.getInt(BYTES + i) != owner) { throw new AssertionError("Flag or pole lost its owner"); }
                int dx = x - WIDTH / 2;
                if (Math.abs(dx) < 30) {
                    if (levels < 1.5f) {
                        if (!eid && reference.getFloat(2 * BYTES + i) != depth) {
                            throw new AssertionError("Wind deformed the steel pole");
                        }
                        pole++;
                    }
                    continue;
                }
                cloth++;
                moment += dx;
                if (eid || x % 31 != 0 || y % 29 != 0) { continue; }
                var hit = board.pick(x, y, WIDTH, HEIGHT);
                if (hit == null || hit.face() != null || !CENTER.equals(hit.coords())) { continue; }
                var ray = VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT);
                ray.getEndPoint(point, (float) Math.sqrt(hit.distance()));
                if (Math.abs(point.prj(camera.camera.combined).z - (1 - 2 * depth)) < .00001f) { picks++; }
            }
        }
        if (cloth < 200 || pole < 50 || !eid && picks < 5) {
            throw new AssertionError("Flag pixels " + cloth + ", pole pixels " + pole + ", matched picks " + picks);
        }
        return moment / (double) cloth;
    }
}
