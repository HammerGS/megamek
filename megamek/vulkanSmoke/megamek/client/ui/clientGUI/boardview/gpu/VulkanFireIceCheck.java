/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.HEIGHT;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanMapPreview.WIDTH;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.function.IntPredicate;

import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;

/** Fixed close views of the river cross section and two snow-covered cliff profiles in Fire And Ice 2. */
record VulkanFireIceCheck(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path) {
    private static final Coords RIVER = new Coords(4, 0);

    // The terrain LOD is selected at scene preparation, before the first frame.
    static void prepare(BoardCamera camera, BoardScene scene, String name, boolean present) {
        if (present || !name.equalsIgnoreCase("16x17 Fire And Ice 2.board") || WIDTH < 440 || HEIGHT < 360) {
            throw new IllegalArgumentException(
                  "checkFireIce requires offscreen 16x17 Fire And Ice 2.board at least 440x360");
        }
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.orbit(180, BoardCamera.ISOMETRIC_TILT);
        focus(camera, scene, RIVER);
    }

    private static void focus(BoardCamera camera, BoardScene scene, Coords at) {
        camera.look(BoardGeometry.center(at, scene.tile(at).elevation()), BoardGeometry.width() / 200);
    }

    void verify() throws IOException {
        var river = capture(RIVER);
        int owner = VulkanScene.id(view.board().scene(), RIVER);
        IntPredicate water = p -> {
            int red = river.get(p) & 255;
            return (river.get(p + 1) & 255) > red + 9 && (river.get(p + 2) & 255) > red + 9;
        };
        check("0501 water face", -36, 56, 72, 24, .75,
              p -> water.test(p) && river.getInt(WIDTH * HEIGHT * 4 + p) == owner);
        check("0501 dry wall below water", -36, 89, 72, 21, .85, water.negate());

        var drift = snow(capture(new Coords(7, 13)), 0, -6);
        check("0814 snow on slope", -24, 70, 82, 16, .55, drift);
        check("0814 snow on scree", 96, 126, 105, 16, .60, drift);
        check("0814 exposed grass", 98, 160, 120, 20, .70, drift.negate());

        var toe = snow(capture(new Coords(12, 12)), -162, -32);
        check("1313 snow below cliff", -200, 150, 95, 26, .55, toe);
        check("1313 snow below shoulder", -15, 140, 55, 20, .55, toe);
        check("1313 exposed cliff", -206, 70, 86, 23, .75, toe.negate());
    }

    private ByteBuffer capture(Coords at) throws IOException {
        focus(camera, view.board().scene(), at);
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        String name = "fire-ice-" + at.getBoardNum();
        VulkanBoardPreview.save(pixels, path.resolve(name + ".png"));
        VulkanBoardPreview.profile(view.gpu(), view.board(), view.target(), view.commands(), name, null);
        return pixels;
    }

    // Use nearby undisturbed snow as a brightness reference for each view.
    private static IntPredicate snow(ByteBuffer pixels, int x, int y) {
        int sum = 0;
        for (int dy = 0; dy < 12; dy++) {
            for (int dx = 0; dx < 24; dx++) {
                sum += minChannel(pixels, offset(x + dx, y + dy));
            }
        }
        double threshold = .82 * sum / (12 * 24);
        return p -> minChannel(pixels, p) >= threshold;
    }

    private static int minChannel(ByteBuffer pixels, int p) {
        return Math.min(pixels.get(p) & 255, Math.min(pixels.get(p + 1) & 255, pixels.get(p + 2) & 255));
    }

    // Pixel offsets relative to the projected hex center at 200 pixels per hex.
    private static int offset(int x, int y) {
        return 4 * ((HEIGHT / 2 + y) * WIDTH + WIDTH / 2 + x);
    }

    private static void check(String label, int x, int y, int width, int height, double minimum, IntPredicate matches) {
        int hits = 0;
        for (int dy = 0; dy < height; dy++) {
            for (int dx = 0; dx < width; dx++) {
                if (matches.test(offset(x + dx, y + dy))) { hits++; }
            }
        }
        double coverage = (double) hits / (width * height);
        System.out.printf("%s coverage %.1f%%%n", label, coverage * 100);
        if (coverage < minimum) {
            throw new AssertionError(label + " coverage " + coverage + " below " + minimum);
        }
    }
}
