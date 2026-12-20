/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static de.javagl.jgltf.model.GltfConstants.GL_TRIANGLES;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMesh;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMeshPart;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNode;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNodePart;
import com.badlogic.gdx.math.Matrix3;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntIntMap;

/**
 * Generated geometry: triangles by board material, in RigidGlb's vertex layout (position, normal, colour, UV),
 * unindexed. Written as one model node ({@link #data}, the multi-hex buildings' shares) or as a connected kit's named
 * pieces ({@link #kit}, the generated building kits).
 */
final class GeneratedMesh {
    /** Whether each board material's .tres is transparent ({@link GodotMaterial#blended}), read once per asset load. */
    private static final Map<String, Boolean> BLENDED = new ConcurrentHashMap<>();
    /**
     * A part keyed {@code <board material>#board} draws that board material textured on the board's axes ({@link #kit}),
     * under a material of its own, so a modelled piece of the same board material keeps its own texture coordinates.
     */
    static final String BOARD_UV = "#board";
    static final String BUILDING_BODY = "structures/common/cast-concrete#body";
    /**
     * A roof part keyed {@code <board material>#deck} (before any {@link #BOARD_UV}) is the roof's own surface, drawn as
     * that board material: what units stand on. Its parapets, fittings and lights
     * are other parts.
     */
    static final String ROOF_DECK = "#deck";
    static final String BUILDING_FLOOR = "#floor";
    /** A mesh's vertex count limit: kit parts index their vertices with shorts. */
    private static final int MESH_VERTICES = 65_536;
    static final int MAX_PART_VERTICES = MESH_VERTICES / 3 * 3;
    final Map<String, FloatArray> parts = new LinkedHashMap<>();
    /** The level of detail it is generated for, 0 the near one: a generator lays at a far level only what shows there. */
    final int lod;

    GeneratedMesh() { this(0); }

    GeneratedMesh(int lod) { this.lod = lod; }

    /** A half plane: the side where {@code at(x, y) >= 0} is kept. */
    interface Keep {
        double at(double x, double y);
    }

    /** An asset reload rereads the board materials' .tres. */
    static void reload() { BLENDED.clear(); }

    /** The missing-model marker in both views, an eight-unit red box standing on the object's anchor. */
    static RigidGlb.Data missing() {
        var material = new RigidGlb.Data();
        RigidGlb.plainMaterial(material, GpuAssets.MISSING, new com.badlogic.gdx.graphics.Color(1, .25f, .1f, 1), .85f);
        var box = new GeneratedMesh();
        box.slab(GpuAssets.MISSING, List.of(new double[] {-4, -4}, new double[] {4, -4},
              new double[] {4, 4}, new double[] {-4, 4}), 0, 8, true);
        return box.data(GpuAssets.MISSING, material);
    }

    FloatArray triangles(String material, int count) {
        int size = count * 3 * RigidGlb.STRIDE;
        var part = parts.computeIfAbsent(material, ignored -> new FloatArray(size));
        part.ensureCapacity(size);
        return part;
    }

    void triangle(String material, float[] a, float[] b, float[] c) {
        var part = triangles(material, 1);
        part.addAll(a);
        part.addAll(b);
        part.addAll(c);
    }

    void quad(String material, float[] a, float[] b, float[] c, float[] d) {
        triangle(material, a, b, c);
        triangle(material, a, c, d);
    }

    /** A solid convex slab, including its underside and edge faces. The existing cap may supply its textured top. */
    void slab(String material, List<double[]> outline, double bottom, double top, boolean cap) {
        List<float[]> upper = new ArrayList<>(), lower = new ArrayList<>();
        for (double[] p : outline) {
            upper.add(slabVertex(p, top, 0, 0, 1));
            lower.addFirst(slabVertex(p, bottom, 0, 0, -1));
        }
        if (cap) { polygon(material, upper); }
        polygon(material, lower);
        for (int i = 0; i < outline.size(); i++) {
            double[] p = outline.get(i), q = outline.get((i + 1) % outline.size()), n = KitOutline.normal(p, q);
            quad(material, slabVertex(p, bottom, n[0], n[1], 0), slabVertex(q, bottom, n[0], n[1], 0),
                  slabVertex(q, top, n[0], n[1], 0), slabVertex(p, top, n[0], n[1], 0));
        }
    }

