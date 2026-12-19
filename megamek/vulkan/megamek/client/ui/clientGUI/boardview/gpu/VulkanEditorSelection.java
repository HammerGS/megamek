/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.boardeditor.BoardEditorSession.Selection;
import megamek.client.ui.boardeditor.BoardEditorSession.SelectMode;
import megamek.client.ui.boardeditor.BoardEditorSession.Snapshot;
import megamek.common.board.BuildingVolumes;
import megamek.common.board.Coords;
import megamek.common.units.Entity;

/** Resolve a Select press once. A held grab keeps its anchor plane as new geometry arrives underneath it. */
final class VulkanEditorSelection {
    private final BoardSource source;
    private final long generation;
    private final boolean additive, remove;
    private final Selection item;
    private final String layer;
    private final Selection drill;
    private final boolean grabbed, building;
    private final float plane, offsetX, offsetY;
    private final double startX, startY;
    private boolean moved;
    private GpuBoardClicks.Pick hover = GpuBoardClicks.Pick.NONE;

    VulkanEditorSelection(BoardSource source, long generation, boolean additive, boolean remove,
          Snapshot state, VulkanScene.Picking picking, Ray ray) {
        this.source = source;
        this.generation = generation;
        this.additive = additive;
        this.remove = remove;
        var object = picking.decoration(ray);
        var struck = new VulkanBuildingPick.Struck();
        var ground = picking.hit(ray, struck);
        var surface = picking.objects() == null ? ground : picking.objects().plant(picking, ray, ground);
        var pointed = surface == null ? null : new Selection(surface.coords(), "");
        var selected = state.selection();
        boolean hex = pointed != null && selected.contains(pointed);
        // A selected hex moves as a whole. A click without movement can drill down to its decoration.
        if (hex) {
            drill = object == null ? null : object.selection();
            object = null;
        } else {
            object = selectedOutline(picking, selected, object, ray);
            var tile = surface == null ? null : picking.scene().tile(surface.coords());
            var member = tile == null ? null : tile.cover().reference();
            drill = member != null && object != null && member.id().equals(object.object().id()) ? pointed : null;
        }
        item = object == null ? pointed : object.selection();
        layer = component(surface, struck.part != null);
        building = object != null && BuildingVolumes.of(object.object().asset()).present();
        // A plant takes the layer and the hex. The grab plane and the hover stay on the ground under the pointer.
        Vector3 point = ground == null ? null : ray.getEndPoint(new Vector3(), (float) Math.sqrt(ground.distance()));
        plane = object != null ? object.geometry().anchor().z : point == null ? 0 : point.z;
        var pressed = onPlane(ray);
        grabbed = !additive && !remove && item != null && pressed != null && selected.contains(item);
        float cx = item == null ? 0 : BoardGeometry.centerX(item.coords());
        float cy = item == null ? 0 : BoardGeometry.centerY(item.coords());
        startX = object != null ? object.object().x() : point == null ? 0 : (point.x - cx) / BoardGeometry.width();
        startY = object != null ? object.object().y() : point == null ? 0 : (point.y - cy) / BoardGeometry.height();
        offsetX = pressed == null ? 0 : pressed.x - cx - (object == null ? 0 : (float) startX * BoardGeometry.width());
        offsetY = pressed == null ? 0 : pressed.y - cy - (object == null ? 0 : (float) startY * BoardGeometry.height());
        if (item != null) { hover(item.coords()); }
        if (grabbed) { press(); }
    }

    private static VulkanEditorObjects.Item selectedOutline(VulkanScene.Picking picking, List<Selection> selection,
          VulkanEditorObjects.Item object, Ray ray) {
        if (picking.objects() == null || object != null && selection.contains(object.selection())) { return object; }
        for (var hit : selection) {
            if (hit.object().isEmpty()) { continue; }
            var current = picking.objects().get(hit.object());
            if (current != null && current.contains(ray)) { return current; }
        }
        return object;
    }

    /** A liquid's surface is Water. A model on the ground, a placed object or authored scenery, is its hex's Ground. */
    private static String component(BoardGeometry.Hit hit, boolean model) {
        if (hit == null) { return "ground"; }
        return switch (hit.receiver()) {
            case "industrial" -> "industry";
            case "ground" -> hit.face() == null && !model ? "water" : "ground";
            default -> hit.receiver();
        };
    }

