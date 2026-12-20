/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Color;

/** Byte order in textures, packed HUD vertices and design tokens. */
class ColorTest {
    private static final float[][] SAMPLES = { { 0, 0, 0, 0 }, { 1, 1, 1, 1 }, { .2f, .4f, .6f, .8f },
          { .999f, .501f, .003f, .5f }, { 1 / 3f, 2 / 3f, .25f, .75f }, { .45f, .92f, .8f, 1 }, { 1, .44f, .4f, .996f } };

    private static Color own(float[] sample) {
        return new Color(sample[0], sample[1], sample[2], sample[3]);
    }

    private static void channels(Color expected, Color actual) {
        assertEquals(expected.r, actual.r, 1e-6);
        assertEquals(expected.g, actual.g, 1e-6);
        assertEquals(expected.b, actual.b, 1e-6);
        assertEquals(expected.a, actual.a, 1e-6);
    }

    @Test
    void packedColoursFollowTheirChannelOrder() {
        int[] rgba = { 0, 0xffffffff, 0x336699cc, 0xfe7f007f, 0x55aa3fbf, 0x72eaccff, 0xff7066fd };
        for (int i = 0; i < SAMPLES.length; i++) {
            Color sample = own(SAMPLES[i]);
            int bytes = rgba[i];
            int argb = Integer.rotateRight(bytes, 8);
            int vertex = Integer.reverseBytes(bytes) & 0xfeffffff;
            assertEquals(bytes, Color.rgba8888(sample));
            assertEquals(argb, Color.argb8888(sample));
            assertEquals(bytes >>> 8, Color.rgb888(sample));
            assertEquals(vertex, Float.floatToRawIntBits(sample.toFloatBits()));
            assertEquals(String.format("%08x", bytes), sample.toString());
            Color expected = new Color(bytes);
            channels(expected, Color.valueOf("#" + sample));

            Color unpacked = new Color();
            Color.argb8888ToColor(unpacked, argb);
            channels(expected, unpacked);
            unpacked.set(0, 0, 0, expected.a);
            Color.rgb888ToColor(unpacked, bytes >>> 8);
            channels(expected, unpacked);
            Color.abgr8888ToColor(unpacked, sample.toFloatBits());
            // Vertices drop the low alpha bit to avoid NaNs. Opaque white must still be fully opaque.
            expected.a = (vertex >>> 24) == 254 ? 1 : (vertex >>> 24) / 255f;
            channels(expected, unpacked);
        }
    }

    @Test
    void channelMixingClampsAndHsvPreservesOpacity() {
        for (float[] a : SAMPLES) {
            for (float[] b : SAMPLES) {
                channels(new Color(a[0] * b[0], a[1] * b[1], a[2] * b[2], a[3] * b[3]), own(a).mul(own(b)));
                channels(new Color(a[0] * b[0], Math.min(1, a[1] * 1.5f), a[2] * b[2], a[3] * .55f),
                      own(a).mul(b[0], 1.5f, b[2], .55f));
                channels(new Color(a[0] * .63f + b[0] * .37f, a[1] * .63f + b[1] * .37f,
                      a[2] * .63f + b[2] * .37f, a[3] * .63f + b[3] * .37f), own(a).lerp(own(b), .37f));
            }
            float[] hsv = own(a).toHsv(new float[3]);
            channels(own(a), new Color(0, 0, 0, a[3]).fromHsv(hsv[0], hsv[1], hsv[2]));
        }
        channels(new Color(.5f, 0, .5f, .75f), new Color(0, 0, 0, .75f).fromHsv(-60, 1, .5f));
        assertEquals(120f, new Color(0, 1, 0, 1).toHsv(new float[3])[0]);
    }

    @Test
    void coloursAreEqualWhenTheyPackToTheSameBytes() {
        assertEquals(new Color(.5f, .25f, 1, 1), new Color(.5001f, .2501f, 1, 1));
        assertEquals(new Color(.5f, .25f, 1, 1).hashCode(), new Color(.5001f, .2501f, 1, 1).hashCode());
        assertNotEquals(new Color(.5f, .25f, 1, 1), new Color(.5f, .25f, 1, .9f));
    }
}
