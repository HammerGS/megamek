/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static de.javagl.jgltf.model.GltfConstants.GL_CLAMP_TO_EDGE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.megamek.render.FloatArray;
import org.megamek.render.IntArray;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix3;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/**
 * Welded model-space geometry. Each range owns the vertices first introduced by its material.
 */
record VulkanModel(float[] vertices, int[] indices, float[] bounds, BoundingBox box, List<Range> ranges) {
    record Range(int first, int end, Material material, float[] facets) { }

    /** Model-space geometry only. Glass follows the frame's placements in a separate pass. */
    record Parts(VulkanModel solid, VulkanModel glass, VulkanModel support) {
        // Fractures and loose debris change the visible edge, never a unit's standing surface.
        Parts(VulkanModel solid, VulkanModel glass) { this(solid, glass, solid); }

        static Parts of(RigidGlb.Data source, Matrix4 frame) {
            var panes = source.blends.isEmpty() ? null : new Builder();
            var solid = VulkanModel.from(source, frame, panes);
            return new Parts(solid, panes == null || panes.empty() ? null : panes.build());
        }

        /** Cut walls are already in kit space. Group the original streams without welding a temporary indexed kit. */
        static Parts of(GeneratedMesh.Assembly walls) {
            var data = walls.data();
            var frame = new Matrix4();
            var normals = new Matrix3();
            var groups = new LinkedHashMap<String, List<Part>>();
            for (var node : walls.pieces().values()) {
                node.parts.forEach((id, part) -> {
                    if (part.size > 0) {
                        groups.computeIfAbsent(id, ignored -> new ArrayList<>())
                              .add(new Part(part.items, null, part.size / RigidGlb.STRIDE, frame, normals, false));
                    }
                });
            }
            var panes = data.blends.isEmpty() ? null : new Builder();
            var solid = grouped(data, groups, panes);
            return new Parts(solid, panes == null || panes.empty() ? null : panes.build());
        }

        VulkanModel shape() { return solid == null ? glass : solid; }

        long bytes() {
            return (solid == null ? 0 : solid.bytes()) + (glass == null ? 0 : glass.bytes())
                  + (support == solid ? 0 : support.bytes());
        }
    }

    long bytes() {
        long size = 192L + 4L * (vertices.length + indices.length);
        for (var range : ranges) { size += 256L + (range.facets() == null ? 0 : 4L * range.facets().length); }
        return size;
    }

    /** Combine the glTF factor with the material tint before adding the untextured glow. */
    record Light(RigidGlb.Image map, float[] tint, float[] glow, RigidGlb.Emission mode) {
        static Light read(RigidGlb.Data source, ModelMaterial model, RigidGlb.Surface surface) {
            var mode = source.emissions.getOrDefault(model.id, RigidGlb.Emission.ALWAYS);
            if (mode == RigidGlb.Emission.OFF) { return null; }
            var map = Material.image(source, model, ModelTexture.USAGE_EMISSIVE);
            var factor = model.emissive;
            var tint = surface.tint();
            var glow = surface.glow();
            if (factor != null) {
                tint = tint.clone();
                tint[0] *= factor.r;
                tint[1] *= factor.g;
                tint[2] *= factor.b;
                if (map == null) {
                    glow = new float[] { glow[0] + tint[0], glow[1] + tint[1], glow[2] + tint[2] };
                }
            }
            if (map == null && glow[0] + glow[1] + glow[2] == 0) { return null; }
            return new Light(map, tint, glow, mode);
        }
    }

