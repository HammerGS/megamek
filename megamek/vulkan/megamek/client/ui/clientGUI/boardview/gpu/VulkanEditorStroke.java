/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.event.InputEvent;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.client.ui.boardeditor.BoardEditorSession.Snapshot;
import megamek.client.ui.boardeditor.BoardEditorSession.Tool;
import megamek.common.board.Coords;
import megamek.common.units.Entity;

/** A ground gesture belongs to the document that received the press, even across terrain installations. */
final class VulkanEditorStroke {
    private final BoardSource source;
    private final long generation;
    private final boolean way, route, sculpt, additive, invert, placement;
    private final Snapshot select;
    private VulkanEditorSelection selection;
    private GpuEditorRotation rotation;
    private double press, sent;
    private Coords last;
    private GpuBoardClicks.Pick hover = GpuBoardClicks.Pick.NONE;

    static VulkanEditorStroke begin(BoardSource source, BoardSource.Frame frame, int modifiers) {
        var state = source.editorState();
        if (state == null || source.editorFilePrompt() != null) { return null; }
        return new VulkanEditorStroke(source, frame.boardGeneration(), modifiers, state);
    }

    private VulkanEditorStroke(BoardSource source, long generation, int modifiers, Snapshot state) {
        this.source = source;
        this.generation = generation;
        select = state.tool() == Tool.SELECT ? state : null;
        way = way(state);
        route = state.drawsRoutes();
        sculpt = state.tool() == Tool.SCULPT;
        placement = objectBrush(state);
        additive = (modifiers & InputEvent.SHIFT_DOWN_MASK) != 0;
        invert = (modifiers & InputEvent.CTRL_DOWN_MASK) != 0;
    }

    private static boolean way(Snapshot state) {
        return state.activeBrush().way() && (state.tool() == Tool.PAINT || state.tool() == Tool.ERASE);
    }

    private static boolean objectBrush(Snapshot state) {
        return state.tool() == Tool.PAINT && !state.activeBrush().way() && state.activeBrush().object() != null;
    }

    /** Use the same receiver and local coordinates for the hover preview and the document event. */
    private record Target(Coords at, double x, double y, float z, String receiver) {
        void publish(BoardSource source) { source.editorHover(at, x, y, receiver); }
    }

    private static Target target(VulkanScene.Picking picking, Ray ray, boolean way, boolean placement) {
        var hit = placement ? picking.placement(ray) : way ? picking.pointed(ray).floor() : picking.pointed(ray).surface();
        if (hit == null) { return null; }
        var at = hit.coords();
        var point = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance()));
        return new Target(at, (point.x - BoardGeometry.centerX(at)) / BoardGeometry.width(),
              (point.y - BoardGeometry.centerY(at)) / BoardGeometry.height(), point.z, hit.receiver());
    }

    static void preview(BoardSource source, VulkanScene.Picking picking, Ray ray) {
        var state = source.editorState();
        var point = ray != null && state != null && (state.tool() == Tool.PAINT || state.tool() == Tool.ERASE)
              ? target(picking, ray, way(state), objectBrush(state)) : null;
        if (point == null) { source.editorHover(null, 0, 0, null); }
        else { point.publish(source); }
    }

    GpuBoardClicks.Pick hover() { return selection == null ? hover : selection.hover(); }

    VulkanEditorSelection marquee() { return selection != null && selection.marquee() ? selection : null; }

    void grab(GpuEditorRotation handle, Ray ray) {
        if (select == null || handle == null) { return; }
        press = handle.angle(ray);
        if (Double.isFinite(press)) { rotation = handle; sent = handle.from(); }
    }

    GpuEditorRotation rotating() { return rotation == null ? null : rotation.rotated(sent); }

    void sample(VulkanScene.Picking picking, Ray ray) {
        if (rotation != null) {
            double angle = rotation.angle(ray);
            if (!Double.isFinite(angle)) { return; }
            double next = Math.round(Math.IEEEremainder(rotation.from() + Math.toDegrees(angle - press), 360));
            if (sent != next) { rotation.turn(source, generation, sent = next); }
            return;
        }
        if (select != null) {
            if (selection == null) {
                selection = new VulkanEditorSelection(source, generation, additive, invert, select, picking, ray);
            } else {
                selection.drag(picking.scene(), ray);
            }
            return;
        }
        var point = target(picking, ray, way, placement);
        if (point == null) {
            hover = GpuBoardClicks.Pick.NONE;
            source.setHover(null);
            source.editorHover(null, 0, 0, null);
            return;
        }
        var at = point.at();
        source.setHover(at);
        hover = new GpuBoardClicks.Pick(at, Entity.NONE, point.z(), true);
        // Sculpt interpolates skipped hexes on the document thread. Keep turns, even within a single event poll.
        if (sculpt && at.equals(last)) { return; }
        point.publish(source);
        source.editorPointer(at, point.x(), point.y(), last != null, null, additive, point.receiver(), invert, generation);
        last = at;
    }

    boolean drawingRoute() { return route; }

    float hexPlane() { return selection == null ? Float.NaN : selection.hexPlane(); }
    boolean draggingObject() { return selection != null && selection.draggingObject(); }

    void finish(boolean interrupted) {
        if (rotation != null) { source.endEditorStroke(); return; }
        if (selection != null) { selection.finish(interrupted); return; }
        if (last == null) { return; }
        if (interrupted && route) { source.cancelEditorStroke(); }
        else { source.endEditorStroke(); }
    }
}
