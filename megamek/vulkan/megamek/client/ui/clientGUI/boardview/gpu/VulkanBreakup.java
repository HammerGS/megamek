/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.RigidGlb.STRIDE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;

/** Cut the shared, indexed object once on the terrain worker. Repeated walls use the same cuts and materials. */
final class VulkanBreakup {
    private record Plane(float x, float y, float z, float offset) {
        double side(float[] p, int at) {
            return x * p[at] + y * p[at + 1] + z * p[at + 2] - offset;
        }
    }

    private static final class Piece {
        final FloatArray vertices = new FloatArray();
        final IntArray indices = new IntArray();
        final List<VulkanModel.Range> ranges = new ArrayList<>();
        VulkanModel.Material current;
        GeneratedMesh.Welder weld;
        int first;

        void finish() {
            if (current != null) {
                ranges.add(new VulkanModel.Range(first, vertices.size / STRIDE, current, null));
            }
        }

        void triangle(VulkanModel.Material material, float[] a, int i, float[] b, int j, float[] c, int k) {
            if (current != material) {
                finish();
                current = material;
                first = vertices.size / STRIDE;
                weld = new GeneratedMesh.Welder(vertices, STRIDE);
            }
            indices.add(weld.add(a, i), weld.add(b, j), weld.add(c, k));
        }
    }

    private final Plane[] planes;
    private final Piece[] pieces;

    private VulkanBreakup(Plane[] planes) {
        this.planes = planes;
        pieces = new Piece[1 << planes.length];
    }

    /** Slightly oblique fractures keep wall panels and roofs from coming down as a regular grid. */
    static List<VulkanModel> cut(VulkanModel model, int cuts) {
        if (cuts == 0 || model.transmits()) { return List.of(model); }
        var box = model.box();
        float x = box.getWidth(), y = box.getHeight(), z = box.getDepth();
        var middle = box.getCenter(new Vector3());
        var planes = new Plane[cuts];
        for (int i = 0; i < cuts; i++) {
            Vector3 normal;
            if (x >= y && x >= z) {
                normal = new Vector3(1, .19f, -.26f);
                x *= .5f;
            } else if (y >= z) {
                normal = new Vector3(-.24f, 1, .13f);
                y *= .5f;
            } else {
                normal = new Vector3(.17f, -.12f, 1);
                z *= .5f;
            }
            float distance = Math.max(x, Math.max(y, z));
            float shift = switch (i) {
                case 0 -> .031f;
                case 1 -> -.33f;
                default -> .37f;
            };
            planes[i] = new Plane(normal.x, normal.y, normal.z, normal.dot(middle) + distance * shift);
        }
        return new VulkanBreakup(planes).split(model);
    }

    private List<VulkanModel> split(VulkanModel model) {
        var points = model.vertices();
        var order = model.indices();
        int vertices = points.length / STRIDE;
        var side = new int[vertices];
        var surface = new VulkanModel.Material[vertices];
        for (var range : model.ranges()) { Arrays.fill(surface, range.first(), range.end(), range.material()); }
        for (int i = 0; i < vertices; i++) {
            for (int p = 0; p < planes.length; p++) {
                if (planes[p].side(points, i * STRIDE) > 0) { side[i] |= 1 << p; }
            }
        }
        for (int i = 0; i < order.length; i += 3) {
            int a = order[i], b = order[i + 1], c = order[i + 2];
            if (side[a] == side[b] && side[b] == side[c]) {
                piece(side[a]).triangle(surface[a], points, a * STRIDE, points, b * STRIDE, points, c * STRIDE);
            } else {
                // Only a triangle crossing a cut needs interpolation of normals, colour and texture coordinates.
                var triangle = List.of(point(points, a), point(points, b), point(points, c));
                clip(surface[a], triangle, 0, 0);
            }
        }
        var result = new ArrayList<VulkanModel>();
        for (var part : pieces) {
            if (part == null || part.vertices.size < 3 * STRIDE) { continue; }
            part.finish();
            result.add(VulkanModel.indexed(part.vertices, part.indices, part.ranges));
        }
        return result.size() < 2 ? List.of(model) : result;
    }

    private Piece piece(int index) {
        if (pieces[index] == null) { pieces[index] = new Piece(); }
        return pieces[index];
    }

    private static float[] point(float[] points, int vertex) {
        return Arrays.copyOfRange(points, vertex * STRIDE, (vertex + 1) * STRIDE);
    }

    private void clip(VulkanModel.Material material, List<float[]> face, int plane, int bits) {
        if (face.isEmpty()) { return; }
        if (plane == planes.length) {
            var piece = piece(bits);
            for (int i = 2; i < face.size(); i++) {
                piece.triangle(material, face.getFirst(), 0, face.get(i - 1), 0, face.get(i), 0);
            }
            return;
        }
        var cut = planes[plane];
        clip(material, GeneratedMesh.clipBy(face, p -> -cut.side(p, 0)), plane + 1, bits);
        clip(material, GeneratedMesh.clipBy(face, p -> cut.side(p, 0)), plane + 1, bits | 1 << plane);
    }
}
