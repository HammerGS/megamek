/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static com.badlogic.gdx.graphics.Color.argb8888;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.gdx.UiDefaults;
import megamek.common.Configuration;
import megamek.common.board.Coords;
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
    private VulkanShapes outline, bands;
    private float[] projection;
    private Coords hovered;
    private float top = Float.NaN;
    private GlyphAtlas atlas;
    private Font regular;
    private VulkanUi.Layer projected, measurement, panel, modal;
    private final ArrayDeque<VulkanPrompt> prompts = new ArrayDeque<>();
    private RulerModel.Snapshot ruler = RulerModel.Snapshot.NONE;
    private final float[] rulerView = new float[16];
    private VulkanHexLabels labels;
    private VulkanMapCard map;
    private VulkanTurnStrip turn;
    private VulkanMovePath path;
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
        if (turn != null) {
            turn.clear();
            path.clear();
        }
        if (modal != null) { modal.clear(); }
        if (!prompts.isEmpty()) { prompts.peek().invalidate(); }
        ruler = RulerModel.Snapshot.NONE;
        card = "";
        if (outline != null) { outline.clear(); }
        hovered = null;
        projection = null;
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
        if (batch == null && !camera.tactical() && text.isEmpty() && !los.open()) { return; }
        initialize();
        try {
            layout(board, types, outlines, text, factor, los);
        } catch (GlyphAtlas.Full full) {
            clear();
            atlas.reset();
            layout(board, types, outlines, text, factor, los);
        }
    }

    private Font regular() throws IOException {
        if (regular == null) { regular = face(UiDefaults.ROBOTO); }
        return regular;
    }

    private void initialize() throws IOException {
        if (batch != null) { return; }
        atlas = new GlyphAtlas(face("Noto Symbols 2/NotoSansSymbols2-Regular.ttf"), face("Bitter/Bitter-Bold.ttf"));
        batch = new VulkanUi(gpu, cache, target, atlas);
        projected = batch.addLayer();
        path = new VulkanMovePath(batch.addLayer());
        measurement = batch.addLayer();
        panel = batch.addLayer();
        turn = new VulkanTurnStrip(batch);
    }

    /** A loading frame has no scene or camera labels. Report only measured progress within the current task. */
    void loading(TerrainLoadProgress.Step step, float factor) throws IOException {
        initialize();
        int w = target.width(), h = target.height();
        boolean measured = step != null && step.total() > 1;
        String text = step == null ? Messages.getString("GpuBoard.previewLoading")
              : measured ? step.text() : Messages.getString("GpuBoard.loading." + step.task());
        if (text.equals(card) && width == w && height == h && scale == factor) { return; }
        panel.clear();
        var font = regular().deriveFont(17 * factor);
        GlyphAtlas.Run label;
        try {
            label = atlas.layout(font, text);
        } catch (GlyphAtlas.Full full) {
            clear();
            atlas.reset();
            label = atlas.layout(font, text);
        }
        float span = Math.min(w * .86f, 520 * factor);
        float fit = Math.min(1, span / Math.max(1, label.width()));
        label.draw(Math.round((w - label.width() * fit) / 2), h / 2, fit, argb8888(UiDefaults.TEXT), panel);
        if (measured) {
            float x = (w - span) / 2, y = h * .5f + 21 * factor;
            float thickness = Math.max(1, 3 * factor);
            panel.rectangle(x, y, span, thickness, argb8888(UiDefaults.LINE));
            panel.rectangle(x, y, span * step.completed() / step.total(), thickness, argb8888(UiDefaults.MUTED));
        }
        card = text;
        width = w;
        height = h;
        scale = factor;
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
            if (map == null) { map = new VulkanMapCard(regular()); }
            map.draw(panel, atlas, text, w, h, factor);
            map.avoid(panel, line, w, h);
        }
        card = text;
        width = w;
        height = h;
        scale = factor;
    }

    VulkanTurnStrip turn(VulkanBoardRenderer board, BoardSource.Frame frame, GpuBoardSource game, GpuHudState hud,
          int hovered, float factor) throws IOException {
        initialize();
        try {
            gameplay(board, frame, game, hud, hovered, factor);
        } catch (GlyphAtlas.Full full) {
            clear();
            atlas.reset();
            gameplay(board, frame, game, hud, hovered, factor);
        }
        return turn;
    }

    private void gameplay(VulkanBoardRenderer board, BoardSource.Frame frame, GpuBoardSource game, GpuHudState hud,
          int hovered, float factor) throws IOException {
        int w = target.width(), h = target.height();
        path.update(atlas, regular(), camera, frame.withScene(board.scene()), hovered, game.uiPreferences().movementColors(),
              w, h, factor, board.picking());
        turn.update(atlas, regular(), frame, hud, w, h, factor);
        turn.dock().update(atlas, regular(), frame, hud, game, w, h, factor);
    }

    /** Keep an outer prompt's checkbox, scroll and selection while a nested Swing request is active. */
    VulkanPrompt prompt(GpuBoardSource source, float factor) throws IOException {
        var request = source.dialog();
        if (request == null) {
            if (!prompts.isEmpty()) {
                prompts.clear();
                modal.clear();
            }
            return null;
        }
        initialize();
        if (modal == null) { modal = batch.addLayer(); }
        if (prompts.isEmpty() || prompts.peek().request != request) {
            while (!prompts.isEmpty() && (prompts.peek().request.id() > request.id() || prompts.peek().answered())) {
                prompts.pop();
            }
            if (prompts.isEmpty() || prompts.peek().request != request) {
                prompts.push(new VulkanPrompt(source, request));
            }
            prompts.peek().invalidate();
        }
        var current = prompts.peek();
        try {
            current.draw(modal, atlas, regular(), target.width(), target.height(), factor);
        } catch (GlyphAtlas.Full full) {
            clear();
            atlas.reset();
            current.draw(modal, atlas, regular(), target.width(), target.height(), factor);
        }
        return current;
    }

    /** One depth-tested world batch survives board replacements. The installed unit renderer borrows it. */
    VulkanShapes bands() throws IOException {
        if (bands == null) { bands = VulkanShapes.triangles(gpu, cache, target); }
        return bands;
    }

    void prepareOutline() throws IOException {
        if (outline == null) { outline = new VulkanShapes(gpu, cache, target); }
    }

    void hover(VulkanBoardRenderer board, GpuBoardClicks.Pick pick) {
        var scene = board.scene();
        var at = pick.coords();
        if (at == null || scene.tile(at) == null) {
            if (hovered != null) { outline.clear(); }
            hovered = null;
            projection = null;
            return;
        }
        float height = GpuHexHover.top(scene, at, pick.floorZ());
        if (at.equals(hovered) && Float.compare(top, height) == 0) { return; }
        hovered = at;
        top = height;
        projection = board.projection();
        outline.clear();
        GpuHexHover.outline(scene, at, top, outline::line);
    }

    void draw(VkCommandBuffer cmd) {
        if (projection != null) {
            outline.draw(cmd, target, projection, 1, 1, 1, GpuBattleView.HOVER_OCCLUDED_ALPHA);
        }
        if (batch != null) { batch.draw(cmd, target); }
    }

    @Override
    public void close() {
        if (bands != null) { bands.close(); }
        if (outline != null) { outline.close(); }
        if (batch != null) { batch.close(); }
    }
}
