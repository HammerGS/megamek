/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** The joints of one rigid unit, in parent-first order. Placement is separate from the model-space transforms. */
final class UnitPose {
    final Matrix4 transform;
    final List<UnitRig> rigs;
    private final List<Joint> joints = new ArrayList<>();
    private final Map<String, Joint> named = new HashMap<>();

    /** Visibility stays live while the geometry and finish are read once when packing a model. */
    interface Part {
        boolean enabled();
        void enabled(boolean shown);
        void remove();
        void wreck();
        void lamp(boolean lit);
        boolean drawn();
        String material();
        UnitGeometry.Finish finish();
        UnitGeometry geometry(UnitGeometry.Readback readback);
        default UnitGeometry geometry() { return geometry(null); }
        int first();
        int count();
        void extend(BoundingBox bounds, Vector3 corner, Matrix4 frame);
    }

    UnitPose(Matrix4 transform, List<UnitRig> rigs) {
        this.transform = transform;
        this.rigs = rigs;
    }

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

        /** First joint after this subtree. */
        int after() { return end; }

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

        /** An emitter follows the active level of detail, even when its tiny housing is hidden by distance. */
        boolean emits() {
            for (int i = first; i < end;) {
                var joint = joints.get(i);
                if (joint.parts.isEmpty()) {
                    i++;
                    continue;
                }
                for (var part : joint.parts) {
                    if (part.enabled() && !part.material().endsWith(UnitDamageDisplay.WRECKED_SUFFIX)) { return true; }
                }
                // With geometry of its own, a lost mount cannot borrow an intact child's emitter.
                i = joint.end;
            }
            return false;
        }

        Matrix4 world(Matrix4 result) { return result.set(transform).mul(globalTransform); }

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
            for (int i = 0; i < parts.size(); i++) {
                var part = parts.get(i);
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

    /** Visit a location and its own sub-parts. A missing or empty location has no visible damage. */
    boolean forParts(String location, BiConsumer<Joint, Part> operation) {
        boolean whole = "*".equals(location);
        var root = whole ? null : joint(location);
        if (!whole && root == null) { return false; }
        boolean found = false;
        int end = whole ? joints.size() : root.end;
        for (int i = whole ? 0 : root.first; i < end;) {
            var node = joints.get(i);
            if (whole || node == root || UnitDamageDisplay.subPart(location, node.id)) {
                found |= !node.parts.isEmpty();
                for (var part : node.parts) { operation.accept(node, part); }
                i++;
            } else {
                i = node.end;
            }
        }
        return found;
    }

    BoundingBox local(BoundingBox result, Vector3 corner) {
        result.inf();
        for (int i = 0; i < joints.size(); i++) {
            var node = joints.get(i);
            node.extend(result, corner, node.globalTransform);
        }
        if (!result.isValid()) { result.set(Vector3.Zero, Vector3.Zero); }
        return result;
    }

    BoundingBox local() { return local(new BoundingBox(), new Vector3()); }

    BoundingBox world() { return local().mul(transform); }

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
