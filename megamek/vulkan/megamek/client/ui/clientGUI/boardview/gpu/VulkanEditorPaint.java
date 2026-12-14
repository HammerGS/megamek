/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.BoardDecalArt;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanSprites;
import org.megamek.render.vulkan.VulkanTarget;

/** CPU projection belongs to the ghost builder. Only the board thread touches the texture pages. */
final class VulkanEditorPaint implements AutoCloseable {
    private final VulkanDevice gpu;
    private final long cache;
    private final Map<String, Page> pages = new HashMap<>();
    private final List<Stamp> stamps = new ArrayList<>();
    private VulkanSprites batch;
    private int nextId;

    VulkanEditorPaint(VulkanDevice gpu, long cache) {
        this.gpu = gpu;
        this.cache = cache;
    }

    private static final class Page {
        final int id, width, height;
        ByteBuffer pixels;
        boolean used;

        Page(int id, java.io.File file) {
            this.id = id;
            var image = GpuColorTexture.decode(new FileHandle(file));
            try {
                width = image.getWidth();
                height = image.getHeight();
                var bytes = GpuColorTexture.arrayPixels(image, width, height, true);
                pixels = ByteBuffer.allocate(bytes.remaining()).put(bytes).flip();
            } finally { image.dispose(); }
        }
    }

    private record Stamp(Page page, FloatArray vertices, int tint) { }

    void reset() {
        stamps.clear();
        pages.values().forEach(page -> page.used = false);
    }

    void add(VulkanScene.Picking board, Coords owner, BoardDecoration object, Color tint) {
        var scene = board.scene();
        var uv = BoardDecals.paintUv(object);
        var vertices = new FloatArray();
        double x = BoardGeometry.centerX(owner) + object.x() * BoardGeometry.width();
        double y = BoardGeometry.centerY(owner) + object.y() * BoardGeometry.height();
        String receiver = object.placement().receiver().terrain();
        for (var at : BoardDecals.footprint(owner, object, scene.width(), scene.height())) {
            var surface = board.surfaces().get(at);
            if (surface == null) { continue; }
            var raised = BoardDecals.receivers(receiver, surface.faces(), board.bridges().get(at),
                  faces -> VulkanDecals.addFaces(receiver, board.buildings().stream()
                        .filter(part -> part.owner().equals(at)).toList(), faces));
            for (var face : BoardDecals.project(owner, at, raised, object)) {
                point(vertices, face.a(), x, y, uv);
                point(vertices, face.b(), x, y, uv);
                point(vertices, face.c(), x, y, uv);
            }
        }
        if (vertices.isEmpty()) { return; }
        var page = pages.computeIfAbsent(object.asset(), asset -> {
            var file = BoardDecalArt.image(asset);
            return file.isFile() ? new Page(++nextId, file) : null;
        });
        if (page != null) {
            page.used = true;
            stamps.add(new Stamp(page, vertices, Color.rgba8888(tint.r, tint.g, tint.b, .78f)));
        }
    }

    private static void point(FloatArray vertices, Vector3 p, double x, double y, BoardDecals.PaintUv uv) {
        vertices.add(p.x, p.y, p.z + BoardDecals.paintLift());
        vertices.add(uv.u(p.x - x, p.y - y), uv.v(p.x - x, p.y - y));
    }

    /** Retain only the active brush's pages. Moving that brush changes just its triangles. */
    void install(VulkanTarget target) {
        if (!stamps.isEmpty() && batch == null) {
            try {
                batch = VulkanSprites.projected(gpu, cache, target, VulkanSpirv.shader("ghost-paint.vert"),
                      VulkanSpirv.shader("ghost-paint.frag"));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not load decal preview shaders", failure);
            }
        }
        if (batch == null) { return; }
        batch.clear();
        pages.values().removeIf(page -> {
            if (page.used) { return false; }
            batch.remove(page.id);
            return true;
        });
        for (var stamp : stamps) {
            var page = stamp.page();
            if (page.pixels != null) {
                batch.upload(page.id, page.width, page.height, VulkanSprites.Format.RGBA8,
                      page.pixels, 10, true, false, false, 4);
                page.pixels = null;
            }
            batch.triangles(page.id, stamp.vertices().items, stamp.vertices().size, stamp.tint());
        }
    }

    void draw(VkCommandBuffer cmd, VulkanTarget target, float[] projection) {
        if (batch != null && !stamps.isEmpty()) { batch.project(cmd, target, projection, .22f); }
    }

    @Override public void close() {
        if (batch != null) { batch.close(); }
    }
}
