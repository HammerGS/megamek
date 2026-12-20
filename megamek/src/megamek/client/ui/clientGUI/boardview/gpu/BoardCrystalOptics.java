/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;

import org.megamek.render.math.Vector3;

/** A ruby mesh part is one closed convex volume. Store each outward plane once, including clipped facets. */
final class BoardCrystalOptics {
    static final int MAX_FACETS = 32;

    private BoardCrystalOptics() { }

    static float[] planes(float[] vertices, int stride, int offset, int[] indices, String name) {
        var centre = new Vector3();
        for (int index : indices) {
            int at = index * stride + offset;
            centre.add(vertices[at], vertices[at + 1], vertices[at + 2]);
        }
        centre.scl(1f / indices.length);
        var planes = new ArrayList<float[]>();
        var a = new Vector3(); var b = new Vector3(); var c = new Vector3();
        Vector3[] triangle = { a, b, c };
        for (int i = 0; i < indices.length; i += 3) {
            for (int j = 0; j < 3; j++) {
                int at = indices[i + j] * stride + offset;
                triangle[j].set(vertices[at], vertices[at + 1], vertices[at + 2]);
            }
            b.sub(a); c.sub(a);
            float edge = Math.max(b.len2(), c.len2());
            var normal = b.crs(c);
            // Clipping can leave a microscopic triangle along an existing edge. Its float normal is unstable;
            // the neighbouring full facet already defines this optical boundary.
            if (normal.len2() < Math.max(1e-12f, edge * edge * 1e-10f)) { continue; }
            normal.nor();
            float distance = normal.dot(a);
            if (normal.dot(centre) > distance) { normal.scl(-1); distance = -distance; }
            boolean found = false;
            for (float[] plane : planes) {
                if (normal.x * plane[0] + normal.y * plane[1] + normal.z * plane[2] > .99999f
                      && Math.abs(distance - plane[3]) < .002f) { found = true; break; }
            }
            if (!found) { planes.add(new float[] { normal.x, normal.y, normal.z, distance }); }
        }
        if (planes.size() > MAX_FACETS) { throw new IllegalArgumentException("Ruby primitive exceeds 32 optical facets: " + name); }
        for (float[] plane : planes) {
            for (int index : indices) {
                int at = index * stride + offset;
                if (plane[0] * vertices[at] + plane[1] * vertices[at + 1] + plane[2] * vertices[at + 2] > plane[3] + .005f) {
                    throw new IllegalArgumentException("Ruby optical primitive must be convex: " + name);
                }
            }
        }
        float[] packed = new float[planes.size() * 4];
        for (int i = 0; i < planes.size(); i++) { System.arraycopy(planes.get(i), 0, packed, i * 4, 4); }
        return packed;
    }
}
