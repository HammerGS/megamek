/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.utils.MeshBuilder;
import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanMaterials;

/** Liquid sheets from the same finished surfaces used by board picking. No graphics context is required. */
final class VulkanWater implements GpuWaterfall.SpraySink {
    static final int REFRACTION_PIXELS = 16;

    interface Sink {
        /** One hex's water, with local triangle indices. The sink owns both arrays. */
        void water(Coords owner, float[] vertices, int[] indices);
    }

    private record Patch(Coords owner, float[] vertices, int[] indices) { }

    // xyz, normal, sheet UV, drop, fray or cut depth, agitation or sheet height, palette, mode and field map.
    private static final int STRIDE = 16;
    private static final int SURFACE = 0, FALL = 1, CUT = 2;
    private final boolean molten;
    private final List<GpuWaterShader.Field.Prepared> fields = new ArrayList<>();
    private final List<Patch> patches = new ArrayList<>();
    private final Map<Vector3, Integer> indices = new HashMap<>();
    private MeshBuilder falls;
    private final FloatArray launches = new FloatArray();
    private final BoundingBox sprayBounds = new BoundingBox().inf();
    private float[] vertices;
    private int next, palette;
    private float top;
    private List<GpuWaterShader.Impact> impacts;
    private GpuWaterShader.Field.Prepared field;

    VulkanWater(boolean molten) { this.molten = molten; }

    void collect(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners) {
        field = molten ? prepared.lava() : prepared.water();
        if (field == null) { return; }
        if (!molten) { GpuWaterShader.prepareDetail(); }
        // Keep the pixels only. Pools retain the chunk's surface builders.
        fields.add(new GpuWaterShader.Field.Prepared(field.width(), field.height(), field.spacing(),
              field.firstX(), field.firstY(), field.pixels(), null));
        boolean hasFalls = !molten && prepared.surfaces().values().stream().anyMatch(s -> !s.waterfalls.isEmpty());
        for (var owner : owners) {
            var tile = scene.tile(owner);
            if (prepared.reused().contains(owner) || !tile.liquid().present() || tile.liquid().molten() != molten) { continue; }
            var surface = prepared.surfaces().get(owner);
            if (surface == null || (surface.water.isEmpty() && surface.waterFaces.isEmpty())) { continue; }
            impacts = hasFalls ? GpuWaterShader.impacts(scene, tile, prepared.surfaces()::get) : List.of();
            emit(tile, surface, prepared.topography().get(owner));
        }
        field = null;
    }

    int vertexFloats() { return patches.stream().mapToInt(p -> p.vertices.length).reduce(0, Math::addExact); }
    int indexCount() { return patches.stream().mapToInt(p -> p.indices.length).reduce(0, Math::addExact); }

    VulkanMaterials.Water pack(Sink sink, boolean wetland, BoardScene scene) {
        if (patches.isEmpty()) { return wetland ? water(0, 0, null, null) : null; }
        var atlas = pack(sink);
        var wind = GpuWaterExposure.prepare(scene);
        var pixels = ByteBuffer.allocate(wind.fetch().length + wind.offshore().length);
        pixels.put(wind.fetch()).put(wind.offshore()).flip();
        var exposure = new VulkanMaterials.Exposure(wind.width(), wind.height(), pixels, wind.mapping());
        return water(atlas.width(), atlas.height(), ByteBuffer.wrap(atlas.pixels()), exposure);
    }

    VulkanMagma magma(Sink sink, GpuAssets assets, boolean crust) {
        return VulkanMagma.prepare(assets, patches.isEmpty() ? null : pack(sink), crust);
    }

    private GpuWaterShader.Field.Prepared pack(Sink sink) {
        var atlas = fields.size() == 1 ? fields.getFirst() : GpuWaterShader.Field.atlas(fields);
        for (var patch : patches) {
            var data = patch.vertices();
            if (!molten) {
                for (int i = 0; i < data.length; i += STRIDE) {
                    data[i + 13] = 1 / atlas.spacing();
                    data[i + 14] = atlas.firstX();
                    data[i + 15] = atlas.firstY();
                }
            }
            sink.water(patch.owner(), data, patch.indices());
        }
        return atlas;
    }

    /** Surface pools share the ripple mip chain even on boards without any open water. */
    private static VulkanMaterials.Water water(int width, int height, ByteBuffer field,
          VulkanMaterials.Exposure exposure) {
        int size = GpuWaterShader.DETAIL_SIZE;
        var levels = GpuTextureCompression.boxLevels(GpuWaterShader.prepareDetail().join(), size, size, false);
        int bytes = 0;
        for (var level : levels) { bytes += level.length; }
        var detail = ByteBuffer.allocate(bytes);
        for (var level : levels) { detail.put(level); }
        return new VulkanMaterials.Water(width, height, field, size, detail.flip(), exposure);
    }

    record Spray(float[] launches, BoundingBox bounds) { }

