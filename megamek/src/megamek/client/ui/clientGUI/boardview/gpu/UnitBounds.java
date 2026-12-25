/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** Shared posed bounds from the imported part bounds, without walking every vertex each frame. */
final class UnitBounds {
    private UnitBounds() { }

    /** Exact bounds for one imported or cut surface. Only referenced vertices contribute to a part's extents. */
    static BoundingBox extend(BoundingBox box, UnitGeometry mesh, int first, int count, Matrix4 transform) {
        int length = mesh.indices().length == 0 ? mesh.count() : mesh.indices().length;
        if (count <= 0 || first < 0 || first > length - count) {
            throw new IllegalArgumentException("Invalid unit part range " + first + " + " + count + " of " + length);
        }
        float[] vertices = mesh.vertices();
        var point = new Vector3();
        for (int i = first, end = first + count; i < end; i++) {
            int at = mesh.offset(i) + mesh.position();
            point.set(vertices[at], vertices[at + 1], vertices[at + 2]);
            if (transform != null) { point.mul(transform); }
            if (point.x < box.min.x) { box.min.x = point.x; }
            if (point.y < box.min.y) { box.min.y = point.y; }
            if (point.z < box.min.z) { box.min.z = point.z; }
            if (point.x >= box.max.x) { box.max.x = point.x; }
            if (point.y >= box.max.y) { box.max.y = point.y; }
            if (point.z >= box.max.z) { box.max.z = point.z; }
        }
        return box;
    }

    /** Borrow each final pose's box until the next rebuild. Camera-facing symbols can move between rebuilds. */
    static final class Frame {
        private final Map<UnitPose, BoundingBox> bounds = new IdentityHashMap<>();
        private final List<BoundingBox> pool = new ArrayList<>();
        private final Vector3 corner = new Vector3();

        void begin() { bounds.clear(); }

        void moved(UnitPose instance) {
            var box = bounds.get(instance);
            if (box != null) { instance.local(box, corner).mul(instance.transform); }
        }

        BoundingBox get(UnitPose instance) {
            BoundingBox result = bounds.get(instance);
            if (result == null) {
                int index = bounds.size();
                if (index == pool.size()) { pool.add(new BoundingBox()); }
                result = instance.local(pool.get(index), corner).mul(instance.transform);
                bounds.put(instance, result);
            }
            return result;
        }
    }

    /**
     * A tipped Mek can rest on a toe, elbow or the edge of its hull. The lowest corner of a rotated part's
     * bounding box can be well below any of those. Project only parts whose boxes could touch the ground.
     * Each rigid part keeps its last projection along the vertical axis. Translation, facing and camera
     * changes do not require another vertex scan.
     */
    static final class Floor {
        private final List<UnitPose.Joint> joints;
        private final float[] projections;

        Floor(UnitPose.Joint root) {
            this(root.subtree());
        }

        Floor(List<UnitPose.Joint> joints) {
            this.joints = joints;
            int count = 0;
            for (var joint : joints) { count += joint.parts.size(); }
            projections = new float[4 * count];
        }

        float height() {
            float lowest = Float.POSITIVE_INFINITY;
            int at = projections.length;
            for (int i = joints.size() - 1; i >= 0; i--) {
                var joint = joints.get(i);
                var m = joint.globalTransform.val;
                float x = m[Matrix4.M20], y = m[Matrix4.M21], z = m[Matrix4.M22], offset = m[Matrix4.M23];
                for (int j = joint.parts.size() - 1; j >= 0; j--) {
                    at -= 4;
                    var part = joint.parts.get(j);
                    if (!part.enabled()) { continue; }
                    if (x != projections[at] || y != projections[at + 1] || z != projections[at + 2]) {
                        var range = part.range;
                        float center = x * range.center.x + y * range.center.y + z * range.center.z;
                        float bottom = center - verticalExtent(m, range);
                        if (offset + bottom >= lowest) { continue; }
                        projections[at] = x;
                        projections[at + 1] = y;
                        projections[at + 2] = z;
                        // A planted sole is level to within joint roundoff. When the horizontal
                        // contribution is negligible the box misses the mesh by at most twice that.
                        float tilt = Math.abs(x) * range.halfExtents.x + Math.abs(y) * range.halfExtents.y;
                        projections[at + 3] = tilt < .00001f ? bottom : project(range, x, y, z);
                    }
                    lowest = Math.min(lowest, offset + projections[at + 3]);
                }
            }
            return lowest;
        }

        static float project(UnitGeometry.Range range, float x, float y, float z) {
            var mesh = range.geometry;
            float[] vertices = mesh.vertices();
            short[] indices = range.contactIndices();
            int count = indices.length == 0 ? range.count : indices.length;
            float bottom = Float.POSITIVE_INFINITY;
            for (int i = 0; i < count; i++) {
                int index = indices.length == 0 ? range.first + i : Short.toUnsignedInt(indices[i]);
                int p = index * mesh.stride() + mesh.position();
                float height = x * vertices[p] + y * vertices[p + 1] + z * vertices[p + 2];
                if (height < bottom) { bottom = height; }
            }
            return bottom;
        }
    }

    private static float verticalExtent(float[] matrix, UnitGeometry.Range mesh) {
        return Math.abs(matrix[Matrix4.M20]) * mesh.halfExtents.x + Math.abs(matrix[Matrix4.M21]) * mesh.halfExtents.y
              + Math.abs(matrix[Matrix4.M22]) * mesh.halfExtents.z;
    }

    static void extendPart(BoundingBox result, Vector3 corner, Matrix4 frame, UnitGeometry.Range mesh) {
        // An affine box transform is its transformed center plus the absolute basis times its half extents.
        // This produces the same eight-corner bounds with one point transform per rigid part.
        corner.set(mesh.center).mul(frame);
        float[] matrix = frame.val;
        float x = Math.abs(matrix[Matrix4.M00]) * mesh.halfExtents.x + Math.abs(matrix[Matrix4.M01]) * mesh.halfExtents.y
              + Math.abs(matrix[Matrix4.M02]) * mesh.halfExtents.z;
        float y = Math.abs(matrix[Matrix4.M10]) * mesh.halfExtents.x + Math.abs(matrix[Matrix4.M11]) * mesh.halfExtents.y
              + Math.abs(matrix[Matrix4.M12]) * mesh.halfExtents.z;
        float z = verticalExtent(matrix, mesh);
        result.ext(corner.x - x, corner.y - y, corner.z - z);
        result.ext(corner.x + x, corner.y + y, corner.z + z);
    }
}
