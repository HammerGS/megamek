/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardSmoke.shader;
import static org.lwjgl.vulkan.VK11.*;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.concurrent.FutureTask;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.Configuration;
import megamek.common.game.Game;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.*;

/** Run a board preview through the real map source. Only the offscreen checks read pixels back. */
public final class VulkanBoardPreview {
    private static final int WIDTH = 1440, HEIGHT = 960;

    private VulkanBoardPreview() { }

    public static void main(String[] args) throws Exception {
        GdxNativesLoader.load();
        Configuration.setDataDir(new File(System.getProperty("megamek.vulkan.data")));
        Path input = Configuration.dataDir().toPath().resolve("boards").resolve(args[2]);
        if (!Files.isRegularFile(input)) { throw new IOException("Missing board " + input); }
        long start = System.nanoTime();
        var capture = new FutureTask<>(() -> {
            if (System.getProperty("megamek.vulkan.unitFixture") != null) {
                return VulkanUnitFixture.capture(input.toFile());
            }
            var game = new Game();
            game.setBoard(GpuBoardWindow.loadPreview(input.toFile()));
            try (var source = new GpuMapSource(game, null, null)) {
                return new VulkanUnitFixture(source.takeFrame().scene(), null, null, -1);
            }
        });
        SwingUtilities.invokeAndWait(capture);
        var fixture = capture.get();
        var scene = fixture.before();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.reset(scene);
        long loaded = System.nanoTime();
        System.out.printf("Board %s, %dx%d, %d features, load %.1f ms%n", input.getFileName(), scene.width(),
              scene.height(), scene.tiles().stream().mapToInt(tile -> tile.features().size()).sum(), (loaded - start) / 1e6);
        run(Path.of(args[0]), args[1], camera, prepare(scene, camera), input.getFileName().toString(), fixture);
    }