    private static float[] slabVertex(double[] p, double z, double nx, double ny, double nz) {
        double u = nz == 0 ? p[0] * ny - p[1] * nx : p[0], v = nz == 0 ? z : p[1];
        return new float[] { (float) p[0], (float) p[1], (float) z, (float) nx, (float) ny, (float) nz,
              1, 1, 1, 1, (float) (u / 18), (float) (-v / 18) };
    }

    /** A convex polygon, fanned from its first vertex. */
    void polygon(String material, List<float[]> points) {
        for (int i = 1; i < points.size() - 1; i++) { triangle(material, points.get(0), points.get(i), points.get(i + 1)); }
    }

    void add(GeneratedMesh other) {
        other.parts.forEach((material, part) -> parts.computeIfAbsent(material, ignored -> new FloatArray()).addAll(part));
    }

    /** A rebuilt storey in its kit placement (a turn and a translation). */
    void placed(GeneratedMesh other, Matrix4 frame) {
        var normals = new Matrix3().set(frame);
        var point = new Vector3();
        other.parts.forEach((material, part) -> {
            var target = parts.computeIfAbsent(material, ignored -> new FloatArray(part.size));
            for (int i = 0; i < part.size; i += RigidGlb.STRIDE) {
                appendVertex(target, part.items, i, frame, normals, point);
            }
        });
    }

    /** A complete authored node hierarchy, retaining its transforms rather than treating it as a kit layout sheet. */
    void placed(ModelData source, ModelNode node, Matrix4 parent) {
        visit(source, node, parent, (material, vertices, indices, frame, normals, mirror) ->
              transform(material, vertices, indices, frame, normals, mirror, null));
    }

    interface PartConsumer {
        void accept(String material, float[] vertices, short[] indices, Matrix4 frame, Matrix3 normals, boolean mirror);
    }

    /** Preserve node order, material assignments and winding while allowing consumers to keep indexed geometry. */
    static void visit(ModelData source, ModelNode node, Matrix4 parent, PartConsumer sink) {
        Matrix4 frame = new Matrix4(parent).mul(new Matrix4(node.translation == null ? Vector3.Zero : node.translation,
              node.rotation == null ? new Quaternion() : node.rotation, node.scale == null ? new Vector3(1, 1, 1) : node.scale));
        Matrix3 normals = new Matrix3().set(frame).inv().transpose();
        boolean mirror = frame.det3x3() < 0;
        if (node.parts != null) {
            var index = source instanceof RigidGlb.Data data ? data.indexedParts() : null;
            for (var nodePart : node.parts) {
                if (index != null) {
                    for (var part : index.getOrDefault(nodePart.meshPartId, List.of())) {
                        sink.accept(nodePart.materialId, part.vertices(), part.indices(), frame, normals, mirror);
                    }
                    continue;
                }
                for (int meshIndex = 0; meshIndex < source.meshes.size; meshIndex++) {
                    var mesh = source.meshes.get(meshIndex);
                    for (var part : mesh.parts) {
                        if (!part.id.equals(nodePart.meshPartId)) { continue; }
                        sink.accept(nodePart.materialId, mesh.vertices, part.indices, frame, normals, mirror);
                    }
                }
            }
        }
        if (node.children != null) { for (var child : node.children) { visit(source, child, frame, sink); } }
    }

    /**
     * Node {@code id} of a pieces GLB's level, placed by {@code frame}, stretched up so its top stands {@code height}
     * over its origin (0: as modelled), its parts by their board materials. The node's position is only its place in
     * the file's layout.
     */
    void piece(ModelData source, String id, Matrix4 frame, float height) {
        piece(source, id, frame, height, null);
    }

