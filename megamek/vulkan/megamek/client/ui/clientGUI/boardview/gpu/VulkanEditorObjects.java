/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.OrientedBoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import megamek.client.ui.boardeditor.BoardEditorSession.Selection;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;

/** Editor-only links from the installed pick triangles to the document objects that own them. */
final class VulkanEditorObjects {
    record Item(Coords owner, BoardDecoration object, GpuTerrain.EditorObject geometry) {
        Selection selection() { return new Selection(owner, object.id()); }

        boolean contains(Ray ray) {
            if (geometry.decal()) { return false; }
            var box = geometry.outline();
            var local = new Ray(ray.origin, ray.direction).mul(new Matrix4(box.getTransform()).inv());
            return Intersector.intersectRayBoundsFast(local, box.getBounds());
        }
    }

    VulkanSection.Index section;
    final VulkanEditorInstances instances = new VulkanEditorInstances();
    private final Map<String, Item> items = new LinkedHashMap<>();
    private final Map<VulkanBuildingPick, Item> owners = new IdentityHashMap<>();
    private final List<Paint> paint = new ArrayList<>();
    private final Map<Coords, List<GpuTerrain.EditorObject>> byHex = new HashMap<>();

    Item get(String id) { return items.get(id); }

    List<GpuTerrain.EditorObject> at(Coords at) { return byHex.getOrDefault(at, List.of()); }

    private void add(Item item) {
        items.put(item.object().id(), item);
        byHex.computeIfAbsent(item.owner(), ignored -> new ArrayList<>()).add(item.geometry());
    }

    /** Editor paint retains only the clipped triangles. It never becomes a game obstacle or a placement support. */
    private static final class Paint {
        final BoardDecals.Stamp stamp;
        final Vector3 anchor;
        final List<Vector3> points = new ArrayList<>();
        final BoundingBox world = new BoundingBox().inf();

        Paint(BoardDecals.Stamp stamp) {
            this.stamp = stamp;
            var object = stamp.object();
            anchor = new Vector3(BoardGeometry.centerX(stamp.owner()) + (float) object.x() * BoardGeometry.width(),
                  BoardGeometry.centerY(stamp.owner()) + (float) object.y() * BoardGeometry.height(), Float.NEGATIVE_INFINITY);
        }

        void add(List<BoardSurface.Face> faces) {
            for (var face : faces) {
                for (var corner : List.of(face.a(), face.b(), face.c())) {
                    var point = new Vector3(corner).add(0, 0, BoardDecals.paintLift());
                    points.add(point);
                    world.ext(point);
                }
                anchor.z = Math.max(anchor.z, face.height(anchor.x, anchor.y));
            }
        }

        Item item() {
            var object = stamp.object();
            if (!Float.isFinite(anchor.z)) { anchor.z = world.min.z; }
            // The projected basis also fits clipped, mirrored and tilted stamps that span multiple chunks.
            var uv = BoardDecals.paintUv(object);
            var toLocal = new Matrix4();
            toLocal.val[Matrix4.M00] = (float) uv.ux();
            toLocal.val[Matrix4.M01] = (float) uv.uy();
            toLocal.val[Matrix4.M10] = (float) -uv.vx();
            toLocal.val[Matrix4.M11] = (float) -uv.vy();
            toLocal.translate(-anchor.x, -anchor.y, 0);
            var local = new BoundingBox().inf();
            var p = new Vector3();
            for (var point : points) { local.ext(p.set(point).mul(toLocal)); }
            var outline = new OrientedBoundingBox(local, toLocal.inv());
            return new Item(stamp.owner(), object, new GpuTerrain.EditorObject(object.id(), world, outline,
                  anchor.z / BoardGeometry.level(), anchor, object.placement(), true, true));
        }
    }

    /** Intersect only what the side camera shows. Empty corners of an object's box remain clickable. */
    GpuTerrain.EditorSectionHit sectionHit(VulkanScene.Picking picking, Coords at, Ray ray, String isolate) {
        var scene = picking.scene();
        if (scene.tile(at) == null) { return null; }
        GpuTerrain.EditorSectionHit result = null;
        float nearest = Float.POSITIVE_INFINITY;
        if (isolate.isEmpty()) {
            var ground = BoardGeometry.hit(scene, ray, List.of(scene.tile(at)), picking.floor(), picking.surfaces()::get);
            if (ground != null) {
                nearest = ground.distance();
                result = new GpuTerrain.EditorSectionHit("", "ground");
            }
            var span = picking.bridges().get(at);
            float distance = span == null ? Float.POSITIVE_INFINITY : span.hit(ray);
            if (distance < nearest) {
                nearest = distance;
                result = new GpuTerrain.EditorSectionHit("", "bridge");
            }
        }
        var inverse = new Matrix4();
        var local = new Ray();
        var point = new Vector3();
        for (var group : picking.structures()) {
            var parts = picking.buildings();
            if (!parts.get(group.first()).owner().equals(at)
                  || !Intersector.intersectRayBoundsFast(ray, group.bounds())) { continue; }
            for (int i = group.first(); i < group.end(); i++) {
                var part = parts.get(i);
                var owner = owners.get(part);
                String id = owner == null ? "" : owner.object().id();
                if (!isolate.isEmpty() && !isolate.equals(id) || !Intersector.intersectRayBoundsFast(ray, part.bounds())) {
                    continue;
                }
                inverse.set(part.transform()).inv();
                local.origin.set(ray.origin).mul(inverse);
                local.direction.set(ray.direction).rot(inverse).nor();
                float t = part.shell().distance(local);
                if (part.floors() != null) { t = Math.min(t, part.floors().distance(local)); }
                if (!Float.isFinite(t)) { continue; }
                float distance = ray.origin.dst2(local.getEndPoint(point, t).mul(part.transform()));
                if (distance >= nearest) { continue; }
                nearest = distance;
                String component = "industrial".equals(part.receiver()) ? "industry" : part.receiver();
                result = new GpuTerrain.EditorSectionHit(id, component);
            }
        }
        for (var decal : paint) {
            String id = decal.stamp.object().id();
            if (!decal.stamp.owner().equals(at) || !isolate.isEmpty() && !id.equals(isolate)
                  || !Intersector.intersectRayBoundsFast(ray, decal.world)) { continue; }
            float t = VulkanBuildingPick.Faces.distance(ray, null, decal.points);
            if (Float.isFinite(t) && t * t <= nearest) {
                nearest = t * t;
                result = new GpuTerrain.EditorSectionHit(id, "");
            }
        }
        return result;
    }

