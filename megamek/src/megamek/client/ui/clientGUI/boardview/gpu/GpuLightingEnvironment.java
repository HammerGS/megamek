/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.Locale;
import javax.imageio.ImageIO;

import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.megamek.render.math.Color;

/** A window's lighting panorama. Imported images filter off-thread; small generated skies rebuild on control changes. */
final class GpuLightingEnvironment {
    static final int WIDTH = BoardLightingSky.WIDTH, HEIGHT = BoardLightingSky.HEIGHT;
    private static final int LEVELS = 6;
    static final int FILTER_WIDTH = 3 * (WIDTH + 2), FILTER_HEIGHT = 2 * (HEIGHT + 2);
    private static final int SAMPLES = 256;
    /** Generated skies retain the original RGB map. Imports own a filtered RGBA atlas. */
    private final float[] pixels;
    private final Color upward;
    final String name;
    /** Generated skies leave the lower hemisphere to the receiving material's existing ground bounce. */
    final boolean generated;

    private GpuLightingEnvironment(String name, float[] source, int width, int height) {
        this.name = name;
        generated = false;
        pixels = filter(source, width, height);
        int at = (((LEVELS - 1) / 3 * (HEIGHT + 2) + 1) * FILTER_WIDTH
              + (LEVELS - 1) % 3 * (WIDTH + 2) + 1) * 4;
        upward = new Color();
        upward.r = pixels[at]; upward.g = pixels[at + 1]; upward.b = pixels[at + 2]; upward.a = 1;
    }

    private GpuLightingEnvironment(BoardLightingSky.Result sky) {
        name = "Generated atmospheric lighting";
        generated = true;
        // Vulkan shades generated reflections analytically. Only the visible sky needs the unfiltered map.
        pixels = sky.radiance();
        upward = sky.upward();
    }

    static GpuLightingEnvironment generated(BoardLightingSky.Result sky) {
        return new GpuLightingEnvironment(sky);
    }

