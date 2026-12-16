/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;
import java.util.Locale;
import java.util.stream.Collectors;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.gpu.TerrainLoadProgress.SectionState;
import megamek.client.ui.design.HudFonts;
import megamek.client.ui.design.HudPalette;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.ui.Label;
import org.megamek.render.ui.Panel;
import org.megamek.render.ui.ProgressBar;
import org.megamek.render.ui.TextBlock;
import org.megamek.render.vulkan.VulkanUi;

/** Loading widgets in framebuffer coordinates. The board owns the layer, fonts and glyph atlas across reloads. */
final class VulkanLoadingPanel {
    private final GlyphAtlas atlas;
    private final VulkanUi.Layer layer;
    private final Font small, body, phase, title, caption, value;
    final float scale;
    private float pulse;
    private TerrainLoadProgress.Sections sections;
    private TerrainLoadProgress.Legend legend;

    VulkanLoadingPanel(VulkanUi.Layer layer, GlyphAtlas atlas, HudFonts fonts, float scale) {
        this.layer = layer;
        this.atlas = atlas;
        this.scale = scale;
        small = fonts.at(HudFonts.SMALL, scale);
        body = fonts.at(HudFonts.BODY, scale);
        phase = fonts.at(HudFonts.PHASE, scale);
        title = fonts.at(HudFonts.TITLE, scale);
        caption = fonts.at(HudFonts.CAPTION, scale);
        value = fonts.at(HudFonts.BUTTON, scale).deriveFont(13 * scale);
    }

    void update(int width, int height, float elapsed, String message, VulkanLoadProgress.Snapshot state) {
        layer.clear();
        pulse = (pulse + 3 * elapsed) % (2 * (float) Math.PI);
        float column = Math.min(.9f * width, 900 * scale);
        float edge = .06f * height;
        float top = edge + 27 * scale;
        float header = 2 * phase.getLineMetrics("H", GlyphAtlas.CONTEXT).getHeight();
        var brand = new Label(atlas.layout(small, "MEGAMEK"), HudPalette.MUTED, column);
        brand.draw(layer, Math.round((width - brand.width()) / 2), edge);
        if (state != null) { message = Messages.getString("GpuBoard.loadingOverall", state.percent()); }
        var heading = new TextBlock(atlas, phase, message, column, HudPalette.TEXT, true);
        heading.draw(layer, (width - heading.width()) / 2, top + (header - heading.height()) / 2);
        if (state == null) { return; }

        // Reserve all worker rows and the task meter even when idle, so progress never shifts the grid.
        float rows = GpuTerrain.BUILD_JOBS * title.getLineMetrics("H", GlyphAtlas.CONTEXT).getHeight();
        float detailsTop = Math.round(height - edge - rows);
        float meterTop = detailsTop - 38 * scale;
        float legendTop = meterTop - 30 * scale;
        float gridTop = top + header + 14 * scale;
        grid(state.sections(), width, gridTop, legendTop - 10 * scale - gridTop);
        legend(state.sections(), width, legendTop);
        var task = state.task();
        if (task.total() > 1) { progress(task, width, meterTop); }
        String details = state.details().stream().map(TerrainLoadProgress.Status::text).collect(Collectors.joining("\n"));
        var text = new TextBlock(atlas, title, details, column, HudPalette.TEXT, true);
        text.draw(layer, (width - text.width()) / 2, detailsTop);
    }

    private void legend(TerrainLoadProgress.Sections next, int width, float top) {
        if (sections != next) {
            sections = next;
            legend = sections.legend();
        }
        float gap = 24 * scale;
        float room = Math.max(1, (width * .9f - 2 * gap) / 3);
        Label waiting = new Label(atlas.layout(body, legend.waiting()), HudPalette.MUTED, room);
        Label active = new Label(atlas.layout(body, legend.active()), HudPalette.AMBER, room);
        Label ready = new Label(atlas.layout(body, legend.ready()), HudPalette.MINT, room);
        float x = (width - waiting.width() - active.width() - ready.width()) / 2 - gap;
        waiting.draw(layer, Math.round(x), top);
        x += waiting.width() + gap;
        active.draw(layer, Math.round(x), top);
        ready.draw(layer, Math.round(x + active.width() + gap), top);
    }

    private void progress(TerrainLoadProgress.Step task, int width, float top) {
        float room = Math.min(width * .9f, 420 * scale);
        var panel = new Panel(room, 24 * scale, 0);
        String taskName = Messages.getString("GpuBoard.loading." + task.task()).toUpperCase(Locale.ROOT);
        float share = Math.clamp((float) task.completed() / task.total(), 0, 1);
        var percent = new Label(atlas.layout(value, (int) (100 * share) + "%"), 0xFFFFFFFF, room);
        var name = new Label(atlas.layout(caption, taskName), HudPalette.MUTED, room - percent.width() - 4 * scale);
        panel.add(name, 0, (16 * scale - name.height()) / 2);
        panel.add(percent, room - percent.width(), (16 * scale - percent.height()) / 2);
        panel.add(new ProgressBar(room, 4 * scale, share, HudPalette.TRACK, HudPalette.MINT), 0, 20 * scale);
        panel.draw(layer, Math.round((width - room) / 2), Math.round(top));
    }

    private void grid(TerrainLoadProgress.Sections data, int width, float top, float height) {
        if (data.states().isEmpty() || height <= 0) { return; }
        var grid = LoadingGrid.fit(data, width * .9f / scale, height / scale);
        float centerY = top + height / 2;
        float radius = grid.radius() * scale, inset = grid.inset() * scale;
        int loading = dim(HudPalette.AMBER, LoadingGrid.brightness(pulse));
        for (int i = 0; i < data.states().size(); i++) {
            float x = width / 2f + grid.x(i) * scale;
            float y = centerY - grid.y(i) * scale;
            var state = data.states().get(i);
            int edge = switch (state) {
                case WAITING -> LoadingGrid.WAITING;
                case LOADING -> HudPalette.AMBER;
                case READY -> HudPalette.MINT;
            };
            int fill = switch (state) {
                case WAITING -> LoadingGrid.EMPTY;
                case LOADING -> loading;
                case READY -> HudPalette.MINT;
            };
            hex(x, y, radius - inset / 2, grid.turned(), edge);
            hex(x, y, radius - inset, grid.turned(), fill);
            if (grid.numbered()) {
                var number = atlas.layout(small, Integer.toString(data.number(i)));
                if (number.width() < radius * 1.4f) {
                    int ink = state == SectionState.READY ? LoadingGrid.INK : LoadingGrid.TEXT;
                    number.draw(Math.round(x - number.width() / 2), Math.round(y + 4 * scale), 1, ink, layer);
                }
            }
        }
    }

    private void hex(float x, float y, float radius, boolean turned, int color) {
        float h = LoadingGrid.HALF_HEIGHT * radius;
        float dx = turned ? h : 0, dy = turned ? 0 : h;
        layer.line(x, y, x + dx, y + dy, 2 * radius, radius, color);
        layer.line(x, y, x - dx, y - dy, 2 * radius, radius, color);
    }

    private static int dim(int rgb, float light) {
        int red = (int) (((rgb >> 16) & 255) * light);
        int green = (int) (((rgb >> 8) & 255) * light);
        int blue = (int) ((rgb & 255) * light);
        return 0xFF000000 | red << 16 | green << 8 | blue;
    }
}