    /** Clearance consumes the same ordered opaque triangles, without producing render vertices. */
    void piece(ModelData source, String id, Matrix4 frame, float height, Map<String, List<Vector3>> clearance) {
        var node = ConnectedKit.node(source, id);
        if (node.parts == null || node.parts.length == 0) { throw new IllegalArgumentException("Empty piece " + id); }
        var data = (RigidGlb.Data) source;
        var mesh = data.meshes.first();
        var meshParts = data.pieceParts();
        var placement = new Matrix4(new Vector3(), node.rotation, node.scale);
        var point = new Vector3();
        if (height > 0) {
            float top = -Float.MAX_VALUE;
            for (var nodePart : node.parts) {
                for (short index : meshParts.get(nodePart.meshPartId).indices) {
                    int at = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                    top = Math.max(top, point.set(mesh.vertices[at], mesh.vertices[at + 1], mesh.vertices[at + 2]).mul(placement).z);
                }
            }
            if (top <= 0) { throw new IllegalArgumentException("Piece " + id + " has no height to stretch"); }
            placement = new Matrix4().scale(1, 1, height / top).mul(placement);
        }
        placement = new Matrix4(frame).mul(placement);
        Matrix3 normals = clearance == null ? new Matrix3().set(placement).inv().transpose() : null;
        // A mirrored piece (a bay laid end for end) keeps facing out: its triangles wound the other way.
        boolean mirror = placement.det3x3() < 0;
        for (var nodePart : node.parts) {
            String board = data.surfaces.get(nodePart.materialId).board();
            if (board == null) {
                throw new IllegalArgumentException("A building kit's pieces use library materials only, not " + nodePart.materialId);
            }
            // Keyed by the GLB's material, its board material and finish (authored_examples#material_id): each finish draws apart.
            if (!boardName(nodePart.materialId).equals(board)) {
                throw new IllegalArgumentException("Piece material " + nodePart.materialId + " is not named after its board material " + board);
            }
            if (clearance != null && blended(nodePart.materialId)) { continue; }
            short[] indices = meshParts.get(nodePart.meshPartId).indices;
            var positions = clearance == null ? null
                  : clearance.computeIfAbsent(nodePart.materialId, ignored -> new ArrayList<>(indices.length));
            transform(nodePart.materialId, mesh.vertices, indices, placement, normals, mirror, positions);
        }
    }

    /** Expand an indexed part straight into its material's stream. Clearance needs only the transformed positions. */
    private void transform(String material, float[] vertices, short[] indices, Matrix4 frame, Matrix3 normals,
          boolean mirror, List<Vector3> positions) {
        if (indices.length == 0) { return; }
        var point = new Vector3();
        var target = positions == null
              ? parts.computeIfAbsent(material, ignored -> new FloatArray(indices.length * RigidGlb.STRIDE)) : null;
        if (target != null) { target.ensureCapacity(indices.length * RigidGlb.STRIDE); }
        for (int i = 0; i < indices.length; i += 3) {
            for (int k = 0; k < 3; k++) {
                int at = Short.toUnsignedInt(indices[i + (mirror && k > 0 ? 3 - k : k)]) * RigidGlb.STRIDE;
                if (positions == null) {
                    appendVertex(target, vertices, at, frame, normals, point);
                } else {
                    positions.add(new Vector3(vertices[at], vertices[at + 1], vertices[at + 2]).mul(frame));
                }
            }
        }
    }

    static void appendVertex(FloatArray target, float[] vertices, int at, Matrix4 frame, Matrix3 normals, Vector3 point) {
        point.set(vertices[at], vertices[at + 1], vertices[at + 2]).mul(frame);
        target.add(point.x, point.y, point.z);
        point.set(vertices[at + 3], vertices[at + 4], vertices[at + 5]).mul(normals).nor();
        target.add(point.x, point.y, point.z);
        target.addAll(vertices, at + 6, RigidGlb.STRIDE - 6);
    }

