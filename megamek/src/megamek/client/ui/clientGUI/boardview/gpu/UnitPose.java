/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/** The joints of one rigid unit, in parent-first order. Placement is separate from the model-space transforms. */
class UnitPose {
    final Matrix4 transform = new Matrix4();
    final List<Joint> roots = new ArrayList<>();
    List<UnitRig> rigs = List.of();
    private final List<Joint> joints = new ArrayList<>();
    private final Map<String, Joint> named = new HashMap<>();

    /** Each instance owns only visibility and a material reference; cut and imported geometry never change. */
    static final class Part {
        private static final float BURNT = GpuColor.linear(.22f);
        private static final int LAMP = UnitGeometry.Finish.rgb(GpuColor.linear(.8f), GpuColor.linear(.75f),
              GpuColor.linear(.45f));
        final UnitGeometry.Range range;
        private UnitGeometry.Material surface;
        private Joint joint;
        private boolean enabled = true;
        private boolean removed;

        Part(UnitGeometry.Range range, UnitGeometry.Material surface) {
            this.range = range;
            this.surface = surface;
        }

        Part copy() {
            var part = new Part(range, surface);
            part.enabled = enabled;
            part.removed = removed;
            return part;
        }

        boolean enabled() { return enabled; }
        void enabled(boolean shown) { enabled = shown && !removed; }

        /** A lost limb stays detached through animation and LOD switches. Repair creates a fresh instance. */
        void remove() {
            removed = true;
            enabled = false;
        }

        void wreck() {
            if (material().endsWith(UnitDamageDisplay.WRECKED_SUFFIX)) { return; }
            var burnt = new UnitGeometry.Finish(BURNT, BURNT, BURNT, 1, 0, finish().roughness(), finish().metal(),
                  finish().board());
            surface = new UnitGeometry.Material(material() + UnitDamageDisplay.WRECKED_SUFFIX, burnt);
        }

        void lamp(boolean lit) {
            if (!"detail".equals(material())) { return; }
            var f = finish();
            surface = new UnitGeometry.Material(material(), new UnitGeometry.Finish(f.red(), f.green(), f.blue(),
                  f.alpha(), lit ? LAMP : 0, f.roughness(), f.metal(), f.board()));
        }

        boolean drawn() { return enabled && !joint.hidden; }
        UnitGeometry.Material surface() { return surface; }
        String material() { return surface.id(); }
        UnitGeometry.Finish finish() { return surface.finish(); }
        UnitGeometry geometry() { return range.geometry; }
        int first() { return range.first; }
        int count() { return range.count; }
    }

    UnitPose() { }

    /** Copy the mutable rig, sharing every vertex, range and unaltered surface. */
    UnitPose(UnitPose source) {
        transform.set(source.transform);
        rigs = source.rigs;
        for (var root : source.roots) { roots.add(root.copy()); }
        index();
    }

    List<Joint> copyRoots() {
        var copies = new ArrayList<Joint>(roots.size());
        for (var root : roots) { copies.add(root.copy()); }
        return copies;
    }

    /** Called once after assembling a rig, and again only when a casualty loses or shatters parts. */
    final void index() {
        joints.clear();
        named.clear();
        for (var root : roots) { index(root); }
    }

    private void index(Joint joint) {
        joint.owner = this;
        joint.first = joints.size();
        joints.add(joint);
        named.putIfAbsent(joint.id, joint);
        for (var part : joint.parts) { part.joint = joint; }
        for (var child : joint.children) { index(child); }
        joint.end = joints.size();
    }

    static final class Joint {
        String id;
        Joint parent;
        final Vector3 translation = new Vector3();
        final Vector3 scale = new Vector3(1, 1, 1);
        final Quaternion rotation = new Quaternion();
        final Matrix4 localTransform = new Matrix4();
        final Matrix4 globalTransform = new Matrix4();
        boolean animated;
        boolean hidden;
        final List<Part> parts = new ArrayList<>();
        final List<Joint> children = new ArrayList<>();
        private UnitPose owner;
        private int first;
        private int end;

