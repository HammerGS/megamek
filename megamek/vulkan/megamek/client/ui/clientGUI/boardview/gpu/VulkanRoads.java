/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.utils.MeshBuilder;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanMaterials;

/** Collects the prepared road coats without retaining their terrain chunks, then packs the board's coverage masks. */
final class VulkanRoads {
    interface Sink {
        /** Borrowed vertices with position, normal, UV, atlas UV, local mask UV, finish, mask region, coat tag and slot. */
        void patch(Coords owner, String material, float[] vertices, int vertexCount, short[] indices, int indexCount);
    }

    private static final int PAGE = 2048;
    private static final int COAT_FLOATS = 10;
    private static final int UV = GpuRoads.VERTICES.getOffset(VertexAttributes.Usage.TextureCoordinates);
    private static final int MASK_UV = GpuRoads.VERTICES.getOffset(VertexAttributes.Usage.Generic);
    private static final GpuRoadMaskAtlas.Place LOCAL = new GpuRoadMaskAtlas.Place(null, 0, 0, 1, 1);

    private final MeshBuilder mesh = new MeshBuilder();
    private final GpuAssets assets;
    private final BoardScene scene;
    private final Map<Coords, Section> previous;
    private final Map<BoardScene.Pixels, Cell> cells = new LinkedHashMap<>();
    private final List<Coat> coats = new ArrayList<>();
    private final FloatArray compact = new FloatArray();
    private final GeneratedMesh.Welder welded = new GeneratedMesh.Welder(compact, COAT_FLOATS);
    private float[] scratch = new float[0];

    // Keep just position, normal and the two UV pairs until the shared mask has a place.
    private record Coat(Coords owner, String material, int metadata, BoardScene.Pixels mask, float[] data, short[] indices) {
        int vertexCount() { return data.length / COAT_FLOATS; }
    }

    /** Keep the fitted, clipped coats. Atlas positions belong to the next board, even for a reused road. */
    record Section(List<Coat> coats, List<Encoded> masks, List<BoardSurface.Face> rim) {
        long bytes(Set<BoardScene.Pixels> counted) {
            long bytes = rim == null ? 0 : 48L + rim.size() * 8L;
            for (var coat : coats) { bytes += 96L + 4L * coat.data().length + 2L * coat.indices().length; }
            for (var mask : masks) {
                if (!counted.contains(mask.pixels())) {
                    bytes += 128L + 4L * mask.pixels().stored() + mask.mask().blocks().capacity()
                          + mask.coverage().bytes();
                }
            }
            return bytes;
        }

        void count(Set<BoardScene.Pixels> counted) {
            for (var mask : masks) { counted.add(mask.pixels()); }
        }
    }

    int vertexFloats() { return coats.stream().mapToInt(coat -> coat.vertexCount() * 16).reduce(0, Math::addExact); }
    int indexCount() { return coats.stream().mapToInt(coat -> coat.indices().length).reduce(0, Math::addExact); }

    VulkanRoads(GpuAssets assets, BoardScene scene, Map<Coords, Section> previous) {
        this.assets = assets;
        this.scene = scene;
        this.previous = previous;
        mesh.begin(GpuRoads.VERTICES, GL20.GL_TRIANGLES);
    }

    /** A deeper outside wall can move its walkable rim even if the street itself did not change. */
    boolean kept(BoardSurface surface) {
        var at = surface.tile.coords();
        var street = previous.get(at);
        if (street == null) { return false; }
        if (street.rim() == null || street.rim().equals(surface.coatingFaces())) { return true; }
        previous.remove(at);
        return false;
    }

    record Run(Coords owner, BoardSurface surface, List<GpuTerrain.RoadPatch> patches, Section kept) { }

    /** Let the workers encode coverage while the caller packs the ground and buildings of this chunk. */
    List<Run> queueMasks(GpuTerrain.Prepared prepared, List<Coords> owners, ForkJoinPool workers) {
        if (previous.isEmpty() && (prepared == null || prepared.roads().isEmpty())) { return List.of(); }
        var sorted = new ArrayList<Run>();
        for (Coords owner : owners) {
            var cached = previous.get(owner);
            if (cached != null) {
                for (var mask : cached.masks()) {
                    cells.computeIfAbsent(mask.pixels(), pixels -> new Cell(mask));
                }
                sorted.add(new Run(owner, null, List.of(), cached));
                continue;
            }
            if (prepared == null) { continue; }
            var source = prepared.roads().get(owner);
            if (source == null) { continue; }
            var patches = new ArrayList<>(source);
            patches.sort(Comparator.comparingDouble(p -> p.patch().lift()));
            sorted.add(new Run(owner, prepared.surfaces().get(owner), patches, null));
            for (var p : patches) {
                cells.computeIfAbsent(p.mask().pixels(), pixels -> new Cell(pixels, workers));
            }
        }
        return sorted;
    }

