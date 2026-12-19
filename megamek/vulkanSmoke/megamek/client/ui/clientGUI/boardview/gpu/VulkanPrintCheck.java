/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanPipelineCache;
import org.megamek.render.vulkan.VulkanTarget;

/** Export while drawing, replacing the live terrain and closing the window. */
final class VulkanPrintCheck {
    private static final Path OUTPUT = Path.of("board-print.jpg").toAbsolutePath();
    private static final Path DURING_EDIT = Path.of("board-print-during-edit.jpg").toAbsolutePath();
    private record Shared(long textures, long geometry) { }

    static void verify(String device, File file) throws Exception {
        record MapView(BoardScene live, BoardScene print, BoardScene replacement) { }
        var capture = new FutureTask<>(() -> {
            try (var source = VulkanMapPreview.open(file)) {
                return new MapView(source.takeFrame().scene(), source.printScene(),
                      GpuEditorTerrainPreviews.scene(Board.createEmptyBoard(4, 4)));
            }
        });
        SwingUtilities.invokeAndWait(capture);
        var map = capture.get();
        var camera = VulkanMapPreview.camera(map.live(), null, 1);
        camera.reset(map.live());
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.height() / GpuBoardPrint.PIXELS_PER_HEX;
        camera.update();
        // Prepare the replacement up front so the live cache changes as soon as the second print starts.
        var revisions = new ArrayDeque<VulkanScene.Revision>();
        revisions.add(new VulkanScene.Load(map.live(), camera, BoardAtmosphere.DEFAULTS).build(null, true));
        revisions.add(new VulkanScene.Load(map.replacement(), camera, BoardAtmosphere.DEFAULTS)
              .build(new VulkanScene.EditCache()));
        var pending = new CompletableFuture<Void>();
        var cancelled = new CompletableFuture<Void>();
        try (var gpu = VulkanDevice.open(device); var cache = new VulkanPipelineCache(gpu, Path.of("cache"))) {
            VulkanBoardSession.run(gpu, cache, null, VulkanTarget.Mode.READBACK, camera,
                  empty -> revisions.remove(), true, Boolean.getBoolean("explicitOffsets"), null, view -> {
                      if (!revisions.isEmpty()) {
                          export(view, map.print());
                          exportSpace(view);
                          start(view, map.print(), pending, DURING_EDIT);
                          return true;
                      }
                      // Only the print can still be holding the old terrain.
                      await(view, pending);
                      if (Files.mismatch(OUTPUT, DURING_EDIT) != -1) { throw new AssertionError("Edit reached print"); }
                      System.out.println("Verified identical JPEG across terrain replacement");
                      start(view, map.replacement(), cancelled, Path.of("cancelled-print.jpg"));
                      return false;
                  });
            if (!cancelled.isCancelled() || gpu.memoryUsage().count() != 0) {
                throw new AssertionError("Print survived shutdown or leaked allocations: " + gpu.memoryUsage());
            }
            System.out.println("Verified cancellation and zero allocations after board shutdown");
        }
    }

    private static void start(VulkanBoardSession view, BoardScene scene, CompletableFuture<Void> saved, Path target) {
        var request = new GpuBoardPrint.Request(scene, target, () -> saved.complete(null), saved::completeExceptionally);
        var gray = new GpuAtmosphere.Options(0, false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);
        view.printer().start(view, request, BoardAtmosphere.DEFAULTS, gray, view.board().switches(), false,
              view.board().picking().objects() != null);
    }

