/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import megamek.client.ui.clientGUI.boardview.gpu.ColorMipmaps.Kind;
import org.junit.jupiter.api.Test;

class ColorMipmapsTest {
    @Test
    void oddBoxMipsIncludeTheOuterEdgeInEveryChannel() {
        byte[] data = { 0, 0, 0, 0, 0, 0, 0, 0, -1, 0, -1, -1 };
        var levels = ColorMipmaps.boxLevels(data, 3, 1, false);
        assertSame(data, levels[0]);
        assertArrayEquals(new byte[] { 85, 0, 85, 85 }, levels[1]);
        assertArrayEquals(new byte[] { -100, 0, -100, 85 }, ColorMipmaps.boxLevels(data, 1, 3, true)[1]);
        assertEquals(6, ColorMipmaps.levelCount(48, 48));
    }

    @Test
    void oddCutoutsIncludeTheLastTexelWithoutTintingItsColour() {
        byte[] rgba = { -1, 0, 0, 0, 0, 0, -1, 0, 0, -1, 0, -1 };
        var levels = ColorMipmaps.levels(rgba, 3, 1, Kind.COLOR);
        assertSame(rgba, levels[0]);
        assertArrayEquals(new byte[] { 0, -1, 0, 85 }, levels[1]);
        assertEquals(2, levels.length);
    }

    @Test
    void sparseSpraysKeepTheirSilhouetteWithoutChangingColourOrSharingOrdinaryMips() {
        assertEquals(Kind.CANOPY, Kind.albedo("canopy-cutout", .30f, null));
        assertEquals(Kind.CANOPY, Kind.albedo("canopy-snow-cutout", .30f, null));
        assertEquals(Kind.COLOR, Kind.albedo("canopy-cutout", .50f, null));
        assertEquals(Kind.COLOR, Kind.albedo("impostor", .30f, null));

        // One thin sprig per eight texels disappears with plain averaging.
        Texel leaf = i -> i % 8 == 0 ? new int[] { 10, 90, 15, 255 } : new int[] { 220, 0, 0, 0 };
        var plain = levels(leaf, Kind.COLOR);
        var canopy = levels(leaf, Kind.CANOPY);
        assertArrayEquals(plain[0], canopy[0]);
        for (int level = 1; level < plain.length; level++) {
            var before = plain[level];
            var after = canopy[level];
            for (int i = 0; i < before.length; i++) {
                int value = before[i] & 255;
                if (i % 4 != 3 || value == 0 || value == 255 || level >= plain.length - 2) {
                    assertEquals(value, after[i] & 255);
                }
            }
        }
        assertTrue((plain[4][3] & 255) < .30f * 255);
        assertTrue((canopy[4][3] & 255) > .30f * 255);
    }

    @Test
    void frondsRetainTheirLeafletsUntilTheImpostorSwitch() {
        var palm = new RigidGlb.Image("palm", null, "palm-frond-cutout_albedo.png", 0, 0, 0, 0);
        var date = new RigidGlb.Image("date#clamp", null, "vegetation/date-palm-frond-cutout_albedo.png", 0, 0, 0, 0);
        assertEquals(Kind.FROND, Kind.albedo("canopy-cutout", .5f, palm));
        assertEquals(Kind.FROND, Kind.albedo("canopy-cutout", .5f, date));
        assertEquals(Kind.COLOR, Kind.albedo("canopy-snow-cutout", .5f, palm));
        assertEquals(Kind.COLOR, Kind.albedo("impostor", .5f, palm));

        // More leaflets at the base than the tip. The higher coverage must survive in the 2x2 level alone.
        Texel frond = i -> i % 16 < (i < 128 * 64 ? 4 : 2)
              ? new int[] { 60, 95, 40, 255 } : new int[] { 200, 50, 0, 0 };
        var chain = levels(frond, Kind.FROND);
        sameColors(levels(frond, Kind.COLOR), chain, 4);
        assertTrue((chain[6][3] & 255) >= 128);
        assertTrue((chain[6][11] & 255) < 128);
        assertTrue((chain[7][3] & 255) < 128);
    }

    @Test
    void coniferMipsRetainSmallSpraysWithoutClosingTheFinalLevel() {
        // A clamped glTF sampler adds a suffix to the key. The file still identifies the authored cutout.
        var pine = new RigidGlb.Image("pine#sampler", null, "vegetation/conifer-cutout_albedo.png", 0, 0, 0, 0);
        var snow = new RigidGlb.Image("snow", null, "vegetation/conifer-snow-cutout_albedo.png", 0, 0, 0, 0);
        assertEquals(Kind.CONIFER, Kind.albedo("canopy-cutout", .5f, pine));
        assertEquals(Kind.CONIFER, Kind.albedo("canopy-snow-cutout", .5f, snow));
        assertEquals(Kind.CANOPY, Kind.albedo("canopy-cutout", .3f, pine));
        assertEquals(Kind.COLOR, Kind.albedo("impostor", .5f, pine));

        // One third of a spray survives in each quadrant. The 2x2 mip must still show needles.
        Texel needles = i -> i % 32 < 11
              ? new int[] { 20, 60, 10, 255 } : new int[] { 80, 0, 0, 0 };
        var chain = levels(needles, Kind.CONIFER);
        byte[][] plain = levels(needles, Kind.COLOR);
        sameColors(plain, chain, 1);
        // Eleven opaque pixels per 32 leave this mixed cell below the half-coverage test at mip three.
        assertTrue((plain[3][7] & 255) < 128);
        assertTrue((chain[3][7] & 255) >= 128);
        assertEquals(0, chain[3][11]);
        assertEquals(255, chain[3][3] & 255);
        assertTrue((chain[6][3] & 255) >= 128);
        assertTrue((chain[7][3] & 255) < 128);
    }

    private static void sameColors(byte[][] plain, byte[][] chain, int firstCorrection) {
        for (int i = 0; i < chain.length; i++) {
            if (i < firstCorrection) {
                assertArrayEquals(plain[i], chain[i]);
            } else {
                for (int j = 0; j < plain[i].length; j++) {
                    if (j % 4 != 3) { assertEquals(plain[i][j], chain[i][j]); }
                }
            }
        }
    }

    private interface Texel { int[] rgba(int texel); }

    private static byte[][] levels(Texel texel, Kind kind) {
        byte[] bytes = new byte[128 * 128 * 4];
        for (int i = 0; i < 128 * 128; i++) {
            int[] rgba = texel.rgba(i);
            for (int j = 0; j < 4; j++) { bytes[i * 4 + j] = (byte) rgba[j]; }
        }
        return ColorMipmaps.levels(bytes, 128, 128, kind);
    }
}
