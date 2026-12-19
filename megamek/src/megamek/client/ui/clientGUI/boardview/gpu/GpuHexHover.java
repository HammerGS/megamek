/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;

/** The same hovered hex and building-floor outline in the game and both map previews. */
final class GpuHexHover {
    /** Hover and editor-brush outline inset as a fraction of the hex radius: 0 is the border, .1 keeps 90%. */
    static final float HOVER_HEX_INSET = .1f;
    /** Hidden hover and editor-brush outlines remain visible through terrain and objects at half opacity. */
    static final float HOVER_OCCLUDED_ALPHA = .5f;

    private GpuHexHover() { }

    static float top(BoardScene scene, Coords coords, float pointedZ) {
        if (coords == null || scene.tile(coords) == null || Float.isNaN(pointedZ)) { return Float.NaN; }
        float base = BoardTacticalGeometry.floatingZ(scene, coords);
        float top = Math.max(base, GpuLosResult.pointedLevel(pointedZ) * BoardGeometry.level()
              + .5f * BoardGeometry.hexScale());
        return top > base + BoardGeometry.hexScale() ? top : Float.NaN;
    }

    static void render(ShapeRenderer lines, Camera camera, BoardScene scene, Coords coords, float top) {
        if (coords == null || scene.tile(coords) == null) { return; }
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthMask(false);
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        lines.setProjectionMatrix(camera.combined);
        try {
            Gdx.gl.glDepthFunc(GL20.GL_GREATER);
            lines.begin(ShapeRenderer.ShapeType.Line);
            draw(lines, scene, coords, top, HOVER_OCCLUDED_ALPHA);
            lines.end();
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
            lines.begin(ShapeRenderer.ShapeType.Line);
            draw(lines, scene, coords, top, 1);
            lines.end();
        } finally {
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }
    }

    static void draw(ShapeRenderer lines, BoardScene scene, Coords coords, float top, float alpha) {
        outline(scene, coords, top, (x, y, z, endX, endY, endZ, strength) -> {
            lines.setColor(1, 1, 1, alpha * strength);
            lines.line(x, y, z, endX, endY, endZ);
        });
    }

    @FunctionalInterface
    interface Segment {
        void line(float x, float y, float z, float endX, float endY, float endZ, float strength);
    }

    /** The upper floor owns the bright ring. Its footprint and connecting edges are quarter intensity. */
    static void outline(BoardScene scene, Coords coords, float top, Segment lines) {
        column(coords, BoardTacticalGeometry.floatingZ(scene, coords), top, .25f, lines);
    }

    /** During an editor drag the destination footprint is as important as its elevated anchor. */
    static void projection(BoardScene scene, Coords coords, float top, Segment lines) {
        if (scene.tile(coords) == null) { return; }
        float base = BoardTacticalGeometry.floatingZ(scene, coords);
        column(coords, base, top > base + BoardGeometry.hexScale() ? top : Float.NaN, 1, lines);
    }

    static void ring(Coords at, float height, Segment lines) {
        column(at, height, Float.NaN, 0, lines);
    }

    private static void column(Coords coords, float base, float top, float lower, Segment lines) {
        boolean raised = !Float.isNaN(top);
        float z = raised ? top : base;
        Vector3 center = BoardGeometry.center(coords, 0);
        Vector3 first = BoardGeometry.inset(BoardGeometry.corner(coords, 0, 0), center, HOVER_HEX_INSET);
        Vector3 a = first;
        for (int edge = 1; edge <= 6; edge++) {
            Vector3 b = edge == 6 ? first
                  : BoardGeometry.inset(BoardGeometry.corner(coords, 0, edge), center, HOVER_HEX_INSET);
            lines.line(a.x, a.y, z, b.x, b.y, z, 1);
            if (raised) {
                lines.line(a.x, a.y, base, b.x, b.y, base, lower);
                lines.line(a.x, a.y, base, a.x, a.y, z, lower);
            }
            a = b;
        }
    }
}
