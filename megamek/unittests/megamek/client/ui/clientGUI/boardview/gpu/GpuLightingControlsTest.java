/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.megamek.render.math.Color;

class GpuLightingControlsTest {
    @TempDir Path directory;

    @Test void defaultsPreserveLightingAndControlsKeepTheBackdrop() {
        var base = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        assertSame(base, base.tuned(1, BoardAtmosphere.DEFAULT_AMBIENT_SHARE, 1, null));
        var noSky = base.tuned(.25f, BoardAtmosphere.DEFAULT_AMBIENT_SHARE, 0, null);
        assertEquals(base.direct(), noSky.direct());
        assertEquals(0, noSky.ambient().r);
        assertEquals(0, noSky.environmentSky().r);
        assertSame(base.sky(), noSky.sky());
        assertSame(base.horizon(), noSky.horizon());
        assertEquals(.25f, noSky.shadowStrength());
        var ambientOnly = base.tuned(1, 1, 1, null);
        assertFalse(ambientOnly.hasDirectLight());
        assertEquals(base.ambient().r / BoardAtmosphere.DEFAULT_AMBIENT_SHARE, ambientOnly.ambient().r, 1e-6);
        var directOnly = base.tuned(1, 0, 1, null);
        assertEquals(0, directOnly.ambient().r);
        assertEquals(base.direct().r / (1 - BoardAtmosphere.DEFAULT_AMBIENT_SHARE), directOnly.direct().r, 1e-6);
    }

    @Test void panoramaDecodesSrgbOnceAndFiltersConstantRadianceWithoutChangingIt() throws Exception {
        Path file = constantPng(directory.resolve("constant.png"), 0x804020);
        var image = GpuLightingEnvironment.load(file);
        float[] expected = { GpuColor.linear(128 / 255f), GpuColor.linear(64 / 255f), GpuColor.linear(32 / 255f) };
        var pixels = FloatBuffer.allocate(GpuLightingEnvironment.FILTER_WIDTH * GpuLightingEnvironment.FILTER_HEIGHT * 4);
        image.write(pixels);
        assertEquals(0, pixels.position());
        for (int at = 0; at < pixels.capacity(); at += 4) {
            for (int c = 0; c < 3; c++) { assertEquals(expected[c], pixels.get(at + c), 2e-6); }
            assertEquals(1, pixels.get(at + 3));
        }
        var base = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        var custom = base.tuned(1, .2f, .5f, image);
        assertSame(image, custom.environmentImage());
        assertSame(base.sky(), custom.sky());
        assertEquals(expected[0] * .5f, custom.ambient().r, 2e-6);
    }

    @Test void importedSkyKeepsItsBearingAndPadsEachRoughnessLevel() throws Exception {
        int width = GpuLightingEnvironment.WIDTH, height = GpuLightingEnvironment.HEIGHT;
        var gradient = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) { gradient.setRGB(x, y, (x * 2 << 16) | (y * 4 << 8)); }
        }
        Path file = directory.resolve("gradient.png");
        ImageIO.write(gradient, "png", file.toFile());
        var image = GpuLightingEnvironment.load(file);
        int stride = GpuLightingEnvironment.FILTER_WIDTH;
        var pixels = FloatBuffer.allocate(stride * GpuLightingEnvironment.FILTER_HEIGHT * 4);
        image.write(pixels);
        int[] visible = image.panorama();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int at = ((y + 1) * (width + 2) + x + 1) * 4;
                assertEquals(GpuColor.linear(x * 2 / 255f), Float.intBitsToFloat(visible[at]), 1e-6);
                assertEquals(GpuColor.linear(y * 4 / 255f), Float.intBitsToFloat(visible[at + 1]), 1e-6);
            }
        }
        for (int y = 0; y < GpuLightingEnvironment.FILTER_HEIGHT; y += height + 2) {
            for (int x = 0; x < stride; x += width + 2) {
                int top = (y * stride + x) * 4;
                int bottom = top + (height + 1) * stride * 4;
                int row = (width + 2) * 4;
                // Filtering blurs the gradient without rotating the source or flipping its poles.
                int middle = top + (height / 2 + 1) * stride * 4;
                assertTrue(pixels.get(middle + width) < pixels.get(middle + 3 * width));
                assertTrue(pixels.get(top + stride * 4 + 5) < pixels.get(bottom - stride * 4 + 5));
                assertEquals(pixels.slice(top, row), pixels.slice(top + stride * 4, row));
                assertEquals(pixels.slice(bottom, row), pixels.slice(bottom - stride * 4, row));
                for (int at = top; at <= bottom; at += stride * 4) {
                    assertEquals(pixels.slice(at, 4), pixels.slice(at + width * 4, 4));
                    assertEquals(pixels.slice(at + 4, 4), pixels.slice(at + (width + 1) * 4, 4));
                }
            }
        }
    }

    @Test void hdrKeepsRadianceAboveOne() throws Exception {
        Path file = constantHdr(130);
        Color color = GpuLightingEnvironment.load(file).upwardIrradiance();
        assertEquals(2, color.r, 2e-5);
        assertEquals(.5, color.g, 2e-5);
        assertEquals(.25, color.b, 2e-5);
    }

    @Test void rejectsRadianceAboveHalfFloatRangeAndCanReload() throws Exception {
        Path file = constantHdr(146);
        assertThrows(java.io.IOException.class, () -> GpuLightingEnvironment.load(file));
        assertEquals(2, GpuLightingEnvironment.load(constantHdr(130)).upwardIrradiance().r, 2e-5);
    }

    private Path constantHdr(int exponent) throws Exception {
        Path file = directory.resolve("constant.hdr");
        var bytes = new java.io.ByteArrayOutputStream();
        bytes.write("#?RADIANCE\nFORMAT=32-bit_rle_rgbe\n\n-Y 2 +X 4\n".getBytes(StandardCharsets.US_ASCII));
        for (int i = 0; i < 8; i++) { bytes.write(new byte[] { (byte) 128, 32, 16, (byte) exponent }); }
        Files.write(file, bytes.toByteArray());
        return file;
    }

    @Test void rejectsAnOrdinaryNonPanoramicImage() throws Exception {
        Path file = directory.resolve("square.png");
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", file.toFile());
        assertThrows(java.io.IOException.class, () -> GpuLightingEnvironment.load(file));
    }

    static Path constantPng(Path file, int rgb) throws Exception {
        var image = new BufferedImage(8, 4, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 4; y++) { for (int x = 0; x < 8; x++) { image.setRGB(x, y, rgb); } }
        ImageIO.write(image, "png", file.toFile());
        return file;
    }
}
