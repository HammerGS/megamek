/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import org.megamek.render.vulkan.VulkanUi;

/** Present only the endpoints and rules published by the board source. */
final class VulkanRuler {
    private VulkanRuler() { }

    static String card(RulerModel.Snapshot los) {
        var text = new StringBuilder(GpuLosResult.range(los))
              .append("\tEsc to close\n").append(GpuLosResult.status(los));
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
        if (los.ruler() == null) { return null; }
        var line = BoardRulerGeometry.draw(camera.camera, los.ruler(), scale, (ax, ay, bx, by, width, rgba) ->
              layer.line(ax, height - ay, bx, height - by, width, Integer.rotateRight(rgba, 8)));
        return line == null ? null : new GpuCardPlacement.Line(line.x1(), height - line.y1(), line.x2(),
              height - line.y2(), line.clearance());
    }
}
