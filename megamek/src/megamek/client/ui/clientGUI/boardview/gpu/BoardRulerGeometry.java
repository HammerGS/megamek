/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.common.board.Coords;

/** Project the ruler's hex crossings before drawing its screen-space strokes and endpoint markers. */
final class BoardRulerGeometry {
    static final int CLEAR = 0x64D8A2FF;
    static final int MODIFIED = 0xF4D35EFF;
    static final int BLOCKED = 0xD84959FF;

    interface Stroke {
        void line(float x1, float y1, float x2, float y2, float width, int rgba);
    }

    interface Stem {
        void line(Vector3 top, float ground);
    }

    private BoardRulerGeometry() { }

    /** A raised endpoint stands on its hex. These lines use scene depth, unlike the screen-space ruler. */
    static void stems(BoardScene scene, BoardTactical.Ruler ruler, Stem ink) {
        if (ruler == null) { return; }
        stem(scene, ruler.start(), ruler.startHeight(), ink);
        if (ruler.end() != null) { stem(scene, ruler.end(), ruler.endHeight(), ink); }
    }

    private static void stem(BoardScene scene, Coords coords, int height, Stem ink) {
        var tile = scene.tile(coords);
        if (tile != null && height > tile.elevation()) {
            ink.line(BoardGeometry.center(coords, height), tile.elevation() * BoardGeometry.level());
        }
    }

    /** Coordinates use the camera's lower-left origin. */
    static GpuCardPlacement.Line draw(Camera camera, BoardTactical.Ruler ruler, float scale, Stroke ink) {
        Vector3 start = BoardGeometry.center(ruler.start(), ruler.startHeight());
        Vector3 end = ruler.end() == null ? null : BoardGeometry.center(ruler.end(), ruler.endHeight());
        if (camera.frustum.planes[0].distance(start) < 0
              || end != null && camera.frustum.planes[0].distance(end) < 0) { return null; }

        float w = camera.viewportWidth, h = camera.viewportHeight;
        if (end != null) {
            var blocked = new Vector3(start).lerp(end, blockedFrom(ruler));
            var modified = new Vector3(start).lerp(end, modifierFrom(ruler));
            camera.project(start, 0, 0, w, h);
            camera.project(end, 0, 0, w, h);
            camera.project(blocked, 0, 0, w, h);
            camera.project(modified, 0, 0, w, h);
            segment(start, modified, CLEAR, scale, ink);
            segment(modified, blocked, MODIFIED, scale, ink);
            segment(blocked, end, BLOCKED, scale, ink);
            crosshair(end, ruler.endArgb(), scale, ink);
        } else {
            camera.project(start, 0, 0, w, h);
            end = start;
        }
        crosshair(start, ruler.startArgb(), scale, ink);
        return new GpuCardPlacement.Line(start.x, start.y, end.x, end.y, 12 * scale);
    }

    static float blockedFrom(BoardTactical.Ruler ruler) {
        return enters(ruler, ruler.blockedAt());
    }

    /** The first modifier starts at its entry edge. A blocker always takes precedence. */
    static float modifierFrom(BoardTactical.Ruler ruler) {
        return Math.min(blockedFrom(ruler), enters(ruler, ruler.modifierAt()));
    }

    private static float enters(BoardTactical.Ruler ruler, Coords coords) {
        if (coords == null || ruler.end() == null) { return 1; }
        float[] interval = BoardGeometry.crossing(BoardGeometry.center(ruler.start(), ruler.startHeight()),
              BoardGeometry.center(ruler.end(), ruler.endHeight()), coords);
        return interval == null ? 0 : interval[0];
    }

    private static void segment(Vector3 start, Vector3 end, int rgba, float scale, Stroke ink) {
        float dx = end.x - start.x, dy = end.y - start.y;
        float length = (float) Math.hypot(dx, dy);
        if (length < .01f) { return; }
        if (rgba != BLOCKED) {
            ink.line(start.x, start.y, end.x, end.y, 6 * scale, rgba);
            return;
        }
        for (float d = 0; d < length; d += 16 * scale) {
            float a = d / length, b = Math.min(length, d + 10 * scale) / length;
            ink.line(start.x + dx * a, start.y + dy * a, start.x + dx * b, start.y + dy * b, 6 * scale, rgba);
        }
    }

    private static void crosshair(Vector3 p, int argb, float scale, Stroke ink) {
        float radius = 8 * scale, arm = 12 * scale;
        for (int pass = 0; pass < 2; pass++) {
            int color = pass == 0 ? 0x000000FF : Integer.rotateLeft(argb, 8);
            float width = (pass == 0 ? 4 : 2) * scale;
            float x = p.x + radius, y = p.y;
            for (int i = 1; i <= 32; i++) {
                double a = i * Math.PI / 16;
                float nextX = p.x + (float) Math.cos(a) * radius, nextY = p.y + (float) Math.sin(a) * radius;
                ink.line(x, y, nextX, nextY, width, color);
                x = nextX;
                y = nextY;
            }
            ink.line(p.x - arm, p.y, p.x + arm, p.y, width, color);
            ink.line(p.x, p.y - arm, p.x, p.y + arm, width, color);
        }
    }
}
