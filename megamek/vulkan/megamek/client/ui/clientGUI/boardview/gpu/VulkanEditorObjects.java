/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.client.ui.boardeditor.BoardEditorSession.Selection;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.OrientedBoundingBox;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/** Editor-only links from the installed pick triangles to the document objects that own them. */
final class VulkanEditorObjects {
    record Item(Coords owner, BoardDecoration object, BoardEditorGeometry.ObjectShape geometry, VulkanLod.Group detail) {
        Selection selection() { return new Selection(owner, object.id()); }
        boolean shown() { return geometry.shown() && (detail == null || !detail.hidden); }

        boolean contains(Ray ray) {
            if (geometry.decal() || !shown()) { return false; }
            var box = geometry.outline();
            var local = new Ray(ray.origin, ray.direction).mul(new Matrix4(box.getTransform()).inv());
            return Intersector.intersectRayBoundsFast(local, box.getBounds());
        }
    }

    VulkanSection.Index section;
    Set<String> pinned = Set.of();
    final VulkanEditorInstances instances = new VulkanEditorInstances();
    private final Map<String, Item> items = new LinkedHashMap<>();
    private final Map<VulkanBuildingPick, Item> owners = new IdentityHashMap<>();
    private final List<Paint> paint = new ArrayList<>();
    private final Map<Coords, List<BoardEditorGeometry.ObjectShape>> byHex = new HashMap<>();
    private List<VulkanBuildingPick> plants = List.of();
    private List<VulkanBuildingPick.Group> plantGroups = List.of();

    private BoardScene shown;
    private Motion motion;

    BoardScene shown(BoardScene installed) { return shown == null ? installed : shown; }

    /** A mixed group with paint or an unavailable model still needs the ordinary incremental rebuild. */
    boolean canMove(List<Selection> selected) {
        for (int i = 0; i < selected.size(); i++) {
            String id = selected.get(i).object();
            if (!items.containsKey(id) || !instances.contains(id)) { return false; }
        }
        return !selected.isEmpty();
    }

    List<VulkanBuildingPick> parts(VulkanScene.Picking picking) {
        return motion == null ? picking.buildings() : motion.parts;
    }

    List<VulkanBuildingPick.Group> groups(VulkanScene.Picking picking) {
        return motion == null ? picking.structures() : motion.groups;
    }

    /** Resolve a new publication once. Unchanged tiles and ordinary camera frames do no placement work. */
    void preview(VulkanScene.Picking picking, BoardScene next) {
        var installed = picking.scene();
        if (next == null || next.width() != installed.width() || next.height() != installed.height()) { return; }
        var previous = shown(installed);
        shown = next;
        if (items.isEmpty() || previous.tiles() == next.tiles()) { return; }
        var changes = BoardEditorGeometry.changedPlacements(previous.tiles(), next.tiles());
        picking.settings().run(() -> changes.forEach((id, placement) -> {
            if (!items.containsKey(id) || !instances.contains(id)) { return; }
            if (motion == null) { motion = new Motion(picking); }
            motion.move(id, placement);
        }));
    }

    private static Matrix4 buildingFrame(Coords at, BoardDecoration object, double base) {
        float scale = BoardGeometry.hexScale();
        return new Matrix4().setToScaling(scale, scale, scale).mul(GpuAuthoredBuilding.frame(at, object, base));
    }

    /** Pick and draw the same borrowed meshes. Workers reading the installed support triangles never see edits. */
    private final class Motion {
        private record Part(int index, VulkanBuildingPick.Group group) { }

        private final VulkanScene.Picking picking;
        private final Map<Coords, List<VulkanBuildingPick>> supports;
        private final Map<String, List<Part>> pieces = new HashMap<>();
        private final List<VulkanBuildingPick> parts;
        private final List<VulkanBuildingPick.Group> groups;

        Motion(VulkanScene.Picking picking) {
            this.picking = picking;
            supports = VulkanProps.supports(picking.buildings());
            parts = new ArrayList<>(picking.buildings());
            groups = VulkanBuildingPick.groups(parts);
            for (var group : groups) {
                for (int i = group.first(); i < group.end(); i++) {
                    var item = owners.get(parts.get(i));
                    if (item != null) {
                        pieces.computeIfAbsent(item.object().id(), ignored -> new ArrayList<>()).add(new Part(i, group));
                    }
                }
            }
        }

