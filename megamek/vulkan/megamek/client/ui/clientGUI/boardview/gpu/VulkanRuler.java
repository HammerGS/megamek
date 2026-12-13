/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.math.Vector2;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import org.megamek.render.vulkan.VulkanUi;

/** Present only the endpoints and rules published by the board source. */
final class VulkanRuler {
    private static final int OUTLINE = 0xe6101419;

    private VulkanRuler() { }

    static String card(RulerModel.Snapshot los) {
        var text = new StringBuilder(GpuLosResult.range(los)).append("\tEsc to close\n").append(GpuLosResult.status(los));
        endpoint(text, "From ", los.start(), los.forward());
        endpoint(text, "To ", los.end(), los.reverse());
        if (!los.modifierSummary().isBlank()) { text.append('\n').append(los.modifierSummary()); }
        return text.toString();
    }

    private static void endpoint(StringBuilder text, String label, RulerModel.Endpoint point, String result) {
        if (point == null) { return; }
        text.append('\n').append(label).append(point.coords().getBoardNum()).append("  ").append(point.name())
              .append('\t').append(point.heightLabel()).append(' ').append(point.height());
        if (!result.isBlank()) { text.append('\n').append(result); }
    }

    static GpuCardPlacement.Line draw(VulkanUi.Layer layer, BoardCamera camera, RulerModel.Snapshot los,
          int height, float scale) {
        var line = los.ruler();
        if (line == null) { return null; }
        var a = BoardCamera.project(camera.camera, BoardGeometry.center(line.start(), line.startHeight()));
        var b = line.end() == null ? null
              : BoardCamera.project(camera.camera, BoardGeometry.center(line.end(), line.endHeight()));
        if (a != null && b != null) {
            float x = (a.x + b.x) * .5f, y = height - (a.y + b.y) * .5f;
            layer.line(a.x, height - a.y, b.x, height - b.y, 5 * scale, OUTLINE);
            layer.line(a.x, height - a.y, x, y, 3 * scale, line.startArgb());
            layer.line(x, y, b.x, height - b.y, 3 * scale, line.endArgb());
        }
        marker(layer, a, line.startArgb(), height, scale);
        marker(layer, b, line.endArgb(), height, scale);
        if (a == null && b == null) { return null; }
        if (a == null) { a = b; }
        if (b == null) { b = a; }
        return new GpuCardPlacement.Line(a.x, height - a.y, b.x, height - b.y, 12 * scale);
    }

    private static void marker(VulkanUi.Layer layer, Vector2 point, int color, int height, float scale) {
        if (point == null) { return; }
        float x = point.x, y = height - point.y;
        layer.rectangle(x - 6 * scale, y - 6 * scale, 12 * scale, 12 * scale, OUTLINE);
        layer.rectangle(x - 4 * scale, y - 4 * scale, 8 * scale, 8 * scale, color);
    }
}
