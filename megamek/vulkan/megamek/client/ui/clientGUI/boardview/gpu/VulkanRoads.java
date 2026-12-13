/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.utils.MeshBuilder;
import megamek.common.board.Coords;

/** Collects the prepared road coats without retaining their terrain chunks, then packs the board's coverage masks. */
final class VulkanRoads {
    /** Tightly packed R8_UNORM layers, sampled linearly at level zero. */
    record Atlas(int width, int height, int layers, ByteBuffer pixels) { }

    interface Sink {
        /** Borrowed vertices in order of position, normal, UV, atlas UV, local mask UV, two free lanes, layer and slot. */
        void patch(Coords owner, String material, float[] vertices, int vertexCount, short[] indices, int indexCount);
    }

    private static final int PAGE = 2048;
    private static final int UV = GpuRoads.VERTICES.getOffset(VertexAttributes.Usage.TextureCoordinates);
    private static final int MASK_UV = GpuRoads.VERTICES.getOffset(VertexAttributes.Usage.Generic);
    private static final GpuRoadMaskAtlas.Place LOCAL = new GpuRoadMaskAtlas.Place(null, 0, 0, 1, 1);

    private final MeshBuilder mesh = new MeshBuilder();
    private final GpuAssets assets;
    private final Map<BoardScene.Pixels, Cell> cells = new LinkedHashMap<>();
    private final List<Coat> coats = new ArrayList<>();
    private float[] scratch = new float[0];

    // Keep just position, normal and the two UV pairs until the shared mask has a place.
    private record Coat(Coords owner, String material, Cell cell, float[] data, short[] indices) {
        int vertexCount() { return data.length / 10; }
    }

    int vertexFloats() { return coats.stream().mapToInt(coat -> coat.vertexCount() * 16).reduce(0, Math::addExact); }
    int indexCount() { return coats.stream().mapToInt(coat -> coat.indices().length).reduce(0, Math::addExact); }

    VulkanRoads(GpuAssets assets) {
        this.assets = assets;
        mesh.begin(GpuRoads.VERTICES, GL20.GL_TRIANGLES);
    }

    void collect(GpuTerrain.Prepared prepared) {
        var owners = new ArrayList<>(prepared.roads().keySet());
        owners.sort(Comparator.comparingInt(Coords::getX).thenComparingInt(Coords::getY));
        for (Coords owner : owners) {
            var surface = prepared.surfaces().get(owner);
            var patches = new ArrayList<>(prepared.roads().get(owner));
            patches.sort(Comparator.comparingDouble(p -> p.patch().lift()));
            for (var p : patches) {
                String texture = p.patch().texture();
                String road = GpuRoads.material(p.source(), p.flat(), texture);
                String material = road == null ? "terrain/surfaces/" + texture : "roads/" + road;
                float coverage = road == null ? assets.sculptCoverage(texture) : assets.roadCoverage(material);
                var mask = new GpuRoads.Mask(LOCAL, p.mask());
                // Prepared triangles already carry the lift. A slab side can append four vertices per request.
                GpuRoads.write(() -> {
                    if (mesh.getNumVertices() + 4 > 65536) { save(owner, material, p.mask().pixels()); }
                    return mesh;
                }, p.triangles(), p.patch(), mask, surface, p.source().coords(), p.flat(), 0, coverage, false, null);
                save(owner, material, p.mask().pixels());
            }
        }
    }

    private void save(Coords owner, String material, BoardScene.Pixels pixels) {
        int count = mesh.getNumVertices();
        if (count == 0) { return; }
        int stride = mesh.getFloatsPerVertex();
        if (scratch.length < count * stride) { scratch = new float[count * stride]; }
        mesh.getVertices(scratch, 0);
        float[] data = new float[count * 10];
        for (int i = 0; i < count; i++) {
            System.arraycopy(scratch, i * stride, data, i * 10, 6);
            System.arraycopy(scratch, i * stride + UV, data, i * 10 + 6, 2);
            System.arraycopy(scratch, i * stride + MASK_UV, data, i * 10 + 8, 2);
        }
        short[] indices = new short[mesh.getNumIndices()];
        mesh.getIndices(indices, 0);
        mesh.clear();
        coats.add(new Coat(owner, material, cells.computeIfAbsent(pixels, Cell::new), data, indices));
    }

    /** One texel of repeated edge on all sides keeps bilinear samples inside this mask's cell. */
    private static final class Cell {
        final BoardScene.Pixels pixels;
        int x, y, layer;

        Cell(BoardScene.Pixels pixels) { this.pixels = pixels; }

        void write(ByteBuffer out, int width, int height, IntBuffer row) {
            int w = pixels.width(), h = pixels.height();
            for (int r = -1; r <= h; r++) {
                // writeRgba expands compressed runs once. The low byte is coverage even on a tinted or worn coat.
                pixels.writeRgba(row.clear(), Math.clamp(r, 0, h - 1) * w, w);
                int start = (layer * height + y + r) * width + x;
                out.put(start - 1, (byte) row.get(0));
                for (int i = 0; i < w; i++) { out.put(start + i, (byte) row.get(i)); }
                out.put(start + w, (byte) row.get(w - 1));
            }
        }
    }

    /** Finish and consume the collected board. A board without coats needs no atlas. */
    Atlas pack(Sink sink) {
        if (coats.isEmpty()) { return null; }
        var ordered = new ArrayList<>(cells.values());
        ordered.sort(Comparator.comparingInt((Cell c) -> c.pixels.height()).reversed());
        int x = 0, y = 0, bottom = 0, width = 0, height = 0, layer = 0;
        for (Cell cell : ordered) {
            int w = cell.pixels.width() + 2, h = cell.pixels.height() + 2;
            if (w > PAGE || h > PAGE) { throw new IllegalArgumentException("Road mask exceeds atlas page"); }
            if (x + w > PAGE) { x = 0; y = bottom; }
            if (y + h > PAGE) { x = y = bottom = 0; layer++; }
            cell.x = x + 1;
            cell.y = y + 1;
            cell.layer = layer;
            x += w;
            bottom = Math.max(bottom, y + h);
            width = Math.max(width, x);
            height = Math.max(height, bottom);
        }
        width = (width + 3) & ~3;
        var pixels = ByteBuffer.allocateDirect(Math.multiplyExact(width * height, layer + 1));
        var row = IntBuffer.allocate(width);
        for (Cell cell : ordered) { cell.write(pixels, width, height, row); }
        for (Coat coat : coats) {
            var cell = coat.cell();
            int count = coat.vertexCount();
            if (scratch.length < count * 16) { scratch = new float[count * 16]; }
            for (int i = 0; i < count; i++) {
                int at = i * 16;
                System.arraycopy(coat.data(), i * 10, scratch, at, 8);
                float u = coat.data()[i * 10 + 8], v = coat.data()[i * 10 + 9];
                scratch[at + 8] = (cell.x + u * cell.pixels.width()) / width;
                scratch[at + 9] = (cell.y + v * cell.pixels.height()) / height;
                scratch[at + 10] = u;
                scratch[at + 11] = v;
                scratch[at + 14] = cell.layer;
            }
            sink.patch(coat.owner(), coat.material(), scratch, count, coat.indices(), coat.indices().length);
        }
        cells.clear();
        coats.clear();
        return new Atlas(width, height, layer + 1, pixels);
    }
}
