/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.widgets.Texture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The atlas hands a renderer finished pages and, after an edit, only the rows that changed. */
class GpuTexturesTest {
    /** A renderer that records what the atlas asks of it. */
    private static final class Pages implements UiPixels.Maker {
        final List<ByteBuffer> made = new ArrayList<>();
        final List<int[]> changed = new ArrayList<>();

        @Override
        public UiPixels.Page page(int width, int height, UiPixels.Format format, ByteBuffer pixels, Texture.Filter filter,
              int levels, int anisotropy, boolean kept) {
            assertTrue(kept, "an atlas page keeps its pixels for later edits");
            made.add(pixels);
            return new UiPixels.Page() {
                @Override public int getWidth() { return width; }
                @Override public int getHeight() { return height; }
                @Override public Filter getFilter() { return filter; }
                @Override public void changed(int top, int rows) { changed.add(new int[] { top, rows }); }
                @Override public void dispose() { }
            };
        }
    }

    private final Pages pages = new Pages();

    @BeforeEach
    void install() { UiPixels.maker(pages); }

    @AfterEach
    void restore() { UiPixels.maker(null); }

    private static BoardScene.Pixels image(int width, int height, int argb) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) { image.setRGB(x, y, argb); }
        }
        return new BoardScene.Pixels(image);
    }

    private static Map<String, BoardScene.Pixels> images(BoardScene.Pixels first, BoardScene.Pixels second) {
        Map<String, BoardScene.Pixels> images = new LinkedHashMap<>();
        images.put("first", first);
        images.put("second", second);
        return images;
    }

    @Test
    void straightRgbaNeedsNoRepackingAndSmallerFormatsStillExpand() {
        var bytes = new byte[] { 17, 34, 51, 68 };
        var rgba = GpuTextures.rgba(new MaterialPixels(1, 1, bytes));
        assertSame(bytes, rgba.array());
        assertEquals(0x11223344, rgba.getInt());
        assertEquals(0x112233FF, GpuTextures.rgba(new MaterialPixels(1, 1, 3, new byte[] { 17, 34, 51 })).getInt());
        assertEquals(0x11111122, GpuTextures.rgba(new MaterialPixels(1, 1, 2, new byte[] { 17, 34 })).getInt());
        assertEquals(0xFFFFFF11, GpuTextures.rgba(new MaterialPixels(1, 1, 1, new byte[] { 17 })).getInt());
    }

    @Test
    void artworkReplacedInPlaceSendsItsRowsAndTheirFilterBorderOnce() {
        var atlas = new GpuTextures<String>(true);
        var kept = image(8, 6, 0xFF2040FF);
        atlas.update(images(image(8, 6, 0xFFFF2020), kept));
        assertEquals(1, pages.made.size());
        assertTrue(pages.changed.isEmpty(), "a new page is made from its finished pixels");

        var slot = atlas.sprite("first");
        atlas.update(images(image(8, 6, 0xFF20FF20), kept));
        assertSame(slot, atlas.sprite("first"));
        assertEquals(1, pages.changed.size());
        int top = Math.round(slot.getV() * slot.getTexture().getHeight());
        assertEquals(top - 1, pages.changed.getFirst()[0]);
        assertEquals(6 + 2, pages.changed.getFirst()[1]);
        // Green, as RGBA bytes, where the slot starts in the page the renderer still holds.
        int left = Math.round(slot.getU() * slot.getTexture().getWidth());
        assertEquals(0x20FF20FF, pages.made.getFirst().getInt((top * slot.getTexture().getWidth() + left) * 4));
    }

    @Test
    void sharingSplitsAndMergesWithoutUploadingUnchangedArtwork() {
        var atlas = new GpuTextures<String>();
        var orange = image(8, 6, 0xFFFF8020);
        var blue = image(8, 6, 0xFF2040FF);
        atlas.update(images(orange, orange));
        var first = atlas.sprite("first");
        assertSame(first, atlas.sprite("second"));
        atlas.update(images(orange, image(8, 6, 0xFFFF8020)));
        assertTrue(pages.changed.isEmpty());
        atlas.update(images(orange, blue));
        assertSame(first, atlas.sprite("first"));
        assertNotSame(first, atlas.sprite("second"));
        assertEquals(1, pages.changed.size());
        atlas.update(images(orange, orange));
        assertSame(first, atlas.sprite("second"));
        assertEquals(1, pages.changed.size());
        atlas.dispose();
    }

    @Test
    void artworkAddedToAShownPageSendsOneSpanForAllOfIt() {
        var atlas = new GpuTextures<String>(false);
        var first = image(8, 6, 0xFFFF2020);
        var second = image(8, 6, 0xFF2040FF);
        atlas.update(images(first, second));
        Map<String, BoardScene.Pixels> more = images(first, second);
        more.put("third", image(5, 9, 0xFF20FF20));
        more.put("fourth", image(7, 4, 0xFFFFFF20));
        atlas.update(more);
        assertEquals(1, pages.made.size(), "the new artwork fits the page on display");
        assertEquals(1, pages.changed.size(), "one upload covers both new slots");
        int top = pages.changed.getFirst()[0];
        int bottom = top + pages.changed.getFirst()[1];
        for (String key : List.of("third", "fourth")) {
            var slot = atlas.sprite(key);
            int y = Math.round(slot.getV() * slot.getTexture().getHeight());
            assertTrue(top <= y - 1 && bottom >= y + slot.getRegionHeight() + 1, key + " lies within the rows sent");
        }
    }
}
