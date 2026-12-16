/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.common.board.BuildingVolumes;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;

/** World geometry depends on the publication and the drag plane, never on the camera. */
final class VulkanEditorMarks {
    private record Stem(Vector3 anchor, float ground) { }

    private final VulkanShapes marks;
    private final List<Stem> stems = new ArrayList<>();
    private final List<BoardScene.Tile> cells = new ArrayList<>();
    private final List<Vector3> edges = new ArrayList<>();
    private List<BoardEditorSession.Selection> selected = List.of();
    private VulkanScene.Picking picking;
    private List<BoardScene.Tile> footprint;
    private BoardEditorSession.Snapshot previous;
    private int gold, red;
    private float plane;
    private boolean dragging;

    VulkanEditorMarks(VulkanShapes marks) {
        this.marks = marks;
    }

    List<BoardScene.Tile> cells() { return cells; }

    void prepare(VulkanScene.Picking installed, BoardEditorSession.Snapshot state, VulkanEditorStroke stroke) {
        float height = stroke == null ? Float.NaN : stroke.hexPlane();
        boolean held = stroke != null && stroke.draggingObject();
        var document = installed.objects() == null ? installed.scene() : installed.objects().shown(installed.scene());
        if (picking != installed || footprint != document.tiles()) {
            selected = null;
            picking = installed;
            footprint = document.tiles();
        } else if (previous == state && dragging == held && Float.compare(plane, height) == 0) {
            return;
        }
        previous = state;
        plane = height;
        dragging = held;
        stems.clear();
        marks.clear();
        var scene = picking.scene();
        var objects = picking.objects();
        var selection = state.selection();
        structures(document, selection);
        for (int i = 0; i < selection.size(); i++) {
            var item = selection.get(i);
            var at = item.coords();
            if (scene.tile(at) == null) { continue; }
            var destination = state.movePreview().size() == selection.size() ? state.movePreview().get(i) : at;
            if (item.object().isEmpty()) {
                float z = BoardTacticalGeometry.floatingZ(scene, at);
                GpuHexHover.ring(at, z, marks::line);
                var cliff = state.property("cliff_top");
                if (at.equals(state.selected()) && cliff != null) {
                    for (int edge = 0; edge < 6; edge++) {
                        if ((cliff.exits() & 1 << BoardGeometry.edgeDirection(edge)) != 0) {
                            var center = BoardGeometry.center(at, 0);
                            float inset = GpuBattleView.HOVER_HEX_INSET + .05f;
                            var from = BoardGeometry.inset(BoardGeometry.corner(at, 0, edge), center, inset);
                            var to = BoardGeometry.inset(BoardGeometry.corner(at, 0, (edge + 1) % 6), center, inset);
                            marks.line(from.x, from.y, z, to.x, to.y, z, 1);
                        }
                    }
                }
                continue;
            }
            var object = objects == null ? null : objects.get(item.object());
            if (object == null) {
                if (scene.tile(destination) != null) { GpuHexHover.outline(scene, destination, Float.NaN, marks::line); }
                continue;
            }
            var drawn = object.geometry();
            if (dragging) {
                GpuHexHover.projection(scene, destination, drawn.anchorLevel() * BoardGeometry.level(), marks::line);
            }
            var anchor = drawn.anchor();
            float support = GpuEditorGestures.support(scene, at, drawn);
            if (anchor.z > support) { stems.add(new Stem(anchor, support)); }
        }
        for (var at : state.movePreview()) {
            if (scene.tile(at) != null) { GpuHexHover.projection(scene, at, plane, marks::line); }
        }
        for (var tile : cells) {
            GpuHexHover.ring(tile.coords(), (tile.elevation() + .06f) * BoardGeometry.level(), marks::line);
        }
        for (int i = 0; i < edges.size(); i += 3) {
            for (int j = 0; j < 3; j++) {
                var from = edges.get(i + j);
                var to = edges.get(i + (j + 1) % 3);
                marks.line(from.x, from.y, from.z, to.x, to.y, to.z, .55f);
            }
        }
        gold = marks.lineCount();
        for (var tile : cells) {
            float roof = tile.elevation() + tile.cover().height();
            GpuHexHover.ring(tile.coords(), (roof + .06f) * BoardGeometry.level(), marks::line);
        }
        red = marks.lineCount();
        for (var at : state.movePreview()) {
            if (scene.tile(at) == null) { GpuHexHover.ring(at, BoardGeometry.level(), marks::line); }
        }
    }

    void draw(VkCommandBuffer cmd, VulkanTarget target, float[] projection, VulkanShapes tethers) {
        for (var stem : stems) {
            var a = stem.anchor();
            tethers.line(a.x, a.y, a.z, a.x, a.y, stem.ground(), 1);
        }
        if (marks.lineCount() == 0) { return; }
        float faded = GpuBattleView.HOVER_OCCLUDED_ALPHA;
        try (var pass = marks.begin(cmd, target)) {
            pass.lines(marks, projection, 0, gold, .45f, 1, .8f, faded);
            pass.lines(marks, projection, gold, red - gold, 1, .75f, .25f, faded);
            pass.lines(marks, projection, red, marks.lineCount() - red, 1, .3f, .3f, faded);
        }
    }

    /** Resolve a selected building's full footprint only when its selection or installed geometry changes. */
    private void structures(BoardScene scene, List<BoardEditorSession.Selection> selection) {
        if (!selection.equals(selected)) {
            cells.clear();
            edges.clear();
            selected = selection;
            var ids = new HashSet<String>();
            for (var item : selection) {
                if (!item.object().isEmpty()) { ids.add(item.object()); }
            }
            if (!ids.isEmpty()) {
                var drawn = new HashSet<String>();
                for (var tile : scene.tiles()) {
                    var ref = tile.cover().reference();
                    if (ref == null || !ids.contains(ref.id())) { continue; }
                    cells.add(tile);
                    if (drawn.contains(ref.id())) { continue; }
                    var feature = tile.features().stream().filter(GpuAuthoredBuilding::supports).findFirst().orElse(null);
                    if (feature == null) { continue; }
                    drawn.add(ref.id());
                    for (var solid : BuildingVolumes.placed(ref.anchor(), feature.decoration(), feature.elevation())) {
                        for (var face : solid.triangles()) {
                            edges.add(world(face.a()));
                            edges.add(world(face.b()));
                            edges.add(world(face.c()));
                        }
                    }
                }
            }
        }
    }

    private static Vector3 world(BuildingVolumes.Point p) {
        return new Vector3((float) p.x(), (float) p.y(), (float) p.z()).scl(BoardGeometry.hexScale());
    }
}
