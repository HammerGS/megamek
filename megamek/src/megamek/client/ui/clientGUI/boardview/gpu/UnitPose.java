/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** The joints of one rigid unit, in parent-first order. Placement is separate from the model-space transforms. */
final class UnitPose {
    final Matrix4 transform;
    private final List<Joint> joints = new ArrayList<>();
    private final Map<String, Joint> named = new HashMap<>();

    /** Visibility stays live while the geometry and finish are read once when packing a model. */
    interface Part {
        boolean enabled();
        void enabled(boolean shown);
        boolean drawn();
        String material();
        UnitGeometry.Finish finish();
        UnitGeometry geometry();
        int first();
        int count();
        void extend(BoundingBox bounds, Vector3 corner, Matrix4 frame);
    }

    UnitPose(Matrix4 transform) { this.transform = transform; }

    final class Joint {
        final String id;
        final Joint parent;
        final Vector3 translation, scale;
        final Quaternion rotation;
        final Matrix4 localTransform, globalTransform;
        private final boolean inherit, animated;
        private final int first;
        private int end;
        final List<Part> parts;

        Joint(String id, Joint parent, Vector3 translation, Quaternion rotation, Vector3 scale,
              Matrix4 local, Matrix4 global, boolean inherit, boolean animated, List<Part> parts) {
            this.id = id;
            this.parent = parent;
            this.translation = translation;
            this.rotation = rotation;
            this.scale = scale;
            localTransform = local;
            globalTransform = global;
            this.inherit = inherit;
            this.animated = animated;
            this.parts = parts;
            first = joints.size();
            joints.add(this);
            named.putIfAbsent(id, this);
        }

        /** Descendants of one figure are contiguous, even when a squad uses the same joint names throughout. */
        void finish() { end = joints.size(); }

        Joint child(String name) {
            for (int i = first + 1; i < end; i++) {
                var joint = joints.get(i);
                if (name.equals(joint.id)) { return joint; }
            }
            return null;
        }

        void forParts(Consumer<Part> operation) {
            for (int i = first; i < end; i++) { joints.get(i).parts.forEach(operation); }
        }

        boolean visible() {
            for (int i = first; i < end; i++) {
                for (var part : joints.get(i).parts) {
                    if (part.enabled()) { return true; }
                }
            }
            return false;
        }

        /** Follow the actual vertices when fitting artwork to a fighter's extents, independent of its squadron. */
        BoundingBox meshBounds() {
            var result = new BoundingBox();
            for (int i = first; i < end; i++) {
                var joint = joints.get(i);
                for (var part : joint.parts) {
                    if (part.enabled()) {
                        UnitBounds.extend(result, part.geometry(), part.first(), part.count(), joint.globalTransform);
                    }
                }
            }
            return result;
        }

        BoundingBox bounds() {
            var result = new BoundingBox().inf();
            var corner = new Vector3();
            for (int i = first; i < end; i++) {
                var joint = joints.get(i);
                joint.extend(result, corner, joint.globalTransform);
            }
            return result;
        }

        /** Replace just the root frame, keeping the shapes and local transforms of every limb. */
        BoundingBox bounds(Matrix4 rootFrame) {
            var result = new BoundingBox().inf();
            measure(result, new Vector3(), rootFrame);
            return result;
        }

        private void measure(BoundingBox result, Vector3 corner, Matrix4 frame) {
            extend(result, corner, frame);
            if (first + 1 == end) { return; }
            var childFrame = new Matrix4();
            for (int i = first + 1; i < end;) {
                var child = joints.get(i);
                child.measure(result, corner, child.inherit
                      ? childFrame.set(frame).mul(child.localTransform) : child.localTransform);
                i = child.end;
            }
        }

        private void extend(BoundingBox result, Vector3 corner, Matrix4 frame) {
            for (var part : parts) {
                if (part.enabled()) { part.extend(result, corner, frame); }
            }
        }

        private void update() {
            if (!animated) { localTransform.set(translation, rotation, scale); }
            if (inherit && parent != null) {
                globalTransform.set(parent.globalTransform).mul(localTransform);
            } else {
                globalTransform.set(localTransform);
            }
        }
    }

    List<Joint> joints() { return joints; }

    void forParts(String location, Consumer<Part> operation) {
        if ("*".equals(location)) {
            for (var joint : joints) { joint.parts.forEach(operation); }
            return;
        }
        var root = joint(location);
        if (root == null) { return; }
        root.parts.forEach(operation);
        for (int i = root.first + 1; i < root.end;) {
            var next = joints.get(i);
            if (UnitDamageDisplay.subPart(location, next.id)) {
                next.parts.forEach(operation);
                i++;
            } else {
                i = next.end;
            }
        }
    }

    Joint joint(String name) { return named.get(name); }

    Joint joint(UnitRig rig, String id) {
        if (rig.container() == null) { return joint(id); }
        var container = joint(rig.container());
        return container == null ? null : container.child(id);
    }

    void calculateTransforms() {
        for (int i = 0; i < joints.size(); i++) { joints.get(i).update(); }
    }
}
