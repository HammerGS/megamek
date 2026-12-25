/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;

/** Compares top-left RGBA8, R32_UINT and D32 planes without changing the producer's buffer position. */
final class KitPixels {
    private static final int CLEAR = 0x090e13;

    private KitPixels() { }

    /** Both draws use the same pipeline, sample locations and order, so every attachment byte should match. */
    static void verify(String label, int width, int height, ByteBuffer actual, ByteBuffer direct,
          int objects, Path output) throws IOException {
        int pixels = Math.multiplyExact(width, height);
        int plane = Math.multiplyExact(pixels, 4);
        int bytes = Math.multiplyExact(plane, 3);
        ByteBuffer data = actual.slice(actual.position(), bytes).order(ByteOrder.nativeOrder());
        int mismatch = data.mismatch(direct.slice(direct.position(), bytes));
        int[] colors = new int[pixels];
        int[] counts = new int[objects + 1];
        int invalid = 0;
        boolean painted = false;
        for (int p = 0; p < pixels; p++) {
            int offset = p * 4;
            int color = ((data.get(offset) & 255) << 16) | ((data.get(offset + 1) & 255) << 8)
                  | (data.get(offset + 2) & 255);
            colors[p] = color;
            int id = data.getInt(plane + offset);
            float depth = data.getFloat(2 * plane + offset);
            if (id < 0 || id > objects) {
                invalid++;
                continue;
            }
            counts[id]++;
            if (id == 0) {
                if (depth != 0 || difference(color, CLEAR) > 1) { invalid++; }
            } else {
                if (!(depth > 0 && depth <= 1)) { invalid++; }
                painted |= difference(color, CLEAR) > 1;
            }
        }
        Files.createDirectories(output);
        write(output.resolve(label + ".png"), width, height, colors);
        String result = label + " Vulkan samples by ID " + Arrays.toString(counts) + ", invalid " + invalid;
        if (mismatch >= 0) {
            int pixel = (mismatch % plane) / 4;
            String attachment = mismatch < plane ? "color" : mismatch < 2 * plane ? "ID" : "depth";
            throw new AssertionError(result + ". Indirect and direct " + attachment + " differ at "
                  + pixel % width + "," + pixel / width);
        }
        if (invalid > 0 || !painted || Arrays.stream(counts).anyMatch(count -> count == 0)) {
            throw new AssertionError(result);
        }
        System.out.println(result);
    }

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
