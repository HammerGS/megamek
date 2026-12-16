/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Random;
import java.util.concurrent.CompletableFuture;

/** Repeating wave gradients, foam, caustics and rainfall for the board materials. */
final class WaterDetail {
    static final int DETAIL_SIZE = 256;
    static final int RAIN_NOISE_SIZE = 64;

    private WaterDetail() {}

    /** The rain noise: the red channel is the puddle field; water borrows the independent green and blue noise. */
    static MaterialPixels rainNoisePixels() {
        byte[] pixels = new byte[RAIN_NOISE_SIZE * RAIN_NOISE_SIZE * 4];
        Random random = new Random(0x7261696eL);
        Random waterRandom = new Random(0x7761746572L);
        for (int i = 0; i < pixels.length; i += 4) {
            pixels[i] = (byte) random.nextInt(256);
            pixels[i + 1] = (byte) waterRandom.nextInt(256);
            pixels[i + 2] = (byte) waterRandom.nextInt(256);
            pixels[i + 3] = (byte) 255;
        }
        return new MaterialPixels(RAIN_NOISE_SIZE, RAIN_NOISE_SIZE, pixels);
    }

    /** The detail maps' RGBA bytes, the same for every terrain: computed once per process, on the common pool. */
    private static CompletableFuture<byte[]> detailPixels;

    /** Start once while the view is opening. Both renderers consume the same RGBA bytes. */
    static synchronized CompletableFuture<byte[]> prepareDetail() {
        if (detailPixels == null) { detailPixels = GpuAssets.pooled(WaterDetail::detailBytes); }
        return detailPixels;
    }

    private static byte[] detailBytes() {
        int size = DETAIL_SIZE;
        float[] slopeX = new float[size * size], slopeY = new float[size * size];
        Random random = new Random(0x7761746572L);
        // Random-phase waves on integer wave vectors: a small wind-driven ripple spectrum that tiles in both
        // directions. Spread about one axis, the shader's downwind, crests run in short trains instead of bumps, yet
        // cross each other widely enough never to line up into ruled stripes.
        waves(random, 128, 3, 26, 2.2f, 1.3f, slopeX, slopeY);
        float[] foam = foam(random, size);
        float squared = 0;
        for (int i = 0; i < slopeX.length; i++) { squared += slopeX[i] * slopeX[i] + slopeY[i] * slopeY[i]; }
        // Three standard deviations fill the encoding; rarer, steeper facets saturate harmlessly.
        float range = 3 * (float) Math.sqrt(squared / (2 * slopeX.length));
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        for (float value : foam) { low = Math.min(low, value); high = Math.max(high, value); }
        float[] caustics = caustics(random, size);
        byte[] rgba = new byte[size * size * 4];
        for (int i = 0; i < slopeX.length; i++) {
            rgba[i * 4] = unorm8(0.5f + 0.5f * slopeX[i] / range);
            rgba[i * 4 + 1] = unorm8(0.5f + 0.5f * slopeY[i] / range);
            // Contrast leaves foam free to break into patches instead of a uniform haze.
            float froth = (foam[i] - low) / (high - low);
            rgba[i * 4 + 2] = unorm8(froth * froth * (3 - 2 * froth));
            rgba[i * 4 + 3] = unorm8(caustics[i]);
        }
        return rgba;
    }

