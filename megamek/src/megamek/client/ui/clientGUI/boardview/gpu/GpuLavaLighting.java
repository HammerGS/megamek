/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.function.IntConsumer;

import org.megamek.render.math.Vector3;

/**
 * Shared local light: installed lava, burning hexes and luminous fungi, and each frame's fireballs and weapon fire.
 * Every visible emitter is binned on the board plane: each grid cell lists the emitters whose reach overlaps it, so a
 * lit pixel evaluates only those. An emitter is a point, or a segment such as a beam.
 */
final class GpuLavaLighting {
    /**
     * An emitter; {@code tile} indexes the scene's tiles for the field-of-view mask, or is negative for an effect. A
     * segment (a beam or a flamer stream) runs from {@code position} to {@code end} as a tube of {@code radius}, in
     * world units, and spreads the light of a point of the same power and size along its length. A point has no end.
     */
    record Source(int tile, Vector3 position, float power, Vector3 color, float size, Vector3 end, float radius) {
        Source(int tile, Vector3 position, float power, Vector3 color, float size) {
            this(tile, position, power, color, size, null, 0);
        }
    }

    /** A burning hex's flames: warmer and dimmer than molten lava, reaching about two hexes. */
    private static final Vector3 FIRE = new Vector3(2f, .8f, .22f);

    static Source fire(int index, BoardScene.Tile tile) {
        var flames = BoardGeometry.center(tile.coords(), tile.elevation());
        flames.z += BoardRelief.metres(4);
        return new Source(index, flames, .2f + .08f * tile.fireSmoke().fire(), FIRE, BoardGeometry.width() * .9f);
    }

    static Source lava(int index, BoardScene.Tile tile, GpuAssets assets) {
        var point = BoardGeometry.center(tile.coords(), tile.elevation());
        boolean molten = tile.liquid().molten();
        if (molten) point.z = BoardGeometry.waterZ(tile);
        point.z += BoardRelief.metres(.7f);
        // The same authored source as the surface, averaged once by its asset owner before shore attenuation.
        // The existing disk/falloff remains an area-light approximation; solid spill is unchanged.
        GpuAssets.LavaEmission emission = molten ? assets.lavaEmission() : null;
        if (molten && emission.red() == 0 && emission.green() == 0 && emission.blue() == 0) { return null; }
        Vector3 color = molten ? new Vector3(emission.red(), emission.green(), emission.blue())
              : new Vector3(1.8f, .24f, .025f);
        return new Source(index, point, molten ? 1f : .035f, color, BoardGeometry.width());
    }

    private static Vector3 end(Source source) { return source.end() == null ? source.position() : source.end(); }

    /**
     * The source's light reaches exactly zero at twice its size, in 3D and so also
     * on the board plane. The 0.1% margin keeps float rounding in the shader's cell and distance from excluding a
     * pixel the light still touches.
     */
    private static float reach(Source source) { return 2 * Math.max(source.size(), .001f) * 1.001f; }

    /** Board-plane coverage of the Vulkan frame's effect masks. */
    record Grid(float originX, float originY, float cell, int columns, int rows) {

        static Grid covering(List<Source> visible, int limit) {
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (Source source : visible) {
                float reach = reach(source);
                Vector3 end = end(source);
                minX = Math.min(minX, Math.min(source.position().x, end.x) - reach);
                minY = Math.min(minY, Math.min(source.position().y, end.y) - reach);
                maxX = Math.max(maxX, Math.max(source.position().x, end.x) + reach);
                maxY = Math.max(maxY, Math.max(source.position().y, end.y) + reach);
            }
            // A widely scattered volley uses larger cells without dropping an emitter or clipping a beam.
            float span = Math.max(maxX - minX, maxY - minY);
            float cell = Math.max(BoardGeometry.width(), span / limit);
            return new Grid(minX, minY, cell, (int) ((maxX - minX) / cell) + 1, (int) ((maxY - minY) / cell) + 1);
        }

        /**
         * Visits each cell whose square the source's reach overlaps on the board plane: a disk round a point, a capsule
         * round a segment.
         */
        void overlapped(Source source, IntConsumer action) {
            float reach = reach(source), x = source.position().x - originX, y = source.position().y - originY;
            float endX = end(source).x - originX, endY = end(source).y - originY;
            int x0 = Math.max(0, (int) Math.floor((Math.min(x, endX) - reach) / cell));
            int x1 = Math.min(columns - 1, (int) Math.floor((Math.max(x, endX) + reach) / cell));
            int y0 = Math.max(0, (int) Math.floor((Math.min(y, endY) - reach) / cell));
            int y1 = Math.min(rows - 1, (int) Math.floor((Math.max(y, endY) + reach) / cell));
            for (int row = y0; row <= y1; row++) {
                for (int column = x0; column <= x1; column++) {
                    if (squaredDistance(x, y, endX, endY, column * cell, row * cell, (column + 1) * cell,
                          (row + 1) * cell) <= reach * reach) {
                        action.accept(row * columns + column);
                    }
                }
            }
        }
    }

    /**
     * The squared distance from the segment between (x, y) and (endX, endY), a point where they agree, to the
     * rectangle from (left, bottom) to (right, top): zero where the segment crosses it, otherwise the least distance
     * from an end to the rectangle or from a corner to the segment.
     */
    private static float squaredDistance(float x, float y, float endX, float endY, float left, float bottom, float right,
          float top) {
        float dx = Math.max(0, Math.max(left - x, x - right));
        float dy = Math.max(0, Math.max(bottom - y, y - top));
        float nearest = dx * dx + dy * dy;
        if (nearest == 0 || (x == endX && y == endY)) { return nearest; }
        // Clip the segment to the rectangle (Liang-Barsky): any part left inside means they cross.
        float alongX = endX - x, alongY = endY - y, enter = 0, exit = 1;
        for (int axis = 0; axis < 2; axis++) {
            float start = axis == 0 ? x : y, delta = axis == 0 ? alongX : alongY;
            float low = axis == 0 ? left : bottom, high = axis == 0 ? right : top;
            if (delta == 0) {
                if (start < low || start > high) { exit = -1; }
            } else {
                float a = (low - start) / delta, b = (high - start) / delta;
                enter = Math.max(enter, Math.min(a, b));
                exit = Math.min(exit, Math.max(a, b));
            }
        }
        if (enter <= exit) { return 0; }
        dx = Math.max(0, Math.max(left - endX, endX - right));
        dy = Math.max(0, Math.max(bottom - endY, endY - top));
        nearest = Math.min(nearest, dx * dx + dy * dy);
        float length2 = alongX * alongX + alongY * alongY;
        for (int corner = 0; corner < 4; corner++) {
            float cornerX = ((corner & 1) == 0 ? left : right) - x, cornerY = (corner < 2 ? bottom : top) - y;
            float t = Math.clamp((cornerX * alongX + cornerY * alongY) / length2, 0, 1);
            float offX = cornerX - t * alongX, offY = cornerY - t * alongY;
            nearest = Math.min(nearest, offX * offX + offY * offY);
        }
        return nearest;
    }
}
