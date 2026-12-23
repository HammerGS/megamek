/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.HEIGHT;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.WIDTH;
import static org.lwjgl.vulkan.VK11.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import megamek.client.ui.toolkit.UiCursorCapture;
import megamek.common.board.Coords;
import org.lwjgl.glfw.GLFW;
import org.megamek.render.InstancePass;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.*;

/** Run a board preview through the real map source. Only the offscreen checks read pixels back. */
public final class VulkanBoardPreview {
    private VulkanBoardPreview() { }

    public static void main(String[] args) throws Exception {
        Path input = VulkanMapPreview.board(args[1]);
        long start = System.nanoTime();
        if (Boolean.getBoolean("checkSpace")) {
            VulkanSpaceCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            return;
        }
        if (Boolean.getBoolean("checkPrint")) {
            VulkanPrintCheck.verify(args[0], input.toFile());
            return;
        }
        if (Boolean.getBoolean("checkClient")) {
            VulkanClientCheck.verify(input.toFile(), args[0], Boolean.getBoolean("explicitOffsets"));
            return;
        }
        record Capture(VulkanUnitFixture fixture, GpuMapSource source) { }
        var capture = new FutureTask<>(() -> {
            if (System.getProperty("megamek.vulkan.unitFixture") != null) {
                return new Capture(VulkanUnitFixture.capture(input.toFile()), null);
            }
            var source = VulkanAuthoredCheck.collapse() ? VulkanAuthoredCheck.collapsed(input.toFile())
                  : VulkanMapPreview.open(input.toFile());
            if (Boolean.getBoolean("checkUi")) {
                var tiles = source.takeFrame().scene().tiles();
                var tile = tiles.stream().filter(t -> t.cover().structure() > 0).findFirst().orElse(tiles.getFirst());
                source.setHover(tile.coords());
                source.refresh();
                return new Capture(new VulkanUnitFixture(source.takeFrame()), source);
            }
            try (source) { return new Capture(new VulkanUnitFixture(source.takeFrame()), null); }
        });
        SwingUtilities.invokeAndWait(capture);
        var captured = capture.get();
        var fixture = captured.fixture();
        var scene = fixture.initial();
        long loaded = System.nanoTime();
        System.out.printf("Board %s, %dx%d, %d features, load %.1f ms%n", input.getFileName(), scene.width(),
              scene.height(), scene.tiles().stream().mapToInt(tile -> tile.features().size()).sum(), (loaded - start) / 1e6);
        boolean visible = Boolean.getBoolean("showWindow");
        boolean updates = Boolean.getBoolean("checkUpdates");
        boolean game = Boolean.getBoolean("checkGame");
        boolean present = visible || updates || game || Boolean.getBoolean("present");
        boolean eid = Boolean.getBoolean("eid");
        try (var source = captured.source();
              var window = present ? VulkanWindow.standalone("MegaMek", WIDTH, HEIGHT, false) : null) {
            if (game) {
                VulkanGameCheck.verify(fixture, args[0], window, Boolean.getBoolean("explicitOffsets"));
                return;
            }
            if (updates) {
                VulkanPlantingCheck.verify();
                VulkanPlantingCheck.colonies();
                VulkanUnitSizeCheck.verify();
                VulkanFlagCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
                VulkanTreeShadowCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
                VulkanPlacedWindCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
                VulkanWakeCheck.verifyModel(args[0], Boolean.getBoolean("explicitOffsets"), fixture);
                VulkanRailCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
                VulkanEditorCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
                VulkanStrokeCheck.verify(args[0], window, Boolean.getBoolean("explicitOffsets"));
                VulkanUpdateCheck.verify(fixture, args[0], window, Boolean.getBoolean("explicitOffsets"));
                return;
            }
            var camera = VulkanMapPreview.camera(scene, window, 1);
            camera.reset(scene);
            String airless = System.getProperty("checkAirless", "");
            if (!airless.isEmpty()) {
                VulkanPlantingCheck.verify();
                String[] xy = airless.split(",");
                var at = new Coords(Integer.parseInt(xy[0]) - 1, Integer.parseInt(xy[1]) - 1);
                VulkanAirlessCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"), camera, fixture.start(), at);
                return;
            }
            int cycles = Integer.getInteger("checkLifetime", 0);
            if (cycles > 0) {
                VulkanLifetimeCheck.verify(args[0], camera, () -> prepare(fixture, camera), cycles);
                return;
            }
            var mode = present ? VulkanTarget.Mode.DISPLAY : VulkanTarget.Mode.READBACK;
            String name = input.getFileName().toString();
            if (Boolean.getBoolean("checkFireIce")) {
                VulkanFireIceCheck.prepare(camera, scene, name, present);
            }
            boolean wind = !present && Boolean.getBoolean("checkWeather") && name.endsWith("Kozice Valley (CDS).board");
            boolean edges = visible || eid || wind || Boolean.getBoolean("checkSmaa")
                  || Boolean.getBoolean("checkScale") || Boolean.getBoolean("checkNormals");
            VulkanBoardSession.run(args[0], window, mode, camera, ignored -> prepare(fixture, camera),
                  edges, Boolean.getBoolean("explicitOffsets"), null, view -> {
                      if (present) {
                          view.board().eid(eid);
                          present(view, camera, fixture, visible);
                      } else {
                          verify(view, camera, fixture, name, eid, source, wind);
                      }
                      return false;
                  });
        }
        if (Boolean.getBoolean("checkWeather")) {
            VulkanFlagCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanTreeShadowCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanPlacedWindCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanCanopyCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanColonyCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanCrystalCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanVentCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanFungalGroundCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanMineralGroundCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanMaterialCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanTundraCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanIceCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanWakeCheck.verify(args[0], Boolean.getBoolean("explicitOffsets"));
            VulkanSprayCheck.verify(args[0]);
            VulkanWeatherCheck.verify(args[0]);
        }
    }

    static BoardAtmosphere.Settings lighting(BoardAtmosphere.Settings sky) {
        // Each live window samples a time in the scenario's daylight range. Pin only the diagnostic clock
        // so comparisons across drivers see the same sun, shadows and water reflections.
        String hour = System.getProperty("megamek.vulkan.profileHour");
        String exposure = System.getProperty("megamek.vulkan.profileExposure");
        var fixed = new BoardAtmosphere.Settings(hour == null ? BoardAtmosphere.DEFAULTS.hour() : Float.parseFloat(hour),
              sky.clouds(), sky.fog(), sky.groundLayerHeight(), sky.haze(),
              exposure == null ? sky.exposure() : Float.parseFloat(exposure), sky.effects(), sky.pressure(),
              sky.temperature(), sky.moonlight(), sky.taint(), sky.gravity());
        System.out.printf("Lighting at %.2f h, exposure %.2f EV%n", fixed.hour(), fixed.exposure());
        return fixed;
    }

    private static VulkanScene.Revision prepare(VulkanUnitFixture fixture, BoardCamera camera) {
        long start = System.nanoTime();
        var scene = fixture.initial();
        var revision = new VulkanScene.Load(scene, camera, lighting(fixture.start().scenarioAtmosphere())).build();
        if (VulkanAuthoredCheck.enabled()) { VulkanAuthoredCheck.verify(revision.picking()); }
        var geometry = revision.batch();
        long prepared = System.nanoTime();
        var atlas = revision.textures().atlas();
        int layers = revision.textures().layers() + (atlas == null ? 0 : atlas.layers());
        int placements = 0;
        for (int i = 2; i < geometry.jobs().length; i += InstancePass.JOB_WORDS) { placements += geometry.jobs()[i]; }
        System.out.printf("Prepared %d surfaces, %d triangles, %d placements, %d commands, %d materials (%d cached) in %.1f ms%n",
              revision.picking().surfaces().size(), geometry.indices().length / 3,
              placements, geometry.commands().length / InstancePass.COMMAND_WORDS, layers,
              revision.textures().cachedLayers(), (prepared - start) / 1e6);
        if (revision.picking().surfaces().size() != scene.tiles().size()) {
            throw new AssertionError("Incomplete board revision");
        }
        return revision;
    }

