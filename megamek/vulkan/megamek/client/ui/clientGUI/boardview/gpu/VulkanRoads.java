/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;

import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanGeometry;
import org.megamek.render.vulkan.VulkanMaterials;

/** Collects the prepared road coats without retaining their terrain chunks, then packs the board's coverage masks. */
final class VulkanRoads {
    interface Sink {
        /** Borrowed vertices with position, normal, UV, atlas UV, local mask UV, finish, mask region, coat tag and slot. */
        void patch(Coords owner, String material, float[] vertices, int vertexCount, short[] indices, int indexCount);
    }

    private static final int PAGE = 2048;
    private static final int COAT_FLOATS = 10;

    // Atlas placement and finish are added at pack time. Keep only the geometry and local UVs here.
    private final VulkanMeshWriter mesh = new VulkanMeshWriter(COAT_FLOATS);
    private final float[] corner = new float[COAT_FLOATS];
    private final GpuAssets assets;
    private final BoardScene scene;
    private final BoardScene original;
    private final Map<Coords, Section> previous = new ConcurrentHashMap<>();
    private Map<BoardScene.Pixels, Encoded> previousMasks = Map.of();
    private final Map<BoardScene.Pixels, Cell> cells = new LinkedHashMap<>();
    private final List<Coat> coats = new ArrayList<>();
    private final BitSet slots;
    private final List<Coords> order = new ArrayList<>();
    private final FloatArray compact = new FloatArray();
    private final GeneratedMesh.Welder welded = new GeneratedMesh.Welder(compact, COAT_FLOATS);
    private float[] scratch = new float[0];

    // Keep just position, normal and the two UV pairs until the shared mask has a place.
    private record Coat(Coords owner, Coords source, String material, int metadata, BoardScene.Pixels mask, float[] data,
                        short[] indices) {
        int vertexCount() { return data.length / COAT_FLOATS; }
    }

    /** Keep the fitted, clipped coats. Atlas positions belong to the next board, even for a reused road. */
    record Section(List<Coat> coats, List<Encoded> masks, List<BoardSurface.Face> rim) {
        /** A lane can spill onto the next hex. Drop that overlap with its source, keeping every other array. */
        Section withoutLostRoads(BoardScene scene) {
            if (coats.stream().allMatch(c -> BoardRoad.rendered(scene.tile(c.source())))) { return this; }
            var left = coats.stream().filter(c -> BoardRoad.rendered(scene.tile(c.source()))).toList();
            if (left.isEmpty()) { return null; }
            var used = left.stream().map(Coat::mask).distinct()
                  .map(key -> masks.stream().filter(m -> m.pixels().equals(key)).findFirst().orElseThrow()).toList();
            return new Section(left, used, rim);
        }

        long bytes(Set<BoardScene.Pixels> counted) {
            long bytes = rim == null ? 0 : 48L + rim.size() * 8L;
            for (var coat : coats) { bytes += 96L + 4L * coat.data().length + 2L * coat.indices().length; }
            for (var mask : masks) {
                if (!counted.contains(mask.pixels())) {
                    bytes += 176L + 4L * mask.pixels().stored() + mask.mask().blocks().capacity()
                          + mask.coverage().bytes();
                }
            }
            return bytes;
        }

        void index(Map<BoardScene.Pixels, Encoded> counted) {
            for (var mask : masks) { counted.putIfAbsent(mask.pixels(), mask); }
        }
    }

    int vertexFloats() { return coats.stream().mapToInt(coat -> coat.vertexCount() * 16).reduce(0, Math::addExact); }
    int indexCount() { return coats.stream().mapToInt(coat -> coat.indices().length).reduce(0, Math::addExact); }

    VulkanRoads(GpuAssets assets, BoardScene scene, BoardPlanting roots, BitSet slots) {
        this.assets = assets;
        this.scene = scene;
        this.slots = slots;
        // A crater can retessellate a concrete block far beyond the missing road. Use the same
        // snapshot for the fitted paint as the terrain uses for the severed ramp.
        original = roots != null && scene.ground().roadbed != null ? scene.ground().roadbed : scene;
    }

