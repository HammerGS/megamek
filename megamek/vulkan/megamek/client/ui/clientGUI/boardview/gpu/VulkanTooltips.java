/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.Affine2;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.Widget;
import megamek.client.ui.gdx.UiTip;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.ui.TextBlock;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanUi;

/** The stage places and fades the tooltip frame. Its text occupies the foreground pass above the sprite batch. */
final class VulkanTooltips implements AutoCloseable {
    private final List<Body> visible = new ArrayList<>();
    private GlyphAtlas atlas;
    private VulkanUi ui;
    private VulkanUi.Layer layer;
    private int generation;

    void begin() { visible.clear(); }

    final class Body extends Widget implements org.megamek.render.ui.Widget.Canvas {
        private final UiTip tip;
        private final Stage stage;
        private final Affine2 pixels;
        private TextBlock block;
        private int measured;
        private String shown;
        private float scale, left, top, zoom, alpha;

        Body(UiTip tip, Stage stage, Affine2 pixels) {
            this.tip = tip;
            this.stage = stage;
            this.pixels = pixels;
        }

        private void measure() {
            float factor = stage.getViewport().getScreenWidth() / stage.getWidth();
            if (block != null && measured == generation && factor == scale && tip.shown().equals(shown)) { return; }
            if (atlas == null) { atlas = tip.style().fonts().atlas(); }
            shown = tip.shown();
            scale = factor;
            try {
                block = layoutText();
            } catch (GlyphAtlas.Full full) {
                atlas.reset();
                generation++;
                block = layoutText();
            }
            measured = generation;
        }

        private TextBlock layoutText() {
            var style = tip.style();
            int color = Color.argb8888(style.label().fontColor);
            return new TextBlock(atlas, style.fonts().at(style.type(), scale), shown, style.width() * scale, color, false);
        }

        @Override public float getPrefWidth() {
            measure();
            return tip.style().fit() && !block.wrapped() ? (float) Math.ceil(block.width() / scale) : tip.style().width();
        }

        @Override public float getPrefHeight() {
            measure();
            return (float) Math.ceil(block.height() / scale);
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            measure();
            left = pixels.m00 * getX() + pixels.m02;
            top = pixels.m11 * (getY() + getHeight()) + pixels.m12;
            zoom = pixels.m00 / scale;
            alpha = parentAlpha;
            visible.add(this);
        }

        @Override
        public void quad(float x, float y, float w, float h, float u, float v, float u2, float v2, int color) {
            int tint = (color & 0xFFFFFF) | (Math.round((color >>> 24) * alpha) << 24);
            layer.quad(left + x * zoom, top + y * zoom, w * zoom, h * zoom, u, v, u2, v2, tint);
        }

        @Override public void rectangle(float x, float y, float w, float h, int color) {
            quad(x, y, w, h, GlyphAtlas.WHITE, GlyphAtlas.WHITE, GlyphAtlas.WHITE, GlyphAtlas.WHITE, color);
        }
    }

    void draw(VkCommandBuffer cmd, VulkanDevice gpu, long cache, VulkanTarget target) {
        if (visible.isEmpty()) { return; }
        if (ui == null) {
            try {
                ui = new VulkanUi(gpu, cache, target, atlas);
                layer = ui.addLayer();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        layer.clear();
        for (Body body : visible) {
            body.measure();
            body.top = target.height() - body.top;
            body.block.draw(body, 0, 0);
        }
        ui.draw(cmd, target);
    }

    @Override public void close() {
        if (ui != null) { ui.close(); }
    }
}
