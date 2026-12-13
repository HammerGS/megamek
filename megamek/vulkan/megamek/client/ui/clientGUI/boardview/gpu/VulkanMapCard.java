/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static com.badlogic.gdx.graphics.Color.argb8888;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.io.IOException;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Rectangle;
import megamek.client.ui.gdx.UiDefaults;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Layout of the map preview's captured two-column card, in framebuffer pixels. */
final class VulkanMapCard {
    private final Font regular, heading;
    private final Rectangle bounds = new Rectangle();
    private final Matrix4 shift = new Matrix4();

    VulkanMapCard() throws IOException {
        regular = VulkanBoardUi.face(UiDefaults.ROBOTO);
        heading = VulkanBoardUi.face("Roboto/Roboto-CondensedMedium.ttf");
    }

    private record Line(GlyphAtlas.Run name, GlyphAtlas.Run detail) { }

    private static void wrap(List<Line> lines, GlyphAtlas atlas, Font font, String name, GlyphAtlas.Run detail, float room) {
        var text = atlas.layout(font, name);
        if (text.width() <= room || name.isEmpty()) {
            lines.add(new Line(text, detail));
            return;
        }
        var value = new AttributedString(name);
        value.addAttribute(TextAttribute.FONT, font);
        var measure = new LineBreakMeasurer(value.getIterator(), new FontRenderContext(null, true, true));
        while (measure.getPosition() < name.length()) {
            int start = measure.getPosition();
            measure.nextLayout(Math.max(1, room));
            lines.add(new Line(atlas.layout(font, name.substring(start, measure.getPosition()).stripTrailing()),
                  start == 0 ? detail : null));
        }
    }

    void draw(VulkanUi.Layer ui, GlyphAtlas atlas, String text, int width, int height, float scale) {
        int right = width - Math.round(GpuBoardHud.GAP * scale);
        int bottom = height - Math.round(GpuBoardHud.GAP * scale);
        int left = right - Math.round(GpuMapHexCard.WIDTH * scale);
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
        int top = bottom - Math.round(61 * scale + lines.size() * step);
        bounds.set(left, top, right - left, bottom - top);
        int split = top + Math.round(44 * scale);
        int primary = argb8888(UiDefaults.TEXT), muted = argb8888(UiDefaults.MUTED);
        ui.rectangle(left, top, right - left, bottom - top, argb8888(UiDefaults.PANEL));
        ui.rectangle(left, split, right - left, Math.max(1, Math.round(scale)), argb8888(UiDefaults.LINE));
        float titleScale = fit(title, room * .6f);
        int x = left + pad, after = x + Math.round(title.width() * titleScale + 8 * scale);
        title.draw(x, top + Math.round(29 * scale), titleScale, primary, ui);
        level.draw(after, top + Math.round(28 * scale), fit(level, right - pad - after), muted, ui);
        float baseline = split + 20 * scale;
        for (var line : lines) {
            int y = Math.round(baseline);
            line.name.draw(x, y, 1, primary, ui);
            if (line.detail != null) {
                float fit = fit(line.detail, room * .45f);
                line.detail.draw(right - pad - Math.round(line.detail.width() * fit), y, fit, muted, ui);
            }
            baseline += step;
        }
    }

    /** Shift the retained panel away from a measurement without rebuilding or uploading its text. */
    void avoid(VulkanUi.Layer ui, GpuCardPlacement.Line line, int width, int height) {
        if (line == null || !line.overlaps(bounds)) {
            ui.projection(null);
            return;
        }
        float gap = width - bounds.x - bounds.width;
        var other = new Rectangle(gap, bounds.y, bounds.width, bounds.height);
        if (line.overlaps(other)) { other.setPosition(bounds.x, gap); }
        ui.projection(shift.setToOrtho2D(bounds.x - other.x, bounds.y - other.y, width, height).val);
    }

    private static float fit(GlyphAtlas.Run text, float room) {
        return Math.clamp(room / Math.max(1, text.width()), 0, 1);
    }
}
