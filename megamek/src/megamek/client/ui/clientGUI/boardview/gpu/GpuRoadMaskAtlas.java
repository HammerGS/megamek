/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** Block-compressed mask cells and conservative triangle coverage for the Vulkan road atlas. */
final class GpuRoadMaskAtlas {
    private static final int BLEED = 2;

    private GpuRoadMaskAtlas() { }

    /**
     * A mask as its slot holds it: a rectangle of {@code width} x {@code height} texels (multiples of 4) as BC4 blocks,
     * row by row, and its tint (0xRRGGBB), or -1 where its colour is data and the rectangle holds its four channels.
     */
    record Cell(int width, int height, int tint, ByteBuffer blocks) { }

    /**
     * Summed area table over the mask's coverage blocks, built once per distinct mask during scene preparation.
     * Only an all-zero BC4 block is known to be empty. A constant tint or the three adjacent data channels
     * have no effect on visibility. A one-block border of zero sums makes rectangle lookups branch free.
     */
    static final class Coverage {
        private final int width, height, stride;
        private final int[] sums;

        Coverage(Cell cell, int width, int height) {
            this.width = width;
            this.height = height;
            stride = side(width) / 4 + 1;
            int rows = side(height) / 4;
            sums = new int[stride * (rows + 1)];
            for (int y = 0; y < rows; y++) {
                int covered = 0;
                for (int x = 0; x < stride - 1; x++) {
                    if (cell.blocks().getLong((y * (cell.width() / 4) + x) * 8) != 0) { covered++; }
                    int at = y * stride + x + 1;
                    sums[at + stride] = sums[at] + covered;
                }
            }
        }

        long bytes() { return (long) Integer.BYTES * sums.length; }

        /** UVs are local to the mask. Include both linear filter taps and its duplicated edge texels. */
        boolean intersects(float u0, float v0, float u1, float v1, float u2, float v2) {
            int left = first(u0, u1, u2, width), right = past(u0, u1, u2, width);
            int top = first(v0, v1, v2, height) * stride, bottom = past(v0, v1, v2, height) * stride;
            return sums[bottom + right] - sums[top + right] != sums[bottom + left] - sums[top + left];
        }

        private static int first(float a, float b, float c, int size) {
            return (int) (Math.clamp(Math.min(a, Math.min(b, c)), 0, 1) * size) / 4;
        }

        private static int past(float a, float b, float c, int size) {
            return ((int) Math.ceil(Math.clamp(Math.max(a, Math.max(b, c)), 0, 1) * size) + 1) / 4 + 1;
        }
    }
    /** A cell's side: a mask's texels and their doubled edge, to whole blocks. */
    private static int side(int texels) { return (texels + BLEED + 3) & ~3; }

    /**
     * A mask as its slot holds it, each channel in BC4 blocks: its coverage in one cell (the mask, its edge doubled,
     * then repeated to whole blocks), and where its colour is not one tint over all its texels, red right of it, green
     * under it and blue right of and under it.
     */
    static Cell encode(BoardScene.Pixels pixels) {
        int width = pixels.width(), height = pixels.height(), cw = side(width), ch = side(height);
        int[] rgba = new int[width * height];
        pixels.writeRgba(IntBuffer.wrap(rgba), 0, rgba.length);
        int tint = rgba[0] >>> 8;
        for (int value : rgba) {
            if (value >>> 8 != tint) {
                tint = -1;
                break;
            }
        }
        int cells = tint < 0 ? 2 : 1;
        ByteBuffer blocks = ByteBuffer.allocateDirect(cells * cw / 4 * cells * ch / 4 * 8).order(ByteOrder.LITTLE_ENDIAN);
        int[] rows = new int[4], block = new int[16];
        Bc4 encoder = new Bc4();
        for (int by = 0; by < cells * ch; by += 4) {
            int top = by % ch - 1;
            for (int i = 0; i < 4; i++) { rows[i] = Math.clamp(top + i, 0, height - 1) * width; }
            for (int bx = 0; bx < cells * cw; bx += 4) {
                // RGBA's shift to each cell's channel: A, then R right of it, G under it, B right of and under it.
                int shift = bx < cw ? by < ch ? 0 : 16 : by < ch ? 24 : 8;
                int x = bx % cw - 1, x1 = x + 1, x2 = x + 2, x3 = x + 3;
                if (x < 0 || x3 >= width) {
                    x = Math.clamp(x, 0, width - 1);
                    x1 = Math.min(x1, width - 1);
                    x2 = Math.min(x2, width - 1);
                    x3 = Math.min(x3, width - 1);
                }
                int first = rgba[rows[0] + x] >>> shift & 255;
                int different = 0;
                for (int row = 0; row < 4; row++) {
                    int at = rows[row], i = 4 * row;
                    block[i] = rgba[at + x] >>> shift & 255;
                    block[i + 1] = rgba[at + x1] >>> shift & 255;
                    block[i + 2] = rgba[at + x2] >>> shift & 255;
                    block[i + 3] = rgba[at + x3] >>> shift & 255;
                    different |= (first ^ block[i]) | (first ^ block[i + 1])
                          | (first ^ block[i + 2]) | (first ^ block[i + 3]);
                }
                // Solid blocks use the same value for both endpoints and zero indices.
                blocks.putLong(different == 0 ? first * 0x101L : encoder.encode(block));
            }
        }
        return new Cell(cells * cw, cells * ch, tint, blocks.flip());
    }

