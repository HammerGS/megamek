/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;

/** Compare exposed sky to the UI palette independently of the renderer's gradient and scene lighting. */
final class VulkanBackdropCheck {
    private VulkanBackdropCheck() { }

    static void verify(ByteBuffer pixels, int width, int height, BoardAtmosphere.Settings sky) {
        var palette = BoardAtmosphere.skyPalette(sky, BoardAtmosphere.DEFAULT_TAINT_STRENGTH, false);
        var top = palette.sky();
        var bottom = palette.horizon();
        double gain = Math.pow(2, sky.exposure());
        int bytes = width * height * 4;
        int columns = Math.min(5, width);
        int[] expected = new int[3];
        int samples = 0;
        for (int y = 0; y < height; y++) {
            boolean first = true;
            for (int column = 0; column < columns; column++) {
                int x = column * (width - 1) / Math.max(1, columns - 1);
                int at = (y * width + x) * 4;
                int id = pixels.getInt(bytes + at);
                float depth = pixels.getFloat(2 * bytes + at);
                if (id != 0 && depth != 0) { continue; }
                if (id != 0 || depth != 0 || (pixels.get(at + 3) & 255) != 255) {
                    throw new AssertionError("Invalid sky ID, depth or alpha at " + x + ", " + y);
                }
                if (first) {
                    // The first row of a Vulkan readback is the top of the screen.
                    double t = 1 - (y + .5) / height;
                    double weight = t * t * (3 - 2 * t);
                    expected[0] = code(bottom.r, top.r, weight, gain);
                    expected[1] = code(bottom.g, top.g, weight, gain);
                    expected[2] = code(bottom.b, top.b, weight, gain);
                    first = false;
                }
                for (int channel = 0; channel < 3; channel++) {
                    int actual = pixels.get(at + channel) & 255;
                    if (Math.abs(actual - expected[channel]) > 1) {
                        throw new AssertionError("Sky at " + x + ", " + y + " channel " + channel
                              + " expected " + expected[channel] + " but got " + actual);
                    }
                }
                samples++;
            }
        }
        if (samples > 0) { System.out.printf("Verified %d sky pixels at %.2f EV%n", samples, sky.exposure()); }
    }

    /** The UI applies only user EV and its historical gamma 2.2 shoulder to the authored palette. */
    private static int code(float horizon, float zenith, double weight, double gain) {
        double light = Math.pow(horizon + (zenith - horizon) * weight, 2.2) * gain;
        double shoulder = light <= .6 ? light : 1 - .4 * Math.exp(-((light - .6) / .4));
        return (int) Math.round(255 * Math.pow(shoulder, 1 / 2.2));
    }
}