    private static void verify(VulkanBoardSession view, BoardCamera camera, VulkanUnitFixture fixture,
          String name, boolean eid, GpuMapSource source, boolean wind) throws IOException {
        var scene = fixture.before();
        var gpu = view.gpu();
        var target = view.target();
        var commands = view.commands();
        var board = view.board();
        try (var readback = new VulkanBuffer(gpu, target.readbackBytes(),
              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var path = Path.of("captures", gpu.name().replaceAll("[^A-Za-z0-9-]+", "-"));
            if (System.getProperty("megamek.vulkan.width") != null) { path = path.resolve(WIDTH + "x" + HEIGHT); }
            Files.createDirectories(path);
            if (Boolean.getBoolean("checkNight")) {
                night(view, readback, camera, path);
                return;
            }
            if (Boolean.getBoolean("checkStorm")) {
                VulkanStormCheck.verify(view, readback, camera, path);
                return;
            }
            if (Boolean.getBoolean("checkFireIce")) {
                new VulkanFireIceCheck(view, readback, camera, path).verify();
                camera.reset(scene);
            }
            if (fixture.movement() != null) {
                VulkanUnitCheck.verify(view, readback, fixture, camera, path, name);
                fixture.bay().verify(view, readback, camera, path, name);
                return;
            }
            if (Boolean.getBoolean("checkUi")) {
                VulkanUiCheck.verify(view, readback, path.resolve(name + "-card.png"), fixture.start().tooltip());
                VulkanUiCheck.ruler(view, camera, source, readback, path.resolve(name + "-ruler.png"));
            }
            if (VulkanAuthoredCheck.enabled()) {
                VulkanAuthoredCheck.capture(view, readback, camera, path);
                camera.reset(scene);
            }
            for (String center : System.getProperty("checkCover", "").split(";")) {
                if (center.isBlank()) { continue; }
                String[] xy = center.split(",");
                var at = new Coords(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]));
                cover(view, readback, camera, at, path.resolve(name + "-cover-" + at.getBoardNum() + ".png"));
                camera.reset(scene);
            }
            String field = System.getProperty("checkScatter", "");
            if (!field.isBlank()) {
                String[] xy = field.split(",");
                // Isolate authored shrubs and stones. A leaning grass tip is neither a shrub nor a stone.
                board.setGrass(false, 1);
                scatter(view, readback, camera, new Coords(Integer.parseInt(xy[0]), Integer.parseInt(xy[1])),
                      path.resolve(name + "-field.png"));
                board.setGrass(true, 1);
                camera.reset(scene);
            }
            profile(gpu, board, target, commands, "iso", null);
            capture(board, target, commands, readback, scene, camera, path.resolve(name + "-iso.png"));
            String relief = System.getProperty("checkRelief", "");
            if (!relief.isEmpty()) {
                var xy = relief.split(",");
                var at = new Coords(Integer.parseInt(xy[0]) - 1, Integer.parseInt(xy[1]) - 1);
                VulkanNormalsCheck.verifyRelief(view, readback, camera, path, name, at);
            }
            if (Boolean.getBoolean("checkNormals")) {
                VulkanNormalsCheck.verify(view, readback, camera, path, name);
                VulkanOcclusionCheck.verify(view, readback, camera, path, name);
            }
            if (Boolean.getBoolean("checkScale")) {
                VulkanScaleCheck.verify(view, readback, camera, path, name);
                profileScale(view, "iso");
            }
            if (Boolean.getBoolean("checkSmaa")) {
                VulkanSmaaCheck.verify(view, readback, camera, path, name);
                if (Integer.getInteger("profileFrames", 0) > 0) {
                    board.antiAliasing(true);
                    profile(gpu, board, target, commands, "iso-smaa", null);
                    board.antiAliasing(false);
                }
            }
            if (Boolean.getBoolean("checkFlight")) {
                flight(view, readback, scene, camera, path.resolve(name + "-flight.png"));
            }
            if (eid) {
                VulkanEidCheck.verify(board, target, commands, readback, scene, camera, path, name);
            }
            camera.setTactical(true, scene);
            camera.fit(scene);
            profile(gpu, board, target, commands, "top", null);
            if (Boolean.getBoolean("checkScale")) { profileScale(view, "top"); }
            capture(board, target, commands, readback, scene, camera, path.resolve(name + "-top.png"));
            if (Boolean.getBoolean("checkUi")) {
                VulkanUiCheck.tactical(view, readback, camera, path.resolve(name + "-tactical.png"));
            }
            if (Boolean.getBoolean("checkLevels")) {
                sweep(board, target, commands, readback, scene, camera, path, name);
                camera.setIsometric(true);
                profile(gpu, board, target, commands, "orbit", camera);
            }
            if (eid && Integer.getInteger("profileFrames", 0) > 0) {
                board.eid(true);
                camera.reset(scene);
                profile(gpu, board, target, commands, "eid-orbit", camera);
            }
            // Profiling advances wind, waves and cloud drift. Finish every fixed-clock capture first.
            if (Boolean.getBoolean("checkWeather")) {
                VulkanSkyCheck.verify(view, readback);
                board.eid(false);
                camera.setTactical(false, scene);
                camera.reset(scene);
                board.depthCues(true);
                board.vignette(true);
                save(render(board, target, commands, readback, 0), path.resolve(name + "-lens.png"));
                profile(gpu, board, target, commands, "lens", null);
                board.depthCues(false);
                board.vignette(false);
                record Weather(String label, BoardAtmosphere.Settings sky) { }
                var views = List.of(
                      new Weather("sand", new BoardAtmosphere.Settings(13, 0, 0, 3, 0, 0,
                            new BoardAtmosphere.Effects(0, 0, 0, 1, 0, .7f, 45))),
                      new Weather("fog", new BoardAtmosphere.Settings(13, 0, 1, 3, 0, 0,
                            new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .7f, 45))),
                      new Weather("clouds", VulkanWeatherCheck.CLOUDS));
                for (var weather : views) {
                    board.atmosphere(weather.sky());
                    save(render(board, target, commands, readback, 0), path.resolve(name + "-" + weather.label() + ".png"));
                }
                // Compare clear and overcast with the same liquid clock above. Also capture a settled gale,
                // then settle each profiled wind so changing the sample count never changes the sea state.
                if (board.snapshotPixels() > 0) {
                    save(render(board, target, commands, readback, 0, GpuOcean.TRANSITION_SECONDS),
                          path.resolve(name + "-gale.png"));
                }
                if (Integer.getInteger("profileFrames", 0) > 0) {
                    for (var weather : views) {
                        board.atmosphere(weather.sky());
                        render(board, target, commands, readback, 0);
                        render(board, target, commands, readback, 0, GpuOcean.TRANSITION_SECONDS);
                        profile(gpu, board, target, commands, weather.label(), null);
                    }
                }
                VulkanDepthCuesCheck.verify(view, camera, readback, eid);
                if (wind) { new VulkanTreeWindCheck(view, readback).verify(camera); }
            }
        }
    }

    /** Industrial Park 1 has both neutral roofs and warm emissive windows beside the green settling pools. */
    private static void night(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path) throws IOException {
        var board = view.board();
        camera.setPerspective(false);
        camera.look(BoardGeometry.center(new Coords(7, 7), 0), 6 * BoardGeometry.width() / WIDTH);
        int count = WIDTH * HEIGHT;
        ByteBuffer geometry = null;
        float previousCool = 0;
        for (float hour : new float[] { 13, 18, 18.5f, 19, 0, 5, 5.5f, 6, 13 }) {
            var sky = new BoardAtmosphere.Settings(hour, 0, 0, 2, 0, 0);
            board.atmosphere(sky);
            var pixels = render(board, view.target(), view.commands(), readback, 0);
            var hits = pixels.slice(4 * count, 8 * count);
            if (geometry == null) { geometry = ByteBuffer.allocate(hits.remaining()).put(hits).flip(); }
            else if (!geometry.equals(hits)) { throw new AssertionError("Time changed board geometry"); }
            int dim = 0, cool = 0, lit = 0;
            for (int i = 0; i < 4 * count; i += 4) {
                int r = pixels.get(i) & 255, g = pixels.get(i + 1) & 255, b = pixels.get(i + 2) & 255;
                if (r > 215 && g > 200 && b + 25 < r) { lit++; }
                if (g < 30 || g > 95 || Math.abs(r - g) > 15) { continue; }
                dim++;
                if (b > r + 3) { cool++; }
            }
            System.out.printf("Hour %.1f, rod share %.3f, %d/%d cool midtones and %d warm lights%n",
                  hour, BoardAtmosphere.lighting(sky).nightVision(true), cool, dim, lit);
            save(pixels, path.resolve("industrial-%02d%02d.png".formatted((int) hour, Math.round(hour * 60) % 60)));
            if (dim == 0) { throw new AssertionError("No midtones in the night vision fixture"); }
            float fraction = (float) cool / dim;
            if ((hour == 18.5f || hour == 19) && fraction <= previousCool
                  || (hour == 5.5f || hour == 6) && fraction >= previousCool) {
                throw new AssertionError("Night vision reversed or stalled at " + hour);
            }
            previousCool = fraction;
            if (hour == 0 && (cool < dim / 3 || lit < 20)) {
                throw new AssertionError("Expected cool night terrain and warm building lights");
            }
        }
    }

    /** Animated pool highlights follow the shared wetness field. They must not move the picking surface. */
    private static void wetland(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Coords at, Path file)
          throws IOException {
        var board = view.board();
        var scene = board.scene();
        var tile = scene.tile(at);
        camera.setIsometric(false);
        camera.camera.zoom = .06f;
        camera.center(BoardGeometry.center(at, tile.elevation()));
        camera.setTactical(true, scene);
        int id = VulkanScene.id(scene, at);
        int bytes = WIDTH * HEIGHT * 4;
        var frame = render(board, view.target(), view.commands(), readback, 0);
        save(frame, file);
        var before = ByteBuffer.allocate(bytes * 3).order(frame.order()).put(0, frame, 0, bytes * 3);
        var later = render(board, view.target(), view.commands(), readback, 3.25f);
        int wet = 0, dry = 0, ripples = 0, movingDry = 0;
        var point = new Vector3();
        float metre = BoardRelief.metres(1);
        int radius = Math.min(Math.min(WIDTH, HEIGHT) / 2, (int) (.30f * BoardGeometry.width() / camera.camera.zoom));
        for (int y = HEIGHT / 2 - radius; y < HEIGHT / 2 + radius; y += 2) {
            for (int x = WIDTH / 2 - radius; x < WIDTH / 2 + radius; x += 2) {
                int p = 4 * (y * WIDTH + x);
                if (before.getInt(bytes + p) != id) { continue; }
                if (later.getInt(bytes + p) != id || before.getInt(2 * bytes + p) != later.getInt(2 * bytes + p)) {
                    throw new AssertionError("Pool motion changed terrain geometry at " + at);
                }
                point.set((2f * x + 1) / WIDTH - 1, 1 - (2f * y + 1) / HEIGHT, 0).prj(camera.camera.invProjectionView);
                float mask = BoardBiome.wetness(point.x / metre, point.y / metre);
                boolean changed = before.getInt(p) != later.getInt(p);
                if (mask < .36f) {
                    wet++;
                    if (changed) { ripples++; }
                } else if (mask > .55f) {
                    dry++;
                    if (changed) { movingDry++; }
                }
            }
        }
        System.out.printf("Wetland %s at %s, moving pixels in pools %d/%d and on banks %d/%d%n",
              BoardBiome.kind(tile), at, ripples, wet, movingDry, dry);
        if (ripples < 10 || dry < 100 || movingDry > 0) { throw new AssertionError("Wetland ripple mask at " + at); }
        var replay = render(board, view.target(), view.commands(), readback, 0);
        if (before.mismatch(replay.slice(0, bytes * 3)) != -1) { throw new AssertionError("Unstable wetland replay"); }
        camera.setTactical(false, scene);
        var hit = board.pick(WIDTH / 2, HEIGHT / 2, WIDTH, HEIGHT);
        if (hit == null || hit.face() == null || !at.equals(hit.coords())) { throw new AssertionError("Wetland pick"); }
    }

    /** Compare a planted hex to the same camera without vegetation. Use interior samples away from adjoining props. */
    private static void cover(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Coords at, Path file)
          throws IOException {
        var board = view.board();
        var scene = board.scene();
        var tile = scene.tile(at);
        var biome = BoardBiome.kind(tile);
        if (biome == BoardScene.Biome.MARSH || biome == BoardScene.Biome.QUICKSAND) {
            wetland(view, readback, camera, at, file);
            if (biome == BoardScene.Biome.MARSH) {
                Path reeds = file.resolveSibling(file.getFileName().toString().replace(".png", "-sedge.png"));
                new VulkanSedgeCheck(view, readback, camera, at).verify(reeds);
            }
            return;
        }
        boolean tussocks = biome == BoardScene.Biome.TUNDRA;
        boolean crops = biome == BoardScene.Biome.FIELD;
        if (!GroundCoverPlan.grows(tile)) { throw new AssertionError("Expected growing ground at " + at); }
        camera.setIsometric(false);
        // At 118 pixels a tussock is visible but ordinary grass is not.
        camera.camera.zoom = tussocks ? BoardGeometry.width() / 118 : .06f;
        camera.center(BoardGeometry.center(at, tile.elevation()));
        var frame = render(board, view.target(), view.commands(), readback, 0);
        int maps = board.coverRedraws();
        if (maps == 0) { throw new AssertionError("Missing ground map"); }
        save(frame, file);
        int bytes = WIDTH * HEIGHT * 4;
        var planted = ByteBuffer.allocate(bytes * 3).order(frame.order()).put(0, frame, 0, bytes * 3);
        profile(view.gpu(), board, view.target(), view.commands(), "cover-" + at.getBoardNum(), null);
        int id = VulkanScene.id(scene, at);
        int radius = Math.min(Math.min(WIDTH, HEIGHT) / 2, (int) (.20f * BoardGeometry.width() / camera.camera.zoom));
        float minimum = crops ? .4f * BoardGeometry.level() / (camera.camera.far - camera.camera.near) : 4 * Math.ulp(1f);
        camera.setTactical(true, scene);
        var bare = render(board, view.target(), view.commands(), readback, 0);
        camera.setTactical(false, scene);
        var blades = new BitSet();
        int samples = 0;
        for (int dy = -radius; dy < radius; dy++) {
            for (int dx = -radius; dx < radius; dx++) {
                if (dx * dx + dy * dy > radius * radius) { continue; }
                int x = WIDTH / 2 + dx, y = HEIGHT / 2 + dy, p = 4 * (y * WIDTH + x);
                if (bare.getInt(bytes + p) != id) { continue; }
                if (planted.getInt(bytes + p) != id) { throw new AssertionError("Lost ground ID under cover"); }
                float z = planted.getFloat(2 * bytes + p);
                if (!Float.isFinite(z)) { throw new AssertionError("Invalid cover depth"); }
                if (z <= bare.getFloat(2 * bytes + p) + minimum) { continue; }
                blades.set(y * WIDTH + x);
                if (samples++ % 1024 == 0) {
                    var hit = board.pick(x, y, WIDTH, HEIGHT);
                    if (hit == null || hit.face() == null || !hit.coords().equals(at)) {
                        throw new AssertionError("Cover obscured ground pick at " + x + "," + y);
                    }
                }
            }
        }
        if (samples < 16) { throw new AssertionError("Missing " + biome + " cover at " + at + " (" + samples + ")"); }
        var restored = render(board, view.target(), view.commands(), readback, 0);
        if (board.coverRedraws() != maps || planted.mismatch(restored.slice(0, bytes * 3)) != -1) {
            throw new AssertionError("Unchanged cover was rebuilt or changed after tactical view");
        }
        if (!tussocks) {
            var before = board.switches();
            // Relight an unchanged blade template. A density change below tests the geometry separately.
            var option = BoardSwitch.DETAILED_SKY;
            board.switches(before.with(option, !before.on(option)));
            var relit = render(board, view.target(), view.commands(), readback, 0);
            if (board.coverRedraws() != maps
                  || planted.slice(bytes, 2 * bytes).mismatch(relit.slice(bytes, 2 * bytes)) != -1) {
                throw new AssertionError("Changing " + option + " disturbed the cover map, IDs or depth");
            }
            long changed = blades.stream().filter(p -> planted.getInt(p * 4) != relit.getInt(p * 4)).count();
            if (changed == 0) { throw new AssertionError("Changing " + option + " did not relight any blades"); }
            System.out.printf("Verified %s relit %d blade pixels at %s with identical IDs and depth%n", option, changed, at);
            var density = crops ? BoardSwitch.CROP_SHARE : BoardSwitch.MEADOW_SHARE;
            board.switches(before.with(density, 0).with(BoardSwitch.TERRAIN_ANISOTROPY, 1));
            var reduced = render(board, view.target(), view.commands(), readback, 0);
            int cleared = 0;
            for (int offset = 0; offset < bytes; offset += 4) {
                if (reduced.getInt(bytes + offset) == id && planted.getInt(bytes + offset) == id
                      && planted.getFloat(2 * bytes + offset) > reduced.getFloat(2 * bytes + offset) + minimum) {
                    cleared++;
                }
            }
            if (cleared < 16) { throw new AssertionError("Changing " + density + " left the plants in place"); }
            board.switches(before);
            var resumed = render(board, view.target(), view.commands(), readback, 0);
            if (planted.mismatch(resumed.slice(0, bytes * 3)) != -1) {
                throw new AssertionError("Restoring cover and filtering changed the board");
            }
        }
        float metre = BoardRelief.metres(1);
        var kind = crops ? BoardFields.crop(BoardFields.code(BoardFields.parcel(BoardGeometry.centerX(at) / metre,
              BoardGeometry.centerY(at) / metre))).name() : tussocks ? "TUSSOCK" : "GRASS";
        System.out.printf("Verified %d %s pixels at %s, stable ground picks and reuse of map %d%n", samples, kind, at, maps);
        coverTransition(view, planted, readback, camera, at);
        if (crops) { fieldFade(view, readback, camera, at, id); }
    }

    /** Compare the template handoff to equally small zoom steps on either side, at a frozen clock. */
    private static void coverTransition(VulkanBoardSession view, ByteBuffer previous, VulkanBuffer readback,
          BoardCamera camera, Coords at) {
        var board = view.board();
        var center = BoardGeometry.center(at, board.scene().tile(at).elevation());
        int radius = Math.min(Math.min(WIDTH, HEIGHT) / 2, 100);
        for (int step = -3; step <= 3; step += 2) {
            camera.camera.zoom = BoardGeometry.width() / (GroundCoverPlan.FINE_START + step * .001f);
            camera.center(center);
            var current = render(board, view.target(), view.commands(), readback, 0);
            int changed = 0;
            for (int y = HEIGHT / 2 - radius; y < HEIGHT / 2 + radius; y++) {
                for (int x = WIDTH / 2 - radius; x < WIDTH / 2 + radius; x++) {
                    int p = (y * WIDTH + x) * 4;
                    for (int c = 0; c < 3; c++) {
                        if (Math.abs((previous.get(p + c) & 255) - (current.get(p + c) & 255)) > 8) {
                            changed++;
                            break;
                        }
                    }
                }
            }
            if (step != -3) {
                System.out.printf("Cover transition %s step %+d: %d changed pixels%n", at, step, changed);
                if (changed > radius * radius / 25) { throw new AssertionError("Cover popped at " + at); }
            }
            previous.put(0, current, 0, WIDTH * HEIGHT * 4);
        }
    }

    /** At the far end of the handoff the crop colour has to come from the ground alone. */
    private static void fieldFade(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Coords at, int id) {
        var board = view.board();
        var scene = board.scene();
        int bytes = WIDTH * HEIGHT * 4;
        int maps = board.coverRedraws();
        float width = GpuBiomeVegetation.CROP_FADE[0] - 1;
        camera.camera.zoom = BoardGeometry.width() / width;
        camera.center(BoardGeometry.center(at, scene.tile(at).elevation()));
        var far = render(board, view.target(), view.commands(), readback, 0);
        if (maps != board.coverRedraws()) { throw new AssertionError("Rebuilt a distant ground map"); }
        var on = ByteBuffer.allocate(bytes * 3).order(far.order()).put(0, far, 0, bytes * 3);
        camera.setTactical(true, scene);
        var off = render(board, view.target(), view.commands(), readback, 0);
        camera.setTactical(false, scene);
        int n = 0, red = 0, green = 0, plants = 0;
        int span = (int) (.14f * width);
        int[] canopy = new int[(2 * span + 1) * (2 * span + 1)];
        for (int y = HEIGHT / 2 - span; y <= HEIGHT / 2 + span; y++) {
            for (int x = WIDTH / 2 - span; x <= WIDTH / 2 + span; x++) {
                int p = (y * WIDTH + x) * 4;
                if (off.getInt(bytes + p) != id) { continue; }
                if (on.getInt(bytes + p) != id || on.getInt(2 * bytes + p) != off.getInt(2 * bytes + p)) {
                    throw new AssertionError("Geometry remained after crop fade at " + at);
                }
                n++;
                red += on.get(p) & 255;
                green += on.get(p + 1) & 255;
                // Exclude grassy headlands. At this zoom the canopy reaches full strength 4.1 m into a parcel.
                var point = VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT).origin.scl(1 / BoardRelief.metres(1));
                if (plantedInterior(point.x, point.y)) { canopy[plants++] = p; }
            }
        }
        if (n == 0) { throw new AssertionError("No distant crop samples at " + at); }
        System.out.printf("Distant crop %s at %.0f pixels/hex, %d ground pixels, mean RG %d/%d%n",
              at, width, n, red / n, green / n);
        if (plants == 0) { throw new AssertionError("Choose a field away from the headland at " + at); }
        fieldWind(view, readback, at, on, Arrays.copyOf(canopy, plants));
    }

    private static boolean plantedInterior(float x, float y) {
        // Parcels are convex. If all four corners belong to one, the whole square is planted.
        long parcel = BoardFields.parcel(x - 4.2f, y - 4.2f);
        return parcel == BoardFields.parcel(x + 4.2f, y - 4.2f)
              && parcel == BoardFields.parcel(x - 4.2f, y + 4.2f)
              && parcel == BoardFields.parcel(x + 4.2f, y + 4.2f);
    }

    /** Only the canopy lighting can move. Hold water, sun and the clear sky fixed through both wind phases. */
    private static void fieldWind(VulkanBoardSession view, VulkanBuffer readback, Coords at, ByteBuffer ground,
          int[] canopy) {
        var board = view.board();
        var original = board.backdrop();
        int bytes = WIDTH * HEIGHT * 4;
        try {
            for (float wind : new float[] { 0, .8f }) {
                board.atmosphere(new BoardAtmosphere.Settings(10, 0, 0, 3, 0, 0,
                      new BoardAtmosphere.Effects(0, 0, 0, 0, 0, wind, 60)));
                int changed = 0;
                for (int phase = 0; phase < 2; phase++) {
                    var image = render(board, view.target(), view.commands(), readback, 1 + phase, 0);
                    for (int p : canopy) {
                        if (image.getInt(p + bytes) != ground.getInt(p + bytes)
                              || image.getInt(p + 2 * bytes) != ground.getInt(p + 2 * bytes)) {
                            throw new AssertionError("Wind changed field ownership or depth at " + at);
                        }
                        if (phase == 0) { ground.putInt(p, image.getInt(p)); }
                        else if (ground.getInt(p) != image.getInt(p)) { changed++; }
                    }
                }
                if (wind == 0 && changed != 0) { throw new AssertionError("Distant crops moved in calm air at " + at); }
                if (wind > 0) {
                    if (changed * 4 < canopy.length) { throw new AssertionError("Static distant crops at " + at); }
                    System.out.printf("Verified distant crops at %s, %d/%d pixels moved only in wind with stable depth and IDs%n",
                          at, changed, canopy.length);
                }
            }
        } finally {
            board.atmosphere(original);
        }
    }

    /** Use a fixed close-up at zoom .06. Tactical removes dressing without changing the top-down projection. */
    private static void scatter(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Coords at, Path file)
          throws IOException {
        var board = view.board();
        var scene = board.scene();
        var tile = scene.tile(at);
        if (!BoardScatter.allowed(tile)) { throw new AssertionError("Expected open ground at " + at); }
        camera.setIsometric(false);
        camera.camera.zoom = .06f;
        camera.center(BoardGeometry.center(at, tile.elevation()));
        int bytes = WIDTH * HEIGHT * 4;
        var frame = render(board, view.target(), view.commands(), readback, 0);
        save(frame, file);
        var close = ByteBuffer.allocate(bytes * 3).order(frame.order()).put(0, frame, 0, bytes * 3);
        camera.setTactical(true, scene);
        var bare = render(board, view.target(), view.commands(), readback, 0);
        int id = VulkanScene.id(scene, at), leaves = 0, stones = 0, shaded = 0;
        for (int y = 4; y < HEIGHT; y += 8) {
            for (int x = 4; x < WIDTH; x += 8) {
                int i = (y * WIDTH + x) * 4;
                if (bare.getInt(bytes + i) != id) { continue; }
                float z = close.getFloat(2 * bytes + i);
                float ground = bare.getFloat(2 * bytes + i);
                if (z == ground && close.getInt(bytes + i) == id) {
                    // Same receiver in the two views. Only a caster above it can darken the terrain.
                    if ((bare.get(i + 1) & 255) - (close.get(i + 1) & 255) > 8) { shaded++; }
                    continue;
                }
                if (z <= ground + 4 * Math.ulp(1f)) { continue; }
                var hit = board.pick(x, y, WIDTH, HEIGHT);
                if (close.getInt(bytes + i) != id || hit == null || !hit.coords().equals(at) || hit.face() == null) {
                    throw new AssertionError("Lost field owner at " + x + "," + y + ": " + hit);
                }
                var ray = VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT);
                var hitPoint = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance()));
                float surface = depth(camera, hitPoint.cpy());
                if (hit.face().scatter()) {
                    // Relief stones, unlike captured rocks, are part of the canonical support mesh.
                    if (Math.abs(z - surface) <= 4 * Math.ulp(1f)) { stones++; }
                    continue;
                }
                if (z <= surface + 4 * Math.ulp(1f)) { throw new AssertionError("Scatter intercepted a ground pick"); }
                if (BoardRelief.fieldAllowed(tile)) {
                    leaves++;
                    continue;
                }
                // Check interiors near authored centres. Leaf colour and shadow coverage change with the light.
                float dx = (hitPoint.x - BoardGeometry.centerX(at)) / BoardGeometry.hexScale();
                float dy = (hitPoint.y - BoardGeometry.centerY(at)) / BoardGeometry.hexScale();
                for (var feature : tile.features()) {
                    if (feature.kind() != BoardScene.FeatureKind.SCATTER
                          || Math.hypot(dx - feature.x(), dy - feature.y()) > 1.5 * feature.scale()) { continue; }
                    if (BoardScatter.stone(feature.asset())) { stones++; }
                    if (feature.asset().equals("scatter-plant")) { leaves++; }
                    break;
                }
            }
        }
        if (leaves == 0 || stones == 0 || shaded == 0) {
            throw new AssertionError("Field samples: " + leaves + " leaves, " + stones + " stones, " + shaded + " shadows");
        }
        camera.setTactical(false, scene);
        var restored = render(board, view.target(), view.commands(), readback, 0);
        if (close.mismatch(restored.slice(0, bytes * 3)) >= 0) {
            throw new AssertionError("Field changed after tactical view");
        }
        System.out.printf("Verified %d shrub, %d stone and %d shadow samples at %s, stable picks and tactical return%n",
              leaves, stones, shaded, at);
    }

    private static void flight(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene, BoardCamera camera,
          Path file) throws IOException {
        var orbit = camera.camera.combined.val.clone();
        camera.setFirstPerson(true);
        flightStart(camera);
        profile(view.gpu(), view.board(), view.target(), view.commands(), "flight", null);
        capture(view.board(), view.target(), view.commands(), readback, scene, camera, file);
        if (Boolean.getBoolean("checkLevels")) {
            var transition = new KitTransition(WIDTH, HEIGHT);
            int changed = 0;
            // Keep the water at the initial pose so the depth comparison isolates the changing model detail.
            // Only the eye moves. The saved orbit's zoom stays fixed, so using it for detail cannot pass.
            for (int replay = 0; replay < 2; replay++) {
                if (replay != 0) {
                    camera.setFirstPerson(false);
                    camera.setFirstPerson(true);
                    flightStart(camera);
                    render(view.board(), view.target(), view.commands(), readback, 0);
                }
                camera.fly(1, 0, 0, camera.camera.distance() * .3f);
                for (int i = 0; i <= 4; i += replay == 0 ? 4 : 1) {
                    float progress = i * .25f;
                    var pixels = render(view.board(), view.target(), view.commands(), readback,
                          1 + TreeLod.DISSOLVE * progress, 0);
                    if (replay == 0) {
                        transition.endpoint(pixels);
                    } else {
                        changed = transition.check(pixels, progress);
                    }
                }
            }
            // A fixed flight need not cross a visible threshold on every map or framebuffer size.
            String name = file.getFileName().toString();
            if (changed == 0 && WIDTH == 1440 && HEIGHT == 960 && (name.equals("16x17 Industrial Park 1.board-flight.png")
                  || name.equals("16x17 Nebraska South Orchard.board-flight.png"))) {
                throw new AssertionError("No detail transition during forward flight at fixed orbit zoom");
            }
            System.out.printf("Flight at fixed orbit zoom changed %d detail pixels%n", changed);
        }
        camera.setFirstPerson(false);
        if (!Arrays.equals(orbit, camera.camera.combined.val)) {
            throw new AssertionError("Leaving flight changed the orbit pose");
        }

        // Descend through the centre of a flat tile in one step. The eye must stop above the displayed surface.
        var tile = scene.tiles().stream().filter(t -> !t.backdrop().present() && t.features().isEmpty()
              && !t.liquid().present() && !t.frozen()).findFirst().orElse(null);
        if (tile == null) { return; }
        camera.setIsometric(false);
        camera.center(BoardGeometry.center(tile.coords(), tile.groundLevel()));
        camera.setFirstPerson(true);
        var eye = camera.camera.position;
        var ray = new Ray(eye, camera.camera.direction);
        var hit = camera.terrainHit.apply(ray);
        if (hit == null) { throw new AssertionError("Missing camera surface at " + tile.coords()); }
        float distance = (float) Math.sqrt(hit.distance());
        camera.fly(0, 0, -1, distance + BoardGeometry.height());
        float clearance = eye.z - (ray.origin.z - distance);
        if (clearance < camera.collisionRadius() - .05f || clearance > BoardGeometry.height()) {
            throw new AssertionError("Flight clearance at " + tile.coords() + " was " + clearance);
        }
        System.out.printf("Flight verified orbit restoration and %.2f terrain clearance%n", clearance);
        // Look back across the board at grazing incidence, where isotropic mips erase surface detail.
        if (Integer.getInteger("profileFrames", 0) > 0) {
            var centre = BoardGeometry.center(new Coords(scene.width() / 2, scene.height() / 2), 0);
            camera.look((float) Math.toDegrees(Math.atan2(centre.x - eye.x, centre.y - eye.y)), 82);
            profile(view.gpu(), view.board(), view.target(), view.commands(), "ground", null);
            save(render(view.board(), view.target(), view.commands(), readback, 0),
                  file.resolveSibling(file.getFileName().toString().replace("-flight.png", "-ground.png")));
        }
        camera.reset(scene);
    }

    private static void flightStart(BoardCamera camera) {
        camera.fly(1, 1, 0, BoardGeometry.height());
        camera.look(4, 3);
    }

    /** A wheel zoom between two off-center drags must leave their equal and opposite turns in balance. */
    private static void checkOrbit(VulkanBoardSession view, BoardCamera camera, boolean split) {
        var input = view.input();
        var size = view.window().metrics();
        input.update(size, 1, view.board());
        float start = camera.azimuth(), tilt = camera.tilt();
        float scale = size.uiScale(1);
        for (int direction : new int[] { 1, -1 }) {
            double x = size.width() * (direction > 0 ? .25 : .75), y = size.height() * .35;
            if (direction < 0) {
                input.scroll(x, y, 0, 2);
                if (split) { input.update(size, 1, view.board()); }
            }
            input.button(x, y, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, GLFW.GLFW_PRESS, 0);
            if (split) {
                input.move(x + direction * 8 * scale, y);
                input.update(size, 1, view.board());
            }
            x += direction * (20 + BoardCameraControls.DRAG_THRESHOLD) * scale;
            input.move(x, y);
            if (GLFW.glfwGetInputMode(view.window().handle(), GLFW.GLFW_CURSOR) != GLFW.GLFW_CURSOR_NORMAL) {
                throw new AssertionError("Synthetic orbit captured the desktop cursor");
            }
            if (direction > 0) {
                input.scroll(x, y, 0, -1);
                if (split) { input.update(size, 1, view.board()); }
            }
            input.button(x, y, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, GLFW.GLFW_RELEASE, 0);
            if (UiCursorCapture.active()) { throw new AssertionError("Orbit retained the cursor after release"); }
            if (!split && direction > 0) { continue; }
            input.update(size, 1, view.board());
            float expected = direction > 0 ? start + 20 * BoardCameraControls.ORBIT_DEGREES : start;
            if (Math.abs(camera.azimuth() - expected) > .001f || camera.tilt() != tilt) {
                throw new AssertionError("Off-center drag changed the view beyond the requested turn");
            }
        }
    }

    private static void present(VulkanBoardSession view, BoardCamera camera, VulkanUnitFixture fixture, boolean visible)
          throws IOException {
        var window = view.window();
        var board = view.board();
        var scene = fixture.before();
        if (!visible) {
            camera.reset(scene);
            checkOrbit(view, camera, true);
            var focus = camera.focus.cpy();
            float zoom = camera.camera.zoom;
            camera.reset(scene);
            checkOrbit(view, camera, false);
            if (!focus.epsilonEquals(camera.focus, .01f) || Math.abs(zoom - camera.camera.zoom) > .001f) {
                throw new AssertionError("Grouping orbit and wheel events into one frame moved the camera");
            }
            camera.reset(scene);
        }
        var timeline = fixture.movement() == null ? null : fixture.timeline();
        var motion = timeline == null ? null : fixture.startWalk(timeline);
        var settled = motion == null ? null : fixture.walked().withTimeline(List.of());
        var destination = motion == null ? null : motion.destination();
        var speed = UnitMotion.Speed.NORMAL;
        double testStep = motion == null ? 0 : motion.remainingSeconds() / speed.rate / 6;
        if (motion != null) {
            var start = motion.position().cpy();
            camera.center(start.lerp(destination, .5f));
            camera.zoom(BoardGeometry.width() / (160 * camera.camera.zoom));
        }
        if (visible) { window.show(); }
        int shown = 0, advanced = -1;
        while (view.poll()) {
            float elapsed = view.update(1);
            if (!visible && shown < 8) { camera.orbit(.5f, 0); }
            if (timeline != null && timeline.running() && (visible || advanced != shown)) {
                // The hidden resize test must cross the walk even on fast or heavily loaded machines.
                advanced = shown;
                double step = visible ? elapsed : testStep;
                timeline.accept(settled, shown == 0 ? 0 : step, false);
                if (!timeline.apply(board, false)) {
                    throw new AssertionError("Walk required a new artwork revision");
                }
            }
            if (Boolean.getBoolean("checkUi")) {
                view.ui().update(board, false, true, fixture.start().tooltip(), shown < 4 ? 1 : 1.25f,
                      fixture.start().panels().los());
            }
            if (!view.present()) { continue; }
            shown++;
            if (!visible) {
                if (shown == 4) {
                    if (motion != null && !motion.isMoving()) { throw new AssertionError("Walk skipped resize"); }
                    window.resize(1024, 768);
                }
                if (shown == 8) {
                    window.resize(WIDTH, HEIGHT);
                    board.eid(false);
                    camera.setTactical(true, scene);
                }
                if (shown == 12) { break; }
            }
        }
        if (!visible && motion != null && (motion.isMoving()
              || !motion.position().epsilonEquals(destination, .001f))) {
            throw new AssertionError("Walk ended at " + motion.position() + " instead of " + destination
                  + " after " + shown + " frames");
        }
        System.out.println("Presented " + shown + " board frames" + (motion == null ? "" : " with unit playback"));
    }

    private static void profileScale(VulkanBoardSession view, String pose) throws IOException {
        if (Integer.getInteger("profileFrames", 0) <= 0) { return; }
        long nativeBytes = view.gpu().memoryUsage().imageBytes();
        try {
            for (int percent : new int[] { 70, 80 }) {
                view.resolution(percent / 100f);
                profile(view.gpu(), view.board(), view.target(), view.commands(), pose + "-fsr-" + percent, null);
                System.out.printf("Scaled image allocation change %+d bytes including readback IDs%n",
                      view.gpu().memoryUsage().imageBytes() - nativeBytes);
            }
        } finally {
            view.resolution(1);
        }
    }

    /** Two command slots, like presentation. Sample on slot reuse, with no readback or present in the interval. */
    static void profile(VulkanDevice gpu, VulkanBoardRenderer board, VulkanTarget target,
          VulkanCommands first, String view, BoardCamera motion) {
        int count = Integer.getInteger("profileFrames", 0);
        if (count <= 0) { return; }
        long[] cpu = new long[count], total = new long[count];
        long[] filters = board.antiAliasing() || board.scaling() ? new long[count] : null;
        // Shaded views split the opaque interval at the three markers in VulkanBoardRenderer.shaded.
        String[] passes = board.eid() ? new String[] { "wireframe" }
              : new String[] { "depth and ambient occlusion", "soil", "opaque meshes",
                    "cover, tokens and background" };
        long[][] stages = new long[passes.length][count];
        int intervals = passes.length + (filters == null ? 2 : 4);
        long[] cull = new long[count], opaque = new long[count], overlays = new long[count];
        int samples = 0, fewest = Integer.MAX_VALUE, most = 0;
        boolean advanceWeather = switch (view) {
            case "clouds", "lens", "sand", "fog" -> true;
            default -> false;
        };
        double startSeconds = board.time().seconds();
        try (var second = new VulkanCommands(gpu);
              var even = new VulkanTimings(gpu, first, intervals);
              var odd = new VulkanTimings(gpu, second, intervals)) {
            // Warm the pipelines for 30 frames. Read each slot's last sample after the final submission.
            for (int frame = -30; frame < count + 2; frame++) {
                var commands = (frame & 1) == 0 ? first : second;
                var timer = (frame & 1) == 0 ? even : odd;
                commands.await();
                if (timer.read() && frame >= 2) {
                    int next = 0;
                    long setup = timer.elapsedNanos(next++);
                    long shaded = 0;
                    boolean valid = setup >= 0;
                    for (long[] stage : stages) {
                        long elapsed = timer.elapsedNanos(next++);
                        valid &= elapsed >= 0;
                        stage[samples] = elapsed;
                        shaded += elapsed;
                    }
                    long water = timer.elapsedNanos(next++);
                    long filter = filters == null ? 0 : timer.elapsedNanos(next++);
                    long labels = filters == null ? 0 : timer.elapsedNanos(next);
                    if (valid && water >= 0 && filter >= 0 && labels >= 0) {
                        if (filters != null) { filters[samples] = filter; }
                        cull[samples] = setup;
                        opaque[samples] = shaded;
                        overlays[samples] = water + labels;
                        total[samples++] = setup + shaded + water + labels + filter;
                    }
                }
                if (frame >= count) { continue; }
                if (motion != null) {
                    // One orbit from close-up to far and back. Sweep every structure level in simulated 60 Hz time.
                    double phase = Math.max(0, frame) / (double) Math.max(1, count - 1);
                    double width = 12 * Math.pow(330.0 / 12, .5 + .5 * Math.cos(phase * 2 * Math.PI));
                    motion.camera.zoom = (float) (BoardGeometry.width() / width);
                    motion.orbit((float) (45 + phase * 360) - motion.azimuth(), 0);
                    motion.update();
                }
                long start = System.nanoTime();
                // Sand, fog and clouds integrate travel on the live clock. Sample the canopy and sea at the
                // same instant so the gust driving the air also reaches the trees during this frame.
                float seconds = (frame + 30) / 60f;
                if (advanceWeather) {
                    board.advance(1.0 / 60);
                    seconds = (float) (startSeconds + (frame + 31) / 60.0);
                }
                int calls = board.render(commands.begin(), target, seconds, timer);
                commands.submit();
                if (frame >= 0) {
                    cpu[frame] = System.nanoTime() - start;
                    fewest = Math.min(fewest, calls);
                    most = Math.max(most, calls);
                }
            }
        }
        String calls = fewest == most ? Integer.toString(most) : fewest + "-" + most;
        System.out.printf("Profile %s %dx%d, %d/%d GPU samples, %s board draw calls, offscreen, %s camera%n",
              view, target.width(), target.height(), samples, count, calls, motion == null ? "fixed" : "moving");
        VulkanLifetimeCheck.reportMemory(gpu);
        report("CPU record and submit", cpu, count);
        if (samples == 0) { return; }
        report("GPU cull", cull, samples);
        report("GPU opaque", opaque, samples);
        if (!board.eid()) {
            for (int i = 0; i < passes.length; i++) { report("GPU " + passes[i], stages[i], samples); }
        }
        report("GPU water, overlays and weather", overlays, samples);
        if (filters != null) {
            String label = board.scaling() ? (board.antiAliasing() ? "SMAA and FSR" : "FSR including depth and IDs")
                  : "SMAA including scene copy";
            report("GPU " + label, filters, samples);
        }
        report("GPU frame", total, samples);
    }

    private static void report(String name, long[] times, int count) {
        Arrays.sort(times, 0, count);
        int over33 = 0, over50 = 0;
        for (int i = 0; i < count; i++) {
            if (times[i] > 33_000_000) { over33++; }
            if (times[i] > 50_000_000) { over50++; }
        }
        double median = (times[(count - 1) / 2] + (double) times[count / 2]) / 2;
        System.out.printf("%s ms median %.3f p95 %.3f p99 %.3f worst %.3f >33 %d >50 %d%n", name, median / 1e6,
              times[(int) Math.ceil(count * .95) - 1] / 1e6, times[(int) Math.ceil(count * .99) - 1] / 1e6,
              times[count - 1] / 1e6, over33, over50);
    }

    static ByteBuffer render(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands,
          VulkanBuffer readback, float seconds) {
        return render(board, target, commands, readback, seconds, seconds);
    }

    static ByteBuffer render(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands,
          VulkanBuffer readback, float seconds, float liquidSeconds) {
        var cmd = commands.begin();
        board.render(cmd, target, seconds, liquidSeconds, null);
        target.copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        return readback.mapped();
    }

    static String difference(VulkanTarget target, ByteBuffer first, ByteBuffer replay, int mismatch) {
        int width = target.width(), count = width * target.height();
        int word = mismatch / Integer.BYTES, pixel = word % count;
        int offset = word * Integer.BYTES, id = (count + pixel) * Integer.BYTES;
        String plane = word < count ? "color" : word < 2 * count ? "ID" : "depth";
        return "%s at (%d,%d) from %08x to %08x (ID %d to %d)".formatted(plane, pixel % width, pixel / width,
              first.getInt(offset), replay.getInt(offset), first.getInt(id), replay.getInt(id));
    }

    /** Cross structure or tree thresholds both ways. Replay at the destination camera to isolate the dissolve. */
    private static void sweep(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands,
          VulkanBuffer readback, BoardScene scene, BoardCamera camera, Path path, String name) throws IOException {
        camera.setTactical(false, scene);
        camera.setIsometric(true);
        Predicate<BoardScene.Tile> plant = t -> t.features().stream().anyMatch(BoardIndustrial::supports);
        Predicate<BoardScene.Tile> trees = t -> t.features().stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.TREE
              && !BoardFeatures.rigid(f.asset()) && !f.authoredPlacement() && f.decoration() == null);
        boolean industrial = scene.tiles().stream().anyMatch(plant);
        var focus = scene.tiles().stream().filter(industrial ? plant : trees)
              .min(Comparator.comparingDouble(t -> Math.hypot(t.coords().getX() - scene.width() / 2.0,
                    t.coords().getY() - scene.height() / 2.0))).orElseThrow();
        camera.center(BoardGeometry.center(focus.coords(), focus.groundLevel()));
        var transition = new KitTransition(WIDTH, HEIGHT);
        boolean broadleaf = focus.features().stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.TREE
              && BoardTreeCoverage.broadleaf(f.asset()) && !f.authoredPlacement() && f.decoration() == null);
        int[] widths = industrial ? new int[] { 320, 255, 95, 65, 30, 20, 19, 14 }
              : broadleaf ? new int[] { 288, 150, 104, 54, 48, 25, 40, 21 }
              : new int[] { 160, 95, 96, 55, 48, 25, 40, 21 };
        boolean drewImpostors = false;
        for (int index = 0; index < widths.length; index++) {
            // The final pair also checks the zenith frame, where the horizontal view direction vanishes.
            if (!industrial && index == widths.length - 2) { camera.setIsometric(false); }
            int from = widths[index], to = widths[index ^ 1];
            System.out.printf("Board LOD %d to %d px per hex%n", from, to);
            for (int replay = 0; replay < 2; replay++) {
                camera.camera.zoom = BoardGeometry.width() / from;
                camera.update();
                render(board, target, commands, readback, 0);
                camera.camera.zoom = BoardGeometry.width() / to;
                camera.update();
                if (replay == 0) {
                    // Water moves independently of the detail transition and writes depth on river boards.
                    transition.endpoint(render(board, target, commands, readback, 1, 0));
                    var end = render(board, target, commands, readback, 1 + TreeLod.DISSOLVE, 0);
                    transition.endpoint(end);
                    drewImpostors |= board.drawsImpostors();
                    save(end, path.resolve(name + "-" + to + "px.png"));
                } else {
                    for (int i = 0; i <= 4; i++) {
                        float progress = i * .25f;
                        var pixels = render(board, target, commands, readback,
                              1 + TreeLod.DISSOLVE * progress, 0);
                        if (transition.check(pixels, progress) == 0) {
                            throw new AssertionError("No ID or depth change from " + from + " to " + to + " px per hex");
                        }
                    }
                }
            }
        }
        if (!industrial && !drewImpostors) { throw new AssertionError("Tree sweep skipped every impostor draw"); }
    }

    static void save(ByteBuffer pixels, Path path) throws IOException {
        save(pixels, path, WIDTH, HEIGHT);
    }

    static void save(ByteBuffer pixels, Path path, int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int p = 0; p < width * height; p++) {
            int i = p * 4;
            image.setRGB(p % width, p / width, (pixels.get(i) & 255) << 16
                  | (pixels.get(i + 1) & 255) << 8 | (pixels.get(i + 2) & 255));
        }
        if (!ImageIO.write(image, "png", path.toFile())) { throw new IOException("No PNG image writer"); }
    }

    private static void capture(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands,
          VulkanBuffer readback, BoardScene scene, BoardCamera camera, Path path) throws IOException {
        var pixels = render(board, target, commands, readback, 0);
        int count = WIDTH * HEIGHT;
        var ids = new BitSet(scene.tiles().size() + 1);
        int covered = 0;
        for (int p = 0; p < count; p++) {
            int id = pixels.getInt(4 * (count + p));
            float z = pixels.getFloat(4 * (2 * count + p));
            if (id < 0 || id > scene.tiles().size() || (id == 0 ? z != 0 : !(z > 0 && z <= 1))) {
                throw new AssertionError("Invalid board ID/depth at pixel " + p + ": " + id + ", " + z);
            }
            if (id > 0) { ids.set(id); covered++; }
        }
        if (covered == 0) { throw new AssertionError("No rendered board image"); }
        save(pixels, path);
        var picks = verifyPicks(board, scene, camera, pixels);
        int animated = 0;
        if (picks.water() > 0 || picks.lava() > 0) {
            var first = ByteBuffer.allocate(pixels.remaining()).order(pixels.order()).put(pixels.duplicate()).flip();
            // Isolate liquid motion from vegetation, rain and wetland highlights.
            var later = render(board, target, commands, readback, 0, 1.25f);
            animated = verifyLiquids(board, scene, camera, first, later, picks);
            var replay = render(board, target, commands, readback, 0);
            int mismatch = first.mismatch(replay);
            if (mismatch >= 0 && (picks.lava() == 0 || !roundingAtMoltenEdge(scene, first, replay, mismatch))) {
                throw new AssertionError("Replay changed " + path + " " + difference(target, first, replay, mismatch));
            }
        }
        if (board.backdrop() != null) {
            // Plumes and translucent leaf edges cross the silhouette without writing depth or IDs.
            // The saved frame and picking checks above still exercise the fully composited view.
            boolean fringes = board.fringes(false);
            if (fringes || board.combatDraws() > 0) {
                var effects = board.combat(null);
                try {
                    pixels = render(board, target, commands, readback, 0);
                } finally {
                    board.fringes(fringes);
                    board.combat(effects);
                }
            }
            VulkanBackdropCheck.verify(pixels, WIDTH, HEIGHT, board.backdrop());
        }
        System.out.printf("Board %s: %d visible hex IDs, %d pixels, %d ground picks, %d water picks, %d lava picks, %d bridge picks, "
                    + "%d animated pixels, %d refraction pixels%n",
              path, ids.cardinality(), covered, picks.ground(), picks.water(), picks.lava(), picks.bridges(),
              animated, board.snapshotPixels());
    }

    /**
     * Stationary captures can round a few dry pixels beside molten light to adjacent 8-bit values.
     * Keep this below one pixel per 100,000. Alpha, ownership and depth must always replay exactly.
     */
    private static boolean roundingAtMoltenEdge(BoardScene scene, ByteBuffer first, ByteBuffer replay, int mismatch) {
        int count = WIDTH * HEIGHT;
        if (mismatch >= 4 * count || !first.slice(4 * count, 8 * count).equals(replay.slice(4 * count, 8 * count))) {
            return false;
        }
        int changed = 0;
        for (int i = mismatch & ~3; i < 4 * count; i += 4) {
            if (first.getInt(i) == replay.getInt(i)) { continue; }
            if (++changed * 100_000L >= count || first.get(i + 3) != replay.get(i + 3)) { return false; }
            for (int c = i; c < i + 3; c++) {
                if (Math.abs((first.get(c) & 255) - (replay.get(c) & 255)) > 1) { return false; }
            }
            int id = first.getInt(4 * count + i);
            if (id == 0) { return false; }
            var tile = scene.tiles().get(id - 1);
            if (tile.liquid().present()) { return false; }
            boolean bank = false;
            for (int side = 0; side < 6 && !bank; side++) {
                var other = scene.neighbor(tile, side);
                bank = other != null && other.liquid().molten();
            }
            if (!bank) { return false; }
        }
        return true;
    }

    private static int verifyLiquids(VulkanBoardRenderer board, BoardScene scene, BoardCamera camera, ByteBuffer first,
          ByteBuffer later, Picks picks) {
        boolean effects = board.switches().on(BoardSwitch.WATER_EFFECTS);
        boolean waves = effects && !camera.tactical() && board.atmosphere().gravity() > 0;
        int count = WIDTH * HEIGHT;
        var wet = new BitSet();
        var molten = new BitSet();
        var banks = new BitSet();
        int reach = 0;
        for (var tile : scene.tiles()) {
            if (tile.liquid().present()) {
                (tile.liquid().molten() ? molten : wet).set(VulkanScene.id(scene, tile.coords()));
                if (tile.liquid().molten()) {
                    if (camera.tactical()) { continue; }
                    var origin = BoardGeometry.center(tile.coords(), tile.elevation());
                    origin.z = BoardGeometry.waterZ(tile);
                    float pixel = BoardCamera.worldUnitsPerPixel(camera.camera, origin);
                    reach = Math.max(reach, (int) Math.ceil(BoardRelief.metres(GpuWaterWaves.MAX_LAVA_LIFT) / pixel));
                    // A molten light reaches two hex widths and drifts up to .18 more, just into the third ring.
                    for (var at : tile.coords().allAtDistanceOrLess(3)) {
                        if (scene.tile(at) != null) { banks.set(VulkanScene.id(scene, at)); }
                    }
                } else {
                    // shoreWetting follows the water clock on the dry side of a shared edge.
                    for (int side = 0; side < 6; side++) {
                        var bank = scene.neighbor(tile, side);
                        if (bank != null) { banks.set(VulkanScene.id(scene, bank.coords())); }
                    }
                }
            }
        }
        var before = new Vector3();
        var after = new Vector3();
        int water = 0, lava = 0;
        for (int p = 0; p < count; p++) {
            int owner = first.getInt(4 * (count + p));
            int next = later.getInt(4 * (count + p));
            int z = 4 * (2 * count + p);
            boolean waterEdge = owner != next && wet.get(owner) && wet.get(next);
            if (waterEdge) {
                // An oblique ray can cross the shared edge of two moving water faces. Require both owners
                // within one pixel in both frames and the stationary gameplay pick on that same boundary.
                var a = scene.tiles().get(owner - 1);
                var b = scene.tiles().get(next - 1);
                var hit = board.pick(p % WIDTH, p / WIDTH, WIDTH, HEIGHT);
                if (!waves || a.frozen() || b.frozen() || a.coords().distance(b.coords()) != 1
                      || !nearby(later, p, 1, id -> id == owner) || !nearby(first, p, 1, id -> id == next)
                      || hit == null || (!hit.coords().equals(a.coords()) && !hit.coords().equals(b.coords()))) {
                    throw new AssertionError("Unexpected water boundary change at " + p + " from " + owner + " to " + next);
                }
            } else if (owner != next) {
                // A raised crest may hide another level or the sky. Each displaced surface must
                // still be visible in the other frame within the projected vertical travel.
                if (reach == 0 || (!molten.get(owner) && !molten.get(next))
                      || (owner != 0 && !nearby(later, p, reach, id -> id == owner))
                      || (next != 0 && !nearby(first, p, reach, id -> id == next))) {
                    throw new AssertionError("Unexpected owner change at " + p + " from " + owner + " to " + next);
                }
            }
            if ((owner == next || waterEdge) && first.getInt(z) != later.getInt(z)) {
                float x = (2f * (p % WIDTH) + 1) / WIDTH - 1, y = 1 - (2f * (p / WIDTH) + 1) / HEIGHT;
                var inverse = camera.camera.invProjectionView;
                before.set(x, y, 1 - 2 * first.getFloat(z)).prj(inverse);
                after.set(x, y, 1 - 2 * later.getFloat(z)).prj(inverse);
                float travel = waves && wet.get(owner) ? 1
                      : reach > 0 && molten.get(owner) ? GpuWaterWaves.MAX_LAVA_LIFT : 0;
                boolean valid = travel > 0 && Math.abs(before.z - after.z) <= BoardRelief.metres(travel);
                if (!valid && waves && wet.get(owner) && owner == next) {
                    // A grazing ray can hit different parts of the same rapid as a wave passes.
                    // Measure both offsets from the static mesh at their respective world positions.
                    var faces = board.picking().surfaces().get(scene.tiles().get(owner - 1).coords()).water();
                    float start = BoardSurface.sampleHeight(faces, before.x, before.y, Float.NaN);
                    float end = BoardSurface.sampleHeight(faces, after.x, after.y, Float.NaN);
                    float limit = BoardRelief.metres(travel) * .5f;
                    valid = Math.abs(before.z - start) <= limit && Math.abs(after.z - end) <= limit;
                }
                if (!valid) {
                    throw new AssertionError("Unexpected liquid depth change at pixel " + p + ": " + before + " to " + after);
                }
            }
            if (first.getInt(4 * p) == later.getInt(4 * p)) { continue; }
            if (wet.get(owner)) { water++; }
            else if (molten.get(owner)) { lava++; }
            // Four quarter-size texels of blur and two for the downsampling and upsampling filters.
            else if (!banks.get(owner) && (molten.isEmpty() || !nearby(first, p, 24, molten::get)
                  && !nearby(later, p, 24, molten::get))) {
                throw new AssertionError("Liquid animation changed inland pixel " + p);
            }
        }
        // Classic keeps the flow clock. Nearby molten light can change water colour even with waves off.
        if (effects || board.picking().classic()) {
            if (picks.water() > 0 && water == 0) { throw new AssertionError("No water motion"); }
        } else if (molten.isEmpty() && water > 0) {
            throw new AssertionError("Water moved with effects off");
        }
        if (picks.lava() > 0 && lava == 0) { throw new AssertionError("No lava motion"); }
        return water + lava;
    }

    record Picks(int ground, int water, int lava, int bridges) { }

    /** Compare against view distance independently of the Vulkan matrix. The shared projection's rounded
     * far depth cannot distinguish a thin concrete slab from the ground beneath it in perspective. */
    private static float depth(BoardCamera board, Vector3 position) {
        var camera = board.camera;
        if (!camera.perspective) { return (1 - position.prj(camera.combined).z) * .5f; }
        double distance = position.sub(camera.position).dot(camera.direction);
        return (float) ((camera.far / distance - 1) * camera.near / (camera.far - camera.near));
    }

    private static float tolerance(BoardCamera board, float depth, float elevation) {
        if (!board.perspective()) { return 4 * Math.ulp(1f); }
        // Horizontal surfaces have a depth gradient in screen y. Allow a 1/256 pixel raster shift
        // plus arithmetic rounding, rather than a fixed epsilon that spans multiple distant surfaces.
        var camera = board.camera;
        float rise = Math.abs(camera.position.z - elevation);
        float slope = 2 * camera.near * Math.abs(camera.up.z) / (camera.viewportHeight * camera.projection.val[Matrix4.M11]
              * Math.max(camera.near, rise)) * (camera.far / (camera.far - camera.near));
        return slope / 256 + 8 * Math.ulp(depth);
    }

    static Picks verifyPicks(VulkanBoardRenderer board, BoardScene scene, BoardCamera camera,
          ByteBuffer pixels) {
        int count = WIDTH * HEIGHT;
        int stride = Math.ceilDiv(scene.tiles().size(), 192);
        int open = 0, verified = 0, water = 0, pools = 0, lava = 0, molten = 0, bridges = 0;
        for (int i = 0; i < scene.tiles().size(); i++) {
            var tile = scene.tiles().get(i);
            if (tile.backdrop().present() || tile.frozen()) { continue; }
            boolean wet = tile.liquid().present();
            var bridge = BoardBridge.standing(tile);
            boolean deck = bridge != null && bridge.elevation() > 0 && !board.eid();
            if (!deck && (wet ? board.eid() && !tile.liquid().molten() : i % stride != stride / 2)) { continue; }
            var center = BoardGeometry.center(tile.coords(), tile.groundLevel());
            if (deck) { center.z = BoardBridge.deckZ(tile); }
            else if (wet) { center.z = BoardGeometry.waterZ(tile); }
            var ndc = center.cpy().prj(camera.camera.combined);
            int x = (int) ((1 + ndc.x) * .5f * WIDTH);
            int y = (int) ((1 - ndc.y) * .5f * HEIGHT);
            if (x < 1 || y < 1 || x >= WIDTH - 1 || y >= HEIGHT - 1) { continue; }
            if (!wet && tile.features().isEmpty()) { open++; }
            var hit = board.pick(x, y, WIDTH, HEIGHT);
            if (deck) {
                // A raised span can have a pitched approach, a rail or a gap. Require a bridge pick wherever
                // the framebuffer independently confirms a flat deck at the projected centre.
                var ray = VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT);
                if (ray.direction.z >= 0) { continue; }
                float t = (center.z - ray.origin.z) / ray.direction.z;
                float coat = GpuRoads.DECK_COAT * BoardGeometry.hexScale();
                float road = depth(camera, ray.getEndPoint(new Vector3(), t + coat / ray.direction.z));
                float depth = depth(camera, ray.origin.mulAdd(ray.direction, t));
                float tolerance = tolerance(camera, depth, center.z);
                int p = y * WIDTH + x;
                float z = pixels.getFloat(4 * (2 * count + p));
                if (pixels.getInt(4 * (count + p)) == VulkanScene.id(scene, tile.coords())
                      && z >= depth - tolerance && z <= road + tolerance) {
                    if (hit == null || !"bridge".equals(hit.receiver()) || !hit.coords().equals(tile.coords())) {
                        throw new AssertionError("Missed visible deck at " + tile.coords() + ", picked " + hit);
                    }
                    var selection = board.selection(VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT), null);
                    if (!tile.coords().equals(selection.coords()) || !Float.isFinite(selection.pointedZ())) {
                        throw new AssertionError("Deck selection lost its walkable floor " + selection);
                    }
                    bridges++;
                }
                continue;
            }
            if (hit == null || !"ground".equals(hit.receiver()) || wet != (hit.face() == null)) { continue; }
            // BoardGeometry reports squared distance from the near plane. Keep interior ground, away from
            // cliff and shore triangles which may extend into a neighbouring hex's picking footprint.
            var ray = VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT);
            float distance = (float) Math.sqrt(hit.distance());
            var point = ray.getEndPoint(new Vector3(), distance);
            if (point.dst(center) > BoardGeometry.width() * .25f) { continue; }
            // The ID attachment includes props. Establish ground visibility from the depth attachment
            // independently of the ID, including for overhanging trees and roofs.
            int p = y * WIDTH + x;
            float elevation = point.z;
            float depth = depth(camera, point);
            float tolerance = tolerance(camera, depth, elevation);
            // Allow rounding through the [-1, 1] to [0, 1] conversion. A wider interval can include
            // the neighbouring building's thin raised slab even when the ray hits the ground below it.
            float z = pixels.getFloat(4 * (2 * count + p));
            float lower = depth - tolerance, upper = depth + tolerance;
            if (wet) {
                if (tile.liquid().molten()) {
                    molten++;
                    // magma-motion.glsl lifts the molten surface above the picked grade, never below it.
                    if (!camera.tactical() && ray.direction.z < 0 && z > upper) {
                        float lift = BoardRelief.metres(GpuWaterWaves.MAX_LAVA_LIFT) / -ray.direction.z;
                        upper = depth(camera, ray.getEndPoint(point, distance - lift)) + tolerance;
                    }
                } else {
                    pools++;
                    // The CPU picks the nominal water plane. Even in calm air a river can rise
                    // or draw down by up to half a metre. Project both limits along this pixel's
                    // ray so we still verify ownership throughout the displaced surface.
                    if (ray.direction.z < 0 && (z < lower || z > upper)) {
                        float span = BoardRelief.metres(.5f) / -ray.direction.z;
                        lower = depth(camera, ray.getEndPoint(point, distance + span)) - tolerance;
                        upper = depth(camera, ray.getEndPoint(point, distance - span)) + tolerance;
                    }
                }
                if (z < lower) {
                    throw new AssertionError("Missing " + tile.liquid().kind() + " over " + hit.coords()
                          + ": expected depth " + depth + ", got " + z);
                }
            }
            if (z < lower || z > upper) { continue; }
            int expected = VulkanScene.id(scene, hit.coords());
            int actual = pixels.getInt(4 * (count + p));
            if (actual != expected && (tile.liquid().molten() || !nearby(pixels, p, 1, id -> id == expected)
                  && !screeAtFoot(board.picking(), tile, hit, actual))) {
                throw new AssertionError("Ground pick at (" + x + ", " + y + ") returned " + hit.coords()
                      + " (ID " + expected + "), rendered ID " + actual);
            }
            if (tile.liquid().molten()) { lava++; }
            else if (wet) { water++; }
            else { verified++; }
        }
        // A broken ray or projection must not silently discard every sample on a board with open ground.
        if (verified < Math.min(8, Math.ceilDiv(open, 16))) {
            throw new AssertionError("Only " + verified + " ground picks verified for " + open + " open samples");
        }
        if (pools >= 8 && water == 0) { throw new AssertionError("No water picks verified for " + pools + " pools"); }
        if (molten >= 8 && lava == 0) { throw new AssertionError("No molten surface picks verified"); }
        return new Picks(verified, water, lava, bridges);
    }

    /** BoardGeometry.foot selects the lower hex under scree, while the draw belongs to the higher cliff. */
    private static boolean screeAtFoot(VulkanScene.Picking picking, BoardScene.Tile lower,
          BoardGeometry.Hit hit, int id) {
        if (hit.face() == null || id <= 0 || !lower.coords().equals(hit.coords())) { return false; }
        var upper = picking.scene().tiles().get(id - 1);
        if (upper.elevation() <= lower.elevation() || upper.coords().distance(lower.coords()) != 1) { return false; }
        var surface = picking.surfaces().get(upper.coords());
        return surface != null && surface.walls().stream().anyMatch(face -> face == hit.face());
    }

    private static boolean nearby(ByteBuffer pixels, int p, int radius, IntPredicate expected) {
        int x = p % WIDTH, y = p / WIDTH;
        int left = Math.max(0, x - radius), right = Math.min(WIDTH - 1, x + radius);
        for (int j = Math.max(0, y - radius); j <= Math.min(HEIGHT - 1, y + radius); j++) {
            int start = (HEIGHT + j) * WIDTH;
            for (int i = left; i <= right; i++) {
                if (expected.test(pixels.getInt(4 * (start + i)))) { return true; }
            }
        }
        return false;
    }
}
