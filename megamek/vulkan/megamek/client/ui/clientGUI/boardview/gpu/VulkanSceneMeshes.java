/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.*;

import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.toolkit.UiScene.Mesh;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanDevice;

/**
 * Meshes stay resident until edited. Pack small vertex and index streams into shared, mapped pages. On an edit
 * the old slice travels with this submission's fence, so earlier draws (even in this frame) see the old vertices.
 */
final class VulkanSceneMeshes implements AutoCloseable {
    private static final int USAGE = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
    private static final int PAGE = 256 * 1024;
    private final VulkanDevice gpu;
    private final List<Page> pages = new ArrayList<>();
    private final Map<Mesh, Slice> live = new IdentityHashMap<>();
    private final List<Slice> replaced = new ArrayList<>();

    VulkanSceneMeshes(VulkanDevice gpu) { this.gpu = gpu; }

    static final class Slice {
        final Page page;
        final int offset;
        int version, indices;

        Slice(Page page, int offset) {
            this.page = page;
            this.offset = offset;
        }

        long buffer() { return page.buffer.handle(); }
    }

    private static final class Page {
        final VulkanBuffer buffer;
        final FloatBuffer vertices;
        final ShortBuffer indices;
        final int stride;
        final BitSet used;
        final Slice[] slices;
        int next;

        Page(VulkanDevice gpu, int stride) {
            int slots = Math.max(1, PAGE / stride);
            this.stride = stride;
            used = new BitSet(slots);
            slices = new Slice[slots];
            buffer = new VulkanBuffer(gpu, slots * stride, USAGE, true);
            vertices = buffer.mapped().asFloatBuffer();
            indices = buffer.mapped().asShortBuffer();
        }

        Slice take() {
            int i = next;
            used.set(i);
            next = used.nextClearBit(i + 1);
            if (slices[i] == null) { slices[i] = new Slice(this, i * stride); }
            return slices[i];
        }

        void release(Slice slice) {
            int i = slice.offset / stride;
            next = Math.min(i, next);
            used.clear(i);
        }
    }

    private Slice reserve(int bytes) {
        int stride = Integer.highestOneBit(Math.max(64, bytes) - 1) * 2;
        for (int i = 0; i < pages.size(); i++) {
            var page = pages.get(i);
            if (page.stride == stride && page.next < page.slices.length) { return page.take(); }
        }
        var page = new Page(gpu, stride);
        pages.add(page);
        return page.take();
    }

    Slice acquire(Mesh mesh) {
        var slice = live.get(mesh);
        if (slice != null && slice.version == mesh.version()) { return slice; }
        int size = mesh.vertexFloats() * Float.BYTES;
        var next = reserve(size + mesh.indexCount() * Short.BYTES);
        next.page.vertices.put(next.offset / Float.BYTES, mesh.vertexData(), 0, mesh.vertexFloats());
        if (mesh.indexCount() > 0) {
            next.indices = next.offset + size;
            next.page.indices.put(next.indices / Short.BYTES, mesh.indexData(), 0, mesh.indexCount());
        } else {
            next.indices = 0;
        }
        next.version = mesh.version();
        live.put(mesh, next);
        if (slice != null) { replaced.add(slice); }
        return next;
    }

    void release(Mesh mesh) {
        var slice = live.remove(mesh);
        if (slice != null) { replaced.add(slice); }
    }

    /** This slot's old fence has completed. Retire its slices and keep this frame's replacements through its new fence. */
    void recycle(List<Slice> slot) {
        if (!slot.isEmpty()) {
            for (int i = 0; i < slot.size(); i++) {
                var slice = slot.get(i);
                slice.page.release(slice);
            }
            slot.clear();
            // Strides are powers of two. Retain at most one empty page per active size, including
            // a large stream edited every frame. Release its spare when the view goes away.
            int spare = 0;
            for (int i = 0; i < pages.size(); i++) {
                var page = pages.get(i);
                if (!page.used.isEmpty()) { spare |= page.stride; }
            }
            for (int i = pages.size() - 1; i >= 0; i--) {
                var page = pages.get(i);
                if (!page.used.isEmpty()) { continue; }
                if ((spare & page.stride) != 0) {
                    spare &= ~page.stride;
                } else {
                    pages.remove(i);
                    page.buffer.close();
                }
            }
        }
        if (!replaced.isEmpty()) {
            slot.addAll(replaced);
            replaced.clear();
        }
    }

    @Override
    public void close() {
        for (var page : pages) { page.buffer.close(); }
        pages.clear();
        live.clear();
        replaced.clear();
    }
}
