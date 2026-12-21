/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.BoardHexText;
import megamek.client.ui.design.HudFonts;
import megamek.common.board.Coords;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Captured hex labels follow the board projection without writing to the picking buffers. */
final class VulkanHexLabels {
    private record Line(boolean roof, int level, float size, float x, float y, float scale, int ink, int sample, float height,
          GlyphAtlas.Run fill, GlyphAtlas.Run outline) {
        void draw(VulkanUi.Layer layer, boolean border) {
            layer.elevation(level * BoardGeometry.level() + .6f * BoardGeometry.hexScale());
            layer.surface(border ? -sample : sample, roof ? -1 : height);
            if (border) {
                outline.draw(x, y, scale, BoardHexText.outline(ink), layer);
            } else {
                fill.draw(x, y, scale, ink, layer);
            }
        }
    }

    private static final Comparator<Line> ORDER = Comparator.comparing(Line::roof)
          .thenComparingInt(Line::level).thenComparing(Line::size);
    private final Font font;
    private final float cap;
    private final float[] previous = new float[16];
    private final Set<Coords> covered = new HashSet<>();
    private List<BoardScene.Unit> units;
    private List<BoardScene.Tile> tiles;
    private Rectangle area;
    private float smallest, skipped;
    private boolean tactical, types, outlines, wireframe;

    VulkanHexLabels(HudFonts fonts) {
        font = fonts.face(HudFonts.WORLD).deriveFont((float) GpuBoardSkin.FONT_RESOLUTION);
        cap = (float) GlyphAtlas.symbol(font, 'H').getVisualBounds().getHeight();
    }

    /** Both editor readouts use the board's Noto Sans atlas, with a shadow in output pixels. */
    void editor(VulkanUi.Layer layer, GlyphAtlas atlas, BoardCamera camera, BoardScene scene, int width, int height,
          float scale, List<BoardScene.Tile> selected, GpuEditorPreview.Data preview) {
        for (var tile : selected) {
            if (tile.cover().height() <= 0) { continue; }
            float roof = tile.elevation() + tile.cover().height();
            var point = camera.camera.project(BoardGeometry.center(tile.coords(), roof + .25f), 0, 0, width, height);
            if (point.z < 0 || point.z > 1) { continue; }
            var text = Messages.getString("BoardEditor.derivedHeightLabel", tile.cover().height());
            readout(layer, atlas, text, point.x, height - point.y, scale, 0xFFFFD700, 0xFF000000);
        }
        if (preview == null || preview.label().isEmpty() || scene.tile(preview.at()) == null) { return; }
        var point = camera.camera.project(preview.labelPoint(scene), 0, 0, width, height);
        if (point.z < 0 || point.z > 1) { return; }
        readout(layer, atlas, preview.label(), point.x, height - point.y, scale,
              preview.erase() ? 0xFFFF7F50 : 0xFFFFFFFF, 0xD9000000);
    }

    private void readout(VulkanUi.Layer layer, GlyphAtlas atlas, String text, float x, float y, float scale,
          int color, int shadow) {
        var run = atlas.layout(font, text);
        float size = GpuEditorPreview.LABEL_HEIGHT * scale / cap;
        float left = Math.round(x - run.width() * size / 2);
        float baseline = Math.round(y + cap * size);
        run.draw(left + scale, baseline + scale, size, shadow, layer);
        run.draw(left, baseline, size, color, layer);
    }

    void clear(VulkanUi.Layer layer) {
        layer.clear();
        tiles = null;
        units = null;
        covered.clear();
        area = null;
    }

