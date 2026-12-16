/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.Messages;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.gdx.UiTheme;
import megamek.common.board.BuildingVolumes;
import megamek.common.board.Coords;

/** Authoring controls sit on top of the terrain and under the editor panels, in output pixels. */
final class VulkanEditorOverlay {
    private static final Color MINT = new Color(.45f, 1, .8f, 1);
    private final VulkanHudBatch batch;
    private final TextureRegion white;
    private final BoardCamera view;
    private final VulkanInput input;
    private final Matrix4 pixels = new Matrix4();
    private final Vector3 a = new Vector3(), b = new Vector3();
    private float scale;
    private int width, height;
    private final GpuEditorBadges badges = new GpuEditorBadges();
    private final GpuTraceOverlay trace = new GpuTraceOverlay(null);
    private final com.badlogic.gdx.graphics.g2d.BitmapFont font;
    private final List<BoardScene.Tile> cells = new ArrayList<>();
    private final List<Vector3> edges = new ArrayList<>();
    private List<BoardEditorSession.Selection> selected = List.of();
    private VulkanScene.Picking picking;
    private VulkanBoardRenderer board;
    GpuEditorRotation handle;

    VulkanEditorOverlay(VulkanHudRenderer renderer, BoardCamera camera, VulkanInput input) {
        batch = renderer.batch;
        font = renderer.theme.skin.getFont("default-font");
        white = renderer.theme.skin.getRegion("white");
        view = camera;
        this.input = input;
    }

    void install(VulkanBoardRenderer renderer) {
        if (board == renderer) { return; }
        board = renderer;
        picking = board.picking();
        selected = null;
    }

    void dispose() {
        badges.dispose();
        trace.dispose();
    }

    boolean onHandle(int x, int y) {
        return handle != null && handle.hit(view.camera, width, height, scale, x, y);
    }

    void draw(BoardSource source, GpuMapHud hud, float factor, int w, int h, Coords hovered) {
        var state = source.editorState();
        handle = null;
        if (state == null || picking == null) { return; }
        scale = factor;
        width = w;
        height = h;
        var scene = picking.scene();
        var objects = picking.objects();
        int x = Gdx.input.getX(), y = Gdx.input.getY();
        batch.setTransformMatrix(pixels.idt());
        trace.render(view, source.trace(), Gdx.graphics.getDeltaTime(), batch);
        batch.setProjectionMatrix(pixels.setToOrtho2D(0, 0, w, h));
        batch.setTransformMatrix(pixels.idt());
        batch.begin();
        badges.render(batch, view.camera, factor, scene, source.editorBadges(), board::roofBounds, hovered);
        structures(scene, state.selection());
        batch.setColor(MINT);
        for (var item : state.selection()) {
            var at = item.coords();
            if (scene.tile(at) == null) { continue; }
            if (!item.object().isEmpty() && objects != null) {
                var object = objects.get(item.object());
                if (object != null) { box(object); continue; }
            }
            float z = BoardTacticalGeometry.floatingZ(scene, at);
            ring(at, z);
            var cliff = state.property("cliff_top");
            if (at.equals(state.selected()) && cliff != null) {
                for (int edge = 0; edge < 6; edge++) {
                    if ((cliff.exits() & 1 << BoardGeometry.edgeDirection(edge)) != 0) { edge(at, z, edge, .05f, 2); }
                }
            }
        }
        for (var at : state.movePreview()) {
            boolean valid = scene.tile(at) != null;
            batch.setColor(valid ? MINT : Color.CORAL);
            ring(at, valid ? BoardTacticalGeometry.floatingZ(scene, at) : BoardGeometry.level());
        }
        int direction = hud.cliffEdgeAt(x, y);
        if (direction >= 0 && state.selected() != null && scene.tile(state.selected()) != null) {
            batch.setColor(Color.GOLD);
            edge(state.selected(), BoardTacticalGeometry.floatingZ(scene, state.selected()), Math.floorMod(1 - direction, 6), 0, 4);
        }
        if (objects != null) {
            batch.setColor(Color.WHITE);
            for (var id : hud.editorHoverObjects()) {
                var object = objects.get(id);
                if (object != null) { box(object); }
            }
            var held = input.stroke() == null ? null : input.stroke().rotating();
            handle = held != null ? held : GpuEditorRotation.of(state, scene, view.camera, factor, objects::at);
            if (handle != null) {
                batch.setColor(held != null || onHandle(x, y) ? Color.WHITE : MINT);
                segment(handle.base(), handle.tip(), 1.5f);
                var tip = project(a, handle.tip());
                float r = 7 * factor;
                for (int i = 0; i < 24; i++) {
                    float angle = i * 15;
                    line(tip.x + MathUtils.cosDeg(angle) * r, tip.y + MathUtils.sinDeg(angle) * r,
                          tip.x + MathUtils.cosDeg(angle + 15) * r, tip.y + MathUtils.sinDeg(angle + 15) * r, 1.5f);
                }
            }
        }
        input.marquee(this);
        batch.setColor(Color.WHITE);
        batch.end();
    }

