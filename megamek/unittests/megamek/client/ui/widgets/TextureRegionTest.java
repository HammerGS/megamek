/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Color;

class TextureRegionTest {
    private static void coordinates(TextureRegion region, float left, float top, float right, float bottom) {
        assertEquals(left / 48, region.getU(), 1e-6f);
        assertEquals(top / 20, region.getV(), 1e-6f);
        assertEquals(right / 48, region.getU2(), 1e-6f);
        assertEquals(bottom / 20, region.getV2(), 1e-6f);
    }

    @Test
    void transparentBackgroundsKeepTheirInsetsWithoutSplittingTheDrawBatch() {
        Texture texture = mock(Texture.class);
        when(texture.getWidth()).thenReturn(8);
        when(texture.getHeight()).thenReturn(4);
        var batch = new TestBatch(new TestWindow(320, 240));
        var region = new TextureRegionDrawable(texture);
        region.setLeftWidth(6);
        var clear = region.tint(Color.CLEAR);
        assertEquals(6, clear.getLeftWidth());
        assertEquals(8, clear.getMinWidth());
        assertEquals(4, clear.getMinHeight());
        batch.setColor(.1f, .2f, .3f, .4f);
        clear.draw(batch, 0, 0, 16, 12);
        clear.draw(batch, 0, 0, 8, 6, 16, 12, 1, 1, 45);
        new TiledDrawable(region.getRegion()).tint(Color.CLEAR).draw(batch, 0, 0, 16, 12);
        assertEquals(0, batch.quads(texture));
        assertEquals(.4f, batch.getColor().a);

        var hover = region.tint(new Color(1, 1, 1, .1f));
        hover.draw(batch, 0, 0, 16, 12);
        hover.draw(batch, 0, 0, 8, 6, 16, 12, 1, 1, 45);
        assertEquals(2, batch.quads(texture));
    }

    @Test
    void onlySingleTexelsAreInsetAndFlipsPreservePixelSize() {
        Texture texture = mock(Texture.class);
        when(texture.getWidth()).thenReturn(48);
        when(texture.getHeight()).thenReturn(20);
        coordinates(new TextureRegion(texture), 0, 0, 48, 20);
        coordinates(new TextureRegion(texture, 0, 0, 1, 1), .25f, .25f, .75f, .75f);
        coordinates(new TextureRegion(texture, 47, 19, 1, 1), 47.25f, 19.25f, 47.75f, 19.75f);
        coordinates(new TextureRegion(texture, 10, 0, 1, 6), 10, 0, 11, 6);
        var region = new TextureRegion(texture, 3, 5, 7, 11);
        coordinates(region, 3, 5, 10, 16);
        region.flip(false, true);
        coordinates(region, 3, 16, 10, 5);
        region.flip(true, false);
        coordinates(region, 10, 16, 3, 5);
        assertEquals(7, region.getRegionWidth());
        assertEquals(11, region.getRegionHeight());
    }
}