    /** Sums wave slopes as separable angle additions: two table lookups per wave and texel, no trigonometry. */
    private static void waves(Random random, int count, float shortest, float longest, float falloff, float spread,
          float[] slopeX, float[] slopeY) {
        int size = DETAIL_SIZE;
        float[] cosX = new float[size], sinX = new float[size], cosY = new float[size], sinY = new float[size];
        for (int wave = 0; wave < count; wave++) {
            // Log-uniform wave numbers, in cycles per tile, with amplitude falling off toward short ripples.
            double number = shortest * Math.pow(longest / shortest, random.nextDouble());
            // A wave and its opposite share one axis; spread is the half-angle around it, most waves near the axis.
            double angle = (random.nextDouble() + random.nextDouble() - 1) * spread;
            int kx = (int) Math.round(number * Math.cos(angle)), ky = (int) Math.round(number * Math.sin(angle));
            if (kx == 0 && ky == 0) { continue; }
            float amplitude = (float) Math.pow(Math.hypot(kx, ky), -falloff);
            double phase = random.nextDouble() * Math.PI * 2;
            for (int i = 0; i < size; i++) {
                double x = Math.PI * 2 * kx * i / size, y = Math.PI * 2 * ky * i / size + phase;
                cosX[i] = (float) Math.cos(x);
                sinX[i] = (float) Math.sin(x);
                cosY[i] = (float) Math.cos(y);
                sinY[i] = (float) Math.sin(y);
            }
            float gradientX = -amplitude * (float) (Math.PI * 2 * kx);
            float gradientY = -amplitude * (float) (Math.PI * 2 * ky);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    float sine = sinX[x] * cosY[y] + cosX[x] * sinY[y];
                    slopeX[y * size + x] += gradientX * sine;
                    slopeY[y * size + x] += gradientY * sine;
                }
            }
        }
    }

    /**
     * Tiling gradient-noise fBm: soft, organic blobs with no preferred direction, so thresholded foam breaks into
     * rounded patches and strands instead of the diamonds that a few interfering plane waves would form.
     */
    private static float[] foam(Random random, int size) {
        float[] result = new float[size * size];
        float amplitude = 1;
        for (int cells = 8; cells <= 128; cells *= 2, amplitude *= 0.65f) {
            float[] gradientX = new float[cells * cells], gradientY = new float[cells * cells];
            for (int i = 0; i < gradientX.length; i++) {
                double angle = random.nextDouble() * Math.PI * 2;
                gradientX[i] = (float) Math.cos(angle);
                gradientY[i] = (float) Math.sin(angle);
            }
            float scale = cells / (float) size;
            for (int y = 0; y < size; y++) {
                int y0 = (int) (y * scale), y1 = (y0 + 1) % cells;
                float ty = y * scale - y0, sy = ty * ty * ty * (ty * (ty * 6 - 15) + 10);
                for (int x = 0; x < size; x++) {
                    int x0 = (int) (x * scale), x1 = (x0 + 1) % cells;
                    float tx = x * scale - x0, sx = tx * tx * tx * (tx * (tx * 6 - 15) + 10);
                    float a = gradientX[y0 * cells + x0] * tx + gradientY[y0 * cells + x0] * ty;
                    float b = gradientX[y0 * cells + x1] * (tx - 1) + gradientY[y0 * cells + x1] * ty;
                    float c = gradientX[y1 * cells + x0] * tx + gradientY[y1 * cells + x0] * (ty - 1);
                    float d = gradientX[y1 * cells + x1] * (tx - 1) + gradientY[y1 * cells + x1] * (ty - 1);
                    float top = a + (b - a) * sx, bottom = c + (d - c) * sx;
                    result[y * size + x] += amplitude * (top + (bottom - top) * sy);
                }
            }
        }
        return result;
    }

    /**
     * A tiling network of focused light: bright where two warped Voronoi cells meet. Two drifting copies are
     * combined by their minimum in the shader, so the web re-forms continuously like light under moving ripples.
     */
    private static float[] caustics(Random random, int size) {
        int cells = 8;
        float cell = size / (float) cells;
        float[] pointX = new float[cells * cells], pointY = new float[cells * cells];
        for (int i = 0; i < pointX.length; i++) {
            pointX[i] = (i % cells + 0.15f + 0.7f * random.nextFloat()) * cell;
            pointY[i] = (i / cells + 0.15f + 0.7f * random.nextFloat()) * cell;
        }
        float[] result = new float[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                // A gentle periodic warp bends the straight cell borders into rounded filaments.
                float wx = x + 0.22f * cell * (float) Math.sin(Math.PI * 2 * (2 * y / (double) size + 0.13));
                float wy = y + 0.22f * cell * (float) Math.sin(Math.PI * 2 * (3 * x / (double) size + 0.61));
                int column = (int) Math.floor(wx / cell), row = (int) Math.floor(wy / cell);
                float first = Float.POSITIVE_INFINITY, second = Float.POSITIVE_INFINITY;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int c = Math.floorMod(column + dx, cells), r = Math.floorMod(row + dy, cells);
                        float px = pointX[r * cells + c] + (column + dx - c) * cell;
                        float py = pointY[r * cells + c] + (row + dy - r) * cell;
                        float distance = (float) Math.hypot(wx - px, wy - py);
                        if (distance < first) {
                            second = first;
                            first = distance;
                        } else if (distance < second) {
                            second = distance;
                        }
                    }
                }
                float border = (second - first) / cell;
                float line = 1 - Math.clamp(border / 0.2f, 0, 1);
                result[y * size + x] = line * line * (3 - 2 * line);
            }
        }
        return result;
    }

    static byte unorm8(float value) {
        return (byte) Math.round(Math.clamp(value, 0, 1) * 255);
    }
}