    record Material(String id, float[] baseColor, float roughness, float metallic, float alphaCutoff,
          RigidGlb.Image albedo, RigidGlb.Image normal, RigidGlb.Image finish, RigidGlb.Image occlusion,
          float boardUV, boolean blended, boolean paintMask, RigidGlb.Relief relief, RigidGlb.Image height,
          Light light, boolean buildingPaint, float scatter, boolean fade, GodotMaterial.Card card, float[] fittings) {
        Material(String id, float[] baseColor, float roughness, float metallic, float alphaCutoff,
              RigidGlb.Image albedo, RigidGlb.Image normal, RigidGlb.Image finish, RigidGlb.Image occlusion,
              float boardUV, boolean blended, boolean paintMask) {
            this(id, baseColor, roughness, metallic, alphaCutoff, albedo, normal, finish, occlusion, boardUV,
                  blended, paintMask, null, null, null, false, 0, false, null, null);
        }

        static Material read(RigidGlb.Data source, ModelMaterial model) {
            String id = model.id;
            var surface = id.equals(AuthoredBoardClip.CAP) ? new RigidGlb.Surface(.85f, 0, null)
                  : Objects.requireNonNull(source.surfaces.get(id), id);
            var c = model.diffuse;
            boolean blended = source.blends.containsKey(id);
            boolean paint = source.paintMasks.contains(id);
            // Opaque meshes can use height even when the same map also supplies projected terrain.
            // The terrain branch of mesh.frag handles its own projection.
            var relief = surface.relief();
            if (relief != null && (blended || paint || c.a < 1 || source.alphaTests.containsKey(id)
                  || BoardFeatures.canopyCard(id) || VulkanTextures.impostor(id) || id.startsWith("flag:")
                  || GpuBiomeVegetation.SEDGE.equals(id)
                  || (relief.depthU() == 0 && relief.depthV() == 0))) {
                relief = null;
            }
            var height = relief == null ? null : Objects.requireNonNull(source.images.get(relief.map()), relief.map());
            float scatter = surface.dielectricScatter() && !BoardFeatures.canopyCard(id) && !"crystal".equals(id)
                  ? surface.scatter() : 0;
            return new Material(id, new float[] { c.r, c.g, c.b, c.a }, surface.roughness(),
                  scatter > 0 ? 0 : surface.metallic(),
                  source.alphaTests.getOrDefault(id, 0f), image(source, model, ModelTexture.USAGE_DIFFUSE),
                  image(source, model, ModelTexture.USAGE_NORMAL), source.images.get(surface.map()),
                  image(source, model, ModelTexture.USAGE_AMBIENT), source.boardUVs.getOrDefault(id, 0f),
                  blended, paint, relief, height, Light.read(source, model, surface),
                  source.buildingPaint.contains(id) && !AuthoredBoardClip.CAP.equals(id), scatter, source.fades.contains(id),
                  surface.card(), surface.fittings());
        }

        boolean fungal() { return light != null && ("fungus".equals(id) || "mycelium".equals(id)); }

        // The same file can supply the pigment and the emission, with different tints.
        static final String EMISSION_MAP = "map:emission";

        Material emission() {
            return new Material(EMISSION_MAP, baseColor, 1, 0, 0, light.map(), null, null, null, 0, false, false);
        }

        boolean ruby() { return "crystal".equals(id); }

        boolean canopy() { return BoardFeatures.canopyCard(id); }

        // A palm frond can contain sixteen triangles before the exporter repeats it in reverse.
        int reverseWindow() {
            if (alphaCutoff <= 0) { return 0; }
            return canopy() && !blended ? 16 : 2;
        }

        private static RigidGlb.Image image(RigidGlb.Data source, ModelMaterial model, int usage) {
            String key = model.texture(usage);
            return key == null ? null : Objects.requireNonNull(source.images.get(key), key);
        }
    }

    static VulkanModel from(RigidGlb.Data data) { return from(data, new Matrix4()); }

    static VulkanModel from(RigidGlb.Data data, Matrix4 parent) {
        return from(data, parent, null);
    }

    /** As in Builder.add, separate blended materials without losing authored node transforms. */
    static VulkanModel from(RigidGlb.Data data, Matrix4 parent, Builder glass) {
        // Match generated geometry's material order without expanding every shared vertex into triangle lists.
        var groups = new LinkedHashMap<String, List<Part>>();
        GeneratedMesh.PartConsumer collect = (material, vertices, indices, frame, normals, mirror) -> {
            if (indices.length != 0 && !material.endsWith(GeneratedMesh.BUILDING_FLOOR)) {
                groups.computeIfAbsent(material, key -> new ArrayList<>())
                      .add(new Part(vertices, indices, indices.length, frame, normals, mirror));
            }
        };
        for (var node : data.nodes) { GeneratedMesh.visit(data, node, parent, collect); }
        return grouped(data, groups, glass);
    }

    private static VulkanModel grouped(RigidGlb.Data data, Map<String, List<Part>> groups, Builder glass) {
        // A modular node borrows a full kit. Resolve only the finishes touched by its visible triangles.
        var materials = materials(data, groups.keySet());
        var builder = new Builder();
        // A modular wall borrows the meshes of the entire kit. Reserve only its visited parts. Each
        // placement can use at most one vertex per index, even when several parts share a vertex buffer.
        int floats = 0, elements = 0, largest = 0;
        for (var parts : groups.values()) {
            for (var part : parts) {
                int vertices = part.vertices.length / RigidGlb.STRIDE;
                floats = Math.addExact(floats, Math.min(vertices, part.count) * RigidGlb.STRIDE);
                elements = Math.addExact(elements, part.count);
                if (part.indices != null) { largest = Math.max(largest, vertices); }
            }
        }
        builder.packed.ensureCapacity(floats);
        builder.indices.ensureCapacity(elements);
        int[] remap = new int[largest];
        groups.forEach((id, parts) -> {
            var surface = Objects.requireNonNull(materials.get(id), id);
            var target = glass != null && surface.blended() ? glass : builder;
            // Even coincident corners must retain the optical volume of their own prism.
            if (surface.ruby()) {
                for (var part : parts) { target.placed(surface, List.of(part), remap); }
            } else {
                target.placed(surface, parts, remap);
            }
        });
        // Normalize signed zero as in the baked path only after welding has preserved the seams.
        if (glass != null && !glass.empty()) {
            glass.translate(0, Vector3.Zero);
            if (builder.empty()) { return null; }
        }
        builder.translate(0, Vector3.Zero);
        return builder.build();
    }

