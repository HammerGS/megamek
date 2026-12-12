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
import java.util.BitSet;
import java.util.concurrent.FutureTask;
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
            var game = new Game();
            game.setBoard(GpuBoardWindow.loadPreview(input.toFile()));
            try (var source = new GpuMapSource(game, null, null)) { return source.takeFrame().scene(); }
        });
        SwingUtilities.invokeAndWait(capture);
        var scene = capture.get();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.reset(scene);
        long loaded = System.nanoTime();
        System.out.printf("Board %s, %dx%d, %d features, load %.1f ms%n", input.getFileName(), scene.width(),
              scene.height(), scene.tiles().stream().mapToInt(tile -> tile.features().size()).sum(), (loaded - start) / 1e6);
        var revision = VulkanScene.prepare(scene, camera);
        var geometry = revision.batch();
        long prepared = System.nanoTime();
        System.out.printf("Prepared %d surfaces, %d triangles, %d placements, %d commands, %d materials (%d cached) in %.1f ms%n",
              revision.picking().surfaces().size(), geometry.indices().length / 3,
              geometry.instances().length / InstancePass.INSTANCE_FLOATS,
              geometry.commands().length / InstancePass.COMMAND_WORDS, revision.textures().layers(),
              revision.textures().cachedLayers(), (prepared - loaded) / 1e6);
        if (revision.picking().surfaces().size() != scene.tiles().size()) {
            throw new AssertionError("Incomplete board revision");
        }
        run(Path.of(args[0]), args[1], camera, revision, input.getFileName().toString());
    }

    private static void run(Path shaders, String filter, BoardCamera camera, VulkanScene.Revision revision, String name)
          throws IOException {
        boolean visible = Boolean.getBoolean("showWindow");
        boolean present = visible || Boolean.getBoolean("present");
        var textures = revision.textures();
        var masks = revision.masks();
        var scene = revision.picking().scene();
        try (var window = present ? new VulkanWindow(WIDTH, HEIGHT, visible) : null;
              var gpu = present ? window.openDevice(filter) : VulkanDevice.open(filter);
              var cache = new VulkanPipelineCache(gpu, Path.of("cache"));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, WIDTH, HEIGHT);
              var shadow = new VulkanShadow(gpu, 2048);
              var materials = new VulkanMaterials(gpu, VulkanTextures.SIZE, VulkanTextures.LEVELS, textures.layers(), shadow,
                    masks == null ? 0 : masks.width(), masks == null ? 0 : masks.height(), masks == null ? 0 : masks.layers());
              var visibility = new VulkanInstancePass(gpu.handle(), cache.handle(), 1,
                    shader(shaders, "compact"), shader(shaders, "cull"));
              var mesh = new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                    shader(shaders, "mesh.vert"), shader(shaders, "mesh.frag"), false);
              var depth = new VulkanMeshPass(gpu, cache.handle(), shadow.renderPass(), materials,
                    shader(shaders, "shadow.vert"), shader(shaders, "shadow.frag"), true);
              var board = VulkanBoardRenderer.install(gpu, commands, camera, revision, materials, visibility, mesh, shadow,
                    depth, Boolean.getBoolean("explicitOffsets"))) {
            System.out.printf("%s, %d upload bytes, pipeline cache loaded %s saved %s%n", gpu.name(),
                  board.uploadBytes(), cache.loaded(), cache.save());
            if (present) {
                present(window, gpu, target, board, camera, scene, visible);
            } else {
                try (var readback = new VulkanBuffer(gpu, 12 * WIDTH * HEIGHT, VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                    var path = Path.of("captures", gpu.name().replaceAll("[^A-Za-z0-9-]+", "-"));
                    Files.createDirectories(path);
                    capture(board, target, commands, readback, scene, camera, path.resolve(name + "-iso.png"));
                    camera.setTactical(true, scene);
                    camera.fit(scene);
                    capture(board, target, commands, readback, scene, camera, path.resolve(name + "-top.png"));
                }
            }
        }
    }

    private static void present(VulkanWindow window, VulkanDevice gpu, VulkanTarget target, VulkanBoardRenderer board,
          BoardCamera camera, BoardScene scene, boolean visible) {
        try (var chain = new VulkanSwapchain(gpu);
              var targets = window.new Targets(gpu, target, chain);
              var input = new VulkanInput(window.handle(), scene, camera, (x, y) -> {
                  var hit = board.pick(x, y, window.width(), window.height());
                  window.title(hit == null ? "MegaMek" : "MegaMek - " + hit.coords().getBoardNum());
              })) {
            int shown = 0;
            while (window.poll()) {
                var current = targets.current();
                if (current == null) { continue; }
                input.update(current.width(), current.height());
                if (!visible) {
                    if (shown == 4) { window.resize(1024, 768); }
                    if (shown == 8) { camera.setTactical(true, scene); }
                    if (shown < 8) { camera.orbit(.5f, 0); }
                }
                if (chain.present(current, board)) {
                    shown++;
                    if (!visible && shown == 12) { break; }
                }
            }
            System.out.println("Presented " + shown + " board frames");
        }
    }

    private static void capture(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands,
          VulkanBuffer readback, BoardScene scene, BoardCamera camera, Path path) throws IOException {
        var cmd = commands.begin();
        board.accept(cmd, target);
        target.copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        ByteBuffer pixels = readback.mapped();
        int count = WIDTH * HEIGHT;
        var ids = new BitSet(scene.tiles().size() + 1);
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        int covered = 0;
        for (int p = 0; p < count; p++) {
            int id = pixels.getInt(4 * (count + p));
            float z = pixels.getFloat(4 * (2 * count + p));
            if (id < 0 || id > scene.tiles().size() || (id == 0 ? z != 1 : !(z >= 0 && z < 1))) {
                throw new AssertionError("Invalid board ID/depth at pixel " + p + ": " + id + ", " + z);
            }
            if (id > 0) { ids.set(id); covered++; }
            int i = p * 4;
            image.setRGB(p % WIDTH, p / WIDTH, (pixels.get(i) & 255) << 16
                  | (pixels.get(i + 1) & 255) << 8 | (pixels.get(i + 2) & 255));
        }
        if (covered == 0 || !ImageIO.write(image, "png", path.toFile())) {
            throw new AssertionError("No rendered board image");
        }
        int picks = verifyGroundPicks(board, scene, camera, pixels);
        System.out.printf("Board %s: %d visible hex IDs, %d pixels, %d ground picks%n",
              path, ids.cardinality(), covered, picks);
    }

    private static int verifyGroundPicks(VulkanBoardRenderer board, BoardScene scene, BoardCamera camera,
          ByteBuffer pixels) {
        int count = WIDTH * HEIGHT;
        int stride = Math.ceilDiv(scene.tiles().size(), 192);
        int open = 0, verified = 0;
        for (int i = stride / 2; i < scene.tiles().size(); i += stride) {
            var tile = scene.tiles().get(i);
            if (tile.liquid().present() || tile.backdrop().present()) { continue; }
            var center = BoardGeometry.center(tile.coords(), tile.groundLevel());
            var ndc = center.cpy().prj(camera.camera.combined);
            int x = (int) ((1 + ndc.x) * .5f * WIDTH);
            int y = (int) ((1 - ndc.y) * .5f * HEIGHT);
            if (x < 1 || y < 1 || x >= WIDTH - 1 || y >= HEIGHT - 1) { continue; }
            if (tile.features().isEmpty()) { open++; }
            var hit = board.pick(x, y, WIDTH, HEIGHT);
            if (hit == null || hit.face() == null) { continue; }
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
            if (Math.abs(depth - pixels.getFloat(4 * (2 * count + p))) > 4 * Math.ulp(1f)) { continue; }
            int expected = VulkanScene.id(scene, hit.coords());
            int actual = pixels.getInt(4 * (count + p));
            if (actual != expected && !adjacentId(pixels, count + p, expected)) {
                throw new AssertionError("Ground pick at (" + x + ", " + y + ") returned " + hit.coords()
                      + " (ID " + expected + "), rendered ID " + actual);
            }
            verified++;
        }
        // A broken ray or projection must not silently discard every sample on a board with open ground.
        if (verified < Math.min(8, Math.ceilDiv(open, 16))) {
            throw new AssertionError("Only " + verified + " ground picks verified for " + open + " open samples");
        }
        return verified;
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