    /** Edits to the course, grade, bridge approaches or rail bed still need a fresh fit. */
    private boolean survives(BoardScene before, Coords at) {
        if (!BoardRoad.rendered(scene.tile(at))) { return false; }
        for (int d = -1; d < 6; d++) {
            var point = d < 0 ? at : at.translated(d);
            var was = before.tile(point);
            if (was == null) { continue; }
            var tile = scene.tile(point);
            if (was.liquid().present() || tile.liquid().present() || was.railExits() != 0 || tile.railExits() != 0) {
                return false;
            }
            // Deck paint always travels with the bridge. Its neighbour can keep the approach when the same
            // landing still clips it, even if a distant crater caused the surrounding concrete to be refitted.
            var bridge = BoardBridge.feature(was);
            var landing = BoardBridge.feature(tile);
            if (bridge != null || landing != null) {
                if (d < 0 || bridge == null || !bridge.equals(landing)
                      || !BoardBridge.deck(before, was).equals(BoardBridge.deck(scene, tile))
                      || !BoardSurface.geometryKey(before, was).equals(BoardSurface.geometryKey(scene, tile))) {
                    return false;
                }
            }
            if (!BoardRoad.rendered(tile)) { continue; }
            if (was.road() != tile.road() || was.roadExits() != tile.roadExits() || was.floor() != tile.floor()
                  || was.surface() != tile.surface() || !was.appearance().equals(tile.appearance())
                  || !BoardRoadGrade.sameRamps(before, was, scene, tile)) { return false; }
        }
        return !tunnelChanged(before, at);
    }

    private boolean tunnelChanged(BoardScene before, Coords at) {
        var was = before.tile(at);
        var tile = scene.tile(at);
        if ((was.roadExits() | tile.roadExits() | was.deckRoadExits() | tile.deckRoadExits()) == 0) { return false; }
        return !BoardTunnel.entrances(before, was).equals(BoardTunnel.entrances(scene, tile));
    }

    void retain(BoardScene before, Map<Coords, Section> streets, Map<BoardScene.Pixels, Encoded> masks,
          Set<Coords> changed) {
        previousMasks = masks;
        streets.forEach((at, road) -> {
            // A bore can reach a third hex, beyond an ordinary road edit. Refit its mask and support together.
            if (!changed.isEmpty() && tunnelChanged(before, at)) { changed.add(at); }
            else if (!changed.contains(at)) { previous.put(at, road); }
            else if (original != scene && survives(original, at)
                  && (before.ground() == original.ground() || survives(before, at))) {
                var kept = road.withoutLostRoads(scene);
                if (kept != null) { previous.put(at, kept); }
            }
        });
    }

    int retained() { return previous.size(); }

    /** A deeper outside wall can move its walkable rim even if the street itself did not change. */
    BoardScene roadbed(BoardSurface surface) {
        var at = surface.tile.coords();
        var street = previous.get(at);
        if (street != null && street.rim() == null) { return null; }
        if (original != scene && survives(original, at)) { return street == null ? original : null; }
        if (street == null) { return scene; }
        if (street.rim().equals(surface.coatingFaces())) { return null; }
        previous.remove(at);
        return scene;
    }

    record Run(Coords owner, BoardSurface surface, List<TerrainRoutes.RoadPatch> patches, Section kept) { }

