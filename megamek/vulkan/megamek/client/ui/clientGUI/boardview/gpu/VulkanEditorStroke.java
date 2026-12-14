/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.event.InputEvent;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.client.ui.boardeditor.BoardEditorSession.Tool;
import megamek.common.board.Coords;

/** A ground gesture belongs to the document that received the press, even across terrain installations. */
final class VulkanEditorStroke {
    private final BoardSource source;
    private final long generation;
    private final boolean way, route, sculpt, additive, invert;
    private Coords last;

    static VulkanEditorStroke begin(BoardSource source, BoardSource.Frame frame, int modifiers, boolean continuous) {
        var state = source.editorState();
        if (state == null || source.editorFilePrompt() != null || continuous && state.tool() == Tool.SELECT) {
            return null;
        }
        boolean way = state.activeBrush().way() && (state.tool() == Tool.PAINT || state.tool() == Tool.ERASE);
        // Placing an object requires its support picker.
        if (!way && state.tool() == Tool.PAINT && state.activeBrush().object() != null) { return null; }
        return new VulkanEditorStroke(source, frame.boardGeneration(), modifiers, way, state.drawsRoutes(),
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

    void sample(VulkanScene.Picking picking, Ray ray) {
        var pointed = picking.pointed(ray);
        var hit = way ? pointed.floor() : pointed.surface();
        if (hit == null || !way && !"ground".equals(hit.receiver())) { return; }
        var at = hit.coords();
        // Sculpt interpolates skipped hexes on the document thread. Keep turns, even within a single event poll.
        if (sculpt && at.equals(last)) { return; }
        var point = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance()));
        double x = (point.x - BoardGeometry.centerX(at)) / BoardGeometry.width();
        double y = (point.y - BoardGeometry.centerY(at)) / BoardGeometry.height();
        if (route) { source.setHover(at); }
        source.editorHover(at, x, y, hit.receiver());
        source.editorPointer(at, x, y, last != null, null, additive, hit.receiver(), invert, generation);
        last = at;
    }

    boolean drawingRoute() { return route; }

    void finish(boolean interrupted) {
        if (last == null) { return; }
        if (interrupted && route) { source.cancelEditorStroke(); }
        else { source.endEditorStroke(); }
    }
}
