/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.File;
import java.io.IOException;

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
    private VulkanUi.Layer projected, panel;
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
        if (panel != null) { panel.clear(); }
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
        if (batch == null) {
            if (!camera.tactical() && text.isEmpty()) { return; }
            atlas = new GlyphAtlas(face("Noto Symbols 2/NotoSansSymbols2-Regular.ttf"), face("Bitter/Bitter-Bold.ttf"));
            batch = new VulkanUi(gpu, cache, target, atlas, shader("ui.vert"), shader("ui.frag"));
            projected = batch.addLayer();
            panel = batch.addLayer();
        }
        try {
            layout(board, types, outlines, text, factor);
        } catch (GlyphAtlas.Full full) {
            clear();
            atlas.reset();
            layout(board, types, outlines, text, factor);
        }
    }

    private void layout(VulkanBoardRenderer board, boolean types, boolean outlines, String text, float factor)
          throws IOException {
        if (camera.tactical()) {
            if (labels == null) { labels = new VulkanHexLabels(); }
            labels.update(projected, atlas, board, camera, types, outlines);
        } else if (labels != null && !projected.empty()) {
            labels.clear(projected);
        }
        int w = target.width(), h = target.height();
        if (card.equals(text) && (text.isEmpty() || (width == w && height == h && scale == factor))) { return; }
        panel.clear();
        if (!text.isEmpty()) {
            if (map == null) { map = new VulkanMapCard(); }
            map.draw(panel, atlas, text, w, h, factor);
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
