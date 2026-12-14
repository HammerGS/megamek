/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanTarget;

/** A depth-zero stream drops three levels into a pool. Smaller drops are graded streams, with no spray pass. */
record VulkanSprayCheck(VulkanBoardSession view, VulkanBuffer readback) {
    private static final int WIDTH = 960, HEIGHT = 640;
    private static final int BYTES = WIDTH * HEIGHT * Integer.BYTES;

    static void verify(String device) throws IOException {
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 6; y++) {
                var ground = BoardScene.Tile.Ground.plain(y < 3 ? 3 : 0, x != 2 ? -1 : y < 3 ? 0 : 1,
                      BoardScene.Surface.SAND);
                tiles.add(new BoardScene.Tile(new Coords(x, y), ground, List.of(), BoardScene.Cover.NONE, false,
                      false, List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        var scene = new BoardScene(0, 5, 6, tiles, List.of(), List.of(), -1, "", List.of());
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.fit(scene);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build(),
              true, false, null, view -> {
                  try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
                      Files.createDirectories(path);
                      new VulkanSprayCheck(view, readback).verify(camera, path.resolve("waterfall-spray.png"));
                  }
                  return false;
              });
    }

    private void verify(BoardCamera camera, Path capture) throws IOException {
        var board = view.board();
        var scene = board.scene();
        camera.camera.zoom = 2 * BoardGeometry.width() / Math.min(WIDTH, HEIGHT);
        camera.center(BoardGeometry.center(new Coords(2, 2), 0).lerp(BoardGeometry.center(new Coords(2, 3), 0), .5f));
        try {
            board.atmosphere(wind(.8f, 90));
            VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            var base = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 4);
            VulkanBoardPreview.save(base, capture, WIDTH, HEIGHT);
            var reference = ByteBuffer.allocate(3 * BYTES).order(base.order()).put(0, base, 0, 3 * BYTES);
            int visible = compare(reference, frame(1, 1));
            reference.put(0, readback.mapped(), 0, BYTES);
            int moving = compare(reference, frame(2, 1));
            double east = center(4);
            board.atmosphere(wind(.8f, 270));
            if (center(4) != east) { throw new AssertionError("Wind reversal moved suspended mist while paused"); }
            double west = center(9);
            board.atmosphere(wind(0, 90));
            if (center(9) != west) { throw new AssertionError("Mist snapped back to the falls as the wind stopped"); }
            double still = center(14);
            if (!(west + 1 < still && still + 1 < east)) {
                throw new AssertionError("Spray drift west/calm/east " + west + "/" + still + "/" + east);
            }
            board.eid(true);
            frame(2, 0);
            board.eid(false);
            camera.setTactical(true, scene);
            frame(2, 0);
            System.out.printf("Verified waterfall spray, %d visible, %d moving pixels, %.1f px wind reversal, "
                  + "steady picks and depth%n", visible, moving, east - west);
        } finally {
            board.eid(false);
            board.atmosphere(BoardAtmosphere.DEFAULTS);
            camera.reset(scene);
        }
    }

    private static BoardAtmosphere.Settings wind(float strength, float direction) {
        return new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, strength, direction));
    }

    /** Accumulate one cycle on black to exclude reflections and changing waves from the centre of brightness. */
    private double center(float seconds) {
        var pixels = frame(0, 5, seconds);
        long sum = 0, moment = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            int light = pixels.get(i) & 255;
            sum += light;
            moment += (long) light * (i / Integer.BYTES % WIDTH);
        }
        return moment / (double) sum;
    }

    /** Freeze the entire scene, then draw just the spray again at another point in its cycle. */
    private ByteBuffer frame(float time, int expected) {
        return frame(time, expected, 4);
    }

    private ByteBuffer frame(float time, int expected, float windSeconds) {
        var commands = view.commands();
        var cmd = commands.begin();
        view.board().render(cmd, view.target(), windSeconds, windSeconds, null);
        if (expected > 1) {
            view.target().begin(cmd, 0, 0, 0);
            view.target().end(cmd);
        }
        int draws = 0;
        for (int i = 0; i < Math.max(1, expected); i++) {
            draws += view.board().drawSpray(cmd, view.target(), time + i);
        }
        view.target().copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        if (draws != expected) { throw new AssertionError("Unexpected spray draws " + draws); }
        return readback.mapped();
    }

    private static int compare(ByteBuffer first, ByteBuffer second) {
        if (!first.slice(BYTES, 2 * BYTES).equals(second.slice(BYTES, 2 * BYTES))) {
            throw new AssertionError("Waterfall spray changed depth or ownership");
        }
        int changed = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            if (first.getInt(i) != second.getInt(i)) { changed++; }
        }
        if (changed < 8) { throw new AssertionError("No visible waterfall spray"); }
        return changed;
    }
}