    Section collect(Run run, boolean retain) {
        if (run.kept() != null) {
            coats.addAll(run.kept().coats());
            return run.kept();
        }
        int first = coats.size();
        Coords owner = run.owner();
        for (var p : run.patches()) {
            String texture = p.patch().texture();
            String road = GpuRoads.material(p.source(), p.flat(), texture);
            String material = road == null ? "terrain/surfaces/" + texture : "roads/" + road;
            float coverage = road == null ? assets.sculptCoverage(texture) : assets.roadCoverage(material);
            var mask = new GpuRoads.Mask(LOCAL, p.mask());
            var cell = cells.get(p.mask().pixels());
            // Prepared triangles already carry the lift. A slab side can append four vertices per request.
            GpuRoads.write(() -> {
                if (mesh.getNumVertices() + 4 > 65536) { save(owner, material, p, cell); }
                return mesh;
            }, p.triangles(), p.patch(), mask, run.surface(), p.source().coords(), p.flat(), 0, coverage, false, null);
            save(owner, material, p, cell);
        }
        if (!retain) { return null; }
        // Keep mask discovery order, including a patch clipped away completely.
        var masks = run.patches().stream().map(p -> p.mask().pixels()).distinct()
              .map(key -> cells.get(key).task.join()).toList();
        var rim = TerrainEdits.boundary(scene, owner) ? run.surface().coatingFaces() : null;
        return new Section(List.copyOf(coats.subList(first, coats.size())), masks, rim);
    }

    private void save(Coords owner, String material, GpuTerrain.RoadPatch patch, Cell cell) {
        int count = mesh.getNumVertices();
        if (count == 0) { return; }
        int stride = mesh.getFloatsPerVertex();
        if (scratch.length < count * stride) { scratch = new float[count * stride]; }
        mesh.getVertices(scratch, 0);
        // Move both UV pairs next to position and normal, skipping the packed color. Keep the
        // source stride so the original indices still address each corner, including slab sides.
        for (int at = 0; at < count * stride; at += stride) {
            System.arraycopy(scratch, at + UV, scratch, at + 6, 2);
            System.arraycopy(scratch, at + MASK_UV, scratch, at + 8, 2);
        }
        short[] indices = new short[mesh.getNumIndices()];
        mesh.getIndices(indices, 0);
        mesh.clear();
        // Only equal corners of this coat share a vertex. Adjacent coats can have different masks.
        compact.clear();
        welded.clear();
        var coverage = cell.task.join().coverage();
        int kept = 0;
        for (int i = 0; i < indices.length; i += 3) {
            int a = Short.toUnsignedInt(indices[i]) * stride;
            int b = Short.toUnsignedInt(indices[i + 1]) * stride;
            int c = Short.toUnsignedInt(indices[i + 2]) * stride;
            if (!coverage.intersects(scratch[a + 8], scratch[a + 9], scratch[b + 8], scratch[b + 9],
                  scratch[c + 8], scratch[c + 9])) { continue; }
            indices[kept++] = (short) welded.add(scratch, a);
            indices[kept++] = (short) welded.add(scratch, b);
            indices[kept++] = (short) welded.add(scratch, c);
        }
        if (kept != indices.length) { indices = Arrays.copyOf(indices, kept); }
        int metadata = GpuRoads.finish(patch.patch()) + 8;
        if ("roads/dirt".equals(material)) { metadata |= 16; }
        coats.add(new Coat(owner, material, metadata, cell.task.join().pixels(), compact.toArray(), indices));
    }

    private record Encoded(BoardScene.Pixels pixels, GpuRoadMaskAtlas.Cell mask, GpuRoadMaskAtlas.Coverage coverage) { }

    /** Compress each unique mask once while later terrain sections are preparing. */
    private static final class Cell {
        final int width, height;
        final CompletableFuture<Encoded> task;
        int x, y, layer;

