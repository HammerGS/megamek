/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.design.HudFonts;
import megamek.client.ui.design.HudPalette;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.ui.Frame;
import org.megamek.render.ui.Label;
import org.megamek.render.ui.Panel;
import org.megamek.render.vulkan.VulkanUi;

/** Layout of the map preview's captured two-column card, in framebuffer pixels. */
final class VulkanMapCard {
    private final HudFonts fonts;
    private final boolean framed;
    private int left, top, width, height;

    VulkanMapCard(HudFonts fonts, boolean framed) {
        this.fonts = fonts;
        this.framed = framed;
    }

    int left() { return left; }
    int bottom() { return top + height; }
    int width() { return width; }
    int height() { return height; }

    private record Line(GlyphAtlas.Run name, GlyphAtlas.Run detail) { }

    private static void wrap(List<Line> lines, GlyphAtlas atlas, Font font, String name, GlyphAtlas.Run detail, float room) {
        for (String line : atlas.wrap(font, name, room)) {
            lines.add(new Line(atlas.layout(font, line), detail));
            detail = null;
        }
    }

    void draw(VulkanUi.Layer ui, GlyphAtlas atlas, String text, int width, int height, float scale) {
        int margin = Math.round(GpuBoardHud.GAP * scale);
        int bottom = height - margin;
        int right = width - margin;
        left = Math.max(margin, right - Math.round(GpuMapHexCard.WIDTH * scale));
        int inset = framed ? Math.round(2 * scale) : 0;
        int pad = inset + Math.round(14 * scale);
        int room = right - left - 2 * pad;
        var font = fonts.face(HudFonts.Face.REGULAR.path).deriveFont(12 * scale);
        var small = fonts.at(HudFonts.SMALL, scale);
        var rows = text.split("\n");
        var head = GpuMapSource.cardCells(rows[0]);
        var heading = framed ? fonts.at(HudFonts.TITLE, scale)
              : fonts.face(HudFonts.Face.CONDENSED_MEDIUM.path).deriveFont(16 * scale);
        var title = atlas.layout(heading, HudFonts.upper(head[0]));
        var level = atlas.layout(framed ? fonts.face(HudFonts.Face.MEDIUM.path).deriveFont(12 * scale) : font, head[1]);
        List<Line> lines = new ArrayList<>();
        for (int i = 1; i < rows.length; i++) {
            var row = GpuMapSource.cardCells(rows[i]);
            var detail = atlas.layout(small, row[1]);
            wrap(lines, atlas, font, row[0], detail, room - Math.min(room * .45f, detail.width()) - 12 * scale);
        }
        // The interactive panel has 15-unit rows. A wrapped label continues on its 14-unit line height.
        int continuations = framed ? lines.size() - (rows.length - 1) : 0;
        float step = (framed ? 15 : 17) * scale;
        top = bottom - 2 * inset - Math.round((61 - continuations) * scale + lines.size() * step);
        this.width = right - left;
        this.height = bottom - top;
        Panel card = new Panel(this.width, this.height, HudPalette.PANEL);
        if (framed) {
            card.add(new Frame(this.width, this.height, Math.max(1, inset), Math.round(13 * scale),
                  HudPalette.RAIL, HudPalette.CORNER), 0, 0);
        }
        int split = inset + Math.round(44 * scale);
        card.add(new Panel(this.width - 2 * inset, Math.max(1, Math.round(scale)), HudPalette.LINE), inset, split);
        Label name = new Label(title, HudPalette.TEXT, room * .6f);
        int after = pad + Math.round(name.width() + 8 * scale);
        card.label(name, pad, inset + Math.round(29 * scale));
        card.label(new Label(level, HudPalette.MUTED, this.width - pad - after), after, inset + Math.round(28 * scale));
        float baseline = split + (framed ? 19 : 20) * scale;
        for (var line : lines) {
            if (framed && line.detail == null) { baseline -= scale; }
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