    /**
     * The pieces of this mesh that reach {@code line}: of its triangles joined through shared corners, whatever their
     * materials, those with a corner within {@code reach} of where {@code line} is 0.
     */
    GeneratedMesh joined(Keep line, double reach) {
        record Corner(int x, int y, int z) { }
        int stride = RigidGlb.STRIDE, count = 0;
        for (FloatArray part : parts.values()) { count += part.size / (3 * stride); }
        int[] group = new int[count];
        boolean[] reaches = new boolean[count];
        Map<Corner, Integer> first = new HashMap<>();
        int triangle = 0;
        for (FloatArray part : parts.values()) {
            for (int start = 0; start < part.size; start += 3 * stride, triangle++) {
                group[triangle] = triangle;
                for (int at = start; at < start + 3 * stride; at += stride) {
                    float x = part.items[at], y = part.items[at + 1], z = part.items[at + 2];
                    reaches[triangle] |= Math.abs(line.at(x, y)) < reach;
                    Integer other = first.putIfAbsent(
                          new Corner(Math.round(x * 256), Math.round(y * 256), Math.round(z * 256)), triangle);
                    if (other != null) { group[root(group, triangle)] = root(group, other); }
                }
            }
        }
        boolean[] kept = new boolean[count];
        for (int i = 0; i < count; i++) { kept[root(group, i)] |= reaches[i]; }
        var result = new GeneratedMesh(lod);
        triangle = 0;
        for (var entry : parts.entrySet()) {
            FloatArray part = entry.getValue();
            for (int start = 0; start < part.size; start += 3 * stride, triangle++) {
                if (kept[root(group, triangle)]) {
                    result.parts.computeIfAbsent(entry.getKey(), ignored -> new FloatArray())
                          .addAll(part.items, start, 3 * stride);
                }
            }
        }
        return result;
    }

    private static int root(int[] group, int index) {
        while (group[index] != index) { index = group[index] = group[group[index]]; }
        return index;
    }

    /** The part of a triangle over the hex (its outline about the centre), attributes interpolated. */
    void clipped(String material, List<float[]> hex, float[] a, float[] b, float[] c) {
        List<float[]> polygon = clipToHex(List.of(a, b, c), hex);
        for (int i = 1; i < polygon.size() - 1; i++) {
            triangle(material, normalised(polygon.get(0)), normalised(polygon.get(i)), normalised(polygon.get(i + 1)));
        }
    }

    static List<float[]> clipToHex(List<float[]> polygon, List<float[]> hex) {
        for (int corner = 0; corner < 6 && !polygon.isEmpty(); corner++) {
            float[] p = hex.get(corner), q = hex.get((corner + 1) % 6);
            float length = (float) Math.hypot(q[0] - p[0], q[1] - p[1]);
            float nx = (q[1] - p[1]) / length, ny = -(q[0] - p[0]) / length;
            polygon = clip(polygon, nx, ny, nx * p[0] + ny * p[1], false);
        }
        return polygon;
    }

    /** The geometry where every half plane in {@code keeps} holds, each triangle clipped, attributes interpolated. */
    GeneratedMesh clipped(List<Keep> keeps) {
        return clipped(keeps, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE);
    }

    /** The last use of a temporary kit piece. Its whole surviving streams belong to the returned mesh. */
    GeneratedMesh moveClipped(List<Keep> keeps) {
        var result = new GeneratedMesh(lod);
        moveClippedInto(result, keeps);
        return result;
    }

    /** Consume a temporary wall. Whole materials can move directly into the module without a second copy. */
    void moveClippedInto(GeneratedMesh result, List<Keep> keeps) {
        clipInto(result, keeps, -Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, true);
        parts.clear();
    }

    /** Reject triangles outside the convex region's bounds before allocating vertices or visiting its planes. */
    GeneratedMesh clipped(List<Keep> keeps, float minX, float minY, float maxX, float maxY) {
        var result = new GeneratedMesh();
        clipInto(result, keeps, minX, minY, maxX, maxY, false);
        return result;
    }

    /**
     * A wall material can have thousands of triangles clear of most cuts. A half plane reaches its extrema on the
     * corners of the material's bounds. Return only the planes that can cross them, or null if one excludes the wall.
     */
    private static List<Keep> wallCuts(FloatArray part, List<Keep> keeps) {
        if (keeps.isEmpty() || part.size < 12 * 3 * RigidGlb.STRIDE) { return keeps; }
        float x0 = part.items[0], x1 = x0, y0 = part.items[1], y1 = y0;
        for (int i = RigidGlb.STRIDE; i < part.size; i += RigidGlb.STRIDE) {
            float x = part.items[i], y = part.items[i + 1];
            x0 = Math.min(x0, x);
            x1 = Math.max(x1, x);
            y0 = Math.min(y0, y);
            y1 = Math.max(y1, y);
        }
        var cuts = new ArrayList<Keep>(keeps.size());
        for (Keep keep : keeps) {
            double a = keep.at(x0, y0), b = keep.at(x1, y0), c = keep.at(x0, y1), d = keep.at(x1, y1);
            // Leave near-coincident corners to the exact triangle tests.
            if (a < -1e-6 && b < -1e-6 && c < -1e-6 && d < -1e-6) { return null; }
            if (a <= 1e-6 || b <= 1e-6 || c <= 1e-6 || d <= 1e-6) { cuts.add(keep); }
        }
        return cuts;
    }

