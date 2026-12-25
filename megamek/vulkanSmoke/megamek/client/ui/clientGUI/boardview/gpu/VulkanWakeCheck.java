/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

import megamek.common.Configuration;
import megamek.common.board.Coords;
import megamek.common.units.EntityMovementType;
import megamek.common.units.ProneCause;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Walk a meeple across a still reservoir. Compare the abandoned wake with the same waves at the same times. */
record VulkanWakeCheck(VulkanBoardSession view, VulkanBuffer readback, Path path) {
    private static final int WIDTH = 640, HEIGHT = 480, BYTES = WIDTH * HEIGHT * Integer.BYTES;
    private static final Coords START = new Coords(4, 4), END = new Coords(5, 4);
    private static final int STEPS = 12;
    private static final float SETTLED = 35;

    static void verify(String device, boolean offsets) throws IOException {
        var image = ImageIO.read(new File(Configuration.unitImagesDir(), "meks/Atlas_7K.png"));
        var pose = new BoardScene.Waypoint(START, -1, START.direction(END));
        var unit = new BoardScene.Unit(1, -1, "Atlas", pose, new BoardScene.Pixels(image), false, null, 2, false);
        verify(device, offsets, unit);
    }

    static void verifyModel(String device, boolean offsets, VulkanUnitFixture fixture) throws IOException {
        var actor = fixture.before().units().stream().filter(u -> u.id() == fixture.id()).findFirst().orElseThrow();
        if (actor.model() == null) { throw new AssertionError("Missing wading model"); }
        verify(device, offsets, actor.at(new BoardScene.Waypoint(START, -1, START.direction(END))));
    }

