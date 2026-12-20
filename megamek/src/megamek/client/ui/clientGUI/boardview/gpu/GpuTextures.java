/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.client.ui.toolkit.AtlasLayout;
import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;

/** Packs HUD artwork into shared pages. Pixel changes update only the rows of affected slots. */
final class GpuTextures<K> {
    private static final int ATLAS_BLEED = 2;

    /** A rectangle of a page. It stays the same object while its artwork is replaced in place. */
    private static final class Slot {
        final Page page;
        final int x;
        final int y;
        final int width;
        final int height;
        /** The rectangle as a HUD batch takes it. */
        final TextureRegion sprite;

        Slot(Page page, int x, int y, int width, int height) {
            this.page = page;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            sprite = new TextureRegion(page.texture, x, y, width, height);
        }
    }

    /** All keys displaying the same artwork share a single rectangle. */
    private static final class Entry {
        BoardScene.Pixels pixels;
        final Slot slot;

        Entry(BoardScene.Pixels pixels, Slot slot) {
            this.pixels = pixels;
            this.slot = slot;
        }
    }

    private final Map<K, Entry> entries = new HashMap<>();
    /** The slots some key uses, by artwork. A slot whose last key moved on stays packed until the pages are rebuilt. */
    private final Map<BoardScene.Pixels, Entry> slots = new HashMap<>();
    private static final class Page {
        final ByteBuffer rgba;
        UiPixels.Page texture;
        /** The rows written since the texture last followed. */
        int top = Integer.MAX_VALUE;
        int bottom;

        Page(int width, int height) {
            rgba = ByteBuffer.allocateDirect(width * height * 4);
        }

        /** A slot's rows changed, with the filter border around them. */
        void wrote(Slot slot) {
            top = Math.min(top, slot.y - 1);
            bottom = Math.max(bottom, slot.y + slot.height + 1);
        }

        /** The rest of the page stays as it is. */
        void upload() {
            if (bottom > top) { texture.changed(top, bottom - top); }
            top = Integer.MAX_VALUE;
            bottom = 0;
        }
    }

    /** The page textures own the same CPU rows for incremental edits and context restoration. */
    private static final class Pages {
        final int width;
        final int height;
        final AtlasLayout layout;
        final List<Page> pages = new ArrayList<>();

        Pages(int width, int height) {
            this.width = width;
            this.height = height;
            layout = new AtlasLayout(width, height, ATLAS_BLEED);
        }

        void dispose() {
            for (Page page : pages) {
                if (page.texture != null) { page.texture.dispose(); }
            }
            pages.clear();
        }
    }

    private final boolean mipmaps;
    private Pages atlas;
    private long packedArea;

    /** What a new atlas's pages must hold: its images' area with their margins, and the largest image each way. */
    private record Extent(long area, int width, int height) {
        static Extent of(Set<BoardScene.Pixels> unique) {
            return new Extent(unique.stream().mapToLong(GpuTextures::area).sum(),
                  unique.stream().mapToInt(BoardScene.Pixels::width).max().orElse(0),
                  unique.stream().mapToInt(BoardScene.Pixels::height).max().orElse(0));
        }

        Pages allocate() {
            int side = 128;
            while (side < 2048 && side * (long) side < area * 1.3) { side *= 2; }
            // Guillotine packing reserves two outer margins AND one margin on each packed rectangle.
            return new Pages(Math.max(side, width + 3 * ATLAS_BLEED), Math.max(side, height + 3 * ATLAS_BLEED));
        }
    }

    GpuTextures() {
        this(false);
    }

    GpuTextures(boolean mipmaps) { this.mipmaps = mipmaps; }

    /** Update a page in place when every old slot still has one distinct image of the same size. */
    void update(Map<K, BoardScene.Pixels> images) {
        if (images.isEmpty()) {
            if (atlas != null) { dispose(); }
            return;
        }
        if (images.size() == entries.size() && (unchanged(images) || repaint(images))) { return; }
        Set<BoardScene.Pixels> unique = new HashSet<>(images.values());
        Extent extent = Extent.of(unique);
        long area = extent.area();
        long addedArea = unique.stream().filter(pixels -> !slots.containsKey(pixels))
              .mapToLong(GpuTextures::area).sum();
        // Append new artwork without moving any live slot. Compact only when discarded artwork would more
        // than double the live storage (with one page of headroom), or the page size must change.
        boolean repack = atlas == null
              || extent.width() + 3 * ATLAS_BLEED > atlas.width
              || extent.height() + 3 * ATLAS_BLEED > atlas.height
              || packedArea + addedArea > Math.max(2 * area, (long) atlas.width * atlas.height);
        if (repack) {
            dispose();
            atlas = extent.allocate();
        }
        packMissing(images);
        slots.keySet().retainAll(unique);
        entries.clear();
        images.forEach((key, pixels) -> entries.put(key, slots.get(pixels)));
    }

