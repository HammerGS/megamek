/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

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
        box.update();
        return box;
    }

    static BoundingBox local(ModelInstance instance) {
        return local(instance, new BoundingBox(), new Vector3());
    }

    private static BoundingBox local(ModelInstance instance, BoundingBox result, Vector3 corner) {
        result.inf();
        for (var node : instance.nodes) { extend(result, node, corner); }
        if (!result.isValid()) {
            result.set(Vector3.Zero, Vector3.Zero);
        }
        return result;
    }

    static BoundingBox world(ModelInstance instance) {
        return local(instance).mul(instance.transform);
    }

    /** Render-thread snapshot. Begin after all poses/part visibility settle; returned boxes are borrowed until next begin. */
    static final class Frame {
        private final Map<ModelInstance, BoundingBox> bounds = new IdentityHashMap<>();
        private final List<BoundingBox> pool = new ArrayList<>();
        private final Vector3 corner = new Vector3();

        void begin() { bounds.clear(); }

        BoundingBox get(ModelInstance instance) {
            BoundingBox result = bounds.get(instance);
            if (result == null) {
                int index = bounds.size();
                if (index == pool.size()) { pool.add(new BoundingBox()); }
                result = local(instance, pool.get(index), corner).mul(instance.transform);
                bounds.put(instance, result);
            }
            return result;
        }
    }

    static BoundingBox subtree(Node node) {
        var bounds = new BoundingBox().inf();
        extend(bounds, node, new Vector3());
        return bounds;
    }

    /** Measure an authored subtree in another root frame without moving or cloning the shared joints. */
    static BoundingBox subtree(Node node, Matrix4 rootFrame) {
        var bounds = new BoundingBox().inf();
        measure(bounds, node, new Vector3(), rootFrame);
        return bounds;
    }

    private static void measure(BoundingBox result, Node node, Vector3 corner, Matrix4 frame) {
        extendParts(result, node, corner, frame);
        if (node.getChildCount() == 0) { return; }
        var childFrame = new Matrix4();
        for (var child : node.getChildren()) {
            measure(result, child, corner, child.inheritTransform
                  ? childFrame.set(frame).mul(child.localTransform) : child.localTransform);
        }
    }

    private static void extend(BoundingBox result, Node node, Vector3 corner) {
        extendParts(result, node, corner, node.globalTransform);
        for (var child : node.getChildren()) { extend(result, child, corner); }
    }

    private static void extendParts(BoundingBox result, Node node, Vector3 corner, Matrix4 frame) {
        for (var part : node.parts) {
            if (!part.enabled || part.meshPart.size == 0) {
                continue;
            }
            var mesh = part.meshPart;
            // Model import supplies these bounds. Procedural/sprite fallback parts initialize them once on demand.
            if (mesh.radius < 0) {
                mesh.update();
            }
            // An affine box transform is its transformed center plus the absolute basis times its half extents.
            // This produces the same eight-corner bounds with one point transform per rigid part.
            corner.set(mesh.center).mul(frame);
            float[] matrix = frame.val;
            float x = Math.abs(matrix[Matrix4.M00]) * mesh.halfExtents.x + Math.abs(matrix[Matrix4.M01]) * mesh.halfExtents.y
                  + Math.abs(matrix[Matrix4.M02]) * mesh.halfExtents.z;
            float y = Math.abs(matrix[Matrix4.M10]) * mesh.halfExtents.x + Math.abs(matrix[Matrix4.M11]) * mesh.halfExtents.y
                  + Math.abs(matrix[Matrix4.M12]) * mesh.halfExtents.z;
            float z = Math.abs(matrix[Matrix4.M20]) * mesh.halfExtents.x + Math.abs(matrix[Matrix4.M21]) * mesh.halfExtents.y
                  + Math.abs(matrix[Matrix4.M22]) * mesh.halfExtents.z;
            result.ext(corner.x - x, corner.y - y, corner.z - z);
            result.ext(corner.x + x, corner.y + y, corner.z + z);
        }
    }
}