    private record Part(float[] vertices, short[] indices, int count, Matrix4 frame, Matrix3 normals, boolean mirror) { }

    private static Map<String, Material> materials(RigidGlb.Data source, Set<String> used) {
        var materials = new HashMap<String, Material>();
        for (var model : source.materials) {
            if (used == null || used.contains(model.id)) { materials.put(model.id, Material.read(source, model)); }
        }
        return materials;
    }

    /** GeneratedMesh has already applied every transform. Preserve its indices and material order. */
    static VulkanModel baked(RigidGlb.Data data) {
        var builder = new Builder();
        builder.add(data, Vector3.Zero);
        return builder.build();
    }

    /** One weld per finish. Generated triangles need no intermediate model nodes or 16-bit index buffer. */
    static VulkanModel rubble(BuildingRubble layout, GeneratedMesh mesh) {
        var data = new RigidGlb.Data();
        layout.generate(mesh, data);
        return generated(mesh, data);
    }

    static VulkanModel generated(GeneratedMesh mesh, RigidGlb.Data data) {
        var builder = new Builder();
        int floats = 0;
        for (var part : mesh.parts.values()) { floats = Math.addExact(floats, part.size); }
        builder.packed.ensureCapacity(floats);
        builder.indices.ensureCapacity(floats / RigidGlb.STRIDE);
        var materials = materials(data, mesh.parts.keySet());
        var welded = new GeneratedMesh.Welder(builder.packed, RigidGlb.STRIDE);
        mesh.parts.forEach((id, part) -> {
            if (id.endsWith(GeneratedMesh.BUILDING_FLOOR) || part.size == 0) { return; }
            welded.clear();
            builder.triangles(materials.get(id), welded, part.items, null, part.size / RigidGlb.STRIDE, Vector3.Zero);
        });
        builder.translate(0, Vector3.Zero);
        return builder.build();
    }

    /** All input nodes here have their transforms baked. Weld the full record so hard edges and UV seams survive. */
    static final class Builder {
        private final FloatArray packed = new FloatArray();
        private final IntArray indices = new IntArray();
        private final List<Range> ranges = new ArrayList<>();

        void add(RigidGlb.Data source, Vector3 offset) {
            add(source, offset, null);
        }

        void add(RigidGlb.Data source, Vector3 offset, Builder glass) {
            var materials = materials(source, null);
            var parts = new HashMap<String, Material>();
            for (var node : source.nodes) {
                for (var part : node.parts) {
                    parts.put(part.meshPartId, Objects.requireNonNull(materials.get(part.materialId), part.materialId));
                }
            }
            int start = packed.size;
            // Material parameters will be baked per vertex, so coincident vertices across finishes stay separate.
            var byMaterial = new HashMap<String, GeneratedMesh.Welder>();
            for (var mesh : source.meshes) {
                for (var part : mesh.parts) {
                    var material = Objects.requireNonNull(parts.get(part.id), part.id);
                    // Floor caps are metadata for the interior builder, excluded from the exterior by GpuBuilding.
                    if (material.id().endsWith(GeneratedMesh.BUILDING_FLOOR) || part.indices.length == 0) { continue; }
                    if (part.indices.length % 3 != 0) {
                        throw new IllegalArgumentException("Expected indexed triangles in " + part.id);
                    }
                    var target = glass != null && material.blended() ? glass : this;
                    var welded = material.ruby() ? new GeneratedMesh.Welder(target.packed, RigidGlb.STRIDE)
                          : byMaterial.computeIfAbsent(material.id(),
                                key -> new GeneratedMesh.Welder(target.packed, RigidGlb.STRIDE));
                    target.triangles(material, welded, mesh.vertices, part.indices, part.indices.length, offset);
                }
            }
            translate(start, offset);
            if (glass != null) { glass.translate(0, offset); }
        }