    /** Let the workers encode coverage while the caller packs the ground and buildings of this chunk. */
    List<Run> queueMasks(PreparedTerrain prepared, List<Coords> owners, ForkJoinPool workers) {
        if (previous.isEmpty() && (slots == null || slots.isEmpty())
              && (prepared == null || prepared.roads().isEmpty())) { return List.of(); }
        var sorted = new ArrayList<Run>();
        for (Coords owner : owners) {
            var cached = previous.get(owner);
            var source = prepared == null ? null : prepared.roads().get(owner);
            if (slots != null) {
                int slot = VulkanScene.id(scene, owner) - 1;
                if (cached != null || source != null) { slots.set(slot); }
                if (slots.get(slot)) { order.add(owner); }
            }
            if (cached != null) {
                for (var mask : cached.masks()) {
                    cells.computeIfAbsent(mask.pixels(), pixels -> new Cell(mask));
                }
                sorted.add(new Run(owner, null, List.of(), cached));
                continue;
            }
            if (source == null) { continue; }
            var patches = new ArrayList<>(source);
            patches.sort(Comparator.comparingDouble(p -> p.patch().lift()));
            sorted.add(new Run(owner, prepared.surfaces().get(owner), patches, null));
            for (var p : patches) {
                // A refitted coat can reach a shared mask before its retained neighbour. Keep discovery order.
                cells.computeIfAbsent(p.mask().pixels(), pixels -> {
                    var found = previousMasks.get(pixels);
                    return found == null ? new Cell(pixels, workers, slots != null) : new Cell(found);
                });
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
        var normals = new GpuRoads.Normals();
        for (var p : run.patches()) {
            String texture = p.patch().texture();
            String road = GpuRoads.material(p.source(), p.flat(), texture);
            String material = road == null ? "terrain/surfaces/" + texture : "roads/" + road;
            float coverage = road == null ? assets.sculptCoverage(texture) : assets.roadCoverage(material);
            float repeat = p.patch().textureRepeat(coverage);
            var cell = cells.get(p.mask().pixels());
            // Prepared triangles already carry the lift. A slab side can append four vertices per request.
            GpuRoads.write(() -> {
                if (mesh.size() + 4 > 65536) { save(owner, material, p, cell); }
                return mesh;
            }, p.triangles(), p.patch(), p.surface(), p.source().coords(), p.flat() ? null : normals, false, null,
                  (target, point, sample, normal, ground) -> {
                      GpuRoads.corner(corner, 6, point, sample, normal, repeat, p.mask(), owner);
                      return target.vertex(corner);
                  });
            save(owner, material, p, cell);
        }
        if (!retain) { return null; }
        // Keep mask discovery order, including a patch clipped away completely.
        var masks = run.patches().stream().map(p -> p.mask().pixels()).distinct()
              .map(key -> cells.get(key).encoded()).toList();
        // Classic paint stops at the column edge. Only sculpted streets can ride the upper rim of a wall.
        var rim = !run.surface().columns() && TerrainEdits.boundary(scene, owner) ? run.surface().coatingFaces() : null;
        return new Section(List.copyOf(coats.subList(first, coats.size())), masks, rim);
    }

    private void save(Coords owner, String material, TerrainRoutes.RoadPatch patch, Cell cell) {
        if (mesh.size() == 0) { return; }
        int stride = mesh.stride();
        var points = mesh.vertices.items;
        short[] indices = new short[mesh.indices.size];
        // Only equal corners of this coat share a vertex. Adjacent coats can have different masks.
        compact.clear();
        welded.clear();
        var encoded = cell.encoded();
        var coverage = encoded.coverage();
        int kept = 0;
        for (int i = 0; i < indices.length; i += 3) {
            int a = mesh.indices.items[i] * stride;
            int b = mesh.indices.items[i + 1] * stride;
            int c = mesh.indices.items[i + 2] * stride;
            if (!coverage.intersects(points[a + 8], points[a + 9], points[b + 8], points[b + 9],
                  points[c + 8], points[c + 9])) { continue; }
            indices[kept++] = (short) welded.add(points, a);
            indices[kept++] = (short) welded.add(points, b);
            indices[kept++] = (short) welded.add(points, c);
        }
        mesh.clear();
        if (kept != indices.length) { indices = Arrays.copyOf(indices, kept); }
        int metadata = GpuRoads.finish(patch.patch()) + 8;
        if ("roads/dirt".equals(material)) { metadata |= 16; }
        coats.add(new Coat(owner, patch.source().coords(), material, metadata, encoded.pixels(),
              compact.toArray(), indices));
    }

    record Encoded(BoardScene.Pixels pixels, GpuRoadMaskAtlas.Cell mask, GpuRoadMaskAtlas.Coverage coverage,
          byte[] digest) { }

    /** Compress each unique mask once while later terrain sections are preparing. */
    private static final class Cell {
        final int width, height;
        private final CompletableFuture<Encoded> task;
        Placement placement;

        Cell(BoardScene.Pixels pixels, ForkJoinPool workers, boolean retain) {
            width = pixels.width();
            height = pixels.height();
            task = GpuAssets.pooled(() -> {
                var mask = GpuRoadMaskAtlas.encode(pixels);
                byte[] digest = null;
                if (retain) {
                    var hash = GpuTextureCompression.sha256();
                    hash.update(mask.blocks().duplicate());
                    digest = hash.digest();
                }
                return new Encoded(pixels, mask, new GpuRoadMaskAtlas.Coverage(mask, width, height), digest);
            }, workers);
        }

        Cell(Encoded ready) {
            width = ready.pixels().width();
            height = ready.pixels().height();
            task = CompletableFuture.completedFuture(ready);
        }

        // The next terrain chunk can occupy every worker. Finish an unclaimed mask here when needed.
        Encoded encoded() { return GpuAssets.joined(task); }
    }

    /** A deferred upload retains only the encoded blocks and their placement. */
    private record Placement(GpuRoadMaskAtlas.Cell mask, int x, int y, int layer) {
        // One exact 24-bit tint (0xRRGGBB) or the negative stride to the three wear channels, in texels.
        float region() {
            return mask.tint() >= 0 ? mask.tint() : -((mask.width() / 2 << 12) | mask.height() / 2);
        }

        void write(ByteBuffer out, int pageWidth, int pageHeight) {
            int bytes = mask.width() / 4 * 8;
            int at = ((layer * pageHeight + y - 1) / 4 * (pageWidth / 4) + (x - 1) / 4) * 8;
            for (int row = 0; row < mask.height() / 4; row++) {
                out.put(at + row * (pageWidth / 4 * 8), mask.blocks(), row * bytes, bytes);
            }
        }
    }

    private static ByteBuffer assemble(List<Placement> placements, int width, int height, int layers) {
        var pixels = ByteBuffer.allocateDirect(Math.multiplyExact(width * height / 2, layers));
        for (var item : placements) { item.write(pixels, width, height); }
        return pixels;
    }

    private VulkanMaterials.Masks atlas(List<Cell> ordered, int width, int height, int layers) {
        var placements = ordered.stream().map(cell -> cell.placement).toList();
        byte[] digest = null;
        if (slots != null) {
            // A retained coat may move between or within pages. The geometry carries its tint separately.
            var hash = GpuTextureCompression.sha256();
            var region = ByteBuffer.allocate(5 * Integer.BYTES);
            for (var cell : ordered) {
                var place = cell.placement;
                hash.update(region.clear().putInt(place.layer()).putInt(place.x()).putInt(place.y())
                      .putInt(place.mask().width()).putInt(place.mask().height()).flip());
                hash.update(cell.encoded().digest());
            }
            digest = hash.digest();
        }
        if (!previous.isEmpty()) {
            // The loader may supersede a board that was never installed. Repack if the actual GPU image differs.
            return new VulkanMaterials.Masks(width, height, layers,
                  () -> assemble(placements, width, height, layers), digest);
        }
        var pixels = assemble(placements, width, height, layers);
        return new VulkanMaterials.Masks(width, height, layers, pixels::duplicate, digest);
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

    boolean split() { return slots != null; }

    /** Coats on one receiver share a draw. Keep empty positions in traversal order across road cuts. */
    void sections(VulkanGeometry geometry, VulkanGeometry prior, int vertices, int indices, int draws) {
        int next = 0;
        for (var owner : order) {
            int first = indices;
            while (next < coats.size() && coats.get(next).owner().equals(owner)) {
                var coat = coats.get(next++);
                vertices += coat.vertexCount();
                indices += coat.indices().length;
            }
            if (first != indices) { draws++; }
            geometry.piece(vertices, indices, draws, prior);
        }
    }

    /** Finish and consume the collected board. A board without coats needs no atlas. */
    VulkanMaterials.Masks pack(Sink sink, Map<Coords, List<BoardTunnel>> entrances) {
        if (coats.isEmpty()) { return null; }
        var ordered = new ArrayList<>(cells.values());
        ordered.sort(Comparator.comparingInt((Cell c) -> c.encoded().mask().height()).reversed());
        int x = 0, y = 0, bottom = 0, width = 0, height = 0, layer = 0;
        for (Cell cell : ordered) {
            var mask = cell.encoded().mask();
            int w = mask.width(), h = mask.height();
            if (w > PAGE || h > PAGE) { throw new IllegalArgumentException("Road mask exceeds atlas page"); }
            if (x + w > PAGE) { x = 0; y = bottom; }
            if (y + h > PAGE) { x = y = bottom = 0; layer++; }
            cell.placement = new Placement(mask, x + 1, y + 1, layer);
            x += w;
            bottom = Math.max(bottom, y + h);
            width = Math.max(width, x);
            height = Math.max(height, bottom);
        }
        var atlas = atlas(ordered, width, height, layer + 1);
        for (Coat coat : coats) {
            var cell = cells.get(coat.mask());
            var mouths = entrances.get(coat.owner());
            // A negative cutoff marks a coat. Five fractional bits below .5 keep array sampling on the same layer.
            float tag = -1 - cell.placement.layer() - coat.metadata() / 64f;
            float region = cell.placement.region();
            int count = coat.vertexCount();
            if (scratch.length < count * 16) { scratch = new float[count * 16]; }
            for (int i = 0; i < count; i++) {
                int at = i * 16, source = i * COAT_FLOATS;
                System.arraycopy(coat.data(), source, scratch, at, 8);
                float u = coat.data()[source + 8], v = coat.data()[source + 9];
                scratch[at + 8] = (cell.placement.x() + u * cell.width) / width;
                scratch[at + 9] = (cell.placement.y() + v * cell.height) / height;
                scratch[at + 10] = u;
                scratch[at + 11] = v;
                scratch[at + 13] = region;
                scratch[at + 14] = mouths == null ? tag : tag - portalOffset(mouths, scratch, at);
            }
            sink.patch(coat.owner(), coat.material(), scratch, count, coat.indices(), coat.indices().length);
        }
        cells.clear();
        coats.clear();
        return atlas;
    }
}