    private static void await(VulkanBoardSession view, CompletableFuture<Void> saved) {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(4);
        while (view.printer().current() != null) {
            if (System.nanoTime() > deadline) { throw new AssertionError("Print stalled"); }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
        saved.join();
    }

    private static void exportSpace(VulkanBoardSession view) throws IOException {
        var file = Path.of("board-print-space.jpg").toAbsolutePath();
        var saved = new CompletableFuture<Void>();
        start(view, VulkanSpaceCheck.scene(false), saved, file);
        await(view, saved);
        var image = ImageIO.read(file.toFile());
        int dark = 0;
        for (int y = 0; y < image.getHeight(); y += 13) {
            for (int x = 0; x < image.getWidth(); x += 13) {
                if ((image.getRGB(x, y) & 255) < 100) { dark++; }
            }
        }
        if (dark < image.getWidth() * image.getHeight() / (13 * 13 * 2)) {
            throw new AssertionError("Space printed as blank paper");
        }
        // One sky spans the sheet: a star does not come back one tile to the right.
        int tile = GpuBoardPrint.TILE_SIZE, stars = 0, repeated = 0;
        for (int y = 0; y < Math.min(tile, image.getHeight()); y++) {
            for (int x = 0; x + tile < image.getWidth(); x++) {
                if (bright(image.getRGB(x, y))) {
                    stars++;
                    if (bright(image.getRGB(x + tile, y))) { repeated++; }
                }
            }
        }
        if (stars < 50 || repeated * 4 > stars) {
            throw new AssertionError(repeated + " of " + stars + " stars repeat one print tile to the right");
        }
        System.out.println("Verified one space sky across the print's tiles (" + repeated + " of " + stars
              + " stars repeat a tile away)");
    }

    private static boolean bright(int rgb) {
        return Math.max(rgb >> 16 & 255, Math.max(rgb >> 8 & 255, rgb & 255)) > 140;
    }

    private static void export(VulkanBoardSession view, BoardScene scene) throws IOException {
        var gpu = view.gpu();
        var target = view.target();
        int bytes = target.readbackBytes();
        try (var readback = new VulkanBuffer(gpu, bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var original = ByteBuffer.allocate(bytes);
            original.put(0, VulkanBoardPreview.render(view.board(), target, view.commands(), readback, 0), 0, bytes);
            var live = gpu.memoryUsage();
            var saved = new CompletableFuture<Void>();
            // The completion callback runs before the print worker releases the shared assets.
            var shared = saved.thenApply(ignored -> new Shared(view.assets().textures.sharedBytes(),
                  view.assets().geometry.sharedBytes()));
            long start = System.nanoTime();
            start(view, scene, saved, OUTPUT);
            int frames = 0;
            while (view.printer().current() != null) {
                if (!original.equals(VulkanBoardPreview.render(view.board(), target, view.commands(), readback, 0))) {
                    throw new AssertionError("Printing altered live color, depth or picking");
                }
                frames++;
                if (System.nanoTime() - start > TimeUnit.MINUTES.toNanos(4)) { throw new AssertionError("Print stalled"); }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
            var used = shared.join();
            System.out.printf("Printed in %.2f s during %d live frames, shared %,d texture and %,d mesh bytes, "
                        + "live %,d and peak %,d device bytes%n", (System.nanoTime() - start) * 1e-9, frames,
                  used.textures(), used.geometry(), live.bytes(), gpu.peakAllocationBytes());
            if (used.textures() == 0 || !live.equals(gpu.memoryUsage())) {
                throw new AssertionError("No texture sharing or print allocations still live: " + gpu.memoryUsage());
            }
        }
        var image = ImageIO.read(OUTPUT.toFile());
        // A mapsheet at 200 DPI: 1.125-inch columns plus the last hex's outer corner, 1.3-inch rows plus the stagger.
        int width = (int) Math.round((scene.width() * 1.125 + .375) * 200);
        int height = (int) Math.round((scene.height() + .5) * 1.3 * 200);
        if (image.getWidth() != width || image.getHeight() != height) {
            throw new AssertionError("Printed " + image.getWidth() + "x" + image.getHeight() + " instead of " + width
                  + "x" + height);
        }
        // Odd columns sit half a row lower: north up and unmirrored, paper shows above column 1 and below column 0.
        int last = height - 65;
        if (!paper(image, 375, 65) || paper(image, 150, 65) || !paper(image, 150, last) || paper(image, 375, last)) {
            throw new AssertionError("Print is flipped, mirrored or lost its paper");
        }
        for (int x : new int[] { 0, scene.width() - 1 }) {
            for (int y : new int[] { 0, scene.height() - 1 }) {
                // The hex number below the top edge of each corner hex, each in another tile.
                int left = 225 * x + 90, top = 260 * y + 130 * (x & 1) + 10, ink = 0;
                for (int py = top; py < top + 50; py++) {
                    for (int px = left; px < left + 120; px++) {
                        if ((image.getRGB(px, py) & 255) <= 20) { ink++; }
                    }
                }
                if (ink < 100) { throw new AssertionError("Missing hex number " + new Coords(x, y).getBoardNum()); }
            }
        }
        int samples = 0;
        for (int y = 0; y < image.getHeight(); y += 13) {
            for (int x = 0; x < image.getWidth(); x += 13) {
                int rgb = image.getRGB(x, y);
                int r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
                if (Math.max(Math.abs(r - g), Math.abs(b - g)) > 6) { throw new AssertionError("Print lost grayscale"); }
                if (r > 20 && r < 235) { samples++; }
            }
        }
        if (samples < (long) image.getWidth() * image.getHeight() / (13 * 13 * 4)) {
            throw new AssertionError("Missing terrain in " + OUTPUT);
        }
        System.out.printf("Verified a %dx%d north-up mapsheet on white paper with every corner's hex number%n",
              width, height);
    }

    /** Only white paper in the nine-pixel square around x, y. */
    private static boolean paper(BufferedImage image, int x, int y) {
        for (int py = y - 4; py <= y + 4; py++) {
            for (int px = x - 4; px <= x + 4; px++) {
                if ((image.getRGB(px, py) & 255) < 250) { return false; }
            }
        }
        return true;
    }
}