        private void triangles(Material material, GeneratedMesh.Welder welded, float[] source, short[] order,
              int count, Vector3 offset) {
            int first = packed.size / RigidGlb.STRIDE;
            int startIndex = indices.size;
            int window = material.reverseWindow();
            for (int i = 0; i < count; i += 3) {
                for (int k = i; k < i + 3; k++) {
                    int vertex = order == null ? k : Short.toUnsignedInt(order[k]);
                    indices.add(welded.add(source, vertex * RigidGlb.STRIDE));
                }
                finishTriangle(startIndex, window);
            }
            finishRange(material, first, startIndex, offset);
        }

        boolean empty() { return indices.size == 0; }

        private void translate(int start, Vector3 offset) {
            for (int i = start; i < packed.size; i += RigidGlb.STRIDE) {
                packed.items[i] += offset.x;
                packed.items[i + 1] += offset.y;
                packed.items[i + 2] += offset.z;
            }
        }

        /** Transform each referenced input vertex once per placement. Weld across parts with the same finish. */
        private void placed(Material material, List<Part> parts, int[] remap) {
            var welded = new GeneratedMesh.Welder(packed, RigidGlb.STRIDE);
            var point = new Vector3();
            int first = packed.size / RigidGlb.STRIDE;
            int startIndex = indices.size;
            int count = 0;
            int window = material.reverseWindow();
            for (var part : parts) {
                if (part.indices != null) {
                    // A small piece can share a large kit buffer. Only its own source indices can be queried.
                    int size = part.vertices.length / RigidGlb.STRIDE;
                    if (part.count < size / 8) {
                        for (short index : part.indices) { remap[Short.toUnsignedInt(index)] = 0; }
                    } else {
                        Arrays.fill(remap, 0, size, 0);
                    }
                }
                for (int i = 0; i < part.count; i += 3) {
                    // Keep the original 16-bit part boundaries, including the scope of reversed-face detection.
                    if (count == GeneratedMesh.MAX_PART_VERTICES) {
                        finishRange(material, first, startIndex, Vector3.Zero);
                        first = packed.size / RigidGlb.STRIDE;
                        startIndex = indices.size;
                        count = 0;
                    }
                    for (int k = 0; k < 3; k++) {
                        if (part.indices == null) {
                            GeneratedMesh.appendVertex(packed, part.vertices, (i + k) * RigidGlb.STRIDE,
                                  part.frame, part.normals, point);
                            indices.add(welded.weldLast());
                            continue;
                        }
                        int src = Short.toUnsignedInt(part.indices[i + (part.mirror && k > 0 ? 3 - k : k)]);
                        if (remap[src] == 0) {
                            GeneratedMesh.appendVertex(packed, part.vertices, src * RigidGlb.STRIDE,
                                  part.frame, part.normals, point);
                            remap[src] = welded.weldLast() + 1;
                        }
                        indices.add(remap[src] - 1);
                    }
                    finishTriangle(startIndex, window);
                    count += 3;
                }
            }
            finishRange(material, first, startIndex, Vector3.Zero);
        }

        /** Cutouts are two-sided. Keep the provoking vertex and compare complete welded records within the part. */
        private void finishTriangle(int startIndex, int window) {
            if (window == 0) { return; }
            int face = indices.size - 3;
            int stop = Math.max(startIndex, face - 3 * window);
            int[] order = indices.items;
            for (int other = face - 3; other >= stop; other -= 3) {
                if (order[face] == order[other] && order[face + 1] == order[other + 2]
                      && order[face + 2] == order[other + 1]) {
                    indices.truncate(face);
                    return;
                }
            }
        }

        private void finishRange(Material material, int first, int firstIndex, Vector3 offset) {
            int end = packed.size / RigidGlb.STRIDE;
            if (first == end) { return; }
            float[] facets = null;
            if (material.ruby()) {
                int[] order = Arrays.copyOfRange(indices.items, firstIndex, indices.size);
                facets = BoardCrystalOptics.planes(packed.items, RigidGlb.STRIDE, 0, order, material.id());
                for (int i = 0; i < facets.length; i += 4) {
                    facets[i + 3] += facets[i] * offset.x + facets[i + 1] * offset.y + facets[i + 2] * offset.z;
                }
            }
            ranges.add(new Range(first, end, material, facets));
        }

        VulkanModel build() { return indexed(packed, indices, ranges); }
    }

