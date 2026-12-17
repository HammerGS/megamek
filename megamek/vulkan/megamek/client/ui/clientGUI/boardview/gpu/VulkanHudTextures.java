/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;

import megamek.client.ui.gdx.UiPixels;
import megamek.client.ui.widgets.Texture;
import org.megamek.render.vulkan.VulkanSprites;

/** The Vulkan window's HUD pages. Each is a page of the sprite renderer, which draws it by its number. */
final class VulkanHudTextures implements UiPixels.Maker {
    private final class Page implements UiPixels.Page {
        final int id = ++last;
        final int width;
        final int height;
        final VulkanSprites.Format format;
        final int levels;
        final int anisotropy;
        final boolean kept;
        /** The caller's own pixels when it keeps them, else a copy. */
        final ByteBuffer pixels;
        Filter filter = Filter.NEAREST;
        /** The rows to send next: all of a new page. */
        int top;
        int bottom;

        Page(int width, int height, VulkanSprites.Format format, ByteBuffer pixels, int levels, int anisotropy,
              boolean kept) {
            this.width = width;
            this.height = height;
            this.format = format;
            this.pixels = pixels;
            this.levels = levels;
            this.anisotropy = anisotropy;
            this.kept = kept;
            bottom = height;
        }

        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public Filter getFilter() { return filter; }

        @Override
        public void setFilter(Filter value) {
            if (filter != value) {
                filter = value;
                // Another sampler or mip chain is another page of the sprite renderer.
                changed(0, height);
            }
        }

        @Override
        public void changed(int top, int rows) {
            if (!kept && rows < height) { throw new IllegalStateException("The page does not keep its pixels"); }
            this.top = Math.min(this.top, top);
            bottom = Math.max(bottom, top + rows);
            pending.add(this);
        }

        @Override
        public void dispose() {
            pending.remove(this);
            sprites.remove(id);
        }
    }

    private final VulkanSprites sprites;
    private final Set<Page> pending = new HashSet<>();
    private int last;

    VulkanHudTextures(VulkanSprites sprites) { this.sprites = sprites; }

    /** The sprite renderer's number for a page made here. */
    static int id(Texture page) { return ((Page) page).id; }

    @Override
    public UiPixels.Page page(int width, int height, UiPixels.Format format, ByteBuffer pixels, int levels,
          int anisotropy, boolean kept) {
        var stored = switch (format) {
            case RGBA -> VulkanSprites.Format.RGBA8;
            case COVERAGE -> VulkanSprites.Format.COVERAGE8;
            case SCENE -> throw new UnsupportedOperationException("HUD pixel format " + format);
        };
        if (width < 1 || height < 1) { throw new IllegalArgumentException("Invalid HUD image size"); }
        int size = Math.multiplyExact(Math.multiplyExact(width, height), format.bytes);
        if (pixels.remaining() < size) { throw new IllegalArgumentException("Missing HUD pixels"); }
        ByteBuffer content = kept ? pixels.slice(pixels.position(), size)
              : ByteBuffer.allocate(size).put(0, pixels, pixels.position(), size);
        var page = new Page(width, height, stored, content, levels, anisotropy, kept);
        pending.add(page);
        return page;
    }

    /** Sends the changed rows of each page that was made or changed since the last frame, once. */
    void upload() {
        if (pending.isEmpty()) { return; }
        for (Page page : pending) {
            sprites.upload(page.id, page.width, page.height, page.format, page.pixels,
                  page.filter == Texture.Filter.MIPMAP ? page.levels : 0, page.filter != Texture.Filter.NEAREST,
                  false, false, page.anisotropy, page.top, page.bottom - page.top);
            page.top = page.height;
            page.bottom = 0;
        }
        pending.clear();
    }
}