    private void clipInto(GeneratedMesh result, List<Keep> keeps, float minX, float minY, float maxX, float maxY,
          boolean move) {
        parts.forEach((material, part) -> {
            int stride = RigidGlb.STRIDE;
            List<float[]> scratch = null;
            boolean reserve = move;
            var cuts = move ? wallCuts(part, keeps) : keeps;
            if (cuts == null) { return; }
            // Copy each run of whole triangles in one operation. Only a cut or a gap breaks the run.
            int first = 0, end = move && cuts.isEmpty() ? 0 : part.size;
            for (int start = 0; start < end; start += 3 * stride) {
                float ax = part.items[start], ay = part.items[start + 1];
                float bx = part.items[start + stride], by = part.items[start + stride + 1];
                float cx = part.items[start + 2 * stride], cy = part.items[start + 2 * stride + 1];
                boolean outside = Math.max(ax, Math.max(bx, cx)) < minX || Math.min(ax, Math.min(bx, cx)) > maxX
                      || Math.max(ay, Math.max(by, cy)) < minY || Math.min(ay, Math.min(by, cy)) > maxY;
                boolean inside = !outside;
                for (int i = 0; !outside && i < cuts.size(); i++) {
                    Keep keep = cuts.get(i);
                    double a = keep.at(ax, ay), b = keep.at(bx, by), c = keep.at(cx, cy);
                    outside = a < 0 && b < 0 && c < 0;
                    inside &= a >= 0 && b >= 0 && c >= 0;
                }
                if (inside) { continue; }
                List<float[]> polygon = List.of();
                if (!outside) {
                    if (scratch == null) { scratch = List.of(new float[stride], new float[stride], new float[stride]); }
                    for (int k = 0; k < 3; k++) {
                        System.arraycopy(part.items, start + k * stride, scratch.get(k), 0, stride);
                    }
                    polygon = scratch;
                    // Keep the original order and rounding of every cut on interpolated vertices.
                    for (Keep keep : keeps) {
                        polygon = clip(polygon, keep);
                        if (polygon.isEmpty()) { break; }
                    }
                }
                // A wall usually loses only its ends. Reserve the remaining stream on its first actual emission.
                if (reserve && (start > first || !polygon.isEmpty())) {
                    result.parts.computeIfAbsent(material, ignored -> new FloatArray(0)).ensureCapacity(part.size - first);
                    reserve = false;
                }
                result.append(material, part, first, start);
                result.polygon(material, polygon);
                first = start + 3 * stride;
            }
            if (move && first == 0 && part.size > 0 && result.parts.putIfAbsent(material, part) == null) { return; }
            result.append(material, part, first, part.size);
        });
    }

    private void append(String material, FloatArray part, int first, int end) {
        if (end > first) {
            parts.computeIfAbsent(material, ignored -> new FloatArray(end - first)).addAll(part.items, first, end - first);
        }
    }

    /** {@code polygon} (convex, counter-clockwise) where n.p <= offset, or >= offset with {@code beyond}. */
    static List<float[]> clip(List<float[]> polygon, float nx, float ny, float offset, boolean beyond) {
        List<float[]> result = new ArrayList<>(polygon.size() + 1);
        float sign = beyond ? -1 : 1;
        for (int i = 0; i < polygon.size(); i++) {
            float[] a = polygon.get(i), b = polygon.get((i + 1) % polygon.size());
            float da = sign * (nx * a[0] + ny * a[1] - offset), db = sign * (nx * b[0] + ny * b[1] - offset);
            if (da <= 0) { result.add(a); }
            if (da < 0 != db < 0 && da != 0 && db != 0) { result.add(between(a, b, da / (da - db))); }
        }
        return result.size() < 3 ? List.of() : result;
    }