    private static void verify(String device, boolean offsets, BoardScene.Unit unit) throws IOException {
        var tiles = new ArrayList<BoardScene.Tile>();
        var water = BoardScene.Tile.Ground.plain(0, 1, BoardScene.Surface.SAND);
        for (int x = 0; x < 9; x++) {
            for (int y = 0; y < 9; y++) {
                tiles.add(new BoardScene.Tile(new Coords(x, y), water, List.of(), BoardScene.Cover.NONE, true, false,
                      List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        var scene = new BoardScene(0, 9, 9, tiles, List.of(unit), List.of(), -1, "", List.of());
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.orbit(0, 43);
        camera.camera.zoom = 2.25f * BoardGeometry.width() / WIDTH;
        camera.center(BoardGeometry.center(START, 0).lerp(BoardGeometry.center(END, 0), .5f));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, wind(0)).build(), false, offsets, null, view -> {
                  // Exercise both toggle directions in this private session, even on Low and Medium.
                  view.board().switches(view.board().switches().with(BoardSwitch.WATER_EFFECTS, true)
                        .with(BoardSwitch.WATER_REFLECTIONS, true));
                  var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
                  if (unit.model() != null) {
                      view.display(UnitDisplayMode.MODELS);
                      path = path.resolve("models");
                  }
                  Files.createDirectories(path);
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      var check = new VulkanWakeCheck(view, buffer, path);
                      check.check(scene, unit);
                      check.submerged(camera, scene, unit);
                      if (unit.model() == null) { check.reflection(camera, scene, unit); }
                  }
                  return false;
              });
    }

    private static BoardAtmosphere.Settings wind(float strength) {
        return new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, strength, 90));
    }

    private ByteBuffer frame(float time) {
        var data = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, time);
        return data.slice(0, 3 * BYTES).order(data.order());
    }

    private ByteBuffer capture(float time, String name) throws IOException {
        var data = frame(time);
        VulkanBoardPreview.save(data, path.resolve("wake-" + name + ".png"), WIDTH, HEIGHT);
        return ByteBuffer.allocate(data.capacity()).order(data.order()).put(0, data, 0, data.capacity());
    }

    private void present(BoardScene scene, UnitPlayback playback) {
        if (!view.board().units(scene, playback)) { throw new AssertionError("Missing resident wader artwork"); }
    }

    private void check(BoardScene scene, BoardScene.Unit unit) throws IOException {
        var empty = scene.withUnits(List.of());
        var idle = new UnitPlayback();
        var target = new BoardScene.Waypoint(END, -1, unit.location().facing());
        var destination = scene.withUnits(List.of(unit.at(target)));
        var walk = new BoardScene.Movement(unit.id(), scene.boardId(), List.of(unit.location(), target),
              EntityMovementType.MOVE_WALK, 0);
        var motion = new UnitPlayback();
        var speed = UnitMotion.Speed.NORMAL;
        motion.accept(List.of(walk), destination, ignored -> false);
        motion.advance(0, speed);
        double duration = motion.motions.get(unit.id()).remainingSeconds() / speed.rate;
        float arrived = (float) duration;

        // Sample the stationary camera before disturbing the water. The wave clock is deterministic.
        present(empty, idle);
        frame(0);
        var reference = capture(arrived, "clear");
        var fading = capture(arrived + 1, "clear-later");
        var settled = capture(SETTLED, "settled");
        present(scene, idle);
        frame(0);
        for (int step = 1; step <= STEPS; step++) {
            motion.advance(duration / STEPS, speed);
            present(destination, motion);
            var data = frame((float) (duration * step / STEPS));
            if (step == STEPS / 2) { VulkanBoardPreview.save(data, path.resolve("wake-walk.png"), WIDTH, HEIGHT); }
        }
        present(empty, idle);
        var trail = capture(arrived, "trail");
        int marked = brightWater(reference, trail, scene.tiles().size());
        if (!trail.equals(frame(arrived))) { throw new AssertionError("Paused wake changed"); }
        int remaining = brightWater(fading, frame(arrived + 1), scene.tiles().size());
        if (!settled.equals(frame(SETTLED))) { throw new AssertionError("Water failed to recover after the unit left"); }

        // Turn on an eastward wind without advancing the sea transition. Only the unit can stir the water.
        present(scene, idle);
        var calm = ByteBuffer.allocate(reference.capacity()).order(reference.order());
        calm.put(0, frame(SETTLED), 0, calm.capacity());
        if (unit.model() != null && view.units().modelsDrawn() != 1) {
            throw new AssertionError("Wading model fell back to a token");
        }
        checkOutline(scene, idle, SETTLED, calm);
        // A trough can be nearly clear. Sample one wave cycle in reverse to erase the previous crest.
        // End each gust at the same instant it began so the wave spectrum stays unchanged.
        int foam = 0, least = Integer.MAX_VALUE;
        for (int step = 0; step < 5; step++) {
            float time = SETTLED - step;
            calm.put(0, frame(time), 0, calm.capacity());
            view.board().atmosphere(wind(1));
            var surf = frame(time);
            int pixels = brightWater(calm, surf, scene.tiles().size());
            least = Math.min(least, pixels);
            if (pixels > foam) {
                foam = pixels;
                VulkanBoardPreview.save(calm, path.resolve("wake-calm.png"), WIDTH, HEIGHT);
                VulkanBoardPreview.save(surf, path.resolve("wake-surf.png"), WIDTH, HEIGHT);
            }
            calm.put(0, surf, 0, calm.capacity());
            if (!calm.equals(frame(time))) { throw new AssertionError("Paused surf changed"); }
            view.board().atmosphere(wind(0));
            frame(time);
        }
        if (foam < 64 || foam == least) { throw new AssertionError("Missing surf cycle " + least + " to " + foam); }
        present(empty, idle);
        frame(0);
        if (!reference.equals(frame(arrived))) { throw new AssertionError("Wake survived rewind"); }
        checkFall(scene, unit);
        checkSwell(scene, unit, idle);
        System.out.printf("Verified %d wake pixels, %d after one second, %d windward surf pixels, pause, fade and picks%n",
              marked, remaining, foam);
    }

    /** Only vary the outline. A submerged limb may project into another hex or through a raised wave. */
    private void checkOutline(BoardScene scene, UnitPlayback playback, float time, ByteBuffer reference) {
        var unit = scene.units().getFirst();
        var tinted = new BoardScene.Unit(unit.id(), unit.part(), unit.name(), unit.location(), unit.image(), false,
              unit.annotations(), unit.height(), unit.airborne(), unit.model(), unit.outlineRgb() ^ 0xffffff);
        present(scene.withUnits(List.of(tinted)), playback);
        if (!reference.equals(frame(time))) { throw new AssertionError("Outline leaked through water at " + time); }
        present(scene, playback);
    }

    private void checkFall(BoardScene scene, BoardScene.Unit unit) throws IOException {
        var start = new BoardScene.Waypoint(END, -1, END.direction(START), ProneCause.NONE);
        var end = unit.location().withProneCause(ProneCause.FORCED);
        var fallen = unit.at(end);
        var destination = scene.withUnits(List.of(fallen));
        var step = new BoardScene.Movement(unit.id(), scene.boardId(), List.of(start, end),
              EntityMovementType.MOVE_WALK, 0, 5, fallen);
        var idle = new BoardSource.Frame(destination, List.of(), null, List.of(), "", null, 0, "", wind(0));
        var timeline = new VulkanPlayback();
        timeline.accept(idle.withScene(scene.withUnits(List.of(unit.at(start)))), 0, false);
        timeline.accept(idle.withTimeline(List.of(step, new BoardScene.SceneUpdate(destination))), 0, false);
        var playback = timeline.playback;
        var motion = playback.motions.get(unit.id());
        double rate = timeline.history.speed().rate;
        timeline.accept(idle, (motion.remainingSeconds() - .6 * UnitMotion.POSTURE_SECONDS) / rate, false);
        var posture = motion.sample().posture();
        if (posture == null || posture.fallen() <= 0 || posture.fallen() >= 1) {
            throw new AssertionError("Missing intermediate fall after walking into water");
        }
        present(timeline.scene(), playback);
        frame(0);
        var splashes = view.units().wake.splashes;
        if (splashes.count() != 0) { throw new AssertionError("Splash before contact"); }
        timeline.accept(idle, motion.remainingSeconds() / rate, false);
        timeline.accept(idle, .05 / rate, false);
        present(destination, playback);
        var crown = capture(1, "entry");
        timeline.history.togglePaused();
        timeline.accept(idle, 4, false);
        present(destination, playback);
        if (splashes.count() != 1 || splashes.spray.size() == 0 || !crown.equals(frame(1))) {
            throw new AssertionError("Missing entry spray or spray advanced while paused");
        }
        checkOutline(destination, playback, 1, crown);
        timeline.history.togglePaused();
        // Finish the action, then leave the board alone. The spray and ring still have to age.
        timeline.accept(idle, UnitPlayback.COMPLETION_HOLD_SECONDS, false);
        if (timeline.busy()) { throw new AssertionError("Water effects delayed the next move"); }
        timeline.accept(idle, .9, false);
        present(destination, playback);
        var ring = capture(2, "ring");
        if (splashes.count() != 1 || splashes.spray.size() != 0 || !ring.equals(frame(2))) {
            throw new AssertionError("The ring should outlive the spray and stay fixed at the same time");
        }
        // A compact prone model can now be entirely below the surface.
        checkOutline(destination, playback, 2, ring);
        // Identical prone pose and sea clock. Only the impact should disappear as its lifetime expires.
        timeline.accept(idle, 4, false);
        present(destination, playback);
        var still = frame(2);
        if (splashes.count() != 0 || ring.slice(0, BYTES).equals(still.slice(0, BYTES))) {
            throw new AssertionError("Missing ring or stale impact");
        }
        // The raised waterline can move a silhouette or a hex edge by a pixel at this zoom.
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            int id = ring.getInt(BYTES + i);
            if (id == still.getInt(BYTES + i)) { continue; }
            int x = i / Integer.BYTES % WIDTH, y = i / Integer.BYTES / WIDTH;
            boolean edge = false;
            for (int row = Math.max(y - 1, 0); row <= Math.min(y + 1, HEIGHT - 1); row++) {
                for (int col = Math.max(x - 1, 0); col <= Math.min(x + 1, WIDTH - 1); col++) {
                    edge |= id == still.getInt(BYTES + (row * WIDTH + col) * Integer.BYTES);
                }
            }
            if (!edge || id == 0) { throw new AssertionError("Impact changed interior pick at " + x + "," + y); }
        }
        checkWaves(ring, still, BYTES, scene.tiles().size());
    }

    /** Require crests and troughs on the water itself, independent of foam, spray and reflections. */
    static void checkWaves(ByteBuffer a, ByteBuffer b, int bytes, int tiles) {
        int up = 0, down = 0;
        for (int i = 0; i < bytes; i += Integer.BYTES) {
            int id = a.getInt(bytes + i);
            if (id <= 0 || id > tiles || id != b.getInt(bytes + i)) { continue; }
            float dz = a.getFloat(2 * bytes + i) - b.getFloat(2 * bytes + i);
            if (!Float.isFinite(dz)) { throw new AssertionError("Invalid water depth"); }
            if (dz > 1e-6f) { up++; }
            if (dz < -1e-6f) { down++; }
        }
        if (Math.min(up, down) < 64) { throw new AssertionError("Missing water displacement " + up + "/" + down); }
        System.out.printf("Verified water displacement in %d rising and %d falling pixels%n", up, down);
    }

    private void checkSwell(BoardScene scene, BoardScene.Unit unit, UnitPlayback idle) {
        view.board().atmosphere(wind(.82f));
        present(scene, idle);
        frame(0);
        var units = view.units();
        int fixed = units.poseRevision();
        frame(1);
        if (units.poseRevision() != fixed) { throw new AssertionError("Swell moved grounded unit"); }

        var hull = unit.at(new BoardScene.Waypoint(START, 0, unit.location().facing()));
        present(scene.withUnits(List.of(hull)), idle);
        var first = frame(0);
        int tiles = scene.tiles().size();
        double initial = centerY(first, hull, tiles);
        int revision = units.poseRevision(), uploads = units.uploadedRuns();
        VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 1, 0);
        if (revision != units.poseRevision() || uploads != units.uploadedRuns()) {
            throw new AssertionError("Air clock moved a floating unit");
        }
        double min = initial, max = initial;
        for (int second = 1; second <= 5; second++) {
            var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 1, second);
            double y = centerY(pixels, hull, tiles);
            min = Math.min(min, y);
            max = Math.max(max, y);
        }
        if (max - min < 1 || centerY(frame(0), hull, tiles) != initial) {
            throw new AssertionError("Missing or unstable hull motion " + min + " to " + max);
        }
        var saved = view.board().switches();
        view.board().switches(saved.with(BoardSwitch.WATER_EFFECTS, false));
        try {
            var flat = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 1, 2);
            var rest = ByteBuffer.allocate(3 * BYTES).put(0, flat, 0, 3 * BYTES);
            int pose = units.poseRevision(), runs = units.uploadedRuns();
            var replay = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 1, 4);
            if (pose != units.poseRevision() || runs != units.uploadedRuns()
                  || !rest.equals(replay.slice(0, 3 * BYTES))) {
                throw new AssertionError("Disabled water effects still moved the hull or changed the surface");
            }
        } finally {
            view.board().switches(saved);
        }
        if (centerY(frame(0), hull, tiles) != initial) { throw new AssertionError("Swell failed to resume"); }
        System.out.printf("Verified %.2f px floating motion, bed support, separate clocks, picks and effects toggle%n",
              max - min);
    }

    /** Units take a click before the terrain does, so the wader's legs under the surface remain a target. */
    private void submerged(BoardCamera camera, BoardScene scene, BoardScene.Unit unit) {
        var board = view.board();
        // Keep the swell's wind and clock, so the calm-sea reflection that follows settles exactly as before.
        present(scene, new UnitPlayback());
        frame(0);
        var pose = view.units().posed(unit.id());
        float surface = BoardGeometry.waterZ(scene.tile(START)) - BoardRelief.metres(.5f);
        var geometry = new UnitPicking();
        var point = new Vector3();
        int below = 0;
        for (int y = 0; y < HEIGHT; y += 3) {
            for (int x = 0; x < WIDTH; x += 3) {
                var ray = VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT);
                float distance = geometry.distance(pose, ray);
                if (!Float.isFinite(distance) || ray.getEndPoint(point, (float) Math.sqrt(distance)).z >= surface) {
                    continue;
                }
                // The terrain pick stops at the water's surface, in front of the unit.
                var water = board.pick(x, y, WIDTH, HEIGHT);
                var pick = board.selection(x, y, WIDTH, HEIGHT);
                if (water == null || water.face() != null || water.distance() >= distance
                      || pick.entityId() != unit.id() || !START.equals(pick.coords())) {
                    throw new AssertionError("The water took a click on the submerged unit at " + x + "," + y + ": "
                          + pick + " behind " + water);
                }
                below++;
            }
        }
        if (below == 0) { throw new AssertionError("No click reached the unit below the water surface"); }
        System.out.printf("Verified %d clicks through the water surface on the submerged part of the unit%n", below);
    }

    private double centerY(ByteBuffer pixels, BoardScene.Unit unit, int tiles) {
        long sum = 0;
        int count = 0, sample = -1;
        for (int y = 1; y < HEIGHT - 1; y++) {
            for (int x = 1; x < WIDTH - 1; x++) {
                int offset = BYTES + (y * WIDTH + x) * Integer.BYTES;
                int id = pixels.getInt(offset);
                if (id <= tiles) { continue; }
                sum += y;
                count++;
                if (sample < 0 && VulkanModelUnitCheck.interior(pixels, offset, WIDTH, id)) {
                    sample = y * WIDTH + x;
                }
            }
        }
        if (sample < 0 || !unit.equals(view.board().pickUnit(sample % WIDTH, sample / WIDTH, WIDTH, HEIGHT))) {
            throw new AssertionError("Floating unit missed at " + sample);
        }
        return (double) sum / count;
    }

    /** An elevated piece casts no wake. Its mirror extends well below both its silhouette and the midday shadow. */
    private void reflection(BoardCamera camera, BoardScene scene, BoardScene.Unit unit) throws IOException {
        camera.setIsometric(false);
        camera.orbit(0, 76);
        camera.camera.zoom = 1.7f * BoardGeometry.width() / WIDTH;
        camera.center(BoardGeometry.center(START, 0));
        view.board().atmosphere(wind(0));
        // The preceding toggle restarts at full wind. Let that sea settle before testing the calm mirror.
        present(scene.withUnits(List.of()), new UnitPlayback());
        frame(0);
        frame(GpuOcean.TRANSITION_SECONDS);
        // Stay below the unit's contact shading even with reflections disabled.
        reflection(scene, unit, START, 1, 380, "near");
        // The token starts above the frame. Its shadow falls above the measured rows.
        camera.center(BoardGeometry.center(START, 0).add(0, -BoardRelief.metres(52), 0));
        reflection(scene, unit, START, 2, 270, "beyond");
        // At twelve degrees the ray to the base of a piece four levels up exceeds 110 metres.
        camera.tilt(2);
        camera.camera.zoom = 3.3f * BoardGeometry.width() / WIDTH;
        var far = new Coords(4, 2);
        camera.center(BoardGeometry.center(far, 0));
        reflection(scene, unit, far, 4, 375, "far");
    }

    private void reflection(BoardScene scene, BoardScene.Unit unit, Coords origin, int levels, int row,
          String name) throws IOException {
        var empty = scene.withUnits(List.of());
        var idle = new UnitPlayback();
        present(empty, idle);
        frame(0);
        var clear = capture(.5f, "unobstructed-" + name);
        var saved = view.board().switches();
        view.board().switches(saved.with(BoardSwitch.WATER_REFLECTIONS, false));
        var unreflected = capture(.5f, "no-reflections-" + name);
        var raised = unit.at(new BoardScene.Waypoint(origin, levels, unit.location().facing()));
        present(scene.withUnits(List.of(raised)), idle);
        frame(0);
        int start = row * WIDTH * Integer.BYTES;
        if (!unreflected.slice(start, BYTES - start).equals(frame(.5f).slice(start, BYTES - start))) {
            throw new AssertionError("Disabled reflections still show the " + name + " unit");
        }
        view.board().switches(saved);
        var mirrored = capture(.5f, "reflection-" + name);
        if (name.equals("beyond") && !clear.slice(BYTES, 2 * BYTES).equals(mirrored.slice(BYTES, 2 * BYTES))) {
            throw new AssertionError("The elevated piece must be outside the image");
        }
        int pixels = 0;
        for (int i = row * WIDTH * Integer.BYTES; i < BYTES; i += Integer.BYTES) {
            if (clear.getInt(BYTES + i) != mirrored.getInt(BYTES + i)
                  || clear.getInt(2 * BYTES + i) != mirrored.getInt(2 * BYTES + i)) {
                throw new AssertionError("Reflection changed depth or picking");
            }
            if (Math.abs((clear.get(i + 2) & 255) - (mirrored.get(i + 2) & 255)) > 5) { pixels++; }
        }
        if (pixels < 1000) { throw new AssertionError("Missing " + name + " reflection, only " + pixels + " pixels"); }
        present(empty, idle);
        frame(0);
        if (!clear.equals(frame(.5f))) { throw new AssertionError("Unit reflection survived removal"); }
        if (name.equals("near")) {
            var sensor = new BoardScene.Unit(unit.id(), -1, "", raised.location(), null, true, null, 2, false);
            present(scene.withUnits(List.of(sensor)), idle);
            var marked = frame(.5f);
            int visible = 0, changed = 0, id = scene.tiles().size() + 1;
            for (int i = 0; i < BYTES; i += Integer.BYTES) {
                if (marked.getInt(BYTES + i) == id) { visible++; }
                else if (marked.getInt(i) != clear.getInt(i)) { changed++; }
            }
            if (visible == 0 || changed != 0) {
                throw new AssertionError("Sensor pixels " + visible + " with " + changed + " reflected");
            }
        }
        System.out.printf("Verified %d %s reflection pixels, clear water after removal and stable picks%n",
              pixels, name);
    }

    private static int brightWater(ByteBuffer before, ByteBuffer after, int tiles) {
        if (!before.slice(BYTES, 2 * BYTES).equals(after.slice(BYTES, 2 * BYTES))) {
            throw new AssertionError("Wake changed water depth or IDs");
        }
        int count = 0, unit = 0;
        long foamX = 0, unitX = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            int id = before.getInt(BYTES + i);
            int x = i / Integer.BYTES % WIDTH;
            if (id > tiles) {
                unit++;
                unitX += x;
                continue;
            }
            if (id == 0) { continue; }
            // Foam raises the red channel above the underlying blue-green water.
            if ((after.get(i) & 255) - (before.get(i) & 255) > 12) {
                count++;
                foamX += x;
            }
        }
        if (unit == 0 && count < 64) { throw new AssertionError("Missing wake, only " + count + " bright pixels"); }
        // North-up camera and eastward wind. Surf must gather west of the stationary unit.
        if (unit > 0 && count >= 64 && foamX * unit >= unitX * count) { throw new AssertionError("Foam collected downwind"); }
        return count;
    }
}