    private static VulkanScene.Revision prepare(BoardScene scene, BoardCamera camera) {
        long start = System.nanoTime();
        var revision = VulkanScene.prepare(scene, camera);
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

    private static void run(Path shaders, String filter, BoardCamera camera, VulkanScene.Revision revision,
          String name, VulkanUnitFixture fixture) throws IOException {
        boolean visible = Boolean.getBoolean("showWindow");
        boolean eid = Boolean.getBoolean("eid");
        boolean present = visible || Boolean.getBoolean("present");
        var scene = revision.picking().scene();
        try (var window = present ? new VulkanWindow(WIDTH, HEIGHT, visible) : null;
              var gpu = present ? window.openDevice(filter) : VulkanDevice.open(filter);
              var cache = new VulkanPipelineCache(gpu, Path.of("cache"));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, WIDTH, HEIGHT);
              var visibility = new VulkanInstancePass(gpu.handle(), cache.handle(), 3 + revision.batch().wire().pages(),
                    shader(shaders, "compact"), shader(shaders, "cull"));
              var units = new VulkanUnits(revision.picking());
              var shadow = new VulkanShadow(gpu, 2048, !units.empty());
              var materials = materials(gpu, shadow, revision, units.artwork());
              var mesh = new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                    shader(shaders, "mesh.vert"), shader(shaders, "mesh.frag"), false);
              var depth = new VulkanMeshPass(gpu, cache.handle(), shadow.renderPass(), materials,
                    shader(shaders, "shadow.vert"), shader(shaders, "shadow.frag"), true);
              var impostors = revision.opaqueDraws() == revision.meshDraws() ? null
                    : new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                          shader(shaders, "impostor.vert"), shader(shaders, "impostor.frag"), false);
              var water = revision.water() == null ? null : new VulkanMeshPass(gpu, cache.handle(), target.renderPass(),
                    materials, shader(shaders, "mesh.vert"), shader(shaders, "water.frag"), false, target.snapshotLayout());
              var edges = !visible && !eid && units.empty() ? null : VulkanMeshPass.wireframe(gpu, cache.handle(), target.renderPass(),
                    materials, shader(shaders, "eid.vert"), shader(shaders, "eid.frag"), visibility.vertexLayout());
              var tokens = units.empty() ? null : VulkanMeshPass.units(gpu, cache.handle(), target.renderPass(),
                    materials, shader(shaders, "unit.vert"), shader(shaders, "unit.frag"));
              var unitDepth = units.empty() ? null : VulkanMeshPass.units(gpu, cache.handle(), shadow.renderPass(),
                    materials, shader(shaders, "unit-shadow.vert"), null);
              var board = VulkanBoardRenderer.install(gpu, commands, camera, revision, materials, visibility, mesh, shadow,
                    depth, impostors, water, edges, tokens, unitDepth, units, Boolean.getBoolean("explicitOffsets"))) {
            // Drop the CPU mesh, masks and direct mip buffers before the event loop. The renderer retains picking.
            revision = null;
            System.out.printf("%s, %d upload bytes, %d staging bytes, pipeline cache loaded %s saved %s%n", gpu.name(),
                  board.uploadBytes(), board.stagingBytes(), cache.loaded(), cache.save());
            if (present) {
                board.eid(eid);
                present(window, gpu, target, board, camera, fixture, visible);
            } else {
                try (var readback = new VulkanBuffer(gpu, 12 * WIDTH * HEIGHT, VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                    var path = Path.of("captures", gpu.name().replaceAll("[^A-Za-z0-9-]+", "-"));
                    Files.createDirectories(path);
                    if (fixture.movement() != null) {
                        VulkanUnitCheck.verify(board, target, commands, readback, fixture, camera, units, path, name);
                        return;
                    }
                    profile(gpu, board, target, commands, "iso", null);
                    capture(board, target, commands, readback, scene, camera, path.resolve(name + "-iso.png"));
                    if (eid) {
                        VulkanEidCheck.verify(board, target, commands, readback, scene, camera, path, name);
                    }
                    camera.setTactical(true, scene);
                    camera.fit(scene);
                    profile(gpu, board, target, commands, "top", null);
                    capture(board, target, commands, readback, scene, camera, path.resolve(name + "-top.png"));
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
                }
            }
        }
    }

    private static VulkanMaterials materials(VulkanDevice gpu, VulkanShadow shadow, VulkanScene.Revision revision,
          VulkanMaterials.Artwork artwork) {
        var masks = revision.masks();
        return new VulkanMaterials(gpu, VulkanTextures.SIZE, VulkanTextures.LEVELS, revision.textures().layers(), shadow,
              masks == null ? 0 : masks.width(), masks == null ? 0 : masks.height(), masks == null ? 0 : masks.layers(),
              revision.water(), revision.textures().atlas(), artwork);
    }

    private static void present(VulkanWindow window, VulkanDevice gpu, VulkanTarget target, VulkanBoardRenderer board,
          BoardCamera camera, VulkanUnitFixture fixture, boolean visible) {
        var scene = fixture.before();
        var playback = fixture.movement() == null ? null : fixture.timeline();
        var motion = playback == null ? null : fixture.startWalk(playback);
        var destination = motion == null ? null : motion.destination();
        var speed = UnitMotion.Speed.NORMAL;
        double testStep = motion == null ? 0 : motion.remainingSeconds() / speed.rate / 6;
        if (motion != null) {
            var start = motion.position().cpy();
            camera.center(start.lerp(destination, .5f));
            camera.zoom(BoardGeometry.width() / (160 * camera.camera.zoom));
        }
        try (var chain = new VulkanSwapchain(gpu);
              var input = new VulkanInput(window.handle(), scene, camera, (x, y) -> {
                  var unit = board.pickUnit(x, y, window.width(), window.height());
                  if (unit != null) {
                      window.title("MegaMek - " + unit.name());
                      return;
                  }
                  var hit = board.pick(x, y, window.width(), window.height());
                  window.title(hit == null ? "MegaMek" : "MegaMek - " + hit.coords().getBoardNum());
              })) {
            int shown = 0, advanced = -1;
            while (window.poll(target, chain)) {
                float elapsed = input.update(target.width(), target.height(), board);
                if (!visible && shown < 8) { camera.orbit(.5f, 0); }
                if (playback != null && playback.busy() && (visible || advanced != shown)) {
                    // The hidden resize test must cross the walk even on fast or heavily loaded machines.
                    advanced = shown;
                    double step = visible ? elapsed : testStep;
                    playback.advance(shown == 0 ? 0 : step, speed);
                    board.units(playback.present(fixture.after()), playback);
                }
                if (!chain.present(target, board)) { continue; }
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
    }

    /** Two command slots, like presentation. Sample on slot reuse, with no readback or present in the interval. */
    private static void profile(VulkanDevice gpu, VulkanBoardRenderer board, VulkanTarget target,
          VulkanCommands first, String view, BoardCamera motion) {
        int count = Integer.getInteger("profileFrames", 0);
        if (count <= 0) { return; }
        long[] cpu = new long[count], total = new long[count];
        long[] cull = new long[count], opaque = new long[count], water = new long[count];
        int samples = 0, fewest = Integer.MAX_VALUE, most = 0;
        boolean refracts = false;
        try (var second = new VulkanCommands(gpu);
              var even = new VulkanTimings(gpu, first, 3);
              var odd = new VulkanTimings(gpu, second, 3)) {
            // Warm the pipelines for 30 frames. Read each slot's last sample after the final submission.
            for (int frame = -30; frame < count + 2; frame++) {
                var commands = (frame & 1) == 0 ? first : second;
                var timer = (frame & 1) == 0 ? even : odd;
                commands.await();
                if (timer.read() && frame >= 2) {
                    long a = timer.elapsedNanos(0), b = timer.elapsedNanos(1), c = timer.elapsedNanos(2);
                    if (a >= 0 && b >= 0 && c >= 0) {
                        cull[samples] = a;
                        opaque[samples] = b;
                        water[samples] = c;
                        total[samples++] = a + b + c;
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
                int calls = board.render(commands.begin(), target, (frame + 30) / 60f, timer);
                commands.submit();
                if (frame >= 0) {
                    cpu[frame] = System.nanoTime() - start;
                    fewest = Math.min(fewest, calls);
                    most = Math.max(most, calls);
                    refracts |= board.snapshotPixels() != 0;
                }
            }
        }
        String calls = fewest == most ? Integer.toString(most) : fewest + "-" + most;
        System.out.printf("Profile %s %dx%d, %d/%d GPU samples, %s indirect calls, offscreen, %s camera%n",
              view, target.width(), target.height(), samples, count, calls, motion == null ? "fixed" : "moving");
        report("CPU record and submit", cpu, count);
        if (samples == 0) { return; }
        report("GPU cull", cull, samples);
        report("GPU opaque", opaque, samples);
        if (refracts) { report("GPU water and copies", water, samples); }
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
        var cmd = commands.begin();
        board.render(cmd, target, seconds, null);
        target.copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        return readback.mapped();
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
        int[] widths = industrial ? new int[] { 320, 255, 95, 65, 30, 20, 19, 14 }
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
                    transition.endpoint(render(board, target, commands, readback, 1));
                    var end = render(board, target, commands, readback, 1 + TreeLod.DISSOLVE);
                    transition.endpoint(end);
                    drewImpostors |= board.drawsImpostors();
                    save(end, path.resolve(name + "-" + to + "px.png"));
                } else {
                    for (int i = 0; i <= 4; i++) {
                        float progress = i * .25f;
                        var pixels = render(board, target, commands, readback, 1 + TreeLod.DISSOLVE * progress);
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
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        for (int p = 0; p < WIDTH * HEIGHT; p++) {
            int i = p * 4;
            image.setRGB(p % WIDTH, p / WIDTH, (pixels.get(i) & 255) << 16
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
            if (id < 0 || id > scene.tiles().size() || (id == 0 ? z != 1 : !(z >= 0 && z < 1))) {
                throw new AssertionError("Invalid board ID/depth at pixel " + p + ": " + id + ", " + z);
            }
            if (id > 0) { ids.set(id); covered++; }
        }
        if (covered == 0) { throw new AssertionError("No rendered board image"); }
        save(pixels, path);
        var picks = verifyPicks(board, scene, camera, pixels);
        int animated = 0;
        if (picks.water() > 0) {
            var first = ByteBuffer.allocate(pixels.remaining()).order(pixels.order()).put(pixels.duplicate()).flip();
            var later = render(board, target, commands, readback, 1.25f);
            animated = verifyWater(scene, first, later);
            if (first.mismatch(render(board, target, commands, readback, 0)) != -1) {
                throw new AssertionError("Replaying the same frame changed a pixel");
            }
        }
        System.out.printf("Board %s: %d visible hex IDs, %d pixels, %d ground picks, %d water picks, "
                    + "%d animated pixels, %d refraction pixels%n",
              path, ids.cardinality(), covered, picks.ground(), picks.water(), animated, board.snapshotPixels());
    }

    private static int verifyWater(BoardScene scene, ByteBuffer first, ByteBuffer later) {
        int count = WIDTH * HEIGHT;
        if (first.slice(4 * count, 8 * count).mismatch(later.slice(4 * count, 8 * count)) != -1) {
            throw new AssertionError("Animating water changed IDs or depth");
        }
        var wet = new BitSet();
        for (var tile : scene.tiles()) {
            if (tile.liquid().present() && !tile.liquid().molten()) { wet.set(VulkanScene.id(scene, tile.coords())); }
        }
        int changed = 0;
        for (int p = 0; p < count; p++) {
            if (first.getInt(4 * p) == later.getInt(4 * p)) { continue; }
            if (!wet.get(first.getInt(4 * (count + p)))) {
                throw new AssertionError("Water animation changed dry pixel " + p);
            }
            changed++;
        }
        if (changed == 0) { throw new AssertionError("No water motion"); }
        return changed;
    }

    record Picks(int ground, int water) { }

    static Picks verifyPicks(VulkanBoardRenderer board, BoardScene scene, BoardCamera camera,
          ByteBuffer pixels) {
        int count = WIDTH * HEIGHT;
        int stride = Math.ceilDiv(scene.tiles().size(), 192);
        int open = 0, verified = 0, water = 0, pools = 0;
        for (int i = 0; i < scene.tiles().size(); i++) {
            var tile = scene.tiles().get(i);
            if (tile.backdrop().present() || tile.liquid().molten() || tile.frozen()) { continue; }
            boolean wet = tile.liquid().present();
            if (wet ? board.eid() : i % stride != stride / 2) { continue; }
            var center = BoardGeometry.center(tile.coords(), tile.groundLevel());
            if (wet) { center.z = BoardGeometry.waterZ(tile); }
            var ndc = center.cpy().prj(camera.camera.combined);
            int x = (int) ((1 + ndc.x) * .5f * WIDTH);
            int y = (int) ((1 - ndc.y) * .5f * HEIGHT);
            if (x < 1 || y < 1 || x >= WIDTH - 1 || y >= HEIGHT - 1) { continue; }
            if (!wet && tile.features().isEmpty()) { open++; }
            var hit = board.pick(x, y, WIDTH, HEIGHT);
            if (hit == null || wet != (hit.face() == null)) { continue; }
            // BoardGeometry reports squared distance from the near plane. Keep interior ground, away from
            // cliff and shore triangles which may extend into a neighbouring hex's picking footprint.
            var ray = VulkanCamera.ray(camera, x, y, WIDTH, HEIGHT);
            var point = ray.origin.mulAdd(ray.direction, (float) Math.sqrt(hit.distance()));
            if (point.dst(center) > BoardGeometry.width() * .25f) { continue; }
            // The ID attachment includes props, but terrain picking passes through them. Establish visibility
            // from the depth attachment independently of the ID, including for overhanging trees and roofs.
            int p = y * WIDTH + x;
            float depth = (1 + point.prj(camera.camera.combined).z) * .5f;
            // Allow rounding through the [-1, 1] to [0, 1] conversion. A wider interval can include
            // the neighbouring building's thin raised slab even when the ray hits the ground below it.
            float z = pixels.getFloat(4 * (2 * count + p));
            if (wet) {
                pools++;
                if (z > depth + 4 * Math.ulp(1f)) {
                    throw new AssertionError("Missing water over " + hit.coords() + ": expected depth " + depth + ", got " + z);
                }
            }
            if (Math.abs(depth - z) > 4 * Math.ulp(1f)) { continue; }
            int expected = VulkanScene.id(scene, hit.coords());
            int actual = pixels.getInt(4 * (count + p));
            if (actual != expected && !adjacentId(pixels, count + p, expected)) {
                throw new AssertionError("Ground pick at (" + x + ", " + y + ") returned " + hit.coords()
                      + " (ID " + expected + "), rendered ID " + actual);
            }
            if (wet) { water++; } else { verified++; }
        }
        // A broken ray or projection must not silently discard every sample on a board with open ground.
        if (verified < Math.min(8, Math.ceilDiv(open, 16))) {
            throw new AssertionError("Only " + verified + " ground picks verified for " + open + " open samples");
        }
        if (pools >= 8 && water == 0) { throw new AssertionError("No water picks verified for " + pools + " pools"); }
        return new Picks(verified, water);
    }

    private static boolean adjacentId(ByteBuffer pixels, int index, int expected) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (pixels.getInt(4 * (index + dy * WIDTH + dx)) == expected) { return true; }
            }
        }
        return false;
    }
}
