/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteOrder;
import java.nio.IntBuffer;

import org.megamek.render.vulkan.VulkanBuffer;

/** Compare camera effects and color controls against a fixed, unadjusted view. */
final class VulkanDepthCuesCheck {
    private final VulkanBoardSession view;
    private final VulkanBuffer readback;
    private final BoardCamera camera;
    private final int width, height, pixels;
    private final IntBuffer reference;

    private VulkanDepthCuesCheck(VulkanBoardSession view, BoardCamera camera, VulkanBuffer readback) {
        this.view = view;
        this.camera = camera;
        this.readback = readback;
        width = view.target().width();
        height = view.target().height();
        pixels = width * height;
        reference = IntBuffer.allocate(3 * pixels);
    }

    static void verify(VulkanBoardSession view, BoardCamera camera, VulkanBuffer readback, boolean eid) {
        var board = view.board();
        var check = new VulkanDepthCuesCheck(view, camera, readback);
        board.atmosphere(BoardAtmosphere.DEFAULTS);
        board.vignette(false);
        for (boolean perspective : new boolean[] { true, false }) {
            camera.setPerspective(perspective);
            camera.reset(board.scene());
            check.projection();
        }
        check.vignette();
        check.colorGrading();
        camera.setTactical(true, board.scene());
        check.excluded("Tactical");
        camera.setTactical(false, board.scene());
        if (eid) {
            board.eid(true);
            check.excluded("EID");
            board.eid(false);
        }
        board.depthCues(false);
    }

