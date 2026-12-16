/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import static org.megamek.render.InstancePass.COMMAND_WORDS;

import java.util.ArrayList;
import java.util.List;

/** Consecutive draws sharing a vertex storage-buffer window. Indexed shading uses the same rebased indices. */
public final class VulkanWireframe {
    // Vulkan guarantees a 128 MiB storage range. Four 64-byte vertices cover a 256-byte offset alignment.
    static final int PAGE_VERTICES = (128 << 20) / (16 * Float.BYTES);
    private record Page(int first, int end, int base, int vertices) { }

    private final List<Page> pages = new ArrayList<>(1);
    private final int draws;

    private VulkanWireframe(int draws) { this.draws = draws; }

    public int draws() { return draws; }
    public int pages() { return pages.size(); }
    public int first(int page) { return pages.get(page).first; }
    public int end(int page) { return pages.get(page).end; }
    public int base(int page) { return pages.get(page).base; }
    public int vertices(int page) { return pages.get(page).vertices; }

    void checkBounds(int vertexCount, int drawCount) {
        if (draws > drawCount) { throw new IllegalArgumentException("Wireframe exceeds draw count"); }
        for (var page : pages) {
            if (page.base + page.vertices > vertexCount) {
                throw new IllegalArgumentException("Wireframe exceeds vertex count");
            }
        }
    }

    /** Rebase the first draws in place before upload. A repeated slice must use the same original base vertex. */
    public static VulkanWireframe prepare(int[] indices, int[] commands, int vertexCount, int draws) {
        return prepare(indices, commands, vertexCount, draws, PAGE_VERTICES);
    }

    static VulkanWireframe prepare(int[] indices, int[] commands, int vertexCount, int draws, int limit,
          int... pageStarts) {
        if (vertexCount < 0 || draws < 0 || commands.length % COMMAND_WORDS != 0
              || draws > commands.length / COMMAND_WORDS || limit <= 0 || limit > PAGE_VERTICES) {
            throw new IllegalArgumentException("Invalid wireframe batch");
        }
        var result = new VulkanWireframe(draws);
        if (draws == 0) { return result; }

        // Validate before rewriting shared storage. Only distinct slices need their vertex extents measured.
        int start = 0, base = 0, end = 0, nextIndex = 0;
        for (int draw = 0; draw < draws; draw++) {
            int at = draw * COMMAND_WORDS;
            int count = commands[at], first = commands[at + 2], offset = commands[at + 3];
            if (draw > 0 && first == commands[at - COMMAND_WORDS + 2]) {
                if (count != commands[at - COMMAND_WORDS] || offset != commands[at - COMMAND_WORDS + 3]) {
                    throw new IllegalArgumentException("Inconsistent shared index range at draw " + draw);
                }
                continue;
            }
            if (first < 0 || first % 3 != 0 || count <= 0 || count % 3 != 0 || first > indices.length - count
                  || (draw > 0 && first != nextIndex)) {
                throw new IllegalArgumentException("Invalid triangle range at draw " + draw);
            }
            nextIndex = first + count;
            int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
            for (int i = first; i < nextIndex; i++) {
                min = Math.min(min, indices[i]);
                max = Math.max(max, indices[i]);
            }
            if (min < 0 || (long) min + offset < 0 || (long) max + offset >= vertexCount) {
                throw new IllegalArgumentException("Vertex outside mesh at draw " + draw);
            }
            min += offset;
            max += offset;
            // A shared slice skipped above must stay on its first draw's page, even at a requested boundary.
            boolean separate = false;
            for (int firstDraw : pageStarts) { separate |= draw == firstDraw; }
            if (separate || min < base || max - base >= limit) {
                if (draw > start) { result.pages.add(new Page(start, draw, base, end - base)); }
                start = draw;
                base = min & ~3;
                if (max - base >= limit) {
                    throw new IllegalArgumentException("Draw " + draw + " exceeds a wireframe page");
                }
                end = 0;
            }
            end = Math.max(end, max + 1);
        }
        for (int at = draws * COMMAND_WORDS; at < commands.length; at += COMMAND_WORDS) {
            if (commands[at + 2] < nextIndex) {
                throw new IllegalArgumentException("Excluded draw overlaps wireframe indices");
            }
        }
        result.pages.add(new Page(start, draws, base, end - base));
        for (var page : result.pages) {
            int previous = -1;
            for (int draw = page.first; draw < page.end; draw++) {
                int at = draw * COMMAND_WORDS, first = commands[at + 2];
                int delta = commands[at + 3] - page.base;
                if (delta != 0 && first != previous) {
                    int stop = first + commands[at];
                    for (int i = first; i < stop; i++) { indices[i] += delta; }
                }
                commands[at + 3] = page.base;
                previous = first;
            }
        }
        return result;
    }
}
