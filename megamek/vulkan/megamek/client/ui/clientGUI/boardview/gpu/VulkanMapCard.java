/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.design.HudFonts;
import megamek.client.ui.design.HudPalette;
import megamek.client.ui.gdx.UiDefaults;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.ui.Label;
import org.megamek.render.ui.Panel;
import org.megamek.render.vulkan.VulkanUi;

/** Layout of the map preview's captured two-column card, in framebuffer pixels. */
final class VulkanMapCard {
    private final Font regular, heading;
    private int left, top, width, height;

    VulkanMapCard(Font regular) throws IOException {
        this.regular = regular;
        heading = VulkanBoardUi.face(HudFonts.Face.CONDENSED_MEDIUM.path);
    }

    private record Line(GlyphAtlas.Run name, GlyphAtlas.Run detail) { }

    private static void wrap(List<Line> lines, GlyphAtlas atlas, Font font, String name, GlyphAtlas.Run detail, float room) {
        for (String line : GlyphAtlas.wrap(font, name, room)) {
            lines.add(new Line(atlas.layout(font, line), detail));
            detail = null;
        }
    }

    void draw(VulkanUi.Layer ui, GlyphAtlas atlas, String text, int width, int height, float scale) {
        int right = width - Math.round(GpuBoardHud.GAP * scale);
        int bottom = height - Math.round(GpuBoardHud.GAP * scale);
        left = right - Math.round(GpuMapHexCard.WIDTH * scale);
        int pad = Math.round(14 * scale);
        int room = right - left - 2 * pad;
        var font = regular.deriveFont(12 * scale);
        var small = regular.deriveFont(11.5f * scale);
        var rows = text.split("\n");
        var head = GpuMapHexCard.cells(rows[0]);
        var title = atlas.layout(heading.deriveFont(16 * scale), UiDefaults.upper(head[0]));
        var level = atlas.layout(font, head[1]);
        List<Line> lines = new ArrayList<>();
        for (int i = 1; i < rows.length; i++) {
            var row = GpuMapHexCard.cells(rows[i]);
            var detail = atlas.layout(small, row[1]);
            wrap(lines, atlas, font, row[0], detail, room - Math.min(room * .45f, detail.width()) - 12 * scale);
        }
        float step = 17 * scale;
        top = bottom - Math.round(61 * scale + lines.size() * step);
        this.width = right - left;
        this.height = bottom - top;
        Panel card = new Panel(this.width, this.height, HudPalette.PANEL);
        int split = Math.round(44 * scale);
        card.add(new Panel(this.width, Math.max(1, Math.round(scale)), HudPalette.LINE), 0, split);
        Label name = new Label(title, HudPalette.TEXT, room * .6f);
        int after = pad + Math.round(name.width() + 8 * scale);
        card.label(name, pad, Math.round(29 * scale));
        card.label(new Label(level, HudPalette.MUTED, this.width - pad - after), after, Math.round(28 * scale));
        float baseline = split + 20 * scale;
        for (var line : lines) {
            card.label(new Label(line.name, HudPalette.TEXT, room), pad, baseline);
            if (line.detail != null) {
                Label detail = new Label(line.detail, HudPalette.MUTED, room * .45f);
                card.label(detail, this.width - pad - Math.round(detail.width()), baseline);
            }
            baseline += step;
        }
        card.draw(ui, left, top);
    }

    /** Shift the retained panel away from a measurement without rebuilding or uploading its text. */
    void avoid(VulkanUi.Layer ui, GpuCardPlacement.Line line, int windowWidth, int windowHeight) {
        if (line == null || !line.overlaps(left, top, width, height)) {
            ui.offset(0, 0);
            return;
        }
        int gap = windowWidth - left - width;
        if (line.overlaps(gap, top, width, height)) {
            int bottomGap = windowHeight - top - height;
            ui.offset(0, bottomGap - top);
        }
        else { ui.offset(gap - left, 0); }
    }
}