    static VulkanModel indexed(FloatArray packed, IntArray indices, List<Range> ranges) {
        if (indices.size == 0) { throw new IllegalStateException("The kit produced no visible geometry"); }
        var box = new BoundingBox().inf();
        for (int at = 0; at < packed.size; at += RigidGlb.STRIDE) {
            box.ext(packed.items[at], packed.items[at + 1], packed.items[at + 2]);
        }
        Vector3 center = box.getCenter(new Vector3());
        float radius = center.dst(box.max);
        if (!(radius > 0 && Float.isFinite(radius))) { throw new IllegalStateException("Invalid kit bounds"); }
        return new VulkanModel(packed.shrink(), indices.shrink(),
              new float[] { center.x, center.y, center.z, radius }, box, List.copyOf(ranges));
    }

    /** Convert each welded vertex once, independent of the number of triangles sharing it. */
    float[] pack(VulkanTextures textures) {
        var result = new FloatArray(0);
        appendTo(textures, result, false, -1);
        return result.shrink();
    }

    boolean fades() { return ranges.stream().anyMatch(range -> range.material().fade()); }

    boolean transmits() {
        return ranges.getFirst().facets() != null && ranges.stream().allMatch(range -> range.facets() != null);
    }

    boolean impostor() {
        return ranges.size() == 1 && VulkanTextures.impostor(ranges.getFirst().material().id());
    }

    int packedSize() { return Math.multiplyExact(vertices.length / RigidGlb.STRIDE, 16); }

    /** Return whether any packed material references the paint and emission table. */
    boolean appendTo(VulkanTextures textures, FloatArray stream, boolean projected, int treeLevel) {
        boolean usesTable = false;
        int offset = stream.size;
        int count = packedSize();
        float[] result = stream.ensureCapacity(count);
        stream.size = Math.addExact(offset, count);
        for (var range : ranges) {
            var material = range.material();
            float repeat = material.boardUV();
            float layer = textures.coordinate(material);
            // The channel selector occupies the low half of the fraction. The high bit selects clamp-to-edge
            // for mesh UVs across the color, depth and shadow passes. Impostors use their own clamped atlas.
            var image = material.albedo();
            if (!projected && !VulkanTextures.impostor(material.id()) && image != null
                  && image.wrapS() == GL_CLAMP_TO_EDGE && image.wrapT() == GL_CLAMP_TO_EDGE) {
                layer += .5f;
            }
            // Dielectric branch cards use the metal selector for transmission.
            // Keep [-1,0) reserved for cloth, and distinguish the dry response of snow.
            float response = material.canopy() ? ("canopy-snow-cutout".equals(material.id()) ? -3 : -2)
                  : range.facets() != null ? textures.volume(range.facets())
                  : material.scatter() > 0 ? 1.5f : material.metallic();
            // The tunnel's baked falloff also extinguishes reflections. Reserve 2 for these two dielectrics.
            if ("tunnel-floor".equals(material.id()) || "tunnel-lining".equals(material.id())) { response = 2; }
            float roughness = response < 0 ? 1 : material.roughness();
            if (projected) { roughness = -1 - roughness; }
            if (material.fungal()) {
                // The thin lighting pass keeps the roughness and reads the pulsing light separately.
                response = textures.modelSurface(material);
            } else if (!projected && (material.light() != null || material.paintMask() || material.buildingPaint()
                  || material.fittings() != null)) {
                roughness = textures.modelSurface(material);
                usesTable = true;
            }
            float cutoff = material.alphaCutoff();
            if (material.card() != null) { cutoff = material.card().cutoff(treeLevel, cutoff); }
            if (material.fade()) { cutoff += 1; }
            for (int index = range.first(); index < range.end(); index++) {
                int at = offset + index * 16;
                int src = index * RigidGlb.STRIDE;
                System.arraycopy(vertices, src, result, at, 6);
                // Opaque kit surfaces carry the repeat in negative tint alpha. A zero way means north up.
                result[at + 6] = repeat > 0 ? 0 : vertices[src + 10];
                result[at + 7] = repeat > 0 ? 0 : vertices[src + 11];
                for (int c = 0; c < 4; c++) {
                    result[at + 8 + c] = material.baseColor()[c] * vertices[src + 6 + c];
                }
                if (repeat != 0) { result[at + 11] = -Math.abs(repeat); }
                result[at + 12] = roughness;
                result[at + 13] = response;
                result[at + 14] = cutoff;
                result[at + 15] = layer;
            }
            // Keep authored UVs available to geometry consumers (e.g. a pine stem's crease).
            // Colour, depth and shadow draws share this projection of the original card.
            if (material.card() != null && repeat == 0) {
                material.card().apply(result, offset + range.first() * 16 + 6, offset + range.end() * 16, 16);
            }
        }
        return usesTable;
    }
}