    private Vector3 onPlane(Ray ray) {
        if (Math.abs(ray.direction.z) < .00001f) { return null; }
        return ray.getEndPoint(new Vector3(), (plane - ray.origin.z) / ray.direction.z);
    }

    private void press() {
        source.editorPointer(item.coords(), startX, startY, false, item.object(), additive, layer, generation);
    }

    private void hover(Coords at) {
        source.setHover(at);
        hover = new GpuBoardClicks.Pick(at, Entity.NONE, plane, true);
    }

    GpuBoardClicks.Pick hover() { return hover; }
    boolean marquee() { return !grabbed; }

    /** The original grab plane stays fixed throughout a drag, even when its destination is much lower. */
    float hexPlane() { return grabbed && moved && item.object().isEmpty() ? plane : Float.NaN; }
    boolean draggingObject() { return grabbed && moved && !item.object().isEmpty(); }

    void drag(BoardScene scene, Ray ray) {
        if (!grabbed) { return; }
        var point = onPlane(ray);
        if (point == null) { return; }
        float x = point.x - offsetX, y = point.y - offsetY;
        var target = BoardGeometry.tile(scene, x, y);
        if (target == null && !building) { return; }
        moved = true;
        hover(target == null ? item.coords() : target.coords());
        if (item.object().isEmpty()) {
            source.editorPointer(target.coords(), 0, 0, true, null, false, generation);
        } else {
            var at = item.coords();
            source.editorPointer(at, (x - BoardGeometry.centerX(at)) / BoardGeometry.width(),
                  (y - BoardGeometry.centerY(at)) / BoardGeometry.height(), true, item.object(), false, generation);
        }
    }

    void finish(boolean interrupted) {
        if (!grabbed) {
            if (interrupted || moved) { return; }
            if (remove) {
                if (item != null) { source.editorSelect(List.of(item), SelectMode.REMOVE, generation); }
                return;
            }
            if (item == null) {
                if (!additive) { source.editorCommand(new Command(Action.CLEAR_SELECTION), generation); }
                return;
            }
            press();
        } else if (!interrupted && !moved && drill != null) {
            if (drill.object().isEmpty()) {
                var at = drill.coords();
                source.editorCommand(new Command(Action.SELECT_AT, at.getX() + "," + at.getY(), ""), generation);
                source.editorCommand(new Command(Action.COMPONENT, "", "building"), generation);
            } else {
                source.editorPointer(drill.coords(), 0, 0, false, drill.object(), false, generation);
            }
        }
        source.endEditorStroke();
    }

    /** Project installed object anchors and cell centres in document order. Only a released box changes selection. */
    void box(VulkanScene.Picking picking, BoardCamera camera, int width, int height, int x, int y, int toX, int toY) {
        moved = true;
        var hits = new ArrayList<Selection>();
        int left = Math.min(x, toX), right = Math.max(x, toX), top = Math.min(y, toY), bottom = Math.max(y, toY);
        var p = new Vector3();
        for (var tile : picking.scene().tiles()) {
            var at = tile.coords();
            p.set(BoardGeometry.centerX(at), BoardGeometry.centerY(at), tile.elevation() * BoardGeometry.level());
            if (inside(p.prj(camera.camera.combined), width, height, left, right, top, bottom)) {
                hits.add(new Selection(at, ""));
            }
            if (picking.objects() == null) { continue; }
            for (var object : picking.objects().at(at)) {
                if (picking.objects().get(object.id()).shown() && inside(p.set(object.anchor()).prj(camera.camera.combined),
                      width, height, left, right, top, bottom)) {
                    hits.add(new Selection(at, object.id()));
                }
            }
        }
        var mode = remove ? SelectMode.REMOVE : additive ? SelectMode.ADD : SelectMode.REPLACE;
        source.editorSelect(hits, mode, generation);
    }

    private static boolean inside(Vector3 p, int width, int height, int left, int right, int top, int bottom) {
        float x = (1 + p.x) * .5f * width, y = (1 - p.y) * .5f * height;
        return p.z >= -1 && p.z <= 1 && x >= left && x <= right && y >= top && y <= bottom;
    }
}