    /** Sutherland-Hodgman: {@code polygon}'s part where {@code keep} holds, attributes interpolated; empty below three. */
    static List<float[]> clip(List<float[]> polygon, Keep keep) {
        return clipBy(polygon, p -> keep.at(p[0], p[1]));
    }

    /** As {@link #clip(List, Keep)}, kept where {@code side} of a vertex (its position first) is not negative. */
    static List<float[]> clipBy(List<float[]> polygon, java.util.function.ToDoubleFunction<float[]> side) {
        boolean inside = false, outside = false;
        for (float[] p : polygon) {
            if (side.applyAsDouble(p) >= 0) { inside = true; } else { outside = true; }
        }
        if (!outside) { return polygon; }
        if (!inside) { return List.of(); }
        List<float[]> result = new ArrayList<>(polygon.size() + 1);
        for (int i = 0; i < polygon.size(); i++) {
            float[] a = polygon.get(i), b = polygon.get((i + 1) % polygon.size());
            double da = side.applyAsDouble(a), db = side.applyAsDouble(b);
            if (da >= 0) { result.add(a); }
            if (da < 0 != db < 0 && da != 0 && db != 0) { result.add(between(a, b, (float) (da / (da - db)))); }
        }
        return result.size() < 3 ? List.of() : result;
    }

    private static float[] between(float[] a, float[] b, float t) {
        float[] cut = new float[a.length];
        for (int k = 0; k < a.length; k++) { cut[k] = a[k] + (b[k] - a[k]) * t; }
        return cut;
    }

    private static float[] normalised(float[] vertex) {
        float length = (float) Math.sqrt(vertex[3] * vertex[3] + vertex[4] * vertex[4] + vertex[5] * vertex[5]);
        if (length > 0 && Math.abs(length - 1) > 1e-4f) {
            vertex = vertex.clone();
            vertex[3] /= length; vertex[4] /= length; vertex[5] /= length;
        }
        return vertex;
    }

    /** Whether any part is (or, with {@code blended} false, is not) a transparent board material. */
    boolean has(boolean blended) {
        return parts.keySet().stream().anyMatch(material -> blended(material) == blended);
    }

    private static boolean blended(String material) {
        return BLENDED.computeIfAbsent(material, name -> GpuMaterialMaps.board(boardName(name)).blended());
    }

    /** Start with any pieces already baked into the model, keeping their order within each material. */
    Map<String, List<Vector3>> opaquePositions() {
        Map<String, List<Vector3>> groups = new LinkedHashMap<>();
        parts.forEach((material, vertices) -> {
            if (blended(material)) { return; }
            List<Vector3> points = new ArrayList<>(vertices.size / RigidGlb.STRIDE);
            groups.put(material, points);
            for (int i = 0; i < vertices.size; i += RigidGlb.STRIDE) {
                points.add(new Vector3(vertices.items[i], vertices.items[i + 1], vertices.items[i + 2]));
            }
        });
        return groups;
    }

    /** Clipped authored geometry keeps the GLB's own materials and textures, including embedded images. */
    RigidGlb.Data data(String id, ModelData source) {
        var data = new RigidGlb.Data();
        data.id = id;
        data.materials.addAll(source.materials);
        if (source instanceof RigidGlb.Data rigid) {
            data.inheritMaterials(rigid);
        }
        parts.forEach((material, vertices) -> {
            // Triangles remain whole; split large authored models across meshes with 16-bit indices.
            int limit = MAX_PART_VERTICES * RigidGlb.STRIDE;
            for (int start = 0; start < vertices.size; start += limit) {
                int size = Math.min(limit, vertices.size - start);
                var mesh = new ModelMesh();
                mesh.id = "slice-" + data.meshes.size;
                mesh.attributes = RigidGlb.attributes();
                mesh.vertices = Arrays.copyOfRange(vertices.items, start, start + size);
                var part = new ModelMeshPart();
                part.id = mesh.id;
                part.primitiveType = GL_TRIANGLES;
                part.indices = new short[size / RigidGlb.STRIDE];
                for (int i = 0; i < part.indices.length; i++) { part.indices[i] = (short) i; }
                mesh.parts = new ModelMeshPart[] { part };
                var nodePart = new ModelNodePart();
                nodePart.meshPartId = part.id;
                nodePart.materialId = material;
                var node = new ModelNode();
                node.id = mesh.id;
                node.meshId = mesh.id;
                node.parts = new ModelNodePart[] { nodePart };
                data.meshes.add(mesh);
                data.nodes.add(node);
            }
        });
        return data;
    }