    /** One instance per launch. The vertex stage expands its four corners from the same seeds as the water sheet. */
    @Override
    public void launch(Vector3 origin, Vector3 direction, Color data) {
        launches.add(origin.x, origin.y, origin.z, palette);
        launches.add(direction.x, direction.y, direction.z);
        launches.add(data.r, data.g, data.b, data.a);
        // The arc lasts 2*v*z/g. Speed scales with sqrt(g), so the range is constant across gravity
        // settings. Include jitter and sprite size, or a full mist lifetime in the strongest wind.
        float speed = data.b * GpuWaterfall.SPRAY_SPEED;
        float travel = 2 * speed * speed * direction.z / BoardAtmosphere.STANDARD_GRAVITY;
        float reach = BoardRelief.metres(data.a > .75f ? 24 : travel + 6);
        sprayBounds.ext(origin.x - reach, origin.y - reach, origin.z - reach)
              .ext(origin.x + reach, origin.y + reach, origin.z + reach);
    }

    Spray spray() {
        return launches.isEmpty() ? null : new Spray(launches.toArray(), sprayBounds);
    }

    private void emit(BoardScene.Tile tile, BoardSurface surface, BoardTacticalGeometry.Surface picking) {
        // Preserve real openings in ice and the canonical banks and channel heights. Only the wave lattice is visual.
        var faces = molten ? picking.water() : GpuWaterWaves.faces(picking.water(), surface.lod());
        var normals = BoardSurface.vertexNormals(faces);
        var cuts = surface.cutFaces;
        palette = molten ? 0 : GpuWaterShader.palette(tile.liquid());
        boolean falling = !tile.frozen() && !picking.waterfalls().isEmpty();
        if (falling) {
            if (falls == null) {
                falls = new MeshBuilder();
                falls.begin(new VertexAttributes(VertexAttribute.Position(), VertexAttribute.Normal(),
                      VertexAttribute.TexCoords(0), VertexAttribute.ColorUnpacked(),
                      new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_material")), GL20.GL_TRIANGLES);
            }
            // Use the authored sheet's full vertex layout, leaving its alpha channel for the pool palette.
            for (var side : picking.waterfalls()) {
                GpuWaterfall.sheet(falls, surface, side, null);
                if (!molten) { GpuWaterfall.spray(surface, side, this); }
            }
        }
        int[] order = new int[3 * (faces.size() + cuts.size()) + (falling ? falls.getNumIndices() : 0)];
        if (order.length == 0) { return; }
        vertices = new float[STRIDE * (normals.size() + 3 * cuts.size() + (falling ? falls.getNumVertices() : 0))];
        next = 0;
        top = BoardGeometry.waterZ(tile);
        indices.clear();
        int at = 0;
        for (var face : faces) {
            order[at++] = index(face.a(), normals);
            order[at++] = index(face.b(), normals);
            order[at++] = index(face.c(), normals);
        }
        for (var face : cuts) {
            var normal = molten ? face.b().cpy().sub(face.a()).crs(face.c().cpy().sub(face.a())).nor() : Vector3.Z;
            order[at++] = vertex(face.a(), normal, CUT);
            order[at++] = vertex(face.b(), normal, CUT);
            order[at++] = vertex(face.c(), normal, CUT);
        }
        if (falling) {
            short[] local = new short[falls.getNumIndices()];
            falls.getIndices(local, 0);
            for (short index : local) { order[at++] = next + Short.toUnsignedInt(index); }
            falls.getVertices(vertices, next * STRIDE);
            for (int i = next * STRIDE; i < vertices.length; i += STRIDE) {
                vertices[i + 11] = palette;
                vertices[i + 12] = FALL;
                // The shared shadow pass treats material.z as an alpha cutoff.
                if (molten) { vertices[i + 14] = 0; }
            }
            falls.clear();
        }
        patches.add(new Patch(tile.coords(), vertices, order));
    }

    private int index(Vector3 p, Map<Vector3, Vector3> normals) {
        Integer existing = indices.get(p);
        if (existing != null) { return existing; }
        int index = vertex(p, normals.get(p), SURFACE);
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
        if (molten) { return next++; }
        if (mode == CUT) {
            vertices[i + 9] = Math.clamp((top - p.z) / BoardGeometry.level(), 0, GpuWaterShader.DEPTH_RANGE);
        } else {
            // Project the shared landing segments onto the existing wave lattice. A distance in radii lets
            // the moving foam cross a hex boundary without a per-fragment search through all the falls.
            float gap = GpuWaterShader.BOIL_REACH;
            for (var hit : impacts) {
                var a = hit.from();
                var b = hit.to();
                gap = Math.min(gap, Intersector.distanceSegmentPoint(a.x, a.y, b.x, b.y, p.x, p.y) / hit.radius());
            }
            vertices[i + 8] = gap;
            vertices[i + 10] = field.pools().agitation(p);
        }
        vertices[i + 11] = palette;
        vertices[i + 12] = mode;
        return next++;
    }
}
