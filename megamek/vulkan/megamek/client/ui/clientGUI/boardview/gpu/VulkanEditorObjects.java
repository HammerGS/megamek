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

    private final Map<String, Item> items = new LinkedHashMap<>();
    private final Map<VulkanBuildingPick, Item> owners = new IdentityHashMap<>();
    private final Map<Coords, List<GpuTerrain.EditorObject>> byHex = new HashMap<>();

    Item get(String id) { return items.get(id); }
    Item owner(VulkanBuildingPick part) { return owners.get(part); }

    List<GpuTerrain.EditorObject> at(Coords at) { return byHex.getOrDefault(at, List.of()); }

    private void add(Item item) {
        items.put(item.object().id(), item);
        byHex.computeIfAbsent(item.owner(), ignored -> new ArrayList<>()).add(item.geometry());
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
        private ObjectParts current;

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

        void end() { current = null; }

        VulkanEditorObjects build() {
            var result = new VulkanEditorObjects();
            for (var group : parts.values()) {
                if (!group.local.isValid()) { continue; }
                var item = group.item();
                result.add(item);
                for (var part : group.parts) { result.owners.put(part, item); }
            }
            return result;
        }
    }
}