    /** Resolve a selected building's full footprint only when its selection or installed geometry changes. */
    private void structures(BoardScene scene, List<BoardEditorSession.Selection> selection) {
        if (!selection.equals(selected)) {
            cells.clear();
            edges.clear();
            selected = selection;
            var ids = new HashSet<String>();
            for (var item : selection) {
                if (!item.object().isEmpty()) { ids.add(item.object()); }
            }
            if (!ids.isEmpty()) {
                var drawn = new HashSet<String>();
                for (var tile : scene.tiles()) {
                    var ref = tile.cover().reference();
                    if (ref == null || !ids.contains(ref.id())) { continue; }
                    cells.add(tile);
                    if (drawn.contains(ref.id())) { continue; }
                    var feature = tile.features().stream().filter(GpuAuthoredBuilding::supports).findFirst().orElse(null);
                    if (feature == null) { continue; }
                    drawn.add(ref.id());
                    for (var solid : BuildingVolumes.placed(ref.anchor(), feature.decoration(), feature.elevation())) {
                        for (var face : solid.triangles()) {
                            edges.add(world(face.a()));
                            edges.add(world(face.b()));
                            edges.add(world(face.c()));
                        }
                    }
                }
            }
        }
        if (cells.isEmpty()) { return; }
        var saved = new Color(font.getColor());
        for (var tile : cells) {
            float roof = tile.elevation() + tile.cover().height();
            batch.setColor(MINT);
            ring(tile.coords(), (tile.elevation() + .06f) * BoardGeometry.level());
            batch.setColor(Color.GOLD);
            ring(tile.coords(), (roof + .06f) * BoardGeometry.level());
            var point = project(a, BoardGeometry.center(tile.coords(), roof + .25f));
            if (tile.cover().height() <= 0 || point.z < 0 || point.z > 1) { continue; }
            var text = Messages.getString("BoardEditor.derivedHeightLabel", tile.cover().height());
            font.setColor(Color.BLACK);
            font.draw(batch, text, point.x + scale, point.y - scale, 0, com.badlogic.gdx.utils.Align.center, false);
            font.setColor(Color.GOLD);
            font.draw(batch, text, point.x, point.y, 0, com.badlogic.gdx.utils.Align.center, false);
        }
        font.setColor(saved);
        batch.setColor(.45f, 1, .8f, .55f);
        for (int i = 0; i < edges.size(); i += 3) {
            segment(edges.get(i), edges.get(i + 1), 1);
            segment(edges.get(i + 1), edges.get(i + 2), 1);
            segment(edges.get(i + 2), edges.get(i), 1);
        }
    }

    private static Vector3 world(BuildingVolumes.Point p) {
        return new Vector3((float) p.x(), (float) p.y(), (float) p.z()).scl(BoardGeometry.hexScale());
    }

    private void box(VulkanEditorObjects.Item object) {
        var corners = object.geometry().outline().getVertices();
        for (int i = 0; i < 8; i++) {
            for (int bit = 1; bit <= 4; bit <<= 1) {
                if ((i & bit) == 0) { segment(corners[i], corners[i | bit], 1.25f); }
            }
        }
    }

    private void ring(Coords at, float z) {
        for (int i = 0; i < 6; i++) { edge(at, z, i, 0, 1.5f); }
    }

    private void edge(Coords at, float z, int i, float extra, float thickness) {
        var center = BoardGeometry.center(at, 0);
        float inset = GpuBattleView.HOVER_HEX_INSET + extra;
        segment(BoardGeometry.inset(BoardGeometry.corner(at, 0, i), center, inset).add(0, 0, z),
              BoardGeometry.inset(BoardGeometry.corner(at, 0, (i + 1) % 6), center, inset).add(0, 0, z), thickness);
    }

    private Vector3 project(Vector3 result, Vector3 point) {
        return view.camera.project(result.set(point), 0, 0, width, height);
    }

    private void segment(Vector3 start, Vector3 end, float thickness) {
        project(a, start);
        project(b, end);
        if (a.z >= 0 && a.z <= 1 && b.z >= 0 && b.z <= 1) { line(a.x, a.y, b.x, b.y, thickness); }
    }

    private void line(float x, float y, float u, float v, float thickness) {
        float size = scale * thickness;
        batch.draw(white, x, y - size / 2, 0, size / 2, (float) Math.hypot(u - x, v - y), size,
              1, 1, MathUtils.atan2Deg(v - y, u - x));
    }

    void rectangle(int x, int y, float u, float v, boolean removing) {
        float bottom = height - Math.max(y, v);
        Color tone = removing ? UiTheme.CORAL : UiTheme.MINT;
        batch.setColor(tone.r, tone.g, tone.b, .12f);
        batch.draw(white, Math.min(x, u), bottom, Math.abs(u - x), Math.abs(v - y));
        batch.setColor(tone);
        line(x, height - y, u, height - y, 1);
        line(u, height - y, u, height - v, 1);
        line(u, height - v, x, height - v, 1);
        line(x, height - v, x, height - y, 1);
    }
}