    // Advance only the weather integration. Both explicit animation clocks stay fixed across the comparison.
    private IntBuffer frame(double elapsed) {
        view.board().advance(elapsed);
        return VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0, 0)
              .order(ByteOrder.nativeOrder()).asIntBuffer();
    }

    private void baseline() {
        view.board().depthCues(false);
        reference.clear().put(frame(0)).flip();
    }

    private void geometry(IntBuffer result) {
        if (!reference.slice(pixels, 2 * pixels).equals(result.slice(pixels, 2 * pixels))) {
            throw new AssertionError("Camera effect changed object IDs or depth");
        }
    }

    private void excluded(String mode) {
        baseline();
        view.board().depthCues(true);
        if (!reference.equals(frame(0))) { throw new AssertionError("Depth cues leaked into " + mode); }
    }

    private double distance(int pixel) {
        // Native reversed D32 already contains the nearest water surface. Zero belongs to the sky.
        double depth = Float.intBitsToFloat(reference.get(2 * pixels + pixel));
        if (depth == 0) { return Double.POSITIVE_INFINITY; }
        double near = camera.camera.near, far = camera.camera.far;
        return camera.perspective() ? near * far / (near + (far - near) * depth) : far - (far - near) * depth;
    }

    /** Independent reference for the middle two fifths of the view in depth-cues-focus.frag. */
    private double focus() {
        double sum = 0, weights = 0;
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                float dx = (x + .5f) / 16 - .5f, dy = (y + .5f) / 16 - .5f;
                double depth = distance((int) ((.5f + dy * .4f) * height) * width + (int) ((.5f + dx * .4f) * width));
                if (!Double.isFinite(depth)) { continue; }
                double weight = Math.exp(-8 * (dx * dx + dy * dy));
                sum += depth * weight;
                weights += weight;
            }
        }
        if (weights == 0) { throw new AssertionError("No surface in the depth cue focus area"); }
        return sum / weights;
    }

    private void projection() {
        baseline();
        double focus = focus();
        float span = height * camera.camera.zoom;
        view.board().depthCues(true);
        var result = frame(0);
        geometry(result);
        int front = 0, hazed = 0;
        for (int i = 0; i < pixels; i++) {
            double depth = distance(i);
            boolean changed = reference.get(i) != result.get(i);
            if (!Double.isFinite(depth) || depth < focus - .01 * span) {
                if (changed) { throw new AssertionError("Haze touched foreground or sky at pixel " + i); }
                if (Double.isFinite(depth)) { front++; }
            } else if (depth > focus + .05 * span && changed) {
                hazed++;
            }
        }
        if (front < 16 || hazed < 16) { throw new AssertionError("Missing separation around focus " + focus); }
        view.board().depthCues(false);
        if (!reference.equals(frame(0))) { throw new AssertionError("Disabling depth cues did not restore the board"); }
        System.out.printf("Verified %s depth cues on %d foreground and %d hazed pixels%n",
              camera.perspective() ? "perspective" : "orthographic", front, hazed);

        if (!camera.perspective()) {
            // Move along the parallel rays. Framing stays fixed while the measured focus moves towards the eye.
            var origin = camera.focus.cpy();
            camera.center(origin.cpy().mulAdd(camera.camera.direction, .3f * span));
            view.board().depthCues(true);
            frame(0);
            camera.center(origin);
            double limit = focus - .01 * span;
            int cut = changedInFront(limit, 0);
            int easing = changedInFront(limit, .3);
            int settled = changedInFront(limit, 3);
            if (!(cut > easing && easing > settled)) {
                throw new AssertionError("Expected focus to settle after the cut, got " + cut + ", " + easing
                      + ", " + settled + " changed foreground pixels");
            }
        }
    }

    private int changedInFront(double limit, double elapsed) {
        var result = frame(elapsed);
        int changed = 0;
        for (int i = 0; i < pixels; i++) {
            if (reference.get(i) != result.get(i) && distance(i) < limit) { changed++; }
        }
        return changed;
    }

    private void vignette() {
        baseline();
        view.board().vignette(true);
        var result = frame(0);
        geometry(result);
        int center = height / 2 * width + width / 2;
        if (result.get(center) != reference.get(center)) { throw new AssertionError("Vignette changed the center"); }
        for (int i : new int[] { 0, width - 1, pixels - width, pixels - 1 }) {
            if (brightness(result.get(i)) >= brightness(reference.get(i))) {
                throw new AssertionError("Vignette did not darken corner " + i);
            }
        }
        view.board().vignette(false);
        if (!reference.equals(frame(0))) { throw new AssertionError("Vignette did not switch off"); }
    }

    private IntBuffer grade(float balance, float tint, float saturation, float contrast) {
        view.board().tuneWeather(new GpuAtmosphere.Options(0, false, 0, 0, 0, 0, 0, 0, 0, 0,
              balance, tint, saturation, contrast));
        var result = frame(0);
        geometry(result);
        return result;
    }

    private void colorGrading() {
        baseline();
        for (int sign : new int[] { -1, 1 }) {
            var balance = grade(sign, 0, 1, 1);
            long warmth = 0;
            for (int i = 0; i < pixels; i++) {
                int before = reference.get(i), after = balance.get(i);
                warmth += (after & 255) - (before & 255) - ((after >>> 16) & 255) + ((before >>> 16) & 255);
            }
            if (sign * warmth <= pixels) { throw new AssertionError("Wrong red/blue balance at " + sign); }

            var tint = grade(0, sign, 1, 1);
            long green = 0;
            for (int i = 0; i < pixels; i++) {
                green += ((tint.get(i) >>> 8) & 255) - ((reference.get(i) >>> 8) & 255);
            }
            if (sign * green >= -pixels) { throw new AssertionError("Wrong green/magenta tint at " + sign); }
        }

        var gray = grade(0, 0, 0, 1);
        for (int i = 0; i < pixels; i++) {
            int color = gray.get(i);
            if ((color & 255) != ((color >>> 8) & 255) || (color & 255) != ((color >>> 16) & 255)) {
                throw new AssertionError("Zero saturation left color at pixel " + i);
            }
        }
        var contrast = grade(0, 0, 1, 1.5f);
        for (int i = 0; i < pixels; i++) {
            for (int shift = 0; shift < 24; shift += 8) {
                int value = (reference.get(i) >>> shift) & 255;
                float expected = Math.clamp(127.5f + (value - 127.5f) * 1.5f, 0, 255);
                if (Math.abs(((contrast.get(i) >>> shift) & 255) - expected) > 1) {
                    throw new AssertionError("Contrast did not pivot at display mid-gray at pixel " + i);
                }
            }
        }
        view.board().tuneWeather(GpuAtmosphere.Options.DEFAULTS);
        if (!reference.equals(frame(0))) { throw new AssertionError("Resetting color did not restore the scene"); }
        System.out.printf("Verified white balance, tint, saturation, contrast and reset on %d pixels%n", pixels);
    }

    private static int brightness(int color) {
        return (color & 255) + ((color >>> 8) & 255) + ((color >>> 16) & 255);
    }
}
