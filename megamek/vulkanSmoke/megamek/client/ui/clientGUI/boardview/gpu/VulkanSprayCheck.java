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
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.BoardArtwork;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.planetaryConditions.Atmosphere;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanTarget;

/** Waterfall spray, currents and refraction above volcanic terrain. */
record VulkanSprayCheck(VulkanBoardSession view, VulkanBuffer readback) {
    private static final int WIDTH = 960, HEIGHT = 640;
    private static final int BYTES = WIDTH * HEIGHT * Integer.BYTES;

    private static final int CHANNEL_METRES = 50;

    private enum Site { STREAM, RAPIDS, LAKE, CHANNEL, LAVA }

    static void verify(String device) throws IOException {
        for (var site : Site.values()) { verify(device, site); }
    }

    private static BoardScene waterfall(Site site) {
        boolean lake = site == Site.LAKE;
        int drop = site == Site.RAPIDS ? 2 : 3;
        int upstreamDepth = site == Site.RAPIDS ? 1 : 0;
        int width = lake ? 11 : 5, height = lake ? 9 : 6;
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                int level = y < 3 ? drop : 0;
                int depth = x != 2 ? -1 : upstreamDepth + (y < 3 ? 0 : 1);
                if (lake) {
                    // Lagomortis 4336 in miniature. Five falls and one sloping outlet.
                    // A green source above a clear lake distinguishes the falling water from its receiver.
                    if (x == 4 && y == 4) {
                        var art = new BoardArtwork.HexImage(new Coords(x, y), List.of(), Map.of(), null);
                        var source = new Hex(-2, "water:1;hazardous_liquid:0", "");
                        tiles.add(BoardScene.captureTile(source, art, null, new BoardScene.PixelPool(), ignored -> null));
                        continue;
                    }
                    level = x == 3 && y == 3 ? -4 : -6;
                    depth = -1 - level;
                }
                var ground = BoardScene.Tile.Ground.plain(level, depth, BoardScene.Surface.SAND);
                tiles.add(new BoardScene.Tile(new Coords(x, y), ground, List.of(), BoardScene.Cover.NONE, false,
                      false, List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        return new BoardScene(0, width, height, tiles, List.of(), List.of(), -1, "", List.of());
    }

    private static BoardScene lava() {
        var tiles = new ArrayList<BoardScene.Tile>();
        var pool = new BoardScene.PixelPool();
        for (int x = 0; x < 7; x++) {
            for (int y = 0; y < 7; y++) {
                var art = new BoardArtwork.HexImage(new Coords(x, y), List.of(), Map.of(), null);
                var hex = new Hex(y < 3 ? 2 : 0, x == 3 && y == 3 ? "magma:2" : "magma:1", "volcano");
                tiles.add(BoardScene.captureTile(hex, art, null, pool, ignored -> null));
            }
        }
        return new BoardScene(0, 7, 7, tiles, List.of(), List.of(), -1, "", List.of());
    }

    /** A level river running left to right, squeezed between two exposed boulders. */
    private static BoardScene channel() {
        var tiles = new ArrayList<BoardScene.Tile>();
        var rocks = List.of(
              new BoardScene.Feature("rough-boulder", 0, -15, 24, 2.1f, 1.85f, 0, BoardScene.FeatureKind.BOULDER),
              new BoardScene.Feature("rough-boulder", 1, 16, 105, 2.05f, 1.8f, 0, BoardScene.FeatureKind.BOULDER));
        for (int x = 0; x < 15; x++) {
            for (int y = 0; y < 9; y++) {
                int depth = y >= 3 && y <= 5 - (x & 1) ? 1 : -1;
                var ground = BoardScene.Tile.Ground.plain(0, depth, BoardScene.Surface.GRASS);
                tiles.add(new BoardScene.Tile(new Coords(x, y), ground, x == 6 && y == 4 ? rocks : List.of(),
                      BoardScene.Cover.NONE, false, false, List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        return new BoardScene(0, 15, 9, tiles, List.of(), List.of(), -1, "", List.of());
    }

    /** Check both sides of the waterline, including the exposed strip that darkens near the river. */
    private static void checkRockShore(BoardScene scene, VulkanScene.Revision revision) {
        float water = BoardGeometry.waterZ(scene.tile(new Coords(6, 4)));
        float metre = BoardRelief.metres(1);
        boolean emerged = false, submerged = false;
        var vertices = revision.batch().vertices();
        for (int i = 0; i < vertices.length; i += 16) {
            // Negative AO and a profiled single material distinguish the rock from the riverbed and props.
            if (vertices[i + 7] >= 0 || vertices[i + 12] != -1 || vertices[i + 15] >= 0) { continue; }
            float above = (vertices[i + 2] - water) / metre;
            // A thin remnant along a clip plane can straddle the water. Its height must still
            // interpolate continuously, independently of which material tag the triangle carries.
            boolean dry = vertices[i + 14] <= -3;
            if (Math.abs(vertices[i + 13] - above) > .001f || (!dry && above > .001f)) {
                throw new AssertionError("Rock height " + above + " m, profile " + vertices[i + 13]
                      + " m, dry " + dry);
            }
            emerged |= dry && above > .001f;
            submerged |= !dry && above < -.001f;
        }
        if (!emerged || !submerged) { throw new AssertionError("Missing exposed or submerged channel rock"); }
    }

    private static void verify(String device, Site site) throws IOException {
        var scene = switch (site) {
            case CHANNEL -> channel();
            case LAVA -> lava();
            default -> waterfall(site);
        };
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.fit(scene);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> {
                  var revision = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build();
                  if (site == Site.CHANNEL) { checkRockShore(scene, revision); }
                  return revision;
              },
              true, false, null, view -> {
                  if (site != Site.LAVA) {
                      view.board().switches(view.board().switches().with(BoardSwitch.WATER_EFFECTS, true));
                  }
                  try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
                      Files.createDirectories(path);
                      var check = new VulkanSprayCheck(view, readback);
                      switch (site) {
                          case STREAM -> check.verify(camera, path.resolve("waterfall-spray.png"));
                          case RAPIDS -> check.rapids(camera, path.resolve("river-rapids.png"));
                          case LAKE -> check.layers(camera, path.resolve("waterfall-layers.png"));
                          case CHANNEL -> check.current(camera, path.resolve("river-channel.png"));
                          case LAVA -> check.heat(camera, path.resolve("lava-heat.png"));
                      }
                  }
                  return false;
              });
    }

    /** Freeze the melt. Changes now come from the air between the camera and the cliff. */
    private void heat(BoardCamera camera, Path capture) throws IOException {
        camera.orbit(9, 68);
        camera.camera.zoom = BoardRelief.metres(47) / WIDTH;
        camera.center(BoardGeometry.center(new Coords(3, 3), 0).add(0, 0, BoardRelief.metres(2)));
        var board = view.board();
        var reference = ByteBuffer.allocate(3 * BYTES).order(readback.mapped().order());
        int moving = 0;
        for (var pressure : List.of(Atmosphere.STANDARD, Atmosphere.VACUUM)) {
            board.atmosphere(new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, wind(0, 0).effects(), pressure));
            var target = view.target();
            var commands = view.commands();
            VulkanBoardPreview.render(board, target, commands, readback, 0, 0);
            var frame = VulkanBoardPreview.render(board, target, commands, readback, 1, 0);
            reference.put(0, frame, 0, reference.capacity());
            var paused = VulkanBoardPreview.render(board, target, commands, readback, 1, 0);
            if (!reference.equals(paused.slice(0, reference.capacity()))) {
                throw new AssertionError("Paused lava shimmer moved");
            }
            var next = VulkanBoardPreview.render(board, target, commands, readback, 1.2f, 0);
            if (pressure.isVacuum()) {
                if (!reference.equals(next.slice(0, reference.capacity()))) {
                    throw new AssertionError("Heat shimmer without an atmosphere");
                }
            } else {
                moving = compare(reference, next);
                if (moving < 200) { throw new AssertionError("Missing lava shimmer"); }
                VulkanBoardPreview.save(next, capture, WIDTH, HEIGHT);
            }
        }
        System.out.printf("Verified lava shimmer in %d pixels, stable depth, picks, pause and vacuum%n", moving);
        new VulkanHeatCheck(view, readback).verify();
    }

    /** Measure actual surface displacement with the wind off, independent of foam, reflections and light. */
    private void current(BoardCamera camera, Path capture) throws IOException {
        var board = view.board();
        var middle = new Coords(6, 4);
        float level = BoardGeometry.waterZ(board.scene().tile(middle));
        camera.setIsometric(false);
        camera.camera.zoom = BoardRelief.metres(CHANNEL_METRES) / WIDTH;
        camera.center(BoardGeometry.center(middle, 0).add(0, 0, level));
        board.atmosphere(wind(0, 0));
        VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
        var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, .2f);
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, board.projection(), WIDTH, HEIGHT);
        float upstream = height(inverse, -16, 0);
        float left = height(inverse, -7, 5);
        float right = height(inverse, -7, -5);
        float gap = height(inverse, 0, 0);
        float recovery = height(inverse, 8, 0);
        if (!(Math.abs(upstream - level / BoardRelief.metres(1)) < .06f
              && Math.min(left, right) > upstream + .08f && Math.max(left, right) < upstream + .5f
              && gap < upstream - .08f && gap > upstream - .4f && recovery > upstream + .08f)) {
            throw new AssertionError("Unexpected river profile " + List.of(upstream, left, right, gap, recovery));
        }
        System.out.printf("Verified calm river, rises %.2f/%.2f m, drawdown %.2f m, recovery %.2f m%n",
              left - upstream, right - upstream, upstream - gap, recovery - upstream);
        VulkanBoardPreview.save(pixels, capture, WIDTH, HEIGHT);

        // At the same animation phase, compare an established wake with a cold start.
        // The moving texture cancels. The carried disturbance should reach the downstream
        // strip, while the corresponding stretch upstream remains clear.
        var developed = transport(4);
        int behind = wakePixels(developed, 15);
        int ahead = wakePixels(developed, -20);
        if (behind < 1000 || behind < 8 * ahead) {
            throw new AssertionError("River wake downstream/upstream " + behind + "/" + ahead);
        }
        System.out.printf("Verified wake 15-20 m downstream, %d changed pixels, %d upstream%n", behind, ahead);

        // A straight, unobstructed stretch clear of the standing waves and eddies.
        camera.center(BoardGeometry.center(new Coords(10, 4), 0));
        checkDrift(0);
        checkDrift(1);
    }

    /** A texture feature should match the next frame better downstream than upstream, even in a headwind. */
    private void checkDrift(float strength) {
        var board = view.board();
        board.atmosphere(wind(strength, 270));
        VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 4);
        // Allow the wind spectrum to settle. The nominal 3 m/s current travels half a metre per sample.
        int drift = Math.round(.5f * WIDTH / CHANNEL_METRES) * Integer.BYTES;
        var previous = ByteBuffer.allocate(BYTES);
        long downstream = 0;
        long upstream = 0;
        for (int frame = 0; frame <= 12; frame++) {
            float time = 4 + GpuOcean.TRANSITION_SECONDS + frame / 6f;
            var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, time);
            if (frame > 0) {
                for (int y = HEIGHT / 4; y < 3 * HEIGHT / 4; y += 4) {
                    for (int x = WIDTH / 4; x < 3 * WIDTH / 4; x += 4) {
                        int i = (y * WIDTH + x) * Integer.BYTES + 1;
                        int green = previous.get(i) & 255;
                        downstream += Math.abs(green - (pixels.get(i + drift) & 255));
                        upstream += Math.abs(green - (pixels.get(i - drift) & 255));
                    }
                }
            }
            previous.put(0, pixels, 0, BYTES);
        }
        if (downstream >= .9 * upstream) {
            throw new AssertionError("Ambiguous flow in " + strength + " headwind, downstream/upstream error "
                  + downstream + "/" + upstream);
        }
        System.out.printf("Verified downstream drift in %.1f headwind, matching error %d/%d%n",
              strength, downstream, upstream);
    }

    private int wakePixels(ByteBuffer developed, int metres) {
        int start = WIDTH / 2 + metres * WIDTH / CHANNEL_METRES;
        int changed = 0;
        var cold = readback.mapped();
        for (int y = HEIGHT / 4; y < 3 * HEIGHT / 4; y++) {
            for (int x = start; x < start + 5 * WIDTH / CHANNEL_METRES; x++) {
                int green = (y * WIDTH + x) * Integer.BYTES + 1;
                if (Math.abs((developed.get(green) & 255) - (cold.get(green) & 255)) > 8) { changed++; }
            }
        }
        return changed;
    }

    private float height(Matrix4 inverse, int x, int y) {
        int column = WIDTH / 2 + x * WIDTH / CHANNEL_METRES;
        int row = HEIGHT / 2 - y * WIDTH / CHANNEL_METRES;
        float depth = readback.mapped().getFloat(2 * BYTES + (row * WIDTH + column) * Float.BYTES);
        return new Vector3(column + .5f, row + .5f, depth).prj(inverse).z / BoardRelief.metres(1);
    }

    /** Look uphill from the pool. The sand behind this patch sits above the eye but below the current. */
    private void rapids(BoardCamera camera, Path capture) throws IOException {
        var board = view.board();
        camera.setFirstPerson(true);
        camera.setFieldOfView(41);
        camera.camera.position.set(BoardGeometry.center(new Coords(2, 4), 0)).add(0, 0, BoardRelief.metres(1.4f));
        camera.look(camera.azimuth(), 97 - camera.tilt());
        board.atmosphere(wind(0, 0));
        VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
        var base = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 4);
        VulkanBoardPreview.save(base, capture, WIDTH, HEIGHT);
        int water = 0, sand = 0, foam = 0;
        // Sample the middle drop between the two exposed shelves. The cut banks flank
        // this patch and the lower boulder rises into view just below it.
        for (int y = 308; y < 378; y++) {
            for (int x = 370; x < 590; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                int r = base.get(i) & 255, g = base.get(i + 1) & 255, b = base.get(i + 2) & 255;
                if (g > r + 6) { water++; }
                if (r > g + 15 && g > b + 8) { sand++; }
                if (Math.min(r, Math.min(g, b)) > 150) { foam++; }
            }
        }
        if (water < 7500 || sand > 500 || foam < 700) {
            throw new AssertionError("Looking uphill, water/sand/foam " + water + "/" + sand + "/" + foam);
        }
        var reference = ByteBuffer.allocate(3 * BYTES).order(base.order()).put(0, frame(1, 1), 0, 3 * BYTES);
        var next = frame(2, 1);
        int moving = compare(reference, next);
        // The jump at the toe cannot reach the upstream shelf. Advance spray alone to distinguish
        // droplets thrown up there from the travelling foam on the water below them.
        int shelf = 0;
        for (int y = 200; y < 280; y++) {
            for (int x = 360; x < 600; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                if (reference.getInt(i) != next.getInt(i)) { shelf++; }
            }
        }
        if (shelf < 40) { throw new AssertionError("No spray over the upstream rocks: " + shelf); }
        System.out.printf("Verified uphill rapids, %d water, %d sand, %d foam, %d moving spray pixels, %d over rocks%n",
              water, sand, foam, moving, shelf);
    }

    /** The outermost streams on the right have deep water, not the cliff, behind them. */
    private void layers(BoardCamera camera, Path capture) throws IOException {
        camera.setIsometric(false);
        camera.orbit(-80, 44);
        camera.camera.zoom = 132 * BoardGeometry.hexScale() / WIDTH;
        camera.center(BoardGeometry.center(new Coords(4, 4), 0).add(-5 * BoardGeometry.hexScale(), 0,
              -3.2f * BoardGeometry.level() - BoardGeometry.hexScale()));
        var board = view.board();
        board.atmosphere(wind(0, 0));
        VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
        var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, .17f);
        VulkanBoardPreview.save(pixels, capture, WIDTH, HEIGHT);
        int sand = 0, lake = 0, foam = 0, tinted = 0, saturated = 0;
        for (int y = 255; y < 590; y++) {
            for (int x = 766; x < 925; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                int r = pixels.get(i) & 255, g = pixels.get(i + 1) & 255, b = pixels.get(i + 2) & 255;
                // The mist beyond the rightmost stream scatters almost white light, even over a dark lake.
                int green = g - Math.max(r, b);
                if (x >= 823 || y >= 480) {
                    if (green > 70) { saturated++; }
                    continue;
                }
                if (green > 6 && Math.min(r, b) > 90) { tinted++; }
                if (r > g + 15 && g > b + 8) { sand++; }
                if (b > r + 12) { lake++; }
                if (Math.min(r, Math.min(g, b)) > 126) { foam++; }
            }
        }
        if (sand > 500 || lake < 1300 || foam < 400) {
            throw new AssertionError("Waterfall over lower pool, sand/lake/foam " + sand + "/" + lake + "/" + foam);
        }
        if (tinted < 1000 || saturated > 30) {
            throw new AssertionError("Expected tinted falls and pale spray, got " + tinted + "/" + saturated);
        }
        System.out.printf("Verified lower water between streams, %d lake, %d foam, %d sand pixels%n", lake, foam, sand);
        // With no wind or units in this fixture, only the falling streams disturb the pool.
        var first = transport(1);
        var later = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 1.28f);
        VulkanWakeCheck.checkWaves(later, first, BYTES, board.scene().tiles().size());
    }

    /** Replay with different frame intervals, then seek directly to the end without the history. */
    private ByteBuffer transport(int seconds) {
        var board = view.board();
        var target = view.target();
        var commands = view.commands();
        var reference = ByteBuffer.allocate(3 * BYTES).order(readback.mapped().order());
        for (int frames : new int[] { 12, 4 }) {
            for (int i = 0; i <= frames * seconds; i++) {
                VulkanBoardPreview.render(board, target, commands, readback, i / (float) frames);
            }
            if (frames == 12) {
                reference.put(0, readback.mapped(), 0, reference.capacity());
            } else if (!reference.equals(readback.mapped().slice(0, reference.capacity()))) {
                throw new AssertionError("Liquid transport depends on frame rate");
            }
        }
        var paused = VulkanBoardPreview.render(board, target, commands, readback, seconds);
        if (!reference.equals(paused.slice(0, reference.capacity()))) {
            throw new AssertionError("Liquid transport advanced while paused");
        }
        VulkanBoardPreview.render(board, target, commands, readback, 0);
        int carried = compare(reference, VulkanBoardPreview.render(board, target, commands, readback, seconds));
        System.out.printf("Verified transport in %d pixels, steady pause and identical fixed-step replay%n", carried);
        return reference;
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
            var active = board.switches();
            board.switches(active.with(BoardSwitch.WATER_EFFECTS, false));
            frame(2, 0);
            board.switches(active);
            frame(2, 1);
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
            throw new AssertionError("Waterfall effects changed depth or ownership");
        }
        int changed = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            if (first.getInt(i) != second.getInt(i)) { changed++; }
        }
        if (changed < 8) { throw new AssertionError("No visible change to the waterfall"); }
        return changed;
    }
}
