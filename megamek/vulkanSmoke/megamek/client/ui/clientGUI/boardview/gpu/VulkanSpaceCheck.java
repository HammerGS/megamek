/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.BoardArtwork;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.planetaryConditions.Atmosphere;
import megamek.common.planetaryConditions.AtmosphericTaint;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** SPACE has only a picking plane. The opaque low-altitude SKY and paved island must hide the stars. */
record VulkanSpaceCheck(VulkanBoardSession view, BoardCamera camera, VulkanBuffer readback, Path path) {
    private static final int WIDTH = 640, HEIGHT = 480, BYTES = WIDTH * HEIGHT * Integer.BYTES;
    private static final Coords CENTER = new Coords(2, 2);
    private static final BoardAtmosphere.Settings VACUUM = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
          BoardAtmosphere.Effects.NONE, Atmosphere.VACUUM, 25, false, AtmosphericTaint.BREATHABLE, 0);

    static BoardScene scene(boolean island) {
        return scene(island ? BoardBackdrop.NONE : BoardBackdrop.SPACE);
    }

    private static BoardScene scene(BoardBackdrop center) {
        var tiles = new ArrayList<BoardScene.Tile>();
        var pool = new BoardScene.PixelPool();
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                var at = new Coords(x, y);
                var art = new BoardArtwork.HexImage(at, List.of(), Map.of(), null);
                var terrain = switch (center) {
                    case SPACE -> "space:1";
                    case SKY -> "sky:1";
                    case NONE -> at.equals(CENTER) ? "pavement:1" : x == 4 ? "sky:1" : "space:1";
                };
                tiles.add(BoardScene.captureTile(new Hex(0, terrain, "lunar"), art, null, pool, ignored -> null));
            }
        }
        return new BoardScene(0, 5, 5, tiles, List.of(), List.of(), -1, "", List.of());
    }

    static void verify(String device, boolean offsets) throws IOException {
        var scenes = new ArrayDeque<>(List.of(scene(BoardBackdrop.SKY), scene(false), scene(true)));
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = 6 * BoardGeometry.width() / WIDTH;
        camera.center(BoardGeometry.center(CENTER, 0));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> {
                  var current = scenes.getFirst();
                  var settings = current.tile(CENTER).backdrop() == BoardBackdrop.SKY
                        ? BoardAtmosphere.DEFAULTS : VACUUM;
                  var revision = new VulkanScene.Load(current, camera, settings).build();
                  if (current.tiles().stream().anyMatch(tile -> tile.backdrop() == BoardBackdrop.SKY)
                        && revision.projectedOnly()) {
                      throw new AssertionError("Sky planes need the backdrop shader path");
                  }
                  return revision;
              }, true, offsets, null, view -> {
                  var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
                  Files.createDirectories(path);
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      var check = new VulkanSpaceCheck(view, camera, buffer, path);
                      var current = scenes.removeFirst();
                      switch (current.tile(CENTER).backdrop()) {
                          case SPACE -> check.empty();
                          case SKY -> check.atmosphere(current);
                          case NONE -> check.island(current);
                      }
                  }
                  return !scenes.isEmpty();
              });
    }

    private ByteBuffer frame(float time) {
        var data = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, time);
        return data.slice(0, 3 * BYTES).order(data.order());
    }

    private ByteBuffer capture(float time, String name) throws IOException {
        var image = frame(time);
        VulkanBoardPreview.save(image, path.resolve("space-" + name + ".png"), WIDTH, HEIGHT);
        return ByteBuffer.allocate(image.capacity()).order(image.order()).put(0, image, 0, image.capacity());
    }

    private void empty() throws IOException {
        var first = capture(0, "empty");
        int stars = 0, dark = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            if (first.getInt(BYTES + i) != 0 || first.getFloat(2 * BYTES + i) != 0 || (first.get(i + 3) & 255) != 255) {
                throw new AssertionError("Opaque space geometry or bad alpha at pixel " + i / 4);
            }
            int green = first.get(i + 1) & 255;
            if (green > 120) { stars++; }
            if (green < 64) { dark++; }
        }
        if (stars < 32 || dark < WIDTH * HEIGHT / 4) { throw new AssertionError("Missing star field " + stars); }
        pick(CENTER);
        if (!first.equals(frame(0))) { throw new AssertionError("Paused space changed"); }
        float zoom = camera.camera.zoom;
        camera.camera.zoom *= .6f;
        camera.center(BoardGeometry.center(new Coords(1, 1), 0));
        if (!first.equals(frame(0))) { throw new AssertionError("Parallax in distant sky"); }
        camera.camera.zoom = zoom;
        camera.center(BoardGeometry.center(CENTER, 0));
        int drift = changed(first, capture(30, "drift"));
        if (!first.equals(frame(0))) { throw new AssertionError("Space replay changed"); }
        camera.orbit(60, 35);
        var tilted = capture(0, "orbit");
        int orbit = changed(first, tilted);
        camera.setPerspective(true);
        var perspective = capture(0, "perspective");
        changed(tilted, perspective);
        camera.setFieldOfView(70);
        changed(perspective, frame(0));
        camera.setFieldOfView(BoardCamera.DEFAULT_FIELD_OF_VIEW);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.center(BoardGeometry.center(CENTER, 0));
        view.board().fixedSun(true);
        var fixed = capture(0, "fixed");
        camera.orbit(60, 0);
        if (!fixed.equals(frame(0))) { throw new AssertionError("Camera-relative sky moved on a turn"); }
        view.board().fixedSun(false);
        changed(fixed, frame(0));
        camera.setIsometric(false);
        if (!first.equals(frame(0))) { throw new AssertionError("World sky failed to return"); }
        flight();
        System.out.printf("Verified %d bright space pixels, %d drift, %d orbit, pan, zoom, pause and picks%n",
              stars, drift, orbit);
    }

    private void flight() throws IOException {
        var sun = BoardAtmosphere.lighting(VACUUM).direction().cpy().scl(-1);
        camera.setFirstPerson(true);
        // Put the disk off centre so a flipped vertical axis or an incorrect FOV fails.
        float bearing = (float) Math.toDegrees(Math.atan2(-sun.x, sun.y));
        float pitch = (float) Math.toDegrees(Math.acos(-sun.z));
        camera.look(camera.azimuth() - bearing + 5, pitch - camera.tilt() + 4);
        var projected = BoardCamera.project(camera.camera, camera.camera.position.cpy().mulAdd(sun, 1000));
        int x = (int) projected.x, y = HEIGHT - 1 - (int) projected.y;
        var first = capture(0, "sun");
        var later = frame(30);
        int moving = changed(first, later);
        for (int row = y - 1; row <= y + 1; row++) {
            for (int col = x - 1; col <= x + 1; col++) {
                int green = (row * WIDTH + col) * Integer.BYTES + 1;
                if ((first.get(green) & 255) < 200 || (later.get(green) & 255) < 200) {
                    throw new AssertionError("Solar disk moved or missing at " + col + ", " + row);
                }
            }
        }
        camera.setFirstPerson(false);
        camera.center(BoardGeometry.center(CENTER, 0));
        System.out.printf("Verified fixed sun, projected disk at %d,%d and %d drifting pixels in flight%n",
              x, y, moving);
    }

    private void atmosphere(BoardScene scene) throws IOException {
        var pixels = capture(0, "atmosphere");
        if (pixels.getInt(BYTES) != 0 || pixels.getInt(BYTES + pick(CENTER)) != VulkanScene.id(scene, CENTER)) {
            throw new AssertionError("Low-altitude board lost its clear exterior or opaque centre");
        }
        VulkanBackdropCheck.verify(pixels, WIDTH, HEIGHT, BoardAtmosphere.DEFAULTS);
        if (!pixels.equals(frame(4))) { throw new AssertionError("Sky drifted in calm air"); }

        view.board().atmosphere(AtmospherePreset.LUNAR.settings(.5));
        changed(capture(0, "lunar"), frame(30));
        view.board().atmosphere(BoardAtmosphere.DEFAULTS);
        if (!pixels.equals(frame(0))) { throw new AssertionError("Restoring air did not restore the sky"); }

        var wind = new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .8f, 270);
        view.board().atmosphere(new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, wind));
        if (!pixels.equals(frame(0))) { throw new AssertionError("Sky jumped as wind started"); }
        var later = capture(4, "clouds");
        int moving = changed(pixels, later);
        pick(CENTER);
        checkDrift(pixels, later, wind, 4);
        view.board().atmosphere(BoardAtmosphere.DEFAULTS);
        if (!later.equals(frame(4)) || !later.equals(frame(8))) {
            throw new AssertionError("Clouds jumped or kept moving after wind stopped");
        }
        System.out.printf("Verified %d moving low-altitude sky pixels, calm, stop, depth and picks%n", moving);
    }

    /** Follow the same patch of sky in world space. Its colour should survive crossing hex boundaries. */
    private void checkDrift(ByteBuffer first, ByteBuffer later, BoardAtmosphere.Effects wind, float seconds) {
        var path = new BoardWind.Motion();
        path.update(wind.windVector(new Vector3()), seconds, new Vector3());
        var offset = path.travel.scl(.18f * 1.6f * BoardGeometry.width());
        var center = BoardGeometry.center(CENTER, 0);
        var origin = BoardCamera.project(camera.camera, center);
        var shifted = BoardCamera.project(camera.camera, center.add(offset.x, offset.y, 0));
        int dx = Math.round(shifted.x - origin.x), dy = Math.round(origin.y - shifted.y);
        int samples = 0, error = 0;
        for (int y = Math.max(0, -dy); y < Math.min(HEIGHT, HEIGHT - dy); y++) {
            for (int x = Math.max(0, -dx); x < Math.min(WIDTH, WIDTH - dx); x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                int j = i + (dy * WIDTH + dx) * Integer.BYTES;
                if (first.getInt(BYTES + i) == 0 || later.getInt(BYTES + j) == 0) { continue; }
                error += Math.abs((first.get(i) & 255) - (later.get(j) & 255));
                samples++;
            }
        }
        if (samples < 1000 || error > samples) {
            throw new AssertionError("Sky drift error " + error + " across " + samples + " samples");
        }
    }

    private void island(BoardScene scene) throws IOException {
        var first = capture(0, "island");
        var later = frame(30);
        int center = pick(CENTER);
        if (first.getInt(BYTES + center) != VulkanScene.id(scene, CENTER)) {
            throw new AssertionError("Missing paved platform");
        }
        int clouds = 0, min = 255, max = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            int id = first.getInt(BYTES + i);
            if (id == 0) { continue; }
            if (first.getFloat(2 * BYTES + i) <= 0 || first.getInt(i) != later.getInt(i)) {
                throw new AssertionError("Space showing through opaque tile " + id);
            }
            if (scene.tiles().get(id - 1).backdrop() != BoardBackdrop.SKY) { continue; }
            int red = first.get(i) & 255, blue = first.get(i + 2) & 255;
            if (blue <= red) { throw new AssertionError("Missing low-altitude sky color"); }
            min = Math.min(min, red);
            max = Math.max(max, red);
            clouds++;
        }
        if (clouds < 1000 || max - min < 8) {
            throw new AssertionError("Missing cloud variation " + min + " to " + max);
        }
        int moving = changed(first, later);
        view.board().eid(true);
        var wire = capture(1, "eid");
        if (!wire.equals(frame(17))) { throw new AssertionError("EID sky changed with the clock"); }
        view.board().eid(false);
        if (!first.equals(frame(0))) { throw new AssertionError("Sky changed after EID"); }
        System.out.printf("Verified %d low-altitude sky pixels, stable platform and EID, %d moving space pixels%n",
              clouds, moving);
    }

    private int pick(Coords expected) {
        int x = WIDTH / 2, y = HEIGHT / 2;
        var hit = view.board().pick(x, y, WIDTH, HEIGHT);
        if (hit == null || !expected.equals(hit.coords())) { throw new AssertionError("Missed " + expected); }
        return (y * WIDTH + x) * Integer.BYTES;
    }

    private static int changed(ByteBuffer before, ByteBuffer after) {
        if (!before.slice(BYTES, 2 * BYTES).equals(after.slice(BYTES, 2 * BYTES))) {
            throw new AssertionError("Space background changed IDs or depth");
        }
        int count = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            if (Math.abs((before.get(i + 1) & 255) - (after.get(i + 1) & 255)) > 8) { count++; }
        }
        if (count < WIDTH * HEIGHT / 100) { throw new AssertionError("Static space background " + count); }
        return count;
    }
}
