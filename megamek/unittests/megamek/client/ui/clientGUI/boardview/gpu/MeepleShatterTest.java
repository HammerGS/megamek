/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class MeepleShatterTest {
    @Test
    void fragmentsAreClosedRightSideOutAndKeepTheOriginalVolume() {
        var source = box();
        var cut = MeepleShatter.cutter(source, Vector3.Z, 4, 271).get();
        assertTrue(cut.matches(source));
        assertTrue(cut.pieces().children.size() >= 8);
        assertEquals(cut.pieces().children.size(), cut.supports().size());
        float total = 0;
        for (var piece : cut.pieces().children) {
            var triangles = triangles(piece);
            assertTrue(opening(triangles) < .01f, piece.id + " has an unsealed cross section");
            float volume = volume(triangles, Vector3.Zero);
            assertTrue(volume > 0, piece.id + " is right side out");
            total += volume;
        }
        assertEquals(40 * 30 * 54, total, 40 * 30 * 54 * 1e-3f);
    }

    @Test
    void pendingCutDoesNotKeepTheLivePoseOrReplaceAChangedSilhouette() {
        var source = box();
        var cutter = MeepleShatter.cutter(source, Vector3.Z, 2, 51);
        var unchanged = source.copy();
        source.parts.getFirst().remove();
        var cut = cutter.get();
        assertTrue(cut.matches(unchanged));
        assertFalse(cut.matches(source));
        assertFalse(cut.matches(box()));
        assertTrue(cut.pieces().children.stream().allMatch(piece ->
              piece.parts.getFirst().surface() == unchanged.parts.getFirst().surface()));
    }

    private static UnitPose.Joint box() {
        var min = new Vector3(-20, -15, 0);
        var max = new Vector3(20, 15, 54);
        List<float[]> corners = new ArrayList<>();
        List<Vector3> normals = new ArrayList<>();
        int[][] faces = { { 0, 2, 3, 1 }, { 4, 5, 7, 6 }, { 0, 1, 5, 4 }, { 2, 6, 7, 3 }, { 0, 4, 6, 2 }, { 1, 3, 7, 5 } };
        Vector3[] outward = { new Vector3(0, 0, -1), new Vector3(0, 0, 1), new Vector3(0, -1, 0), new Vector3(0, 1, 0),
              new Vector3(-1, 0, 0), new Vector3(1, 0, 0) };
        for (int face = 0; face < 6; face++) {
            int[] quad = faces[face];
            for (int corner : new int[] { quad[0], quad[1], quad[2], quad[0], quad[2], quad[3] }) {
                corners.add(new float[] { (corner & 1) == 0 ? min.x : max.x, (corner & 2) == 0 ? min.y : max.y,
                      (corner & 4) == 0 ? min.z : max.z });
                normals.add(outward[face]);
            }
        }
        float[] records = new float[corners.size() * 6];
        for (int index = 0; index < corners.size(); index++) {
            System.arraycopy(corners.get(index), 0, records, index * 6, 3);
            records[index * 6 + 3] = normals.get(index).x;
            records[index * 6 + 4] = normals.get(index).y;
            records[index * 6 + 5] = normals.get(index).z;
        }
        var geometry = new UnitGeometry(records, new short[0], 6, 0, 3, -1, -1);
        var range = new UnitGeometry.Range(geometry, 0, corners.size());
        var joint = new UnitPose.Joint("body");
        joint.parts.add(new UnitPose.Part(range, UnitTestGeometry.triangle().surface()));
        return joint;
    }

    private static List<Vector3> triangles(UnitPose.Joint piece) {
        List<Vector3> result = new ArrayList<>();
        for (var part : piece.parts) {
            var mesh = part.geometry();
            var vertices = mesh.vertices();
            for (int vertex = part.first(); vertex < part.first() + part.count(); vertex++) {
                int at = mesh.offset(vertex) + mesh.position();
                result.add(new Vector3(vertices[at], vertices[at + 1], vertices[at + 2]));
            }
        }
        return result;
    }

    /** The length of the sum of the triangles' area vectors: none for a closed surface, an opening's area for an open one. */
    private static float opening(List<Vector3> triangles) {
        return openingVector(triangles).len();
    }

    /** The sum of the triangles' area vectors: none for a closed surface, an opening's area facing into it. */
    private static Vector3 openingVector(List<Vector3> triangles) {
        var sum = new Vector3();
        for (int at = 0; at < triangles.size(); at += 3) {
            sum.add(new Vector3(triangles.get(at + 1)).sub(triangles.get(at))
                  .crs(new Vector3(triangles.get(at + 2)).sub(triangles.get(at))).scl(.5f));
        }
        return sum;
    }

    /** The signed volume the triangles enclose, measured from {@code origin}: the same from anywhere when closed. */
    private static float volume(List<Vector3> triangles, Vector3 origin) {
        double volume = 0;
        for (int at = 0; at < triangles.size(); at += 3) {
            var a = new Vector3(triangles.get(at)).sub(origin);
            var b = new Vector3(triangles.get(at + 1)).sub(origin);
            var c = new Vector3(triangles.get(at + 2)).sub(origin);
            volume += a.dot(new Vector3(b).crs(c)) / 6.0;
        }
        return (float) volume;
    }
}
