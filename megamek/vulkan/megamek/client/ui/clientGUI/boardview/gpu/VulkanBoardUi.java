/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.common.Configuration;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.*;

/** The window keeps its text cache and pipeline across scene changes and swaps of the framebuffer. */
final class VulkanBoardUi implements AutoCloseable {
    private final VulkanDevice gpu;
    private final long cache;
    private final VulkanTarget target;
    private final BoardCamera camera;
    private VulkanUi batch;
    private GlyphAtlas atlas;
    private VulkanUi.Layer projected, measurement, panel;
    private RulerModel.Snapshot ruler = RulerModel.Snapshot.NONE;
    private final float[] rulerView = new float[16];
    private VulkanHexLabels labels;
    private VulkanMapCard map;
    private String card = "";
    private int width, height;
    private float scale;

    VulkanBoardUi(VulkanDevice gpu, long cache, VulkanTarget target, BoardCamera camera) {
        this.gpu = gpu;
        this.cache = cache;
        this.target = target;
        this.camera = camera;
    }

    VulkanUi.Layer panel() { return panel; }

    void clear() {
        if (labels != null) { labels.clear(projected); }
        if (panel != null) {
            panel.clear();
            panel.projection(null);
            measurement.clear();
        }
        ruler = RulerModel.Snapshot.NONE;
        card = "";
    }

    static Font face(String path) throws IOException {
        var file = new File(Configuration.fontsDir(), path);
        try {
            return Font.createFont(Font.TRUETYPE_FONT, file);
        } catch (FontFormatException e) {
            throw new IOException("Cannot read " + file, e);
        }
    }

    void update(VulkanBoardRenderer board, boolean types, boolean outlines, String text, float factor) throws IOException {
        update(board, types, outlines, text, factor, RulerModel.Snapshot.NONE);
    }

    void update(VulkanBoardRenderer board, boolean types, boolean outlines, String text, float factor,
          RulerModel.Snapshot los) throws IOException {
        if (batch == null) {
            if (!camera.tactical() && text.isEmpty() && !los.open()) { return; }
            atlas = new GlyphAtlas(face("Noto Symbols 2/NotoSansSymbols2-Regular.ttf"), face("Bitter/Bitter-Bold.ttf"));
            batch = new VulkanUi(gpu, cache, target, atlas);
            projected = batch.addLayer();
            measurement = batch.addLayer();
            panel = batch.addLayer();
        }
        try {
            layout(board, types, outlines, text, factor, los);
        } catch (GlyphAtlas.Full full) {
            clear();
            atlas.reset();
            layout(board, types, outlines, text, factor, los);
        }
    }

    private void layout(VulkanBoardRenderer board, boolean types, boolean outlines, String text, float factor,
          RulerModel.Snapshot los) throws IOException {
        if (camera.tactical()) {
            if (labels == null) { labels = new VulkanHexLabels(); }
            labels.update(projected, atlas, board, camera, types, outlines);
        } else if (labels != null && !projected.empty()) {
            labels.clear(projected);
        }
        int w = target.width(), h = target.height();
        boolean same = los.equals(ruler);
        GpuCardPlacement.Line line = null;
        boolean moved = false;
        float[] view = camera.camera.combined.val;
        if (los.open()) {
            if (!same || width != w || height != h || scale != factor || !Arrays.equals(view, rulerView)) {
                measurement.clear();
                line = VulkanRuler.draw(measurement, camera, los, h, factor);
                moved = true;
                System.arraycopy(view, 0, rulerView, 0, view.length);
            }
            text = same ? card : VulkanRuler.card(los);
        } else if (ruler.open()) {
            measurement.clear();
            panel.projection(null);
        }
        ruler = los;
        if (card.equals(text) && (text.isEmpty() || (width == w && height == h && scale == factor))) {
            if (moved) { map.avoid(panel, line, w, h); }
            return;
        }
        panel.clear();
        if (!text.isEmpty()) {
            if (map == null) { map = new VulkanMapCard(); }
            map.draw(panel, atlas, text, w, h, factor);
            map.avoid(panel, line, w, h);
        }
        card = text;
        width = w;
        height = h;
        scale = factor;
    }

    void draw(VkCommandBuffer cmd) {
        if (batch != null) { batch.draw(cmd, target); }
    }

    @Override
    public void close() {
        if (batch != null) { batch.close(); }
    }
}
