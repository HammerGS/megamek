/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.utils.MeshBuilder;
import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanMaterials;

/** Liquid sheets from the same finished surfaces used by board picking. No graphics context is required. */
final class VulkanWater implements GpuWaterfall.SpraySink {
    static final int REFRACTION_PIXELS = 16;

    interface Sink {
        /** Borrow one hex's immutable arrays. Apply the current atlas to the destination only. Lava has no atlas here. */
        void water(Coords owner, float[] vertices, int[] indices, Layout atlas);
    }

    private record Patch(Coords owner, float[] vertices, int[] indices) { }
    private record Fan(Vector3 point, float nx, float ny, int palette, float seed) { }

    /** Local mesh indices and field pixels survive atlas moves without retaining the pool samplers or their scene. */
    static final class Section {
        private final GpuWaterShader.Field.Prepared field;
        private final List<Patch> patches;
        private final List<Fan> fans;
        private final long bytes;
        private final byte[] digest;

        private Section(GpuWaterShader.Field.Prepared field, List<Patch> patches, List<Fan> fans, byte[] digest) {
            this.field = field;
            this.digest = digest;
            this.patches = List.copyOf(patches);
            this.fans = List.copyOf(fans);
            long size = 176L + field.pixels().length + 72L * fans.size();
            for (var patch : patches) {
                size += 96L + (long) Float.BYTES * patch.vertices.length + (long) Integer.BYTES * patch.indices.length;
            }
            bytes = size;
        }

        long bytes() { return bytes; }
    }

    // The sheet uses all four interpolated colour channels. Its constant palette travels with the flat mode.
    private static final int STRIDE = 16;
    private static final float SPRAY_SPACING_METRES = 1.45f;
    private static final int CUT = -1, SURFACE = 0, FALL = 1;
    private final boolean molten;
    private final GpuLavaMotion motion;
    private int pool;
    private final List<GpuWaterShader.Field.Prepared> fields = new ArrayList<>();
    private final List<Patch> patches = new ArrayList<>();
    private final List<Patch> curtains = new ArrayList<>();
    final Map<Coords, Integer> sprayRates = new HashMap<>();
    private final Map<Vector3, Integer> indices = new HashMap<>();
    private final List<Vector3> contact = new ArrayList<>();
    private MeshBuilder falls;
    private final FloatArray launches = new FloatArray();
    private final List<Fan> fans = new ArrayList<>();
    private final BoundingBox sprayBounds = new BoundingBox().inf();
    private float[] vertices;
    private int next, palette;
    private float top;
    private List<GpuWaterShader.Impact> impacts;
    private GpuWaterShader.Field.Prepared field;

    /** The editor retains just the placement and digest. No previous atlas pixels or pool samplers. */
    record Layout(int width, int height, float spacing, int firstX, int firstY, byte[] digest) { }
    Layout layout;
    private final MessageDigest atlasHash;
    private byte[] lastDigest;