    static GpuLightingEnvironment load(Path path) throws IOException {
        if (path.toString().toLowerCase(Locale.ROOT).endsWith(".hdr")) {
            try (var stack = MemoryStack.stackPush()) {
                var width = stack.mallocInt(1); var height = stack.mallocInt(1); var channels = stack.mallocInt(1);
                if (!STBImage.stbi_info(path.toString(), width, height, channels)) {
                    throw new IOException("Cannot read HDR image: " + STBImage.stbi_failure_reason());
                }
                checkSize(width.get(0), height.get(0));
                FloatBuffer data = STBImage.stbi_loadf(path.toString(), width, height, channels, 3);
                if (data == null) { throw new IOException("Cannot read HDR image: " + STBImage.stbi_failure_reason()); }
                float[] linear;
                try {
                    linear = new float[data.remaining()];
                    // STB frees the buffer at its current position, which must stay at the allocation base.
                    data.get(0, linear);
                } finally {
                    STBImage.stbi_image_free(data);
                }
                for (float value : linear) {
                    if (!Float.isFinite(value) || value < 0 || value > 65504) {
                        throw new IOException("HDR radiance must be finite, nonnegative and fit RGBA16F (maximum 65504).");
                    }
                }
                return new GpuLightingEnvironment(path.getFileName().toString(), linear, width.get(0), height.get(0));
            }
        }
        BufferedImage image = ImageIO.read(path.toFile());
        if (image == null) { throw new IOException("Use a 2:1 panoramic PNG, JPEG or Radiance HDR image."); }
        checkSize(image.getWidth(), image.getHeight());
        float[] linear = new float[image.getWidth() * image.getHeight() * 3];
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y), at = (y * image.getWidth() + x) * 3;
                linear[at] = GpuColor.linear((rgb >> 16 & 255) / 255f);
                linear[at + 1] = GpuColor.linear((rgb >> 8 & 255) / 255f);
                linear[at + 2] = GpuColor.linear((rgb & 255) / 255f);
            }
        }
        return new GpuLightingEnvironment(path.getFileName().toString(), linear, image.getWidth(), image.getHeight());
    }

    private static void checkSize(int width, int height) throws IOException {
        if (width != height * 2 || height < 2 || width > 8192) {
            throw new IOException("Use a 2:1 equirectangular panorama, up to 8192 × 4096 pixels.");
        }
    }

    Color upwardIrradiance() { return upward; }

    /** The unblurred RGBA tile, including the seam and pole gutters, for the Vulkan sky pass. */
    int[] panorama() {
        int[] rgba = new int[(WIDTH + 2) * (HEIGHT + 2) * 4];
        int to = 0;
        for (int y = 0; y < HEIGHT + 2; y++) {
            for (int x = 0; x < WIDTH + 2; x++) {
                int from = generated
                      ? (Math.clamp(y - 1, 0, HEIGHT - 1) * WIDTH + Math.floorMod(x - 1, WIDTH)) * 3
                      : (y * FILTER_WIDTH + x) * 4;
                rgba[to++] = Float.floatToRawIntBits(pixels[from]);
                rgba[to++] = Float.floatToRawIntBits(pixels[from + 1]);
                rgba[to++] = Float.floatToRawIntBits(pixels[from + 2]);
                rgba[to++] = Float.floatToRawIntBits(1);
            }
        }
        return rgba;
    }

    /** Upload the six imported roughness tiles in shader order, including their seam and pole gutters. */
    void write(FloatBuffer destination) {
        destination.put(0, pixels);
    }

    private static float[] filter(float[] source, int width, int height) {
        float[] result = new float[FILTER_WIDTH * FILTER_HEIGHT * 4];
        double[] lx = new double[SAMPLES], ly = new double[SAMPLES], lz = new double[SAMPLES];
        for (int level = 0; level < LEVELS; level++) {
            int startX = level % 3 * (WIDTH + 2), startY = level / 3 * (HEIGHT + 2);
            int sampleCount = level == 0 ? 1 : SAMPLES;
            double a2 = Math.pow((double) level / (LEVELS - 1), 4);
            double weight = 0;
            int samples = 0;
            for (int i = 0; i < sampleCount; i++) {
                double u = (i + .5) / sampleCount, phi = 2 * Math.PI * (Integer.reverse(i) & 0xffffffffL) / 4294967296.0;
                double hz = Math.sqrt((1 - u) / (1 + (a2 - 1) * u));
                double radial = Math.sqrt(Math.max(0, 1 - hz * hz));
                lx[i] = 2 * hz * radial * Math.cos(phi); ly[i] = 2 * hz * radial * Math.sin(phi);
                lz[i] = 2 * hz * hz - 1;
                // The sample cosine decreases monotonically. Stop once the lobe is below the horizon.
                if (lz[i] <= 0) { break; }
                weight += lz[i];
                samples++;
            }
            for (int y = 0; y < HEIGHT; y++) {
                double theta = Math.PI * (y + .5) / HEIGHT, nz = Math.cos(theta), radial = Math.sin(theta);
                int row = ((startY + y + 1) * FILTER_WIDTH + startX) * 4;
                // Each sample rotates around the pole with the output longitude. Its latitude and relative
                // longitude are constant across a row, so only the horizontal texture coordinate changes.
                for (int i = 0; i < samples; i++) {
                    double bearing = Math.atan2(lx[i], radial * lz[i] - nz * ly[i]) / (2 * Math.PI);
                    double z = nz * lz[i] + radial * ly[i];
                    sampleRow(source, width, height, bearing, z, (float) lz[i], result, row);
                }
                for (int x = 0; x < WIDTH; x++) {
                    int at = row + (x + 1) * 4;
                    for (int c = 0; c < 3; c++) { result[at + c] /= (float) weight; }
                    result[at + 3] = 1;
                }
                System.arraycopy(result, row + WIDTH * 4, result, row, 4);
                System.arraycopy(result, row + 4, result, row + (WIDTH + 1) * 4, 4);
            }
            int top = (startY * FILTER_WIDTH + startX) * 4;
            int bottom = top + (HEIGHT + 1) * FILTER_WIDTH * 4;
            System.arraycopy(result, top + FILTER_WIDTH * 4, result, top, (WIDTH + 2) * 4);
            System.arraycopy(result, bottom - FILTER_WIDTH * 4, result, bottom, (WIDTH + 2) * 4);
        }
        return result;
    }

    private static void sampleRow(float[] source, int width, int height, double bearing, double z, float weight,
          float[] result, int row) {
        double v = Math.acos(Math.clamp(z, -1, 1)) / Math.PI * height - .5;
        int top = (int) Math.floor(v);
        float fy = (float) (v - top);
        int upper = Math.clamp(top, 0, height - 1) * width * 3;
        int lower = Math.clamp(top + 1, 0, height - 1) * width * 3;
        for (int x = 0; x < WIDTH; x++) {
            double u = (bearing + (x + .5) / WIDTH) * width - .5;
            int left = (int) Math.floor(u);
            float fx = (float) (u - left);
            left = Math.floorMod(left, width);
            int right = left + 1 == width ? 0 : left + 1;
            float lo = weight * (1 - fx), hi = weight * fx;
            int at = row + (x + 1) * 4;
            for (int c = 0; c < 3; c++) {
                result[at + c] += source[upper + left * 3 + c] * (lo * (1 - fy));
                result[at + c] += source[upper + right * 3 + c] * (hi * (1 - fy));
                result[at + c] += source[lower + left * 3 + c] * (lo * fy);
                result[at + c] += source[lower + right * 3 + c] * (hi * fy);
            }
        }
    }
}
