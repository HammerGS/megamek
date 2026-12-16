/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;

import megamek.client.ui.design.HudFonts;
import megamek.client.ui.design.HudPalette;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.ui.Label;
import org.megamek.render.ui.Panel;
import org.megamek.render.ui.ProgressBar;

/** Shared step caption, percentage and track for loading and printing. */
final class VulkanProgressMeter {
    private final Font caption, value;
    private final float scale;

    VulkanProgressMeter(HudFonts fonts, float scale) {
        this.scale = scale;
        caption = fonts.at(HudFonts.CAPTION, scale);
        value = fonts.at(HudFonts.BUTTON, scale).deriveFont(13 * scale);
    }

    Panel layout(GlyphAtlas atlas, float room, String step, float progress) {
        var panel = new Panel(room, 24 * scale, 0);
        float share = Math.clamp(progress, 0, 1);
        var percent = new Label(atlas.layout(value, (int) (100 * share) + "%"), 0xFFFFFFFF, room);
        var name = new Label(atlas.layout(caption, HudFonts.upper(step)), HudPalette.MUTED,
              room - percent.width() - 4 * scale);
        panel.add(name, 0, (16 * scale - name.height()) / 2);
        panel.add(percent, room - percent.width(), (16 * scale - percent.height()) / 2);
        panel.add(new ProgressBar(room, 4 * scale, share, HudPalette.TRACK, HudPalette.MINT), 0, 20 * scale);
        return panel;
    }
}