        void move(String id, BoardEditorGeometry.Placement placement) {
            var affected = pieces.get(id);
            if (affected == null) { return; }
            var base = owners.get(picking.buildings().get(affected.getFirst().index()));
            var old = base.object();
            var owner = placement == null ? base.owner() : placement.coords();
            var object = placement == null ? old : placement.feature().decoration();
            if (!old.asset().equals(object.asset()) || old.levels() != object.levels()
                  || !old.colours().equals(object.colours()) || !old.billboard().equals(object.billboard())) { return; }
            var initial = base.geometry().outline();
            var pose = initial.getTransform();
            if (placement != null) {
                var feature = placement.feature();
                if (BoardRail.route(feature)) { return; }
                pose = GpuAuthoredBuilding.supports(feature) ? buildingFrame(owner, object, feature.elevation())
                      : VulkanProps.pose(picking.scene(), owner, feature, picking.surfaces(), picking.bridges(), supports);
                if (pose == null) { return; }
            }
            var current = items.get(id);
            if (owner.equals(current.owner()) && object.equals(current.object())
                  && java.util.Arrays.equals(pose.val, current.geometry().outline().getTransform().val)) { return; }
            boolean reset = owner.equals(base.owner()) && object.equals(old)
                  && java.util.Arrays.equals(pose.val, initial.getTransform().val);
            var delta = reset ? null : new Matrix4(pose).mul(new Matrix4(initial.getTransform()).inv());
            instances.move(id, delta, VulkanScene.id(picking.scene(), owner));
            var bounds = new BoundingBox().inf();
            var anchor = pose.getTranslation(new Vector3());
            var item = reset ? base : new Item(owner, object, new BoardEditorGeometry.ObjectShape(id, bounds,
                  new OrientedBoundingBox(initial.getBounds(), pose), anchor.z / BoardGeometry.level(), anchor,
                  object.placement(), true, false), base.detail());
            for (var piece : affected) {
                var original = picking.buildings().get(piece.index());
                var previous = parts.get(piece.index());
                if (previous != original) { owners.remove(previous); }
                var next = reset ? original : new VulkanBuildingPick(owner, new Matrix4(delta).mul(original.transform()),
                      original.receiver(), new BoundingBox(original.bounds()).mul(delta), original.shell(),
                      original.roof(), null, original.terrainOwned(), original.detail());
                parts.set(piece.index(), next);
                owners.put(next, item);
                bounds.ext(next.bounds());
                var group = piece.group();
                // The broad phase also covers any other parts sharing this group.
                group.bounds().ext(next.bounds());
            }
            byHex.get(current.owner()).remove(current.geometry());
            add(item);
        }
    }

    /** The nearer of {@code surface} and a terrain plant on the ray. Board picking looks through these crowns. */
    BoardGeometry.Hit plant(VulkanScene.Picking picking, Ray ray, BoardGeometry.Hit surface) {
        var nearest = surface;
        for (var group : plantGroups) {
            nearest = group.pick(picking.scene(), plants, ray, VulkanBuildingPick.Query.IMPACT, nearest, null);
        }
        return nearest;
    }

    Item get(String id) { return items.get(id); }