    Item nearest(Ray ray, VulkanBuildingPick part, BoardGeometry.Hit support) {
        Item closest = owners.get(part);
        float distance = support == null ? Float.POSITIVE_INFINITY : (float) Math.sqrt(support.distance());
        for (var decal : paint) {
            if (!Intersector.intersectRayBoundsFast(ray, decal.world)) { continue; }
            float depth = VulkanBuildingPick.Faces.distance(ray, null, decal.points);
            // Different clips triangulate the same supporting plane differently. Resolve roundoff in painter order.
            if (Float.isFinite(depth) && depth <= distance + 4 * Math.ulp(depth)) {
                distance = Math.min(distance, depth);
                closest = get(decal.stamp.object().id());
            }
        }
        return closest;
    }

    /** A rotated or stretched mesh may already be baked into world coordinates. Recover the
     * local extent from its actual vertices, including every clipped share of an authored building. */
    static final class Builder {
        private static final class ObjectParts {
            final Coords owner;
            final BoardDecoration object;
            final Matrix4 transform;
            final BoundingBox local = new BoundingBox().inf();
            final BoundingBox world = new BoundingBox().inf();
            final List<VulkanBuildingPick> parts = new ArrayList<>();

            ObjectParts(Coords owner, BoardDecoration object, Matrix4 transform) {
                this.owner = owner;
                this.object = object;
                this.transform = new Matrix4(transform);
            }

            void include(VulkanBuildingPick part, BoundingBox model) {
                parts.add(part);
                world.ext(part.bounds());
                // Most repeated props share their model's local coordinates. Only baked meshes need a vertex scan.
                if (model != null && java.util.Arrays.equals(transform.val, part.transform().val)) {
                    local.ext(model);
                    return;
                }
                var toLocal = new Matrix4(transform).inv().mul(part.transform());
                extend(part.shell(), toLocal);
                if (part.floors() != null) { extend(part.floors(), toLocal); }
            }

            private void extend(VulkanBuildingPick.Faces mesh, Matrix4 toLocal) {
                var xyz = mesh.xyz();
                var p = new Vector3();
                for (int i = 0; i < xyz.length; i += 3) {
                    local.ext(p.set(xyz[i], xyz[i + 1], xyz[i + 2]).mul(toLocal));
                }
            }

            Item item() {
                var anchor = transform.getTranslation(new Vector3());
                return new Item(owner, object, new GpuTerrain.EditorObject(object.id(), world,
                      new OrientedBoundingBox(local, transform), anchor.z / BoardGeometry.level(), anchor,
                      object.placement(), true, false));
            }
        }

        private final Map<String, ObjectParts> parts = new LinkedHashMap<>();
        private final Map<VulkanFlags.Flag, ObjectParts> flags = new IdentityHashMap<>();
        private final Map<BoardDecals.Stamp, Paint> paint = new java.util.TreeMap<>(BoardDecals.ORDER);
        private ObjectParts current;
        boolean route;
        final List<String> identifiers = new ArrayList<>();

        int identifier() {
            if (current == null) { return 0; }
            String id = current.object.id();
            if (identifiers.isEmpty() || !identifiers.getLast().equals(id)) { identifiers.add(id); }
            return identifiers.size();
        }

        void paint(BoardDecals.Stamp stamp, List<BoardSurface.Face> faces) {
            paint.computeIfAbsent(stamp, Paint::new).add(faces);
        }

        void begin(Coords at, BoardDecoration object, Matrix4 transform) {
            current = object == null || BoardFeatures.terrainOwned(object) ? null
                  : parts.computeIfAbsent(object.id(), ignored -> new ObjectParts(at, object, transform));
        }

        void include(VulkanBuildingPick part, BoundingBox model) {
            if (current != null) { current.include(part, model); }
        }

        void building(GpuAuthoredBuilding.Layout layout, VulkanBuildingPick part) {
            float scale = BoardGeometry.hexScale();
            var pose = new Matrix4().setToScaling(scale, scale, scale);
            pose.mul(GpuAuthoredBuilding.frame(layout.anchor(), layout.object(), layout.base()));
            begin(layout.anchor(), layout.object(), pose);
            include(part, null);
            end();
        }

        void flag(VulkanFlags.Flag flag) {
            if (current != null) { flags.put(flag, current); }
        }

        void cloth(VulkanFlags.Flag flag, VulkanBuildingPick part) {
            var owner = flags.get(flag);
            if (owner != null) { owner.include(part, null); }
        }

        void end() {
            current = null;
            route = false;
        }

        VulkanEditorObjects build() {
            var result = new VulkanEditorObjects();
            for (var group : parts.values()) {
                if (!group.local.isValid()) { continue; }
                var item = group.item();
                result.add(item);
                for (var part : group.parts) { result.owners.put(part, item); }
            }
            for (var decal : paint.values()) {
                result.add(decal.item());
                result.paint.add(decal);
            }
            return result;
        }
    }
}
