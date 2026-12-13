/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.clientGUI.boardview.TacticalGlyphs;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Camera-facing range letters and the client painter's text at its captured anchors. */
final class VulkanTacticalLabels {
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);
    private final VulkanUi.Layer layer;
    private final Map<String, Font> sizes = new HashMap<>();
    private final Matrix4 pose = new Matrix4();
    private final Vector3 point = new Vector3();
    private final float[] projection = new float[16];
    private List<BoardScene.RangeLabel> ranges = List.of();
    private List<BoardTactical.Label> labels = List.of();
    private List<BoardScene.Tile> tiles;
    private int width, height;
    private boolean tactical;

    VulkanTacticalLabels(VulkanUi.Layer layer) { this.layer = layer; }

    void clear() {
        layer.clear();
        tiles = null;
        ranges = List.of();
        labels = List.of();
    }

    void update(GlyphAtlas atlas, BoardCamera board, BoardScene scene, int w, int h) {
        var next = BoardTactical.SCROLLING_RANGE_LABELS ? List.<BoardScene.RangeLabel>of() : scene.rangeLabels();
        var text = scene.tactical().labels();
        if (next.isEmpty() && text.isEmpty()) {
            if (tiles != null) { clear(); }
            return;
        }
        var camera = board.camera;
        if (width == w && height == h && tactical == board.tactical() && tiles == scene.tiles()
              && Arrays.equals(projection, camera.combined.val) && ranges.equals(next) && labels.equals(text)) {
            return;
        }
        width = w;
        height = h;
        tactical = board.tactical();
        tiles = scene.tiles();
        labels = text;
        ranges = next;
        System.arraycopy(camera.combined.val, 0, projection, 0, 16);
        layer.clear();
        for (var label : ranges) {
            var tile = scene.tile(label.coords());
            if (tile == null) { continue; }
            GpuFireControl.labelTransform(pose, camera, tile);
            pose.getTranslation(point);
            if (!camera.frustum.sphereInFrustum(point, BoardGeometry.width())) { continue; }
            float scale = BoardGeometry.hexScale() / (GpuFireControl.LABEL_ART_SCALE
                  * BoardCamera.worldUnitsPerPixel(camera, point));
            camera.project(point, 0, 0, w, h);
            if (point.z < 0 || point.z > 1) { continue; }
            layer.elevation(tactical ? 1 : 1 - point.z);
            var font = sizes.computeIfAbsent(label.label(), value -> TacticalGlyphs.hexTextFont(value, CONTEXT,
                  (int) Math.ceil(BoardGeometry.TILE_WIDTH) * GpuFireControl.LABEL_ART_SCALE,
                  (int) BoardGeometry.TILE_HEIGHT * GpuFireControl.LABEL_ART_SCALE));
            var run = atlas.layout(font, label.label());
            float left = point.x - run.width() * scale / 2;
            float baseline = h - point.y + (run.ascent() - run.descent()) * scale / 2;
            atlas.layout(font, label.label(), GpuFireControl.LABEL_ART_SCALE).draw(left, baseline, scale, 0xff000000, layer);
            run.draw(left, baseline, scale, 0xff000000 | label.rgb(), layer);
        }
        layer.elevation(1);
        for (var label : labels) {
            var anchor = label.anchor();
            var hex = BoardTacticalGeometry.anchorCoords(scene, anchor);
            if (hex == null) { continue; }
            point.set(anchor.x() * BoardGeometry.hexScale(), -anchor.y() * BoardGeometry.hexScale(),
                  BoardTacticalGeometry.floatingZ(scene, hex));
            if (!camera.frustum.sphereInFrustum(point, BoardGeometry.width())) { continue; }
            float scale = BoardGeometry.hexScale() / BoardCamera.worldUnitsPerPixel(camera, point);
            camera.project(point, 0, 0, w, h);
            var glyph = label.text();
            var font = glyph.font().deriveFont(glyph.font().getSize2D() * 2);
            float x = point.x + glyph.x() * scale, y = h - point.y + glyph.y() * scale;
            atlas.layout(font, glyph.value(), 1).draw(x, y, scale / 2, glyph.argb() & 0xff000000, layer);
            atlas.layout(font, glyph.value()).draw(x, y, scale / 2, glyph.argb(), layer);
        }
    }
}
