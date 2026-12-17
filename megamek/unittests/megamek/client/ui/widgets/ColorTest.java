/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/** The OpenGL fallback's sprites and the board still read libGDX colours: both kinds have to agree bit for bit. */
class ColorTest {
    private static final float[][] SAMPLES = { { 0, 0, 0, 0 }, { 1, 1, 1, 1 }, { .2f, .4f, .6f, .8f },
          { .999f, .501f, .003f, .5f }, { 1 / 3f, 2 / 3f, .25f, .75f }, { .45f, .92f, .8f, 1 }, { 1, .44f, .4f, .996f } };

    private static Color own(float[] sample) {
        return new Color(sample[0], sample[1], sample[2], sample[3]);
    }

    private static com.badlogic.gdx.graphics.Color gdx(float[] sample) {
        return new com.badlogic.gdx.graphics.Color(sample[0], sample[1], sample[2], sample[3]);
    }

    private static void assertSame(com.badlogic.gdx.graphics.Color expected, Color actual) {
        assertEquals(expected.r, actual.r);
        assertEquals(expected.g, actual.g);
        assertEquals(expected.b, actual.b);
        assertEquals(expected.a, actual.a);
    }

    @Test
    void packsAndUnpacksAsLibGdxDoes() {
        for (float[] sample : SAMPLES) {
            Color own = own(sample);
            var gdx = gdx(sample);
            assertEquals(Float.floatToRawIntBits(gdx.toFloatBits()), Float.floatToRawIntBits(own.toFloatBits()));
            assertEquals(com.badlogic.gdx.graphics.Color.rgba8888(gdx), Color.rgba8888(own));
            assertEquals(com.badlogic.gdx.graphics.Color.argb8888(gdx), Color.argb8888(own));
            assertEquals(com.badlogic.gdx.graphics.Color.rgb888(gdx), Color.rgb888(own));
            assertEquals(gdx.toString(), own.toString());
            assertSame(com.badlogic.gdx.graphics.Color.valueOf("#" + gdx), Color.valueOf("#" + own));

            Color unpacked = new Color();
            var expected = new com.badlogic.gdx.graphics.Color();
            Color.abgr8888ToColor(unpacked, own.toFloatBits());
            com.badlogic.gdx.graphics.Color.abgr8888ToColor(expected, gdx.toFloatBits());
            assertSame(expected, unpacked);
            int bytes = Color.rgba8888(own);
            Color.argb8888ToColor(unpacked, bytes);
            com.badlogic.gdx.graphics.Color.argb8888ToColor(expected, bytes);
            assertSame(expected, unpacked);
            Color.rgb888ToColor(unpacked, bytes);
            com.badlogic.gdx.graphics.Color.rgb888ToColor(expected, bytes);
            assertSame(expected, unpacked);
            assertSame(new com.badlogic.gdx.graphics.Color(bytes), new Color(bytes));
        }
    }

    @Test
    void mixesAsLibGdxDoes() {
        float[] hsv = new float[3];
        float[] expectedHsv = new float[3];
        for (float[] sample : SAMPLES) {
            for (float[] other : SAMPLES) {
                assertSame(gdx(sample).mul(gdx(other)), own(sample).mul(own(other)));
                assertSame(gdx(sample).mul(other[0], 1.5f, other[2], .55f), own(sample).mul(other[0], 1.5f, other[2], .55f));
                assertSame(gdx(sample).lerp(gdx(other), .37f), own(sample).lerp(own(other), .37f));
            }
            own(sample).toHsv(hsv);
            gdx(sample).toHsv(expectedHsv);
            assertEquals(expectedHsv[0], hsv[0]);
            assertEquals(expectedHsv[1], hsv[1]);
            assertEquals(expectedHsv[2], hsv[2]);
            assertSame(gdx(sample).fromHsv(sample[0] * 400 - 20, sample[1], sample[2]),
                  own(sample).fromHsv(sample[0] * 400 - 20, sample[1], sample[2]));
        }
    }

    @Test
    void coloursAreEqualWhenTheyPackToTheSameBytes() {
        assertEquals(new Color(.5f, .25f, 1, 1), new Color(.5001f, .2501f, 1, 1));
        assertEquals(new Color(.5f, .25f, 1, 1).hashCode(), new Color(.5001f, .2501f, 1, 1).hashCode());
        assertNotEquals(new Color(.5f, .25f, 1, 1), new Color(.5f, .25f, 1, .9f));
    }
}
