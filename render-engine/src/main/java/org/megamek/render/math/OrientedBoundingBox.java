/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

/** Local bounds and their placement. Only selected objects need world-space wireframe corners. */
public final class OrientedBoundingBox {
    private final BoundingBox bounds;
    private final Matrix4 transform;
    private Vector3[] vertices;

    public OrientedBoundingBox(BoundingBox bounds, Matrix4 transform) {
        this.bounds = new BoundingBox(bounds);
        this.transform = new Matrix4(transform);
    }

    public BoundingBox getBounds() { return bounds; }
    public Matrix4 getTransform() { return transform; }

    public Vector3[] getVertices() {
        if (vertices == null) {
            vertices = new Vector3[8];
            for (int i = 0; i < vertices.length; i++) {
                vertices[i] = corner(i, new Vector3());
            }
        }
        return vertices;
    }

    /** Bits 2, 1 and 0 select the upper coordinate for X, Y and Z respectively. */
    public Vector3 corner(int i, Vector3 out) {
        return out.set((i & 4) == 0 ? bounds.min.x : bounds.max.x, (i & 2) == 0 ? bounds.min.y : bounds.max.y,
              (i & 1) == 0 ? bounds.min.z : bounds.max.z).mul(transform);
    }
}
