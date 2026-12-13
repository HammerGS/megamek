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
    private VulkanUi batch;
    private GlyphAtlas atlas;
    private VulkanMapCard map;
    private String card = "";
    private int width, height;
    private float scale;

    VulkanBoardUi(VulkanDevice gpu, long cache, VulkanTarget target) {
        this.gpu = gpu;
        this.cache = cache;
        this.target = target;
    }

    VulkanUi batch() throws IOException {
        if (batch == null) {
            atlas = new GlyphAtlas();
            batch = new VulkanUi(gpu, cache, target, atlas, shader("ui.vert"), shader("ui.frag"));
        }
        return batch;
    }

    static Font face(String path) throws IOException {
        var file = new File(Configuration.fontsDir(), path);
        try {
            return Font.createFont(Font.TRUETYPE_FONT, file);
        } catch (FontFormatException e) {
            throw new IOException("Cannot read " + file, e);
        }
    }

    void updateCard(String text, int w, int h, float factor) throws IOException {
        if (card.equals(text) && (text.isEmpty() || (width == w && height == h && scale == factor))) { return; }
        batch().clear();
        if (!text.isEmpty()) {
            if (map == null) { map = new VulkanMapCard(); }
            try {
                map.draw(batch, atlas, text, w, h, factor);
            } catch (GlyphAtlas.Full full) {
                batch.clear();
                atlas.reset();
                map.draw(batch, atlas, text, w, h, factor);
            }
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
