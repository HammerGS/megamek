/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

/** The board cuts the same atlas pages with libGDX regions: a HUD region has to sample the same texels. */
class TextureRegionTest {
    private static void assertSame(com.badlogic.gdx.graphics.g2d.TextureRegion expected, TextureRegion actual) {
        assertEquals(expected.getU(), actual.getU());
        assertEquals(expected.getV(), actual.getV());
        assertEquals(expected.getU2(), actual.getU2());
        assertEquals(expected.getV2(), actual.getV2());
        assertEquals(expected.getRegionWidth(), actual.getRegionWidth());
        assertEquals(expected.getRegionHeight(), actual.getRegionHeight());
    }

    @Test
    void aRectangleSamplesTheTexelsLibGdxGivesIt() {
        Texture texture = mock(Texture.class);
        when(texture.getWidth()).thenReturn(48);
        when(texture.getHeight()).thenReturn(20);
        var gdx = mock(com.badlogic.gdx.graphics.Texture.class);
        when(gdx.getWidth()).thenReturn(48);
        when(gdx.getHeight()).thenReturn(20);
        // The last three are single texels and a single column, which libGDX insets or leaves alone.
        int[][] rectangles = { { 0, 0, 48, 20 }, { 3, 5, 7, 11 }, { 47, 19, 1, 1 }, { 0, 0, 1, 1 }, { 10, 0, 1, 6 } };
        for (int[] at : rectangles) {
            var region = new TextureRegion(texture, at[0], at[1], at[2], at[3]);
            var expected = new com.badlogic.gdx.graphics.g2d.TextureRegion(gdx, at[0], at[1], at[2], at[3]);
            assertSame(expected, region);
            region.flip(false, true);
            expected.flip(false, true);
            assertSame(expected, region);
            region.flip(true, false);
            expected.flip(true, false);
            assertSame(expected, region);
        }
        assertSame(new com.badlogic.gdx.graphics.g2d.TextureRegion(gdx), new TextureRegion(texture));
    }
}
