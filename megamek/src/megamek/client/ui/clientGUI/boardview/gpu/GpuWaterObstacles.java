/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.BitSet;

/**
 * Divert the river around solid waterline samples once at terrain build time. Distances here are in
 * field texels, velocities in signed current codes. Ripples and foam read the same corrected current.
 */
final class GpuWaterObstacles {
    private static final int STEPS = 7;
    // A blocked face, one cell per pressure pass and a centred difference. Also covers the diagonal width probes.
    static final int REACH = STEPS + 2;

    final BitSet solids = new BitSet();
    final float[] drain;
    private final int width, height;

    GpuWaterObstacles(int width, int height) {
        this.width = width;
        this.height = height;
        drain = new float[width * height];
    }

    void route(byte[] pixels) {
        int size = width * height;
        int[] active = new int[size];
        int count = 0;
        for (int i = width; i < size - width; i++) {
            int p = i * 4;
            int shore = Byte.toUnsignedInt(pixels[p]);
            if (shore >= 128 && shore < 255 && drain[i] < 1 && i % width > 0 && i % width < width - 1
                  && (pixels[p + 2] != (byte) 128 || pixels[p + 3] != (byte) 128)) {
                active[count++] = i;
            }
        }
        if (count == 0) { return; }

        float[] pressure = new float[size], loss = new float[size];
        if (!solids.isEmpty()) {
            float[] next = new float[size];
            for (int step = 1; step <= STEPS; step++) {
                // Carry the lee of each obstruction downstream, tapering to the undisturbed flow.
                float shelter = BoardRelief.smooth(1 - (step - 1f) / STEPS);
                for (int n = 0; n < count; n++) {
                    int i = active[n];
                    float u = Byte.toUnsignedInt(pixels[4 * i + 2]) - 128;
                    float v = Byte.toUnsignedInt(pixels[4 * i + 3]) - 128;
                    float distance = step / (float) Math.sqrt(u * u + v * v);
                    float x = i % width - distance * u, y = i / width - distance * v;
                    if (x < 0 || x >= width - 1 || y < 0 || y >= height - 1) { continue; }
                    int j = (int) y * width + (int) x;
                    float a = cover(j, x - (int) x);
                    float b = cover(j + width, x - (int) x);
                    loss[i] = Math.max(loss[i], shelter * BoardRelief.lerp(a, b, y - (int) y));
                }
                // Correct only the lost flux. Projecting the whole river would cancel the deliberate
                // sources and sinks at inlets and waterfalls. A closed face exchanges no pressure.
                for (int n = 0; n < count; n++) {
                    int i = active[n];
                    int u = Byte.toUnsignedInt(pixels[4 * i + 2]) - 128;
                    int v = Byte.toUnsignedInt(pixels[4 * i + 3]) - 128;
                    float residual = face(loss, pressure, i, i + 1, u) + face(loss, pressure, i, i - 1, -u)
                          + face(loss, pressure, i, i + width, v) + face(loss, pressure, i, i - width, -v);
                    next[i] = pressure[i] + .65f * (pressure[i] - next[i]) + .33f * residual;
                }
                float[] previous = pressure;
                pressure = next;
                next = previous;
            }
        }

        for (int n = 0; n < count; n++) {
            int i = active[n], p = 4 * i;
            float u = Byte.toUnsignedInt(pixels[p + 2]) - 128, v = Byte.toUnsignedInt(pixels[p + 3]) - 128;
            float speed = (float) Math.sqrt(u * u + v * v);
            float dx = u / speed, dy = v / speed;
            // Share the velocity deficit across the four faces. Only the most sheltered water turns
            // back outwards. Further downstream the side streams close over the wake.
            float gx = loss[i + 1] - loss[i - 1], gy = loss[i + width] - loss[i - width];
            float shelter = (2 * loss[i] + loss[i + 1] + loss[i - 1] + loss[i + width] + loss[i - width]) / 6;
            float forward = 1 - 1.72f * shelter;
            float turn = .34f * (dy * gx - dx * gy) * BoardRelief.smooth(4 * loss[i] - 3);
            float x = u * forward - v * turn + correction(pressure, i, 1);
            float y = v * forward + u * turn + correction(pressure, i, width);

            // Compare the local opening with the reach on either side of it. An ordinary straight wall
            // displaces the same amount in all three sections, so it cannot accelerate a parallel current.
            float squeeze = 0;
            for (int side = -5; side <= 5; side += 2) {
                float sx = i % width - dy * side, sy = i / width + dx * side;
                float here = obstruction(pixels, sx, sy);
                if (here <= 0) { continue; }
                float before = obstruction(pixels, sx - dx * 6, sy - dy * 6);
                float after = obstruction(pixels, sx + dx * 6, sy + dy * 6);
                squeeze += Math.max(0, here - .5f * (before + after)) * (1 - .09f * Math.abs(side));
            }
            float gain = 1 + .35f * squeeze;
            float limit = Math.min(127, 2 * speed);
            float length = (float) Math.sqrt(x * x + y * y);
            if (length * gain > limit) { gain = limit / length; }
            // Keep the upstream component of either eddy below a quarter of the incoming speed,
            // even beside an accelerated jet. Preserve its turn as it slows.
            float returning = -(dx * x + dy * y);
            if (returning * gain > .25f * speed) { gain = .25f * speed / returning; }
            // At the lip the stream must still pour over its own drop, never recirculate up a chute.
            pixels[p + 2] = (byte) (128 + Math.round(BoardRelief.lerp(x * gain, u, drain[i])));
            pixels[p + 3] = (byte) (128 + Math.round(BoardRelief.lerp(y * gain, v, drain[i])));
        }
    }

    private float cover(int i, float t) {
        return (solids.get(i) ? 1 - t : 0) + (solids.get(i + 1) ? t : 0);
    }

    private float obstruction(byte[] pixels, float x, float y) {
        if (x < 0 || x >= width - 1 || y < 0 || y >= height - 1) { return 0; }
        int p = ((int) y * width + (int) x) * 4;
        float a = shore(pixels, p, x - (int) x), b = shore(pixels, p + width * 4, x - (int) x);
        return BoardRelief.smooth((138 - BoardRelief.lerp(a, b, y - (int) y)) / 20);
    }

    private static float shore(byte[] pixels, int p, float t) {
        return BoardRelief.lerp(Byte.toUnsignedInt(pixels[p]), Byte.toUnsignedInt(pixels[p + 4]), t);
    }

    private float face(float[] loss, float[] pressure, int i, int j, int outward) {
        return solids.get(j) ? outward : pressure[j] - pressure[i] + .5f * (loss[i] + loss[j]) * outward;
    }

    private float correction(float[] pressure, int i, int step) {
        float a = solids.get(i - step) ? pressure[i] : pressure[i - step];
        float b = solids.get(i + step) ? pressure[i] : pressure[i + step];
        return .68f * (a - b);
    }
}