    void update(VulkanUi.Layer layer, GlyphAtlas atlas, VulkanBoardRenderer board, BoardCamera camera,
          BoardScene scene, boolean hexTypes, boolean outlinePreference) {
        boolean outlined = outlinePreference || board.eid();
        boolean rebuild = tiles != scene.tiles() || camera.tactical() != tactical
              || hexTypes != types || outlined != outlines || wireframe != board.eid();
        if (camera.tactical() && units != scene.units()) {
            var positions = new HashSet<Coords>();
            for (var unit : scene.units()) { positions.addAll(unit.footprint()); }
            if (!positions.equals(covered)) {
                covered.clear();
                covered.addAll(positions);
                rebuild = true;
            }
            units = scene.units();
        }
        float pixels = 1 / camera.camera.zoom;
        float[] view = camera.camera.combined.val;
        if (!rebuild && Arrays.equals(view, previous)) { return; }
        System.arraycopy(view, 0, previous, 0, view.length);
        // The renderer fills this frame's reversed-depth matrix after layout, before the UI draw.
        layer.worldProjection(board.projection(), !camera.tactical() && !camera.isTopDown());
        var visible = camera.visibleArea(scene);
        if (!rebuild && area.contains(visible) && BoardHexLabels.readable(smallest, pixels)
              && !BoardHexLabels.readable(skipped, pixels)) { return; }
        // Reuse the batch through small pans. Only crossing a readability threshold or the padded area needs layout.
        visible.grow(4, 4);
        area = visible.intersection(new Rectangle(0, 0, scene.width(), scene.height()));
        tiles = scene.tiles();
        tactical = camera.tactical();
        wireframe = board.eid();
        types = hexTypes;
        outlines = outlined;
        smallest = Float.POSITIVE_INFINITY;
        skipped = 0;
        var lines = new ArrayList<Line>();
        for (int x = area.x; x < area.x + area.width; x++) {
            for (int y = area.y; y < area.y + area.height; y++) {
                var tile = scene.tile(x, y);
                boolean occupied = tactical && covered.contains(tile.coords());
                for (var label : BoardHexLabels.labels(tile, tactical, types, occupied)) {
                    layout(lines, atlas, board, tile, label, pixels);
                }
            }
        }
        lines.sort(ORDER);
        layer.clear();
        for (int first = 0, end; first < lines.size(); first = end) {
            end = first + 1;
            while (end < lines.size() && ORDER.compare(lines.get(first), lines.get(end)) == 0) { end++; }
            if (outlines) {
                for (int i = first; i < end; i++) { lines.get(i).draw(layer, true); }
            }
            for (int i = first; i < end; i++) { lines.get(i).draw(layer, false); }
        }
    }

    private void layout(List<Line> lines, GlyphAtlas atlas, VulkanBoardRenderer board, BoardScene.Tile tile,
          BoardHexText label, float pixels) {
        float size = label.font().getSize2D();
        if (!readable(size, pixels)) { return; }
        var text = atlas.layout(font, label.text());
        float scale = size / font.getSize2D();
        var at = tile.coords();
        float x = BoardGeometry.centerX(at);
        float baseline = BoardHexLabels.baseline(label, BoardGeometry.centerY(at));
        var roof = label.elevation() > 0 ? board.roofBounds(at) : null;
        if (roof != null) {
            scale *= BoardHexLabels.roofFit(roof.getWidth(), text.width() * scale);
            x = roof.getCenterX();
            baseline = roof.getCenterY() - cap * scale * .5f;
        }
        float fitted = Math.round(scale * font.getSize2D() * 4) / 4f;
        if (!readable(fitted, pixels)) { return; }
        smallest = Math.min(smallest, Math.min(size, fitted));
        int contrast = BoardHexLabels.contrast(tile, label.argb(), wireframe);
        int ink = contrast == 2 ? label.argb() | 0xffffff : label.argb();
        int sample = contrast == 1 ? at.getY() * board.scene().width() + at.getX() + 1 : 0;
        lines.add(new Line(label.elevation() > 0, tile.elevation() + label.elevation(), fitted,
              x - text.width() * scale * .5f, -baseline + (label.fromTop() ? cap * scale : 0), scale, ink, sample,
              BoardHexLabels.headroom(tile, label), text,
              outlines ? atlas.layout(font, label.text(), GpuBoardSkin.OUTLINE) : null));
    }

    private boolean readable(float size, float pixels) {
        if (BoardHexLabels.readable(size, pixels)) { return true; }
        skipped = Math.max(skipped, size);
        return false;
    }
}