    VulkanWater(boolean molten, boolean editing) {
        this.molten = molten;
        motion = molten ? new GpuLavaMotion() : null;
        atlasHash = editing ? sha256() : null;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    // Source order breaks ties in overlapping margins. Include placement as well as the RGBA samples.
    private static byte[] fingerprint(GpuWaterShader.Field.Prepared image) {
        var hash = sha256();
        hash.update(ByteBuffer.allocate(20).putInt(image.width()).putInt(image.height()).putFloat(image.spacing())
              .putInt(image.firstX()).putInt(image.firstY()).flip());
        return hash.digest(image.pixels());
    }

    void collect(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners) {
        field = molten ? prepared.lava() : prepared.water();
        if (field == null) { return; }
        if (!molten) { GpuWaterShader.prepareDetail(); }
        // Keep the pixels only. Pools retain the chunk's surface builders.
        fields.add(new GpuWaterShader.Field.Prepared(field.width(), field.height(), field.spacing(),
              field.firstX(), field.firstY(), field.pixels(), null));
        if (atlasHash != null) {
            lastDigest = fingerprint(field);
            atlasHash.update(lastDigest);
        }
        for (var owner : owners) {
            var tile = scene.tile(owner);
            if (prepared.reused().contains(owner) || !tile.liquid().present() || tile.liquid().molten() != molten) { continue; }
            var surface = prepared.surfaces().get(owner);
            if (surface == null || (surface.water.isEmpty() && surface.waterFaces.isEmpty())) { continue; }
            impacts = molten ? List.of() : GpuWaterShader.impacts(scene, tile, field.pools());
            emit(tile, surface, prepared.topography().get(owner));
        }
        field = null;
    }

    /** Only still or flowing surface sheets are cacheable. Chunks with waterfalls or lava use collect directly. */
    Section capture(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners) {
        int first = patches.size(), fieldCount = fields.size(), falling = curtains.size(), firstFan = fans.size();
        collect(scene, prepared, owners);
        if (fields.size() == fieldCount) { return null; }
        if (molten || curtains.size() != falling) { throw new IllegalStateException("Cannot cache lava or waterfalls"); }
        // A field without visible triangles still contributes to the neighbouring chunks' atlas margins.
        return new Section(fields.getLast(), patches.subList(first, patches.size()),
              fans.subList(firstFan, fans.size()), lastDigest);
    }

    void append(Section section) {
        if (section == null) { return; }
        GpuWaterShader.prepareDetail();
        atlasHash.update(section.digest);
        fields.add(section.field);
        patches.addAll(section.patches);
        fans.addAll(section.fans);
    }

    // A stream seen edge-on can have a different hex's pool behind it. Resolve all pools
    // before blending the falling water, independent of chunk order and cached sections.
    private Stream<Patch> ordered() { return Stream.concat(patches.stream(), curtains.stream()); }

    int vertexFloats() { return ordered().mapToInt(p -> p.vertices.length).reduce(0, Math::addExact); }
    int indexCount() { return ordered().mapToInt(p -> p.indices.length).reduce(0, Math::addExact); }

    boolean hasSurface() { return !patches.isEmpty() || !curtains.isEmpty(); }

    /**
     * The water pass borrows the ground's hex sampler for wakes. Append the same packed cells after the light lists
     * and terminate the immutable data with a directory for board-biomes.glsl.
     */
    void habitat(BoardScene scene, VulkanTextures textures, VulkanMaterials.Cover cover) {
        if (!hasSurface()) { return; }
        if (!GpuBiomeSurface.active(scene)) {
            textures.storage(4).add(0, 0, 0, 0);
            return;
        }
        var cells = cover.hexes() == null ? IntBuffer.wrap(GpuBiomeSurface.table(scene).pixels())
              : cover.hexes().asIntBuffer();
        int count = scene.width() * scene.height();
        int words = (count + 3) & ~3;
        var data = textures.storage(words + 4);
        int start = data.size;
        data.setSize(start + words);
        for (int i = 0; i < count; i++) { data.items[start + i] = Float.intBitsToFloat(cells.get(i)); }
        data.add(Float.intBitsToFloat(scene.width()), Float.intBitsToFloat(scene.height()),
              Float.intBitsToFloat(start), 0);
    }

    VulkanMaterials.Water pack(Sink sink, boolean wetland, BoardScene scene) {
        if (!hasSurface()) {
            layout = null;
            return wetland ? water(null, null) : null;
        }
        var digest = atlasHash == null ? null : atlasHash.digest();
        Supplier<ByteBuffer> samples;
        if (layout != null && MessageDigest.isEqual(layout.digest, digest)) {
            // A newer loader revision might supersede one that never reached the GPU. Retain the inputs
            // only until install, so a miss against the actual resident image can still reconstruct it.
            var sources = List.copyOf(fields);
            samples = () -> ByteBuffer.wrap(join(sources).pixels());
        } else {
            var atlas = join(fields);
            samples = () -> ByteBuffer.wrap(atlas.pixels());
            layout = new Layout(atlas.width(), atlas.height(), atlas.spacing(), atlas.firstX(), atlas.firstY(), digest);
        }
        emit(sink, layout);
        var wind = GpuWaterExposure.prepare(scene);
        var pixels = ByteBuffer.allocate(wind.fetch().length + wind.offshore().length);
        pixels.put(wind.fetch()).put(wind.offshore()).flip();
        var exposure = new VulkanMaterials.Exposure(wind.width(), wind.height(), pixels, wind.mapping());
        return water(samples, exposure);
    }

    VulkanMagma magma(Sink sink, GpuAssets assets, boolean crust) {
        var atlas = patches.isEmpty() ? null : join(fields);
        if (atlas != null) { emit(sink, null); }
        return VulkanMagma.prepare(assets, atlas, crust, motion);
    }

    private static GpuWaterShader.Field.Prepared join(List<GpuWaterShader.Field.Prepared> sources) {
        return sources.size() == 1 ? sources.getFirst() : GpuWaterShader.Field.atlas(sources);
    }

    private void emit(Sink sink, Layout atlas) {
        ordered().forEach(patch -> sink.water(patch.owner(), patch.vertices(), patch.indices(), atlas));
    }

    /** Surface pools share the ripple mip chain even on boards without any open water. */
    private VulkanMaterials.Water water(Supplier<ByteBuffer> field, VulkanMaterials.Exposure exposure) {
        int size = GpuWaterShader.DETAIL_SIZE;
        var levels = GpuTextureCompression.boxLevels(GpuWaterShader.prepareDetail().join(), size, size, false);
        int bytes = 0;
        for (var level : levels) { bytes += level.length; }
        var detail = ByteBuffer.allocate(bytes);
        for (var level : levels) { detail.put(level); }
        if (layout == null) { return new VulkanMaterials.Water(0, 0, null, size, detail.flip(), exposure); }
        return new VulkanMaterials.Water(layout.width(), layout.height(), field, size, detail.flip(), exposure,
              layout.digest(), layout.firstX(), layout.firstY());
    }

    record Spray(float[] launches, BoundingBox bounds) { }

    /** One instance per launch. The vertex stage expands its four corners from the same seeds as the water sheet. */
    @Override
    public void launch(GpuWaterfall.Landing hit, Vector3 direction, Color data) {
        Vector3 origin = hit.point();
        launches.add(origin.x, origin.y, origin.z, palette);
        launches.add(direction.x, direction.y, direction.z);
        launches.add(data.r, data.g, data.b, data.a);
        launches.add(hit.across(), hit.delay());
        // The arc lasts 2*v*z/g. Speed scales with sqrt(g), so the range is constant across gravity
        // settings. Include jitter and sprite size, or a full mist lifetime in the strongest wind.
        float speed = data.b * GpuWaterfall.SPRAY_SPEED;
        float travel = 2 * speed * speed * direction.z / BoardAtmosphere.STANDARD_GRAVITY;
        float reach = Math.max(BoardRelief.metres(1), GpuWaterfall.verticalMetre()) * (data.a > .75f ? 24 : travel + 6);
        sprayBounds.ext(origin.x - reach, origin.y - reach, origin.z - reach)
              .ext(origin.x + reach, origin.y + reach, origin.z + reach);
    }

    Spray spray() {
        if (fans.isEmpty()) { return launches.isEmpty() ? null : new Spray(launches.toArray(), sprayBounds); }
        // Keep just the contact points in cached sections. Expand once into the same immutable
        // instance buffer as waterfall spray. A negative palette identifies a wall impact.
        int count = 4; // Two overlapping sheets and two fast drops per sample.
        var data = new FloatArray(launches.size + fans.size() * count * 13);
        data.addAll(launches);
        float reach = 6 * Math.max(BoardRelief.metres(1), GpuWaterfall.verticalMetre());
        for (var fan : fans) {
            Vector3 p = fan.point;
            sprayBounds.ext(p.x - reach, p.y - reach, p.z - reach).ext(p.x + reach, p.y + reach, p.z + reach);
            for (int i = 0; i < count; i++) {
                data.add(p.x, p.y, p.z, -1 - fan.palette);
                data.add(fan.nx, fan.ny, fan.seed);
                data.add(BoardRelief.hash(i, 11), BoardRelief.hash(i, 23), BoardRelief.hash(i, 47), i < 2 ? 0 : .5f);
                // The leading sheet spans the contact, the other particles can break free.
                data.add(i == 0 ? SPRAY_SPACING_METRES : 0, 0);
            }
        }
        return new Spray(data.items, sprayBounds);
    }

    private void wallSpray(BoardSurface surface, int edge) {
        if (surface.mouth(edge) || !surface.relief.cliffBank(edge)) { return; }
        var bank = surface.waterBoundary(edge);
        var at = surface.tile.coords();
        var outward = BoardFlow.direction(at.translated(BoardGeometry.edgeDirection(edge)), at);
        // Follow the fitted contact at metre spacing independent of tessellation. Carry the
        // remaining distance across segment boundaries so tight bends don't gather extra spray.
        float spacing = BoardRelief.metres(SPRAY_SPACING_METRES);
        float along = spacing * .5f;
        for (int i = 1; i < bank.size(); i++) {
            var a = bank.get(i - 1);
            var b = bank.get(i);
            float dx = b.x - a.x, dy = b.y - a.y;
            float length = Vector2.len(dx, dy);
            if (along >= length) {
                along -= length;
                continue;
            }
            if (!surface.bankAlong(edge, a, b)) {
                along = spacing * .5f;
                continue;
            }
            var normal = new Vector2(dy, -dx).scl(1 / length);
            if (normal.dot(outward) < 0) { normal.scl(-1); }
            normal.lerp(outward, .24f).nor();
            for (; along < length; along += spacing) {
                var point = a.cpy().lerp(b, along / length);
                float seed = BoardRelief.hash(Float.floatToIntBits(point.x), Float.floatToIntBits(point.y));
                fans.add(new Fan(point, normal.x, normal.y, palette, seed));
            }
            along -= length;
        }
    }

    private void emit(BoardScene.Tile tile, BoardSurface surface, BoardTacticalGeometry.Surface picking) {
        // Preserve real openings in ice and the canonical banks and channel heights. Only the wave lattice is visual.
        // Close molten crust buckles over shorter distances than water waves.
        var faces = GpuWaterWaves.faces(picking.water(), surface.lod(), molten);
        var normals = BoardSurface.vertexNormals(faces);
        var cuts = surface.cutFaces;
        palette = molten ? 0 : GpuWaterShader.palette(tile.liquid());
        top = BoardGeometry.waterZ(tile);
        if (molten) {
            pool = motion.register(tile.coords());
            motion.seedGas(surface, field.pools());
        }
        contact.clear();
        for (int edge = 0; edge < 6; edge++) {
            if (!molten && !tile.frozen()) { wallSpray(surface, edge); }
            if (!surface.quenches(edge)) { continue; }
            var bank = surface.waterBoundary(edge);
            int margin = BoardSurface.QUENCH_MARGIN;
            contact.addAll(bank.subList(margin, bank.size() - margin));
        }
        if (molten) { motion.steam.addAll(contact); }
        if (!faces.isEmpty() || !cuts.isEmpty()) {
            int[] order = new int[3 * (faces.size() + cuts.size())];
            vertices = new float[STRIDE * (normals.size() + 3 * cuts.size())];
            next = 0;
            indices.clear();
            int at = 0;
            for (var face : faces) {
                order[at++] = index(face.a(), normals, surface);
                order[at++] = index(face.b(), normals, surface);
                order[at++] = index(face.c(), normals, surface);
            }
            for (var face : cuts) {
                var normal = molten ? face.b().cpy().sub(face.a()).crs(face.c().cpy().sub(face.a())).nor() : Vector3.Z;
                order[at++] = vertex(face.a(), normal, CUT);
                order[at++] = vertex(face.b(), normal, CUT);
                order[at++] = vertex(face.c(), normal, CUT);
            }
            patches.add(new Patch(tile.coords(), vertices, order));
        }
        if (!tile.frozen() && !picking.waterfalls().isEmpty()) {
            if (falls == null) {
                falls = new MeshBuilder();
                falls.begin(new VertexAttributes(VertexAttribute.Position(), VertexAttribute.Normal(),
                      VertexAttribute.TexCoords(0), VertexAttribute.ColorUnpacked(),
                      new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_material")), GL20.GL_TRIANGLES);
            }
            for (var side : picking.waterfalls()) {
                var sheet = field.pools().sheet(surface, side);
                sheet.draw(falls, surface, side, field.pools());
                if (!molten) {
                    GpuWaterfall.spray(surface, side, sheet, this);
                    int energy = Math.round(15 * (float) Math.sqrt(Math.clamp(sheet.rate(), 0, 1)));
                    int shift = 4 * BoardGeometry.edgeDirection(side.edge());
                    sprayRates.merge(tile.coords(), energy << shift, (a, b) -> a | b);
                }
            }
            short[] local = new short[falls.getNumIndices()];
            falls.getIndices(local, 0);
            int[] order = new int[local.length];
            for (int i = 0; i < local.length; i++) { order[i] = Short.toUnsignedInt(local[i]); }
            float[] sheet = new float[STRIDE * falls.getNumVertices()];
            falls.getVertices(sheet, 0);
            for (int i = 0; i < sheet.length; i += STRIDE) {
                sheet[i + 12] = FALL + palette;
                // The shared shadow pass treats material.z as an alpha cutoff.
                if (molten) {
                    // At the top, follow the same displacement as the inlet. Sink the trailing
                    // fillet into the pool far enough to hide its edge in a moving trough.
                    sheet[i + 13] = sheet[i + 2] < top - .5f * BoardGeometry.level() ? -1 : 1;
                    sheet[i + 14] = 0;
                    sheet[i + 15] = pool;
                }
            }
            (molten ? patches : curtains).add(new Patch(tile.coords(), sheet, order));
            falls.clear();
        }
    }

    private int index(Vector3 p, Map<Vector3, Vector3> normals, BoardSurface surface) {
        Integer existing = indices.get(p);
        if (existing != null) { return existing; }
        int index = vertex(p, normals.get(p), SURFACE);
        if (molten) { vertices[STRIDE * index + 8] = surface.lavaWallDistance(p); }
        if (!contact.isEmpty()) {
            float radius = BoardRelief.metres(molten ? 3.5f : 4.8f);
            float distance = radius * radius;
            for (var front : contact) { distance = Math.min(distance, p.dst2(front)); }
            // Palette indices are integral and uniform on this patch. Use their fractional part for the
            // interpolated contact, leaving both the fall and its landing coordinates intact.
            float quench = 1 - BoardRelief.smooth((float) Math.sqrt(distance) / radius);
            if (molten) { vertices[STRIDE * index + 9] = quench; }
            else { vertices[STRIDE * index + 11] += .25f * quench; }
        }
        indices.put(p, index);
        return index;
    }

    private int vertex(Vector3 p, Vector3 normal, int mode) {
        int i = STRIDE * next;
        if (normal.isZero()) { normal = Vector3.Z; }
        vertices[i] = p.x;
        vertices[i + 1] = p.y;
        vertices[i + 2] = p.z;
        vertices[i + 3] = normal.x;
        vertices[i + 4] = normal.y;
        vertices[i + 5] = normal.z;
        if (molten) {
            vertices[i + 8] = 1; // Board cuts have no pool wall.
            vertices[i + 12] = mode;
            vertices[i + 15] = pool;
            if (mode == CUT && p.z < top - .001f) { vertices[i + 13] = -1; }
            return next++;
        }
        if (mode == CUT) {
            vertices[i + 9] = Math.clamp((top - p.z) / BoardGeometry.level(), 0, GpuWaterShader.DEPTH_RANGE);
        } else {
            // Project the shared landing segments onto the existing wave lattice. A distance in radii lets
            // the moving foam cross a hex boundary without a per-fragment search through all the falls.
            float gap = GpuWaterShader.BOIL_REACH;
            for (var hit : impacts) {
                var a = hit.from();
                var b = hit.to();
                float d = Intersector.distanceSegmentPoint(a.x, a.y, b.x, b.y, p.x, p.y) / hit.radius();
                if (d >= gap) { continue; }
                gap = d;
                float x = b.x - a.x, y = b.y - a.y;
                float t = Math.clamp(((p.x - a.x) * x + (p.y - a.y) * y) / Math.max(.001f, x * x + y * y), 0, 1);
                vertices[i + 6] = BoardRelief.lerp(hit.start().across(), hit.end().across(), t);
                vertices[i + 7] = BoardRelief.lerp(hit.start().delay(), hit.end().delay(), t);
                vertices[i + 9] = hit.rate();
            }
            vertices[i + 8] = gap;
            vertices[i + 10] = field.pools().agitation(p);
        }
        vertices[i + 11] = palette;
        vertices[i + 12] = mode;
        return next++;
    }
}