        Joint(String id) { this.id = id; }

        Joint copy() {
            var joint = new Joint(id);
            joint.translation.set(translation);
            joint.rotation.set(rotation);
            joint.scale.set(scale);
            joint.localTransform.set(localTransform);
            joint.globalTransform.set(globalTransform);
            joint.animated = animated;
            for (var part : parts) { joint.parts.add(part.copy()); }
            for (var child : children) { joint.addChild(child.copy()); }
            return joint;
        }

        void addChild(Joint child) {
            child.detach();
            child.parent = this;
            children.add(child);
        }

        void detach() {
            if (parent != null) {
                parent.children.remove(this);
                parent = null;
            }
        }

        /** Descendants of one figure are contiguous even when a squad uses the same joint names. */
        List<Joint> subtree() { return owner.joints.subList(first, end); }

        /** Refresh a joint and only its descendants after a local rotation during contact fitting. */
        void updateSubtree() {
            for (int i = first; i < end; i++) { owner.joints.get(i).update(); }
        }

        /** First joint after this subtree. */
        int after() { return end; }

        Joint child(String name) {
            for (int i = first + 1; i < end; i++) {
                var joint = owner.joints.get(i);
                if (name.equals(joint.id)) { return joint; }
            }
            return null;
        }

        void forParts(Consumer<Part> operation) {
            for (int i = first; i < end; i++) { owner.joints.get(i).parts.forEach(operation); }
        }

        boolean visible() {
            for (int i = first; i < end; i++) {
                for (var part : owner.joints.get(i).parts) {
                    if (part.enabled()) { return true; }
                }
            }
            return false;
        }

        /** An emitter follows the active level of detail, even when its tiny housing is hidden by distance. */
        boolean emits() {
            for (int i = first; i < end;) {
                var joint = owner.joints.get(i);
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

        Matrix4 world(Matrix4 result) { return result.set(owner.transform).mul(globalTransform); }

        /** Follow the actual vertices when fitting artwork to a fighter's extents, independent of its squadron. */
        BoundingBox meshBounds() {
            return owner.meshBounds(first, end);
        }

        BoundingBox bounds() {
            if (owner == null) { return bounds(globalTransform); }
            var result = new BoundingBox().inf();
            var corner = new Vector3();
            for (int i = first; i < end; i++) {
                var node = owner.joints.get(i);
                node.extend(result, corner, node.globalTransform);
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
            if (children.isEmpty()) { return; }
            var childFrame = new Matrix4();
            for (var child : children) {
                child.measure(result, corner, childFrame.set(frame).mul(child.localTransform));
            }
        }

        void extend(BoundingBox result, Vector3 corner, Matrix4 frame) {
            for (int i = 0; i < parts.size(); i++) {
                var part = parts.get(i);
                if (part.enabled()) { UnitBounds.extendPart(result, corner, frame, part.range); }
            }
        }

        private void update() {
            if (!animated) { localTransform.set(translation, rotation, scale); }
            if (parent != null) {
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

    /** Assembly can rename or reparent joints. The published rig uses the flat index for every subsequent lookup. */
    Joint joint(String name) {
        return joints.isEmpty() ? find(roots, name) : named.get(name);
    }

    private static Joint find(List<Joint> roots, String name) {
        for (var node : roots) {
            if (name.equals(node.id)) { return node; }
            var nested = find(node.children, name);
            if (nested != null) { return nested; }
        }
        return null;
    }

    BoundingBox meshBounds() { return meshBounds(0, joints.size()); }

    private BoundingBox meshBounds(int first, int end) {
        var result = new BoundingBox().inf();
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

    Joint joint(UnitRig rig, String id) {
        if (rig.container() == null) { return joint(id); }
        var container = joint(rig.container());
        return container == null ? null : container.child(id);
    }

    private static void update(List<Joint> roots) {
        for (var root : roots) {
            root.update();
            update(root.children);
        }
    }

    void calculateTransforms() {
        if (joints.isEmpty()) { update(roots); }
        for (int i = 0; i < joints.size(); i++) { joints.get(i).update(); }
    }
}
