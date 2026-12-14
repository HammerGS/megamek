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
    private final boolean way, route, sculpt, additive, invert;
    private Coords last;
    private GpuBoardClicks.Pick hover = GpuBoardClicks.Pick.NONE;

    static VulkanEditorStroke begin(BoardSource source, BoardSource.Frame frame, int modifiers, boolean continuous) {
        var state = source.editorState();
        if (state == null || source.editorFilePrompt() != null || continuous && state.tool() == Tool.SELECT) {
            return null;
        }
        if (objectBrush(state)) { return null; }
        return new VulkanEditorStroke(source, frame.boardGeneration(), modifiers, way(state), state.drawsRoutes(),
              state.tool() == Tool.SCULPT);
    }

    private VulkanEditorStroke(BoardSource source, long generation, int modifiers, boolean way, boolean route, boolean sculpt) {
        this.source = source;
        this.generation = generation;
        this.way = way;
        this.route = route;
        this.sculpt = sculpt;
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

    private static Target target(VulkanScene.Picking picking, Ray ray, boolean way) {
        var pointed = picking.pointed(ray);
        var hit = way ? pointed.floor() : pointed.surface();
        if (hit == null || !way && !"ground".equals(hit.receiver())) { return null; }
        var at = hit.coords();
        var point = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance()));
        return new Target(at, (point.x - BoardGeometry.centerX(at)) / BoardGeometry.width(),
              (point.y - BoardGeometry.centerY(at)) / BoardGeometry.height(), point.z, hit.receiver());
    }

    static void preview(BoardSource source, VulkanScene.Picking picking, Ray ray) {
        var state = source.editorState();
        var point = ray != null && state != null && (state.tool() == Tool.PAINT || state.tool() == Tool.ERASE)
              && !objectBrush(state) ? target(picking, ray, way(state)) : null;
        if (point == null) { source.editorHover(null, 0, 0, null); }
        else { point.publish(source); }
    }

    GpuBoardClicks.Pick hover() { return hover; }

    void sample(VulkanScene.Picking picking, Ray ray) {
        var point = target(picking, ray, way);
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

    void finish(boolean interrupted) {
        if (last == null) { return; }
        if (interrupted && route) { source.cancelEditorStroke(); }
        else { source.endEditorStroke(); }
    }
}