    List<BoardEditorGeometry.ObjectShape> at(Coords at) { return byHex.getOrDefault(at, List.of()); }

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
            return new Item(stamp.owner(), object, new BoardEditorGeometry.ObjectShape(object.id(), world, outline,
                  anchor.z / BoardGeometry.level(), anchor, object.placement(), true, true), null);
        }
    }

    /** Intersect only what the side camera shows. Empty corners of an object's box remain clickable. */
    BoardEditorGeometry.SectionHit sectionHit(VulkanScene.Picking picking, Coords at, Ray ray, String isolate) {
        var scene = picking.scene();
        if (scene.tile(at) == null) { return null; }
        BoardEditorGeometry.SectionHit result = null;
        float nearest = Float.POSITIVE_INFINITY;
        if (isolate.isEmpty()) {
            var ground = BoardGeometry.hit(scene, ray, List.of(scene.tile(at)), picking.floor(), picking.surfaces()::get);
            if (ground != null) {
                nearest = ground.distance();
                result = new BoardEditorGeometry.SectionHit("", "ground");
            }
            var span = picking.bridges().get(at);
            float distance = span == null ? Float.POSITIVE_INFINITY : span.hit(ray);
            if (distance < nearest) {
                nearest = distance;
                result = new BoardEditorGeometry.SectionHit("", "bridge");
            }
        }
        var inverse = new Matrix4();
        var local = new Ray();
        var point = new Vector3();
        var parts = parts(picking);
        for (var group : groups(picking)) {
            if (!Intersector.intersectRayBoundsFast(ray, group.bounds())) { continue; }
            for (int i = group.first(); i < group.end(); i++) {
                var part = parts.get(i);
                if (!part.owner().equals(at)) { continue; }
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
                result = new BoardEditorGeometry.SectionHit(id, component);
            }
        }
        // Each plant group holds one hex's plants.
        for (var group : isolate.isEmpty() ? plantGroups : List.<VulkanBuildingPick.Group>of()) {
            if (!plants.get(group.first()).owner().equals(at)) { continue; }
            var plant = group.pick(scene, plants, ray, VulkanBuildingPick.Query.IMPACT, null, null);
            if (plant != null && plant.distance() < nearest) {
                nearest = plant.distance();
                result = new BoardEditorGeometry.SectionHit("", "vegetation");
            }
        }
        for (var decal : paint) {
            String id = decal.stamp.object().id();
            if (!decal.stamp.owner().equals(at) || !isolate.isEmpty() && !id.equals(isolate)
                  || !Intersector.intersectRayBoundsFast(ray, decal.world)) { continue; }
            float t = Intersector.meshDistance(ray, decal.points);
            if (Float.isFinite(t) && t * t <= nearest) {
                nearest = t * t;
                result = new BoardEditorGeometry.SectionHit(id, "");
            }
        }
        return result;
    }

    Item nearest(Ray ray, VulkanBuildingPick part, BoardGeometry.Hit support) {
        Item closest = owners.get(part);
        float distance = support == null ? Float.POSITIVE_INFINITY : (float) Math.sqrt(support.distance());
        for (var decal : paint) {
            if (!Intersector.intersectRayBoundsFast(ray, decal.world)) { continue; }
            float depth = Intersector.meshDistance(ray, decal.points);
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
                for (int i = 0; i < xyz.length; i += mesh.stride()) {
                    local.ext(p.set(xyz[i], xyz[i + 1], xyz[i + 2]).mul(toLocal));
                }
            }

            Item item() {
                var anchor = transform.getTranslation(new Vector3());
                return new Item(owner, object, new BoardEditorGeometry.ObjectShape(object.id(), world,
                      new OrientedBoundingBox(local, transform), anchor.z / BoardGeometry.level(), anchor,
                      object.placement(), true, false), parts.isEmpty() ? null : parts.getFirst().detail());
            }
        }

        private final Map<String, ObjectParts> parts = new LinkedHashMap<>();
        private final Map<VulkanFlags.Flag, ObjectParts> flags = new IdentityHashMap<>();
        private final Map<BoardDecals.Stamp, Paint> paint = new java.util.TreeMap<>(BoardDecals.ORDER);
        private final List<VulkanBuildingPick> plants = new ArrayList<>();
        private ObjectParts current;
        boolean route;
        String authored;
        final List<String> identifiers = new ArrayList<>();

        int identifier() {
            return identifier(current);
        }

        int cloth(VulkanFlags.Flag flag) { return identifier(flags.get(flag)); }

        private int identifier(ObjectParts parts) {
            String id = parts == null ? authored : parts.object.id();
            if (id == null) { return 0; }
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
            var pose = buildingFrame(layout.anchor(), layout.object(), layout.base());
            begin(layout.anchor(), layout.object(), pose);
            include(part, null);
            end();
        }

        void plant(VulkanBuildingPick part) { plants.add(part); }

        void flag(VulkanFlags.Flag flag) {
            if (current != null) { flags.put(flag, current); }
        }

        void cloth(VulkanFlags.Flag flag, VulkanBuildingPick part) {
            var owner = flags.get(flag);
            if (owner != null) { owner.include(part, null); }
        }

        void end() {
            current = null;
            authored = null;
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
            result.plants = List.copyOf(plants);
            result.plantGroups = VulkanBuildingPick.groups(result.plants);
            return result;
        }
    }
}