    /** The transparent or opaque board-material parts; oversized shares use the same mesh splitting as authored models. */
    RigidGlb.Data data(String id, boolean blended) {
        int vertexCount = parts.entrySet().stream().filter(part -> blended(part.getKey()) == blended)
              .mapToInt(part -> part.getValue().size / RigidGlb.STRIDE).sum();
        if (vertexCount > MESH_VERTICES) {
            // Detailed tall buildings can exceed one 16-bit mesh. Reuse the authored-geometry chunking path,
            // keeping every storey and material rather than dropping detail or overflowing the indices.
            var visible = new GeneratedMesh();
            var materials = new RigidGlb.Data();
            parts.forEach((material, part) -> {
                if (blended(material) != blended) { return; }
                visible.parts.put(material, part);
                RigidGlb.boardMaterial(materials, material, boardName(material));
            });
            return visible.data(id, materials);
        }
        var data = new RigidGlb.Data();
        data.id = id;
        var vertices = new FloatArray();
        var mesh = new ModelMesh();
        mesh.id = "multihex";
        mesh.attributes = RigidGlb.attributes();
        var node = new ModelNode();
        node.id = "multihex";
        node.meshId = mesh.id;
        node.children = new ModelNode[0];
        List<ModelMeshPart> meshParts = new ArrayList<>();
        List<ModelNodePart> nodeParts = new ArrayList<>();
        parts.forEach((material, part) -> {
            if (blended(material) != blended) { return; }
            int first = vertices.size / RigidGlb.STRIDE, count = part.size / RigidGlb.STRIDE;
            if (first + count > MESH_VERTICES) { throw new IllegalStateException("Multi-hex building share too large: " + id); }
            vertices.addAll(part);
            var meshPart = new ModelMeshPart();
            meshPart.id = material;
            meshPart.primitiveType = GL_TRIANGLES;
            meshPart.indices = new short[count];
            for (int i = 0; i < count; i++) { meshPart.indices[i] = (short) (first + i); }
            meshParts.add(meshPart);
            RigidGlb.boardMaterial(data, material, boardName(material));
            var nodePart = new ModelNodePart();
            nodePart.meshPartId = material;
            nodePart.materialId = material;
            nodeParts.add(nodePart);
        });
        mesh.vertices = vertices.toArray();
        mesh.parts = meshParts.toArray(ModelMeshPart[]::new);
        node.parts = nodeParts.toArray(ModelNodePart[]::new);
        data.meshes.add(mesh);
        data.nodes.add(node);
        return data;
    }

    /** Triangle streams in storey order, with each board finish registered once. */
    record Assembly(RigidGlb.Data data, Map<String, GeneratedMesh> pieces) {
        /** Bake the streams into named, indexed model nodes when the consumer needs individual pieces. */
        RigidGlb.Data bake() { return kit(data, pieces); }
    }

    static Assembly assemble(String id, Map<String, GeneratedMesh> pieces, Map<String, Float> boardUVs) {
        var data = new RigidGlb.Data();
        data.id = id;
        for (var piece : pieces.values()) { piece.materials(data, boardUVs); }
        return new Assembly(data, pieces);
    }

    /** Register each board finish at its first use, in the same order as the mesh parts. */
    void materials(RigidGlb.Data data, Map<String, Float> boardUVs) {
        for (var name : parts.keySet()) {
            if (data.surfaces.containsKey(name)) { continue; }
            RigidGlb.boardMaterial(data, name, boardName(name));
            if (boardUVs.containsKey(name)) { data.boardUVs.put(name, boardUVs.get(name)); }
        }
    }

