/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Disposable;
import megamek.client.ui.gdx.AtlasLayout;
import megamek.client.ui.gdx.GdxTexture;
import megamek.client.ui.gdx.UiPixels;

/** Shared atlas ownership. Pixel changes update existing slots without invalidating mesh UVs. */
final class GpuTextures<K> implements Disposable {
    private static final int ATLAS_BLEED = 2;

    /** One packed slot. Keys with equal artwork share it; {@code users} counts them. */
    private static final class Entry {
        final BoardScene.Pixels pixels;
        final Page page;
        final TextureRegion region;
        /** The same rectangle as the HUD's batch takes it. */
        final megamek.client.ui.widgets.TextureRegion sprite;
        int users;

        Entry(BoardScene.Pixels pixels, Page page, TextureRegion region) {
            this.pixels = pixels;
            this.page = page;
            this.region = region;
            sprite = new megamek.client.ui.widgets.TextureRegion(page.hud, region.getRegionX(), region.getRegionY(),
                  region.getRegionWidth(), region.getRegionHeight());
        }
    }

    private final Map<K, Entry> entries = new HashMap<>();
    /** The slots some key uses, by artwork. A slot whose last key moved on stays packed until the pages are rebuilt. */
    private final Map<BoardScene.Pixels, Entry> slots = new HashMap<>();
    private static final class Page {
        final ByteBuffer rgba;
        Texture texture;
        /** The same texture as a HUD batch takes it. */
        megamek.client.ui.widgets.Texture hud;

        Page(int width, int height) {
            rgba = ByteBuffer.allocateDirect(width * height * 4);
        }
    }

    /** The page textures own the same CPU rows for incremental edits and context restoration. */
    private static final class Pages implements Disposable {
        final int width;
        final int height;
        final AtlasLayout layout;
        final List<Page> pages = new ArrayList<>();

        Pages(int width, int height) {
            this.width = width;
            this.height = height;
            layout = new AtlasLayout(width, height, ATLAS_BLEED);
        }

        @Override
        public void dispose() {
            for (Page page : pages) {
                if (page.texture != null) { page.texture.dispose(); }
            }
            pages.clear();
        }
    }

    private final boolean mipmaps;
    private final boolean sceneColors;
    private Pages atlas;
    private long packedArea, liveArea;
    private boolean retainReplaced;
    private final List<Pages> retired = new ArrayList<>();
    private Pages publishedColor;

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

    /** Terrain keeps old atlas pages alive until all meshes borrowing them have been retired. */
    void retainReplacedPages() { retainReplaced = true; }

    void publish() { publishedColor = atlas; }

    void releaseRetiredPages() {
        retired.removeIf(pages -> {
            if (pages == publishedColor) { return false; }
            pages.dispose();
            return true;
        });
    }

    private void replacePages() {
        if (atlas != null) {
            if (retainReplaced && atlas == publishedColor) { retired.add(atlas); }
            else { atlas.dispose(); }
        }
        atlas = null;
        entries.clear();
        slots.clear();
        packedArea = 0;
        liveArea = 0;
    }

    GpuTextures() {
        this(false);
    }

    GpuTextures(boolean mipmaps) {
        this(mipmaps, false);
    }

    /** Scene artwork samples linear RGB; UI artwork and masks retain their authored/data values. */
    GpuTextures(boolean mipmaps, boolean sceneColors) {
        this.mipmaps = mipmaps;
        this.sceneColors = sceneColors;
    }

    /** Returns true only when the atlas layout changes. Must run on the GL thread. */
    boolean update(Map<K, BoardScene.Pixels> images) {
        return !updateRegions(images).isEmpty();
    }

