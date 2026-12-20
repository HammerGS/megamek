/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.List;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** A tilted outcrop crosses the sun on a neutral receiver. Transmission changes colour only, never depth or ownership. */
final class VulkanCrystalCheck {
    private static final int WIDTH = 600, HEIGHT = 360, BYTES = WIDTH * HEIGHT * Integer.BYTES;
    private static final Coords ROOT = new Coords(3, 2);

    private VulkanCrystalCheck() { }

    static void verify(String device, boolean offsets) throws IOException {
        var board = Board.createEmptyBoard(7, 5);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) { board.setHex(x, y, new Hex(0, "pavement:1", "")); }
        }
        board.getHex(ROOT).setDecorations(List.of(new BoardDecoration("ruby", "prop", "crystal/giant-level2",
              null, 0, 0, 27, true, 1, BoardDecoration.Placement.absolute(0), 0, false, 11, -7)));
        var scene = GpuEditorTerrainPreviews.scene(board);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / 150;
        camera.center(BoardGeometry.center(ROOT, 1));
        var morning = new BoardAtmosphere.Settings(9, 0, 0, 2, 0, 0);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, morning).build(), false, offsets, null, view -> {
                  var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
                  Files.createDirectories(path);
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      var first = frame(view, buffer);
                      var reference = ByteBuffer.allocate(3 * BYTES).order(first.order()).put(0, first, 0, 3 * BYTES);
                      var before = shadow(view.board(), first);
                      VulkanBoardPreview.save(first, path.resolve("crystal-morning.png"), WIDTH, HEIGHT);
                      view.board().atmosphere(new BoardAtmosphere.Settings(15, 0, 0, 2, 0, 0));
                      var afternoon = frame(view, buffer);
                      var after = shadow(view.board(), afternoon);
                      VulkanBoardPreview.save(afternoon, path.resolve("crystal-afternoon.png"), WIDTH, HEIGHT);
                      if (!reference.slice(BYTES, 2 * BYTES).equals(afternoon.slice(BYTES, 2 * BYTES))) {
                          throw new AssertionError("Relighting changed the crystal depth or picking IDs");
                      }
                      int overlap = before.cardinality();
                      before.and(after);
                      if (before.cardinality() > overlap / 2) { throw new AssertionError("Fixed crystal shadow"); }
                      view.board().atmosphere(morning);
                      if (!reference.equals(frame(view, buffer))) { throw new AssertionError("Stale crystal lighting"); }
                  }
                  return false;
              });
    }

    private static ByteBuffer frame(VulkanBoardSession view, VulkanBuffer buffer) {
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
        return pixels.slice(0, 3 * BYTES).order(pixels.order());
    }

    private static BitSet shadow(VulkanBoardRenderer board, ByteBuffer pixels) {
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, board.projection(), WIDTH, HEIGHT);
        var samples = new BitSet(WIDTH * HEIGHT);
        var point = new Vector3();
        int raised = 0;
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            int offset = i * Integer.BYTES;
            float depth = pixels.getFloat(2 * BYTES + offset);
            if (depth <= 0) { continue; }
            point.set(i % WIDTH + .5f, i / WIDTH + .5f, depth).prj(inverse);
            int red = pixels.get(offset) & 255;
            int other = Math.max(pixels.get(offset + 1) & 255, pixels.get(offset + 2) & 255);
            if (red <= other + 12) { continue; }
            if (point.z > BoardGeometry.level() * .5f) {
                if (pixels.getInt(BYTES + offset) != VulkanScene.id(board.scene(), ROOT)) {
                    throw new AssertionError("Incorrect crystal picking owner");
                }
                raised++;
            } else if (Math.abs(point.z) < .02f * BoardGeometry.level()) { samples.set(i); }
        }
        System.out.printf("Crystal, %d raised samples, %d tinted ground samples%n", raised, samples.cardinality());
        if (raised < 500 || samples.cardinality() < 300) { throw new AssertionError("Lost crystal or its transmission"); }
        return samples;
    }
}