    /**
     * BC4's encoder: a 4x4 block of one channel (0 to 255, row by row) as its 8 bytes, little-endian: two endpoints and
     * sixteen 3-bit indices. Both modes with the block's extremes as endpoints (eight values; six and exact 0 and 255,
     * for a coverage edge's empty and full texels), each refitted once by least squares; the one that errs less.
     */
    private static final class Bc4 {
        private final int[] palette = new int[8];
        private final int[] indices = new int[16];

        long encode(int[] values) {
            int min = 255, max = 0, innerMin = 255, innerMax = 0;
            for (int v : values) {
                min = Math.min(min, v);
                max = Math.max(max, v);
                if (v != 0 && v != 255) {
                    innerMin = Math.min(innerMin, v);
                    innerMax = Math.max(innerMax, v);
                }
            }
            long eight = fitted(values, max, min);
            long eightError = error;
            if (eightError == 0 || min > 0 && max < 255) { return eight; }
            if (innerMin > innerMax) { innerMin = innerMax = 0; }
            long six = fitted(values, innerMin, innerMax);
            return error < eightError ? six : eight;
        }

        /** The squared error of the last code {@link #fitted} returned. */
        private long error;

        /** Endpoints (e0, e1) with the nearest indices, and once more refitted to those indices; the better code. */
        private long fitted(int[] values, int e0, int e1) {
            long code = code(values, e0, e1);
            if (error == 0) { return code; }
            long first = error;
            boolean eight = e0 > e1;
            double aa = 0, ab = 0, bb = 0, av = 0, bv = 0;
            for (int i = 0; i < 16; i++) {
                int index = indices[i];
                if (!eight && index >= 6) { continue; }
                double t = index == 0 ? 0 : index == 1 ? 1 : (index - 1) / (eight ? 7.0 : 5.0);
                aa += (1 - t) * (1 - t);
                ab += (1 - t) * t;
                bb += t * t;
                av += (1 - t) * values[i];
                bv += t * values[i];
            }
            double det = aa * bb - ab * ab;
            if (Math.abs(det) < 1e-9) {
                error = first;
                return code;
            }
            int f0 = (int) Math.clamp(Math.round((av * bb - bv * ab) / det), 0, 255);
            int f1 = (int) Math.clamp(Math.round((bv * aa - av * ab) / det), 0, 255);
            // The endpoints' order is the mode: keep it.
            if (eight ? f0 <= f1 : f0 > f1) {
                error = first;
                return code;
            }
            long refit = code(values, f0, f1);
            if (error < first) { return refit; }
            error = first;
            return code;
        }

        /** The code of endpoints (e0, e1) and each value's nearest entry; its squared error in {@link #error}. */
        private long code(int[] values, int e0, int e1) {
            palette[0] = e0;
            palette[1] = e1;
            if (e0 > e1) {
                for (int i = 1; i < 7; i++) { palette[i + 1] = Math.round(((7 - i) * e0 + i * e1) / 7f); }
            } else {
                for (int i = 1; i < 5; i++) { palette[i + 1] = Math.round(((5 - i) * e0 + i * e1) / 5f); }
                palette[6] = 0;
                palette[7] = 255;
            }
            long bits = 0, total = 0;
            for (int i = 0; i < 16; i++) {
                int best = 0, bestError = Integer.MAX_VALUE;
                for (int p = 0; p < 8; p++) {
                    int d = values[i] - palette[p];
                    if (d * d < bestError) {
                        bestError = d * d;
                        best = p;
                    }
                }
                indices[i] = best;
                bits |= (long) best << (3 * i);
                total += bestError;
            }
            error = total;
            return e0 | (long) e1 << 8 | bits << 16;
        }
    }
}