        Cell(BoardScene.Pixels pixels, ForkJoinPool workers) {
            width = pixels.width();
            height = pixels.height();
            task = CompletableFuture.supplyAsync(() -> {
                var mask = GpuRoadMaskAtlas.encode(pixels);
                return new Encoded(pixels, mask, new GpuRoadMaskAtlas.Coverage(mask, width, height));
            }, workers);
        }

        Cell(Encoded ready) {
            width = ready.pixels().width();
            height = ready.pixels().height();
            task = CompletableFuture.completedFuture(ready);
        }

        // One exact 24-bit tint (0xRRGGBB) or the negative stride to the three wear channels, in texels.
        float region() {
            var mask = task.join().mask();
            return mask.tint() >= 0 ? mask.tint() : -((mask.width() / 2 << 12) | mask.height() / 2);
        }

        void write(ByteBuffer out, int pageWidth, int pageHeight) {
            var mask = task.join().mask();
            int bytes = mask.width() / 4 * 8;
            int at = ((layer * pageHeight + y - 1) / 4 * (pageWidth / 4) + (x - 1) / 4) * 8;
            for (int row = 0; row < mask.height() / 4; row++) {
                out.put(at + row * (pageWidth / 4 * 8), mask.blocks(), row * bytes, bytes);
            }
        }
    }

    // Keep the axial distance linear across large triangles. The fraction below half a tag step
    // leaves round(fract(layer) * 64) unchanged for both the road shader and the vegetation mask.
    private static float portalOffset(List<BoardTunnel> mouths, float[] vertex, int at) {
        float depth = -96;
        for (var mouth : mouths) {
            float d = mouth.depth(vertex[at], vertex[at + 1]);
            float rise = Math.max(0, d - BoardTunnel.SETBACK) * mouth.bore().rise()
                  / (mouth.bore().depth() - BoardTunnel.SETBACK);
            // A bridge can carry a second road over the portal's approach.
            float height = mouth.origin().z + rise * BoardGeometry.hexScale();
            if (Math.abs(vertex[at + 2] - height) < .5f * BoardGeometry.level()) {
                depth = Math.max(depth, d);
            }
        }
        return (Math.min(96, depth) + 96) / (512 * 64);
    }

    /** Finish and consume the collected board. A board without coats needs no atlas. */
    VulkanMaterials.Masks pack(Sink sink, Map<Coords, List<BoardTunnel>> entrances) {
        if (coats.isEmpty()) { return null; }
        var ordered = new ArrayList<>(cells.values());
        ordered.sort(Comparator.comparingInt((Cell c) -> c.task.join().mask().height()).reversed());
        int x = 0, y = 0, bottom = 0, width = 0, height = 0, layer = 0;
        for (Cell cell : ordered) {
            var mask = cell.task.join().mask();
            int w = mask.width(), h = mask.height();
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
        var pixels = ByteBuffer.allocateDirect(Math.multiplyExact(width * height / 2, layer + 1));
        for (Cell cell : ordered) { cell.write(pixels, width, height); }
        for (Coat coat : coats) {
            var cell = cells.get(coat.mask());
            var mouths = entrances.get(coat.owner());
            // A negative cutoff marks a coat. Five fractional bits below .5 keep array sampling on the same layer.
            float tag = -1 - cell.layer - coat.metadata() / 64f;
            float region = cell.region();
            int count = coat.vertexCount();
            if (scratch.length < count * 16) { scratch = new float[count * 16]; }
            for (int i = 0; i < count; i++) {
                int at = i * 16, source = i * COAT_FLOATS;
                System.arraycopy(coat.data(), source, scratch, at, 8);
                float u = coat.data()[source + 8], v = coat.data()[source + 9];
                scratch[at + 8] = (cell.x + u * cell.width) / width;
                scratch[at + 9] = (cell.y + v * cell.height) / height;
                scratch[at + 10] = u;
                scratch[at + 11] = v;
                scratch[at + 13] = region;
                scratch[at + 14] = mouths == null ? tag : tag - portalOffset(mouths, scratch, at);
            }
            sink.patch(coat.owner(), coat.material(), scratch, count, coat.indices(), coat.indices().length);
        }
        cells.clear();
        coats.clear();
        return new VulkanMaterials.Masks(width, height, layer + 1, pixels);
    }
}
