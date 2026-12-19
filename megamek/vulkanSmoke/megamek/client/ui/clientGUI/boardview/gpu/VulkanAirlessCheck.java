/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import megamek.common.board.Coords;
import megamek.common.planetaryConditions.Atmosphere;
import megamek.common.planetaryConditions.AtmosphericTaint;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** The same capture at a water hex in all three environments. Use Kozice Valley with -PcheckAirless=25,5. */
final class VulkanAirlessCheck {
    static final BoardAtmosphere.Settings VACUUM = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
          BoardAtmosphere.Effects.NONE, Atmosphere.VACUUM);
    static final BoardAtmosphere.Settings ZERO = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
          BoardAtmosphere.Effects.NONE, Atmosphere.STANDARD, 25, true, AtmosphericTaint.BREATHABLE, 0);

    private VulkanAirlessCheck() { }

    static void verify(String device, boolean offsets, BoardCamera camera, BoardSource.Frame frame, Coords at)
          throws IOException {
        var scene = frame.scene();
        var pool = scene.tile(at);
        if (pool == null || pool.waterDepth() <= 0 || pool.frozen() || BoardBridge.feature(pool) != null) {
            throw new IllegalArgumentException("Choose open water at least one level deep");
        }
        var skies = List.of(BoardAtmosphere.DEFAULTS, VACUUM, ZERO, BoardAtmosphere.DEFAULTS).iterator();
        var timeline = new VulkanPlayback();
        camera.setPerspective(false);
        camera.camera.zoom = 6 * BoardGeometry.width() / VulkanMapPreview.WIDTH;
        camera.center(BoardGeometry.center(at, pool.elevation()));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var sky = skies.next();
            timeline.accept(VulkanUpdateCheck.weather(frame, sky), 0, false);
            var load = new VulkanScene.Load(timeline.landscape(), camera, sky, frame.boardState(), false,
                  BoardSwitches.BASE, false);
            var revision = load.build();
            if (sky.pressure().isVacuum() && (revision.water() != null || revision.spray() != null)
                  || sky == VACUUM && revision.ice() == null
                  || sky == ZERO && (revision.magma() != null || revision.ice() != null)) {
                throw new AssertionError("Wrong liquid passes for " + sky);
            }
            return revision;
        }, false, offsets, null, view -> {
            var board = view.board();
            var shown = board.picking().scene();
            if (!timeline.apply(board, true) || board.scene().tiles() != shown.tiles()) {
                throw new AssertionError("Unit support and picking use different ground");
            }
            var sky = board.atmosphere();
            boolean airless = sky.pressure().isVacuum();
            if (airless ? shown.tiles().stream().anyMatch(t -> !t.barren()
                  || t.features().stream().anyMatch(BoardPlanting::naturalPlant)) : shown.tiles() != scene.tiles()) {
                throw new AssertionError("Lost or stale vegetation for " + sky);
            }
            var target = view.target();
            int width = target.width(), height = target.height();
            var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
            Files.createDirectories(path);
            try (var pixels = new VulkanBuffer(view.gpu(), target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                String name = sky == ZERO ? "zero" : sky == VACUUM ? "vacuum" : skies.hasNext() ? "day" : "restored";
                var image = VulkanBoardPreview.render(board, target, view.commands(), pixels, 0);
                VulkanBoardPreview.save(image, path.resolve("landscape-" + name + ".png"));
                if (sky == VACUUM) {
                    int bytes = width * height * 4;
                    var still = ByteBuffer.allocate(bytes).put(image.slice(0, bytes)).flip();
                    image = VulkanBoardPreview.render(board, target, view.commands(), pixels, 0, 7.5f);
                    if (!still.equals(image.slice(0, bytes))) { throw new AssertionError("Ice moved with liquid time"); }
                }
                for (int d = 0; d < 6; d++) {
                    var upper = scene.neighbor(pool, d);
                    if (upper == null || upper.elevation() <= pool.elevation() || !BoardSurface.waterSlope(pool, upper)) {
                        continue;
                    }
                    var lip = BoardGeometry.center(upper.coords(), upper.elevation())
                          .lerp(BoardGeometry.center(at, pool.elevation()), .5f);
                    camera.look(lip, 2.6f * BoardGeometry.width() / width);
                    image = VulkanBoardPreview.render(board, target, view.commands(), pixels, 0);
                    VulkanBoardPreview.save(image, path.resolve("channel-" + name + ".png"));
                    camera.look(BoardGeometry.center(at, pool.elevation()), 6 * BoardGeometry.width() / width);
                    break;
                }
                camera.setIsometric(false);
                // Changing the orbit can anchor the camera on a bank. Probe the same hex centre in every state.
                camera.center(BoardGeometry.center(at, shown.tile(at).elevation()));
                image = VulkanBoardPreview.render(board, target, view.commands(), pixels, 0);
                VulkanBoardPreview.save(image, path.resolve("overhead-" + name + ".png"));
                int x = width / 2, y = height / 2;
                var hit = board.pick(x, y, width, height);
                int id = image.getInt(4 * (width * height + y * width + x));
                if (hit == null || !hit.coords().equals(at) || id != VulkanScene.id(scene, at)) {
                    throw new AssertionError("Lost the centre hex in " + name);
                }
                float z = board.boardPoint(x, y, width, height).z;
                float expected = (sky == ZERO ? pool.floor() : pool.elevation()) * BoardGeometry.level();
                if (airless && Math.abs(z - expected) > .05f * BoardGeometry.level()) {
                    throw new AssertionError("Expected support " + expected + " in " + name + ", got " + z);
                }
                System.out.printf("Verified %s at %s, picked z=%.2f%n", name, at.getBoardNum(), z);
                camera.setIsometric(true);
                camera.center(BoardGeometry.center(at, pool.elevation()));
            }
            return skies.hasNext();
        });
    }
}
