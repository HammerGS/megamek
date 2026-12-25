/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.widgets.Texture;
import org.megamek.render.vulkan.VulkanSprites;

/** The Vulkan window's HUD pages. Each is a page of the sprite renderer, which draws it by its number. */
final class VulkanHudTextures implements UiPixels.Maker {
    interface Image extends Texture {
        int id();
    }

    private final class Page implements UiPixels.Page, Image {
        final int id = reserve();
        final int width;
        final int height;
        final VulkanSprites.Format format;
        final int levels;
        final int anisotropy;
        final boolean kept;
        /** Mutable pages keep their source. A one-shot copy belongs to the sprite renderer after upload. */
        ByteBuffer pixels;
        final Filter filter;
        /** The rows to send next: all of a new page. */
        int top;
        int bottom;

        Page(int width, int height, VulkanSprites.Format format, ByteBuffer pixels, Filter filter, int levels,
              int anisotropy, boolean kept) {
            this.width = width;
            this.height = height;
            this.format = format;
            this.pixels = pixels;
            this.filter = filter;
            this.levels = levels;
            this.anisotropy = anisotropy;
            this.kept = kept;
            bottom = height;
        }

        @Override public int id() { return id; }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public Filter getFilter() { return filter; }

        @Override
        public void changed(int top, int rows) {
            if (!kept) { throw new IllegalStateException("The page does not keep its pixels"); }
            this.top = Math.min(this.top, top);
            bottom = Math.max(bottom, top + rows);
            pending.add(this);
        }

        @Override
        public void dispose() {
            if (recording) {
                retire.add(this);
            } else {
                pending.remove(this);
                sprites.remove(id);
            }
        }
    }

    private final VulkanSprites sprites;
    private final Set<Page> pending = new HashSet<>();
    private final List<Page> retire = new ArrayList<>();
    private boolean recording;
    private int last;

    /** Input handlers can switch sectors after a draw, before its page has even reached the upload list. */
    void beginFrame() { recording = true; }

    void endFrame() {
        recording = false;
        for (int i = 0; i < retire.size(); i++) { retire.get(i).dispose(); }
        retire.clear();
    }

    VulkanHudTextures(VulkanSprites sprites) { this.sprites = sprites; }

    /** The sprite renderer's number for a page made here. */
    static int id(Texture page) { return ((Image) page).id(); }

    int reserve() { return ++last; }

    @Override
    public UiPixels.Page page(int width, int height, UiPixels.Format format, ByteBuffer pixels, Texture.Filter filter,
          int levels, int anisotropy, boolean kept) {
        var stored = switch (format) {
            case RGBA -> VulkanSprites.Format.RGBA8;
            case COVERAGE -> VulkanSprites.Format.COVERAGE8;
        };
        if (width < 1 || height < 1) { throw new IllegalArgumentException("Invalid HUD image size"); }
        int size = Math.multiplyExact(Math.multiplyExact(width, height), format.bytes);
        if (pixels.remaining() < size) { throw new IllegalArgumentException("Missing HUD pixels"); }
        // The window owns one-shot images until staging. Freeze just the range, avoiding a full image copy.
        ByteBuffer content = pixels.slice(pixels.position(), size);
        var page = new Page(width, height, stored, content, filter, levels, anisotropy, kept);
        pending.add(page);
        return page;
    }

    /** Sends the changed rows of each page that was made or changed since the last frame, once. */
    void upload() {
        if (pending.isEmpty()) { return; }
        for (Page page : pending) {
            sprites.upload(page.id, page.width, page.height, page.format, page.pixels,
                  page.levels, page.filter != Texture.Filter.NEAREST, false, false, page.anisotropy, page.top,
                  page.bottom - page.top);
            // VulkanSprites holds a slice until the page is first drawn, even if it isn't visible this frame.
            if (!page.kept) { page.pixels = null; }
            page.top = page.height;
            page.bottom = 0;
        }
        pending.clear();
    }
}
