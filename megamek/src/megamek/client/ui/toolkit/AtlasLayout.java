/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import java.util.ArrayList;
import java.util.List;

/** Incremental atlas packing for glyphs and board images. Existing UVs never move when a page fills. */
public final class AtlasLayout {
    /** Top-left corner of an image, excluding padding. */
    public record Slot(int page, int x, int y) { }

    private record Space(int x, int y, int width, int height) { }

    private final int padding;
    private final Space empty;
    private final List<Space> free = new ArrayList<>();
    private int page;

    public AtlasLayout(int width, int height, int padding) {
        this.padding = padding;
        empty = new Space(padding, padding, width - 2 * padding, height - 2 * padding);
        free.add(empty);
    }

    /** First fit on the last page. Split the larger remainder first, keeping its whole span for a later image. */
    public Slot pack(int width, int height) {
        int w = width + padding;
        int h = height + padding;
        if (w > empty.width || h > empty.height) {
            throw new IllegalArgumentException("Image does not fit atlas page: " + width + "x" + height);
        }
        int i = 0;
        while (i < free.size() && (w > free.get(i).width || h > free.get(i).height)) { i++; }
        if (i == free.size()) {
            free.clear();
            free.add(empty);
            page++;
            i = 0;
        }
        Space space = free.remove(i);
        int right = space.width - w;
        int below = space.height - h;
        if (right > below) {
            free.add(i, new Space(space.x + w, space.y, right, space.height));
            if (below > 0) { free.add(i, new Space(space.x, space.y + h, w, below)); }
        } else {
            if (below > 0) { free.add(i, new Space(space.x, space.y + h, space.width, below)); }
            if (right > 0) { free.add(i, new Space(space.x + w, space.y, right, h)); }
        }
        return new Slot(page, space.x, space.y);
    }
}
