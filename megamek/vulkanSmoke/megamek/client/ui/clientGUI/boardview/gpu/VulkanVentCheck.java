/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.BoardArtwork;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.board.TilesetScenery;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** The two halves contain an erupting geyser and a fungal colony. Only their airborne effects should move. */
record VulkanVentCheck(VulkanBoardSession view, BoardCamera camera, VulkanBuffer readback) {
    private static final int WIDTH = 960, HEIGHT = 540, BYTES = WIDTH * HEIGHT * Integer.BYTES;
    private static final Coords PIT = new Coords(2, 0);
    private static final Coords GEYSER = new Coords(1, 2), FUNGUS = new Coords(3, 2);

    static void verify(String device, boolean offsets) throws IOException {
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.orbit(0, 65);
        camera.camera.zoom = 3 * BoardGeometry.width() / WIDTH;
        camera.center(BoardGeometry.center(GEYSER, 1).lerp(BoardGeometry.center(FUNGUS, 1), .5f));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> load(camera), true, offsets, null, view -> {
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      new VulkanVentCheck(view, camera, buffer).check();
                  }
                  return false;
              });
    }

    private static VulkanScene.Revision load(BoardCamera camera) {
        var tiles = new ArrayList<BoardScene.Tile>();
        var pool = new BoardScene.PixelPool();
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                var at = new Coords(x, y);
                // Bare pavement keeps windblown bushes out of the depth comparison.
                var hex = at.equals(FUNGUS) ? new Hex(0, "woods:2;foliage_elev:2", "fungus", at)
                      : new Hex(0, at.equals(GEYSER) ? "geyser:2" : "pavement:1", "lunar", at);
                if (at.equals(PIT)) { hex = new Hex(-2, "ultra_sublevel:0", "fungus", at); }
                var art = new BoardArtwork.HexImage(at, List.of(), Map.of(), null,
                      TilesetScenery.resolve(hex, true).scenery(), null);
                tiles.add(BoardScene.captureTile(hex, art, null, pool, ignored -> null));
            }
        }
        var scene = new BoardScene(0, 5, 5, tiles, List.of(), List.of(), -1, "", List.of());
        var revision = new VulkanScene.Load(scene, camera, wind(90)).build();
        if (revision.geysers().size() != 1 || !revision.geysers().getFirst().active()) {
            throw new AssertionError("Expected one erupting geyser, got " + revision.geysers());
        }
        long clouds = revision.spores().stream().filter(GpuFungus.Emitter::cloud).count();
        if (clouds != 1 || revision.spores().size() <= clouds) {
            throw new AssertionError("Expected one colony cloud and cup outlets, got " + revision.spores());
        }
        return revision;
    }

    private static BoardAtmosphere.Settings wind(float bearing) {
        return weather(13, bearing);
    }

    private static BoardAtmosphere.Settings weather(int hour, float bearing) {
        return new BoardAtmosphere.Settings(hour, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, 1, bearing));
    }

    private ByteBuffer frame(float seconds) {
        var data = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, seconds);
        return data.slice(0, 3 * BYTES).order(data.order());
    }

    private void check() throws IOException {
        var board = view.board();
        var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
        Files.createDirectories(path);
        board.setGrass(false, 1);
        frame(0);
        var first = frame(16);
        var reference = ByteBuffer.allocate(3 * BYTES).order(first.order()).put(0, first, 0, 3 * BYTES);
        VulkanBoardPreview.save(first, path.resolve("vents-east.png"), WIDTH, HEIGHT);
        checkPicks(first);
        if (!reference.equals(frame(16))) { throw new AssertionError("Paused vents kept moving"); }
        checkMotion(reference, frame(17), "time");
        if (!reference.equals(frame(16))) { throw new AssertionError("Vent replay changed colour, IDs or depth"); }
        // Wind can change while paused. Emitted particles must keep their positions, then drift with the new air.
        board.atmosphere(wind(270));
        if (!reference.equals(frame(16))) { throw new AssertionError("Wind change moved a paused plume"); }
        // Replay the same emission ages with a full history of the opposite wind.
        frame(0);
        var west = frame(16);
        checkMotion(reference, west, "wind reversal");
        checkPicks(west);
        VulkanBoardPreview.save(west, path.resolve("vents-west.png"), WIDTH, HEIGHT);
        board.atmosphere(weather(0, 270));
        var night = frame(16);
        checkPicks(night);
        checkSpill(night);
        VulkanBoardPreview.save(night, path.resolve("vents-night.png"), WIDTH, HEIGHT);
        reference.put(0, night, 0, 3 * BYTES);
        checkSpores(reference, frame(17));
        board.atmosphere(wind(90));
        board.eid(true);
        var held = frame(1);
        checkPicks(held);
        reference.put(0, held, 0, 3 * BYTES);
        board.atmosphere(wind(270));
        if (!reference.equals(frame(6))) { throw new AssertionError("Vent effects leaked into EID"); }
        board.eid(false);
        camera.setIsometric(false);
        camera.center(BoardGeometry.center(PIT, -3));
        var pit = frame(0);
        int centre = (HEIGHT / 2 * WIDTH + WIDTH / 2) * Integer.BYTES;
        if (pit.getInt(BYTES + centre) != VulkanScene.id(board.scene(), PIT) || pit.getFloat(2 * BYTES + centre) <= 0
              || (pit.get(centre) | pit.get(centre + 1) | pit.get(centre + 2)) != 0) {
            throw new AssertionError("Ultra-sublevel must absorb light and preserve its depth and ID");
        }
    }

    /** Require light reaching the flat floor. Neither the emissive cups nor their airborne spores count. */
    private void checkSpill(ByteBuffer pixels) {
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, view.board().projection(), WIDTH, HEIGHT);
        var point = new Vector3();
        int id = VulkanScene.id(view.board().scene(), FUNGUS);
        int warm = 0;
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            int offset = i * Integer.BYTES;
            if (pixels.getInt(BYTES + offset) != id) { continue; }
            float depth = pixels.getFloat(2 * BYTES + offset);
            point.set(i % WIDTH + .5f, i / WIDTH + .5f, depth).prj(inverse);
            if (Math.abs(point.z) > .1f) { continue; }
            int r = pixels.get(offset) & 255, g = pixels.get(offset + 1) & 255, b = pixels.get(offset + 2) & 255;
            if (r > 75 && r > g + 20 && r > b + 15) { warm++; }
        }
        if (warm < 500) { throw new AssertionError("Colony lost its light on the floor, warm pixels " + warm); }
    }

    private static void checkSpores(ByteBuffer a, ByteBuffer b) {
        int violet = 0;
        for (int y = HEIGHT / 5; y < HEIGHT * 4 / 5; y++) {
            for (int x = WIDTH / 2; x < WIDTH; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                int green = a.get(i + 1) & 255;
                int blue = a.get(i + 2) & 255;
                if (blue > 100 && blue > green + 25 && (a.get(i) & 255) > green + 15
                      && Math.abs(blue - (b.get(i + 2) & 255)) > 5) { violet++; }
            }
        }
        if (violet < 64) { throw new AssertionError("Night spores lost their colour, violet pixels " + violet); }
    }

    private void checkPicks(ByteBuffer data) {
        for (var at : List.of(GEYSER, FUNGUS)) {
            var screen = BoardCamera.project(camera.camera, BoardGeometry.center(at, 0));
            if (screen == null) { throw new AssertionError("Vent behind camera at " + at); }
            int x = (int) screen.x, y = HEIGHT - 1 - (int) screen.y;
            int offset = (y * WIDTH + x) * Integer.BYTES;
            var hit = view.board().pick(x, y, WIDTH, HEIGHT);
            if (hit == null || !at.equals(hit.coords()) || data.getFloat(2 * BYTES + offset) <= 0
                  || data.getInt(BYTES + offset) != VulkanScene.id(view.board().scene(), at)) {
                throw new AssertionError("Vent lost its underlying pick at " + at);
            }
        }
    }

    /** The centre line passes one level above each source. Exclude pool ripples and most of the low mist. */
    private static void checkMotion(ByteBuffer a, ByteBuffer b, String change) {
        if (!a.slice(BYTES, 2 * BYTES).equals(b.slice(BYTES, 2 * BYTES))) {
            throw new AssertionError("Vent " + change + " changed IDs or depth");
        }
        int spray = 0, spores = 0;
        for (int y = HEIGHT / 5; y < HEIGHT / 2; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                int delta = 0;
                for (int c = i; c < i + 3; c++) { delta += Math.abs((a.get(c) & 255) - (b.get(c) & 255)); }
                if (delta < 4) { continue; }
                if (x < WIDTH / 2) { spray++; }
                else { spores++; }
            }
        }
        if (spray < 64 || spores < 32) {
            throw new AssertionError("Insufficient motion on " + change + " for spray " + spray + ", spores " + spores);
        }
        System.out.printf("Verified %s changed %d spray and %d spore pixels without moving geometry%n",
              change, spray, spores);
    }
}
