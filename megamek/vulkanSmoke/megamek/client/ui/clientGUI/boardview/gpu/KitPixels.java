/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import javax.imageio.ImageIO;

/** Compares top-left RGBA8, R32_UINT and D32 planes without changing the producer's buffer position. */
final class KitPixels {
    private static final int CLEAR = 0x090e13;
    private static final int INVALID = 0xff00ff, ID = 0xffa000, DEPTH = 0x00ffff, RGB = 0xff3030;

    private KitPixels() { }

    private static final class Frame {
        final ByteBuffer data;
        final int[] colors, counts;
        private final boolean reversed;
        boolean painted;

        Frame(ByteBuffer source, int pixels, int objects, boolean reversed) {
            this.reversed = reversed;
            data = source.slice(source.position(), Math.multiplyExact(pixels, 12)).order(ByteOrder.nativeOrder());
            colors = new int[pixels];
            counts = new int[objects + 1];
        }

        int id(int p) { return data.getInt(4 * (colors.length + p)); }
        float depth(int p) {
            float value = data.getFloat(4 * (2 * colors.length + p));
            return reversed ? 1 - value : value;
        }

        boolean sample(int p) {
            int offset = p * 4;
            colors[p] = ((data.get(offset) & 255) << 16) | ((data.get(offset + 1) & 255) << 8)
                  | (data.get(offset + 2) & 255);
            int id = id(p);
            if (id < 0 || id >= counts.length) { return false; }
            counts[id]++;
            float z = depth(p);
            if (id == 0) { return z == 1f && difference(colors[p], CLEAR) <= 1; }
            painted |= difference(colors[p], CLEAR) > 1;
            return Float.isFinite(z) && z >= 0 && z < 1;
        }

        boolean complete() {
            for (int count : counts) { if (count == 0) { return false; } }
            return painted;
        }

        boolean near(int p, int width, int value) {
            int x = p % width;
            for (int row = p - width; row <= p + width; row += width) {
                if (row < 0 || row >= colors.length) { continue; }
                if (id(row) == value || (x > 0 && id(row - 1) == value)
                      || (x + 1 < width && id(row + 1) == value)) { return true; }
            }
            return false;
        }

        boolean interior(int p, int width, int id) {
            return p >= width && p < colors.length - width && p % width != 0 && p % width != width - 1
                  && id(p - 1) == id && id(p + 1) == id && id(p - width) == id && id(p + width) == id;
        }
    }

    /**
     * Different rasterizers can round shared edges differently. Allow ID disagreement only within one pixel of
     * both silhouettes or when OpenGL independently switches foreground to background at ±0.5/255 alpha.
     * Isolated thin geometry must flip on an independent shift of at most 1/256 pixel. A change between
     * two different nonzero IDs is always an error. All differences count against the same 0.5% cap.
     * Compare depth and RGB on the common interior, allowing
     * isolated triangle ties (0.2% for depth, 0.5% for RGB) and a mean maximum-channel error of two 8-bit steps.
     */
    static void verify(String label, int width, int height, ByteBuffer actual, GlKitReference.Reference reference,
          int objects, Path output) throws IOException {
        int n = Math.multiplyExact(width, height);
        var vk = new Frame(actual, n, objects, true);
        var gl = reference == null ? null : new Frame(reference.pixels(), n, objects, false);
        int[] diff = new int[n];
        int cutout = 0, subpixel = 0;
        int invalid = 0, mismatched = 0, displaced = 0, interior = 0, depthErrors = 0, colorErrors = 0;
        long sum = 0;
        for (int p = 0; p < n; p++) {
            boolean valid = vk.sample(p);
            if (gl != null) { valid &= gl.sample(p); }
            if (!valid) {
                invalid++;
                diff[p] = INVALID;
            } else if (gl != null) {
                int id = vk.id(p);
                if (id != gl.id(p)) {
                    mismatched++;
                    boolean edge = id == 0 || gl.id(p) == 0;
                    int offset = p * Integer.BYTES;
                    if (edge && reference.cutoffBoundary(offset, Math.max(id, gl.id(p)))) {
                        cutout++;
                    } else if (edge && reference.rasterBoundary(offset, id)) {
                        subpixel++;
                    } else if (!edge || !gl.near(p, width, id) || !vk.near(p, width, gl.id(p))) {
                        if (displaced++ < 3) {
                            System.out.printf("%s mismatch at %d,%d: VK %d, GL %d%n", label, p % width, p / width,
                                  id, gl.id(p));
                        }
                    }
                    diff[p] = ID;
                } else if (id != 0 && vk.interior(p, width, id) && gl.interior(p, width, id)) {
                    interior++;
                    int error = difference(vk.colors[p], gl.colors[p]);
                    sum += error;
                    if (error > 6) {
                        colorErrors++;
                        diff[p] = RGB;
                    }
                    if (Math.abs(vk.depth(p) - gl.depth(p)) > 0.0002f) {
                        depthErrors++;
                        diff[p] = DEPTH;
                    }
                }
            }
        }
        Files.createDirectories(output);
        write(output.resolve(label + ".png"), width, height, vk.colors);
        boolean ok = invalid == 0 && vk.complete();
        String result = label + " Vulkan samples by ID " + Arrays.toString(vk.counts) + ", invalid " + invalid;
        if (gl != null) {
            ok &= gl.complete() && interior > 0 && displaced == 0 && mismatched <= allowance(n - gl.counts[0])
                  && depthErrors <= Math.max(1, interior / 500) && colorErrors <= allowance(interior)
                  && sum <= 2L * interior;
            for (int id = 1; id <= objects; id++) {
                ok &= Math.abs(gl.counts[id] - vk.counts[id]) <= allowance(gl.counts[id]);
            }
            result += String.format(Locale.ROOT, ", GL %s, differing IDs %d (%d cutout, %d subpixel, %d displaced), interior %d, "
                        + "depth errors %d, RGB errors %d, mean max RGB delta %.3f",
                  Arrays.toString(gl.counts), mismatched, cutout, subpixel, displaced, interior, depthErrors, colorErrors,
                  (double) sum / Math.max(1, interior));
        }
        if (!ok) {
            if (gl != null) { write(output.resolve(label + "-gl.png"), width, height, gl.colors); }
            for (int p = 0; p < n; p++) {
                if (diff[p] == 0) { diff[p] = (vk.colors[p] >>> 2) & 0x3f3f3f; }
            }
            Path file = output.resolve(label + "-diff.png");
            write(file, width, height, diff);
            throw new AssertionError(result + ". " + file + " (magenta invalid, orange ID, cyan depth, red RGB)");
        }
        System.out.println(result);
    }

    private static int allowance(int pixels) { return Math.max(4, pixels / 200); }

    private static int difference(int a, int b) {
        return Math.max(Math.abs((a >> 16) - (b >> 16)), Math.max(Math.abs(((a >> 8) & 255) - ((b >> 8) & 255)),
              Math.abs((a & 255) - (b & 255))));
    }

    private static void write(Path file, int width, int height, int[] colors) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, width, height, colors, 0, width);
        if (!ImageIO.write(image, "png", file.toFile())) { throw new IOException("No PNG writer for " + file); }
    }
}
