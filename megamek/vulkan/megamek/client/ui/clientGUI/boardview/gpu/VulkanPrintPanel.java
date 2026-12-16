/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.MegaMek;
import megamek.client.ui.Messages;
import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.design.HudFonts;
import megamek.client.ui.design.HudPalette;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.ui.Button;
import org.megamek.render.ui.Frame;
import org.megamek.render.ui.Label;
import org.megamek.render.ui.Panel;
import org.megamek.render.ui.TextBlock;
import org.megamek.render.vulkan.VulkanUi;

/** A non-modal progress card over the printable board area. A press belongs to just one print job. */
final class VulkanPrintPanel {
    final GpuBoardPrint job;
    final Button.Pointer pointer = new Button.Pointer();
    private float left, top, scale;
    private Panel card;
    private Button cancel;
    private VulkanProgressMeter meter;
    private GpuBoardPrint.Progress shown;

    VulkanPrintPanel(GpuBoardPrint job) {
        this.job = job;
    }

    boolean contains(float x, float y) {
        return card != null && card.contains(x - left, y - top);
    }

    Button buttonAt(float x, float y) {
        return card == null ? null : card.buttonAt(x - left, y - top);
    }

    void clear() {
        pointer.cancel();
        card = null;
        cancel = null;
    }

    void draw(VulkanUi.Layer layer, GlyphAtlas atlas, HudFonts fonts, float center, float bottom, float factor) {
        if (cancel == null || scale != factor) {
            clear();
            scale = factor;
            meter = new VulkanProgressMeter(fonts, scale);
            var caption = atlas.layout(fonts.at(HudFonts.MINI, scale), HudFonts.upper(Messages.getString("Cancel")));
            cancel = new Button(button(caption, false), button(caption, true), job::cancel);
        }
        var progress = job.progress();
        if (card == null || !progress.equals(shown)) {
            layout(atlas, fonts, progress);
            shown = progress;
        }
        left = Math.round(center - card.width() / 2);
        top = Math.round(bottom - card.height());
        card.draw(layer, left, top);
    }

    private void layout(GlyphAtlas atlas, HudFonts fonts, GpuBoardPrint.Progress progress) {
        float width = Math.round(GpuMapHexCard.WIDTH * scale);
        float padding = Math.round(16 * scale);
        float room = width - 2 * padding;
        var hint = hint(atlas, fonts, room);
        float height = Math.round(94 * scale + hint.height());
        card = new Panel(width, height, HudPalette.PANEL);
        card.add(new Frame(width, height, Math.max(1, Math.round(2 * scale)), Math.round(13 * scale),
              HudPalette.RAIL, HudPalette.CORNER), 0, 0);
        var name = HudFonts.upper(Messages.getString("CommonMenuBar.PrintMenu"));
        var title = new Label(atlas.layout(fonts.at(HudFonts.TITLE, scale), name), HudPalette.TEXT,
              room - cancel.width() - 8 * scale);
        card.label(title, padding, Math.round(32 * scale));
        card.add(cancel, width - padding - cancel.width(), Math.round(13 * scale));
        card.add(meter.layout(atlas, room, progress.step(), progress.done()), padding, Math.round(47 * scale));
        card.add(hint, padding, Math.round(77 * scale));
    }

    private TextBlock hint(GlyphAtlas atlas, HudFonts fonts, float room) {
        var tokens = DesignTokens.shipped();
        var presentation = DesignTokens.Presentation.GAME;
        var overline = tokens.roleStyle("overline");
        var face = tokens.condensed("overline", presentation) ? HudFonts.Face.CONDENSED_MEDIUM : HudFonts.Face.MEDIUM;
        var style = new HudFonts.Style(face, overline.size(), overline.tracking(tokens.upperCase("overline", presentation)));
        var hint = tokens.cased("overline", presentation, Messages.getString("GpuBoard.print.hint"),
              MegaMek.getMMOptions().getLocale());
        return new TextBlock(atlas, fonts.at(style, scale), hint, room,
              tokens.color("text.muted", DesignTokens.Mode.DARK), false);
    }

    private Panel button(GlyphAtlas.Run text, boolean over) {
        float width = Math.round(text.width() + 18 * scale);
        float height = Math.round(26 * scale);
        float edge = Math.max(1, Math.round(scale));
        int stroke = over ? HudPalette.HOVER : HudPalette.QUIET;
        var panel = new Panel(width, height, over ? 0x0AFFFFFF : 0x03FFFFFF);
        var horizontal = new Panel(width - 2 * edge, edge, stroke);
        var vertical = new Panel(edge, height - 2 * edge, stroke);
        panel.add(horizontal, edge, 0);
        panel.add(horizontal, edge, height - edge);
        panel.add(vertical, 0, edge);
        panel.add(vertical, width - edge, edge);
        var label = new Label(text, over ? 0xFFFFFFFF : HudPalette.ACCENT, width - 2 * edge);
        panel.add(label, Math.round((width - label.width()) / 2), (height - label.height()) / 2);
        return panel;
    }
}