    static RigidGlb.Data kit(RigidGlb.Data data, Map<String, GeneratedMesh> pieces) {
        var vertices = new FloatArray();
        List<ModelMeshPart> meshParts = new ArrayList<>();
        var welded = new Welder(vertices, RigidGlb.STRIDE);
        for (var piece : pieces.entrySet()) {
            int count = piece.getValue().parts.values().stream().mapToInt(part -> part.size / RigidGlb.STRIDE).sum();
            if (vertices.size > 0 && vertices.size / RigidGlb.STRIDE + count > MESH_VERTICES) {
                kitMesh(data, vertices, meshParts);
                vertices.clear(); meshParts.clear(); welded.clear();
            }
            var node = new ModelNode();
            node.id = piece.getKey();
            node.children = new ModelNode[0];
            // At the kit's origin, as a GLB's nodes read (RigidGlb#node).
            node.translation = new Vector3();
            node.rotation = new Quaternion();
            node.scale = new Vector3(1, 1, 1);
            List<ModelNodePart> nodeParts = new ArrayList<>();
            piece.getValue().parts.forEach((material, part) -> {
                var meshPart = new ModelMeshPart();
                meshPart.id = piece.getKey() + "/" + material;
                meshPart.primitiveType = GL_TRIANGLES;
                meshPart.indices = new short[part.size / RigidGlb.STRIDE];
                for (int i = 0; i < meshPart.indices.length; i++) {
                    meshPart.indices[i] = (short) welded.add(part.items, i * RigidGlb.STRIDE);
                }
                meshParts.add(meshPart);
                var nodePart = new ModelNodePart();
                nodePart.meshPartId = meshPart.id;
                nodePart.materialId = material;
                nodeParts.add(nodePart);
            });
            node.parts = nodeParts.toArray(ModelNodePart[]::new);
            data.nodes.add(node);
        }
        kitMesh(data, vertices, meshParts);
        return data;
    }

    private static void kitMesh(RigidGlb.Data data, FloatArray vertices, List<ModelMeshPart> meshParts) {
        if (vertices.size / RigidGlb.STRIDE > MESH_VERTICES) { throw new IllegalStateException("Generated kit piece too large: " + data.id); }
        var mesh = new ModelMesh();
        mesh.id = data.id + "-mesh" + data.meshes.size;
        mesh.attributes = RigidGlb.attributes();
        mesh.vertices = vertices.toArray();
        mesh.parts = meshParts.toArray(ModelMeshPart[]::new);
        data.meshes.add(mesh);
    }

    /** The board material a part's key names: its key up to a finish or {@link #BOARD_UV}. */
    static String boardName(String key) {
        int suffix = key.indexOf('#');
        return suffix < 0 ? key : key.substring(0, suffix);
    }

    /** Store destination offsets so array growth never retains old buffers or requires per-vertex keys. */
    static final class Welder {
        private final IntIntMap offsets = new IntIntMap();
        private final FloatArray vertices;
        private final int stride;

        Welder(FloatArray vertices, int stride) {
            this.vertices = vertices;
            this.stride = stride;
        }

        void clear() { offsets.clear(); }

        int add(float[] source, int at) {
            int offset = intern(source, at, vertices.size);
            if (offset == vertices.size) { vertices.addAll(source, at, stride); }
            return offset / stride;
        }

        /** Terrain writes the vertex directly into the destination. Keep only its first occurrence. */
        int weldLast() {
            int last = vertices.size - stride;
            int offset = intern(vertices.items, last, last);
            if (offset != last) { vertices.truncate(last); }
            return offset / stride;
        }

        private int intern(float[] source, int at, int next) {
            int hash = 1;
            for (int i = at; i < at + stride; i++) { hash = 31 * hash + Float.floatToIntBits(source[i]); }
            // Compare the entire record on collisions. Normals, UVs and signed zero can distinguish seams.
            for (;; hash++) {
                int offset = offsets.get(hash, -1);
                if (offset < 0) {
                    offsets.put(hash, next);
                    return next;
                }
                if (Arrays.equals(source, at, at + stride, vertices.items, offset, offset + stride)) { return offset; }
            }
        }
    }
}
