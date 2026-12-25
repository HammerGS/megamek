/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBiomeVegetation.FULL_PIXELS;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBiomeVegetation.START_PIXELS;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.HEIGHT;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.WIDTH;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

import megamek.common.board.Coords;
import org.megamek.render.math.MathUtils;
import org.megamek.render.vulkan.VulkanBuffer;

/** Inspect the interior of a planted marsh hex. Only depth distinguishes moving reeds from rippling soil. */
record VulkanSedgeCheck(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Coords at) {
    private record Sample(float[] depth, int[] color) { }

    void verify(Path file) throws IOException {
        var board = view.board();
        var original = board.backdrop();
        board.setGrass(false, 1);
        try {
            // One complete travelling wave later the local phase repeats. Any remaining motion must
            // come from the board's changing gust strength or bearing.
            var wind = new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .72f, 45);
            float later = MathUtils.PI2 / BoardAtmosphere.Effects.gustRate(wind.wind());
            float close = FULL_PIXELS[0] * 1.25f;
            int radius = radius(close);
            board.atmosphere(BoardAtmosphere.DEFAULTS);
            var bare = tactical(close, radius);
            var calm = sample(close, radius, 0);
            checkCover(bare, calm, radius, 0, close);
            if (!Arrays.equals(calm.depth, sample(close, radius, later).depth)) {
                throw new AssertionError("Marsh reeds moved without wind at " + at);
            }
            // Even the one-segment clumps need a silhouette from directly above in calm air.
            float middle = .95f * START_PIXELS[0];
            int middleRadius = radius(middle);
            checkCover(tactical(middle, middleRadius), sample(middle, middleRadius, 0), middleRadius, 1, middle);
            board.atmosphere(new BoardAtmosphere.Settings(13, 0, 0, 3, 0, 0, wind));
            var first = sample(close, radius, 0);
            var gust = sample(close, radius, later);
            VulkanBoardPreview.save(readback.mapped(), file);
            int moved = 0;
            float tolerance = tolerance();
            for (int i = 0; i < gust.depth.length; i++) {
                if (Math.abs(gust.depth[i] - first.depth[i]) > tolerance && gust.color[i] != first.color[i]) {
                    moved++;
                }
            }
            if (moved < 16) { throw new AssertionError("Unchanging marsh wind at " + at); }
            var paused = sample(close, radius, later);
            if (!Arrays.equals(gust.depth, paused.depth) || !Arrays.equals(gust.color, paused.color)) {
                throw new AssertionError("Paused marsh changed at " + at);
            }
            System.out.printf("Verified %d moving sedge pixels at %s, still in calm air and on pause%n", moved, at);
            for (int lod = 0; lod < START_PIXELS.length; lod++) {
                if (lod > 0) {
                    float width = .95f * START_PIXELS[lod - 1];
                    int span = radius(width);
                    checkCover(tactical(width, span), sample(width, span, 0), span, lod, width);
                }
                transition(START_PIXELS[lod]);
                transition((START_PIXELS[lod] + FULL_PIXELS[lod]) * .5f);
                transition(FULL_PIXELS[lod]);
            }
            float far = START_PIXELS[START_PIXELS.length - 1] - 1;
            if (!Arrays.equals(tactical(far, radius(far)).depth, sample(far, radius(far), 0).depth)) {
                throw new AssertionError("Sedge geometry remained past the final fade at " + at);
            }
        } finally {
            camera.setTactical(false, board.scene());
            board.atmosphere(original);
            board.setGrass(true, 1);
        }
    }

    private static int radius(float width) {
        return Math.min(Math.min(WIDTH, HEIGHT) / 2, (int) (.26f * width));
    }

    private float tolerance() {
        return BoardRelief.metres(.04f) / (camera.camera.far - camera.camera.near);
    }

    private Sample tactical(float width, int radius) {
        camera.setTactical(true, view.board().scene());
        var bare = sample(width, radius, 0);
        camera.setTactical(false, view.board().scene());
        return bare;
    }

    private Sample sample(float width, int radius, float seconds) {
        var board = view.board();
        var scene = board.scene();
        camera.camera.zoom = BoardGeometry.width() / width;
        camera.center(BoardGeometry.center(at, scene.tile(at).elevation()));
        var frame = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, seconds, 0);
        int bytes = WIDTH * HEIGHT * 4;
        int id = VulkanScene.id(scene, at);
        float[] depth = new float[4 * radius * radius];
        int[] color = new int[depth.length];
        int i = 0;
        for (int y = HEIGHT / 2 - radius; y < HEIGHT / 2 + radius; y++) {
            for (int x = WIDTH / 2 - radius; x < WIDTH / 2 + radius; x++) {
                int p = (y * WIDTH + x) * 4;
                if (frame.getInt(bytes + p) != id) { throw new AssertionError("Lost sedge owner at " + x + "," + y); }
                depth[i] = frame.getFloat(2 * bytes + p);
                if (!Float.isFinite(depth[i])) { throw new AssertionError("Invalid sedge depth"); }
                color[i++] = frame.getInt(p);
            }
        }
        return new Sample(depth, color);
    }

    private void checkCover(Sample bare, Sample planted, int radius, int lod, float width) {
        int visible = 0;
        float tolerance = tolerance();
        for (int i = 0; i < bare.depth.length; i++) {
            if (planted.depth[i] <= bare.depth[i] + tolerance) { continue; }
            if (visible++ != 0) { continue; }
            int x = WIDTH / 2 - radius + i % (2 * radius), y = HEIGHT / 2 - radius + i / (2 * radius);
            var hit = view.board().pick(x, y, WIDTH, HEIGHT);
            if (hit == null || hit.face() == null || !at.equals(hit.coords())) {
                throw new AssertionError("Sedge obscured ground pick at " + x + "," + y);
            }
        }
        if (visible < (lod == 0 ? 16 : 1)) { throw new AssertionError("Missing sedge LOD" + lod + " at " + at); }
        System.out.printf("Verified %d SEDGE LOD%d pixels at %s, %.1f pixels/hex%n", visible, lod, at, width);
    }

    /** Step across a dissolve by much less than a pixel, keeping time and the sample area fixed. */
    private void transition(float width) {
        int radius = radius(width);
        var before = sample(width - .001f, radius, 0);
        var after = sample(width + .001f, radius, 0);
        float tolerance = tolerance();
        int changed = 0;
        for (int i = 0; i < before.depth.length; i++) {
            if (Math.abs(before.depth[i] - after.depth[i]) > tolerance) { changed++; }
        }
        if (changed > 2 + before.depth.length / 500) {
            throw new AssertionError("Sedge popped at " + width + " pixels/hex (" + changed + " pixels)");
        }
    }
}