    /** Keys whose UVs or texture pages changed; unchanged meshes can keep their existing atlas references. */
    Set<K> updateRegions(Map<K, BoardScene.Pixels> images) {
        if (images.isEmpty()) {
            Set<K> changed = Set.copyOf(entries.keySet());
            replacePages();
            return changed;
        }
        // An edit hands back the same pixel objects for every slot it left alone. Those are told apart by reference,
        // so a large board costs one lookup per slot rather than a rebuilt index, and only the rest get a look.
        Map<K, BoardScene.Pixels> changed =
              atlas != null && entries.size() == images.size() ? changedSlots(images) : null;
        if (changed != null && changed.isEmpty()) { return Set.of(); }
        if (changed != null && retainReplaced) {
            Set<K> appended = append(changed);
            if (appended != null) { return appended; }
        }
        Map<Entry, BoardScene.Pixels> replacements = new IdentityHashMap<>();
        boolean sameLayout = atlas != null && entries.keySet().equals(images.keySet())
              && images.entrySet().stream().allMatch(item -> {
                  Entry old = entries.get(item.getKey());
                  BoardScene.Pixels pixels = item.getValue();
                  BoardScene.Pixels shared = replacements.putIfAbsent(old, pixels);
                  // A shared slot can change in place only if all of its users still agree.
                  return old.pixels.width() == pixels.width() && old.pixels.height() == pixels.height()
                        && (shared == null || shared.equals(pixels));
              });
        // Previously different images may become identical after an edit; merge those slots too.
        sameLayout &= new HashSet<>(replacements.values()).size() == replacements.size();
        // Pending terrain must not repaint the pages still displayed by the previous revision. Append changed
        // artwork to new slots; publication will switch every mesh whose UVs changed in the same frame.
        sameLayout &= !retainReplaced || replacements.entrySet().stream()
              .allMatch(item -> item.getKey().pixels.equals(item.getValue()));
        if (sameLayout) {
            Set<Texture> updated = new HashSet<>();
            Map<Entry, Entry> next = new IdentityHashMap<>();
            replacements.forEach((old, pixels) -> {
                if (!old.pixels.equals(pixels)) {
                    write(old.page, old.region.getRegionX(), old.region.getRegionY(), pixels);
                    upload(old.page, old.region);
                    Entry entry = new Entry(pixels, old.page, old.region);
                    entry.users = old.users;
                    next.put(old, entry);
                    updated.add(old.region.getTexture());
                }
            });
            // Two slots may have traded artwork; clear every replaced one before indexing the new contents.
            next.keySet().forEach(old -> slots.remove(old.pixels));
            next.values().forEach(entry -> slots.put(entry.pixels, entry));
            entries.replaceAll((key, old) -> next.getOrDefault(old, old));
            if (mipmaps) { updated.forEach(GpuTextures::regenerateMipmaps); }
            return Set.of();
        }
        Map<K, Entry> before = new HashMap<>(entries);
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
            replacePages();
            atlas = extent.allocate();
        }
        packMissing(images);
        // Rebind every key; a slot no key uses any more leaves the index, its pixels staying packed until a repack.
        entries.clear();
        slots.values().forEach(entry -> entry.users = 0);
        images.forEach((key, pixels) -> {
            Entry entry = slots.get(pixels);
            entry.users++;
            entries.put(key, entry);
        });
        slots.values().removeIf(entry -> entry.users == 0);
        liveArea = area;
        Set<K> moved = new HashSet<>(before.keySet());
        moved.addAll(entries.keySet());
        moved.removeIf(key -> before.containsKey(key) && entries.containsKey(key)
              && before.get(key).region == entries.get(key).region);
        return moved;
    }

    /** The keys given other artwork than their slot holds, in the order given; {@code null} if a key is new. */
    private Map<K, BoardScene.Pixels> changedSlots(Map<K, BoardScene.Pixels> images) {
        Map<K, BoardScene.Pixels> changed = new LinkedHashMap<>();
        for (var item : images.entrySet()) {
            Entry old = entries.get(item.getKey());
            if (old == null) { return null; }
            if (old.pixels == item.getValue()) { continue; }
            // The same artwork under another object is still the slot's artwork.
            if (!old.pixels.equals(item.getValue())) { changed.put(item.getKey(), item.getValue()); }
        }
        return changed;
    }

    /**
     * Rebinds the changed keys to slots holding their new artwork, packing artwork no slot in use holds into the
     * pages on display: only those rectangles are uploaded, and the slots the keys vacate keep their pixels for
     * the meshes still showing them. Returns {@code null} when the pages must be rebuilt instead, which the full
     * update decides by the same rule.
     */
    private Set<K> append(Map<K, BoardScene.Pixels> changed) {
        Map<Entry, Integer> arrivals = new IdentityHashMap<>();
        Set<BoardScene.Pixels> fresh = new HashSet<>();
        long addedArea = 0;
        for (var item : changed.entrySet()) {
            BoardScene.Pixels pixels = item.getValue();
            arrivals.merge(entries.get(item.getKey()), -1, Integer::sum);
            Entry target = slots.get(pixels);
            if (target != null) {
                arrivals.merge(target, 1, Integer::sum);
            } else if (pixels.width() + 3 * ATLAS_BLEED > atlas.width
                  || pixels.height() + 3 * ATLAS_BLEED > atlas.height) {
                return null;
            } else if (fresh.add(pixels)) {
                addedArea += area(pixels);
            }
        }
        long area = liveArea + addedArea;
        for (var item : arrivals.entrySet()) {
            if (item.getKey().users + item.getValue() == 0) { area -= area(item.getKey().pixels); }
        }
        if (packedArea + addedArea > Math.max(2 * area, (long) atlas.width * atlas.height)) {
            return null;
        }
        packMissing(changed);
        changed.forEach((key, pixels) -> {
            entries.get(key).users--;
            Entry entry = slots.get(pixels);
            entry.users++;
            entries.put(key, entry);
        });
        for (Entry entry : arrivals.keySet()) {
            if (entry.users == 0) {
                slots.remove(entry.pixels);
                liveArea -= area(entry.pixels);
            }
        }
        return changed.keySet();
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
            Texture texture = new Texture(UiPixels.page(atlas.width, atlas.height, page.rgba, mipmaps, sceneColors));
            page.texture = texture;
            page.hud = new GdxTexture(texture);
            texture.setFilter(mipmaps ? Texture.TextureFilter.MipMapLinearLinear : Texture.TextureFilter.Linear,
                  Texture.TextureFilter.Linear);
            if (mipmaps) {
                texture.bind();
                // Keep the sampling footprint inside the artwork margin and duplicated atlas border.
                Gdx.gl.glTexParameterf(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAX_LEVEL, 2);
            }
        }
        Set<Texture> updated = new HashSet<>();
        added.forEach((pixels, at) -> {
            Page page = atlas.pages.get(at.page());
            var region = new TextureRegion(page.texture, at.x(), at.y(), pixels.width(), pixels.height());
            if (at.page() < priorPages) {
                upload(page, region);
                updated.add(page.texture);
            }
            slots.put(pixels, new Entry(pixels, page, region));
            liveArea += area(pixels);
        });
        if (mipmaps) { updated.forEach(GpuTextures::regenerateMipmaps); }
    }

    private static long area(BoardScene.Pixels pixels) {
        return (long) (pixels.width() + ATLAS_BLEED) * (pixels.height() + ATLAS_BLEED);
    }

    /** A one-pixel copy of each edge keeps bilinear samples inside the image. */
    private void write(Page page, int x, int y, BoardScene.Pixels pixels) {
        writeRgba(pixels, 1, page.rgba.asIntBuffer(), (y - 1) * atlas.width + x - 1, atlas.width);
    }

    /** Upload one changed slot including the filter border. The rest of the page stays as it is. */
    private static void upload(Page page, TextureRegion region) {
        int x = region.getRegionX() - 1, y = region.getRegionY() - 1;
        int width = region.getRegionWidth() + 2, height = region.getRegionHeight() + 2;
        ByteBuffer part = ByteBuffer.allocateDirect(width * height * 4);
        for (int row = 0; row < height; row++) {
            int start = ((y + row) * page.texture.getWidth() + x) * 4;
            part.put(row * width * 4, page.rgba, start, width * 4);
        }
        page.texture.bind();
        Gdx.gl.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, x, y, width, height, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, part);
    }

    private static void regenerateMipmaps(Texture texture) {
        texture.bind();
        Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
    }

    /** Dialog and trace images use trilinear filtering. The persistent trace keeps its pixels for context reloads. */
    static megamek.client.ui.widgets.Texture picture(MaterialPixels image, boolean managed) {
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
        pixels.flip();
        megamek.client.ui.widgets.Texture texture = managed
              ? new GdxTexture(new Texture(UiPixels.page(image.width(), image.height(), pixels, true, false)))
              : UiPixels.rgba(image.width(), image.height(), pixels, true);
        texture.setFilter(megamek.client.ui.widgets.Texture.Filter.MIPMAP);
        return texture;
    }

    static Pixmap pixmap(BoardScene.Pixels image, int border) {
        Pixmap result = new Pixmap(image.width() + 2 * border, image.height() + 2 * border, Pixmap.Format.RGBA8888);
        result.setBlending(Pixmap.Blending.None);
        // One direct-buffer write loop instead of one JNI call per pixel. RGBA bytes have fixed order.
        var buffer = result.getPixels().duplicate().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        writeRgba(image, border, buffer, 0, result.getWidth());
        return result;
    }

    private static void writeRgba(BoardScene.Pixels image, int border, IntBuffer buffer, int offset, int stride) {
        if (border == 0) {
            image.writeRgba(buffer, 0, image.width() * image.height());
        } else {
            for (int y = -border; y < image.height() + border; y++) {
                buffer.position(offset + (y + border) * stride);
                int row = Math.clamp(y, 0, image.height() - 1) * image.width();
                for (int x = 0; x < border; x++) { buffer.put(image.rgba(row)); }
                image.writeRgba(buffer, row, image.width());
                for (int x = 0; x < border; x++) { buffer.put(image.rgba(row + image.width() - 1)); }
            }
        }
    }

    /** A key's slot for the board's meshes. */
    TextureRegion region(K key) {
        return entries.get(key).region;
    }

    /** A key's slot for a HUD batch. */
    megamek.client.ui.widgets.TextureRegion sprite(K key) {
        return entries.get(key).sprite;
    }

    /** Whether the atlas holds every one of these keys. */
    boolean holds(Set<K> keys) { return atlas != null && entries.keySet().containsAll(keys); }

    @Override
    public void dispose() {
        publishedColor = null;
        releaseRetiredPages();
        replacePages();
    }
}
