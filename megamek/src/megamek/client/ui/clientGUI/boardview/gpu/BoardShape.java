/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.math.Matrix3;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import megamek.common.Configuration;
import megamek.common.board.BoardDecoration;

/** Shared CPU geometry for the terrain-rock and scatter kits; no GL resources or placement policy. */
record BoardShape(List<BoardShape.Polygon> polygons, float height, BoardShape.Solid solid) {
    /** One flat face, counter-clockwise seen from outside; linear {@code color}, and its source {@code material}. */
    record Polygon(Vector3[] points, Vector3 normal, Color color, String material) { }

    record Solid(Vector3[] points, Vector3[] normals, int[] indices, float[] exposure) {
        float radius(float sx, float sy) {
            float radius = 0;
            for (var point : points) { radius = Math.max(radius, (float) Math.hypot(point.x * sx, point.y * sy)); }
            return radius;
        }
    }

    BoardShape(List<Polygon> polygons, float height) { this(polygons, height, null); }

    /** Weight by area and corner angle so narrow bevels catch light without rounding off a broad fracture. */
    BoardShape indexedStone() {
        var ids = new IdentityHashMap<Vector3, Integer>();
        var points = new ArrayList<Vector3>();
        var normals = new ArrayList<Vector3>();
        var indices = new int[polygons.size() * 3];
        int at = 0;
        var a = new Vector3();
        var b = new Vector3();
        for (var polygon : polygons) {
            var face = polygon.points();
            for (int i = 0; i < 3; i++) {
                var p = face[i];
                Integer index = ids.get(p);
                if (index == null) {
                    index = points.size();
                    ids.put(p, index);
                    points.add(p);
                    normals.add(new Vector3());
                }
                indices[at++] = index;
                a.set(face[(i + 1) % 3]).sub(p);
                b.set(face[(i + 2) % 3]).sub(p);
                float dot = a.dot(b);
                float area = a.crs(b).len();
                normals.get(index).mulAdd(polygon.normal(), area * (float) Math.atan2(area, dot));
            }
        }
        normals.forEach(Vector3::nor);
        // Estimate the sky blocked by the opposite side of a cleft once per kit, before instancing.
        // Treat each triangle as an equal-area disk facing the receiving corner.
        float[] exposure = new float[points.size()];
        for (var polygon : polygons) {
            var p = polygon.points();
            float area = .5f * a.set(p[1]).sub(p[0]).crs(b.set(p[2]).sub(p[0])).len();
            var centre = a.set(p[0]).add(p[1]).add(p[2]).scl(1f / 3);
            for (int i = 0; i < points.size(); i++) {
                b.set(centre).sub(points.get(i));
                float facing = -b.dot(polygon.normal()), above = b.dot(normals.get(i));
                if (facing <= 0 || above <= 0) { continue; }
                float distance2 = b.len2();
                exposure[i] += facing * above / distance2 * area / (area + (float) Math.PI * distance2);
            }
        }
        for (int i = 0; i < exposure.length; i++) { exposure[i] = Math.max(.28f, 1 - exposure[i]); }
        return new BoardShape(polygons, height, new Solid(points.toArray(Vector3[]::new),
              normals.toArray(Vector3[]::new), indices, exposure));
    }

    static Map<String, BoardShape> loadKit(String asset) {
        File root = new File(Configuration.dataDir(), "models/board");
        return shapes(RigidGlb.load(new FileHandle(megamek.common.board.BoardModelBounds.file(root, asset)), root.toPath()));
    }

    /** CPU support uses the same finest authored level as the visible rigid model. */
    static BoardShape loadModel(String asset) {
        var shapes = loadNodes(asset, BoardDecoration.Colours.NONE);
        if (shapes.size() != 1) { throw new IllegalArgumentException("Expected one shape in " + asset); }
        return shapes.values().iterator().next();
    }

    /**
     * Every root node of the asset's finest authored level by name, its colour slots in {@code colours} by the one
     * recolour rule ({@link RigidGlb#recolour}): the CPU twin of {@link GpuAssets#model(String, BoardDecoration.Colours)}.
     */
    static Map<String, BoardShape> loadNodes(String asset, BoardDecoration.Colours colours) {
        File root = new File(Configuration.dataDir(), "models/board");
        var data = RigidGlb.loadLods(new FileHandle(megamek.common.board.BoardModelBounds.file(root, asset)), root.toPath()).getFirst();
        RigidGlb.recolour(data, colours);
        return shapes(data);
    }

    static Map<String, BoardShape> shapes(ModelData data) {
        var mesh = data.meshes.first();
        Map<String, short[]> indices = new HashMap<>();
        for (var part : mesh.parts) { indices.put(part.id, part.indices); }
        Map<String, Color> colors = new HashMap<>();
        for (var material : data.materials) { colors.put(material.id, material.diffuse); }
        Map<String, BoardShape> result = new HashMap<>();
        for (var node : data.nodes) {
            if (node.children.length != 0) { throw new IllegalArgumentException("Kit shapes must be root nodes"); }
            Matrix4 transform = new Matrix4(node.translation, node.rotation, node.scale);
            Matrix3 normals = new Matrix3().set(transform).inv().transpose();
            Map<Vector3, Vector3> corners = new HashMap<>();
            List<Polygon> polygons = new ArrayList<>();
            float height = 0;
            for (var part : node.parts) {
                short[] triangles = indices.get(part.meshPartId);
                for (int i = 0; i < triangles.length; i += 3) {
                    Vector3[] points = new Vector3[3];
                    for (int j = 0; j < 3; j++) {
                        int offset = Short.toUnsignedInt(triangles[i + j]) * RigidGlb.STRIDE;
                        Vector3 point = new Vector3(mesh.vertices[offset], mesh.vertices[offset + 1],
                              mesh.vertices[offset + 2]).mul(transform);
                        // Restore shared position identity for ground sampling across flat-shaded faces.
                        points[j] = corners.computeIfAbsent(point, key -> key);
                        height = Math.max(height, point.z);
                    }
                    int offset = Short.toUnsignedInt(triangles[i]) * RigidGlb.STRIDE + 3;
                    Vector3 normal = new Vector3(mesh.vertices[offset], mesh.vertices[offset + 1],
                          mesh.vertices[offset + 2]).mul(normals).nor();
                    Color color = new Color(colors.get(part.materialId));
                    color.r *= mesh.vertices[offset + 3];
                    color.g *= mesh.vertices[offset + 4];
                    color.b *= mesh.vertices[offset + 5];
                    polygons.add(new Polygon(points, normal, color, part.materialId));
                }
            }
            if (polygons.isEmpty() || height <= 0) { throw new IllegalArgumentException("Empty kit shape: " + node.id); }
            if (result.put(node.id, new BoardShape(List.copyOf(polygons), height)) != null) {
                throw new IllegalArgumentException("Duplicate kit shape: " + node.id);
            }
        }
        return Map.copyOf(result);
    }
}