    /** Idle frames need no temporary maps and no uploads. */
    private boolean unchanged(Map<K, BoardScene.Pixels> images) {
        for (var image : images.entrySet()) {
            Entry old = entries.get(image.getKey());
            if (old == null || !old.pixels.equals(image.getValue())) { return false; }
        }
        return true;
    }

    private boolean repaint(Map<K, BoardScene.Pixels> images) {
        var replacements = new IdentityHashMap<Entry, BoardScene.Pixels>();
        for (var image : images.entrySet()) {
            Entry old = entries.get(image.getKey());
            var pixels = image.getValue();
            if (old == null || old.slot.width != pixels.width() || old.slot.height != pixels.height()) { return false; }
            var shared = replacements.putIfAbsent(old, pixels);
            if (shared != null && !shared.equals(pixels)) { return false; }
        }
        // A merge or split of shared artwork requires relabelling the slots.
        if (new HashSet<>(replacements.values()).size() != replacements.size()) { return false; }
        slots.clear();
        replacements.forEach((entry, pixels) -> {
            if (!entry.pixels.equals(pixels)) {
                Slot slot = entry.slot;
                write(slot.page, slot.x, slot.y, pixels);
                slot.page.wrote(slot);
                entry.pixels = pixels;
            }
            slots.put(entry.pixels, entry);
        });
        atlas.pages.forEach(Page::upload);
        return true;
    }

    /** Pack each new image once in map order. Finish all CPU writes before uploading a new page. */
    private void packMissing(Map<K, BoardScene.Pixels> images) {
        int priorPages = atlas.pages.size();
        Map<BoardScene.Pixels, AtlasLayout.Slot> added = new LinkedHashMap<>();
        for (BoardScene.Pixels pixels : images.values()) {
            if (slots.containsKey(pixels) || added.containsKey(pixels)) { continue; }
            var at = atlas.layout.pack(pixels.width(), pixels.height());
            if (at.page() == atlas.pages.size()) { atlas.pages.add(new Page(atlas.width, atlas.height)); }
            write(atlas.pages.get(at.page()), at.x(), at.y(), pixels);
            added.put(pixels, at);
            packedArea += area(pixels);
        }
        for (int i = priorPages; i < atlas.pages.size(); i++) {
            Page page = atlas.pages.get(i);
            // Two smaller copies keep the sampling footprint inside the artwork margin and duplicated atlas border.
            page.texture = UiPixels.page(atlas.width, atlas.height, page.rgba, mipmaps ? 2 : 0);
        }
        added.forEach((pixels, at) -> {
            Page page = atlas.pages.get(at.page());
            var slot = new Slot(page, at.x(), at.y(), pixels.width(), pixels.height());
            if (at.page() < priorPages) { page.wrote(slot); }
            slots.put(pixels, new Entry(pixels, slot));
        });
        atlas.pages.forEach(Page::upload);
    }

    private static long area(BoardScene.Pixels pixels) {
        return (long) (pixels.width() + ATLAS_BLEED) * (pixels.height() + ATLAS_BLEED);
    }

    /** A one-pixel copy of each edge keeps bilinear samples inside the image. */
    private void write(Page page, int x, int y, BoardScene.Pixels pixels) {
        IntBuffer buffer = page.rgba.asIntBuffer();
        int width = pixels.width();
        for (int line = -1; line <= pixels.height(); line++) {
            buffer.position((y + line) * atlas.width + x - 1);
            int row = Math.clamp(line, 0, pixels.height() - 1) * width;
            buffer.put(pixels.rgba(row));
            pixels.writeRgba(buffer, row, width);
            buffer.put(pixels.rgba(row + width - 1));
        }
    }

    /** Dialog and trace images are immutable. Release the CPU pixels after their first upload. */
    static Texture picture(MaterialPixels image) {
        return UiPixels.rgba(image.width(), image.height(), rgba(image), Texture.Filter.MIPMAP);
    }

    /** A decoded UI image as tightly packed RGBA. */
    static ByteBuffer rgba(MaterialPixels image) {
        byte[] source = image.bytes();
        ByteBuffer pixels = ByteBuffer.allocateDirect(image.width() * image.height() * 4);
        if (image.channels() == 4) {
            pixels.put(source);
        } else {
            for (int i = 0; i < source.length; i += image.channels()) {
                switch (image.channels()) {
                    // Single-channel UI images indicate coverage of white, unlike greyscale material maps.
                    case 1 -> pixels.putInt(0xFFFFFF00 | (source[i] & 255));
                    case 2 -> pixels.put(source[i]).put(source[i]).put(source[i]).put(source[i + 1]);
                    case 3 -> pixels.put(source[i]).put(source[i + 1]).put(source[i + 2]).put((byte) 255);
                }
            }
        }
        return pixels.flip();
    }

    TextureRegion sprite(K key) {
        return entries.get(key).slot.sprite;
    }

    void dispose() {
        if (atlas != null) { atlas.dispose(); }
        atlas = null;
        entries.clear();
        slots.clear();
        packedArea = 0;
    }
}
