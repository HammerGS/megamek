/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Map;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;

/** Terrain and structure heights with the sampling pattern used by both sky visibility backends. */
final class BoardSkyVisibility {
    /**
     * How strongly the board's relief and buildings hide the sky, 0 to 1: 1 their full darkening, .5 half of it. 0 leaves
     * it out of every program and searches nothing.
     */
    static final float STRENGTH = 1;
    /** The cells' horizontal size in metres, coarser where the board would need more than MAX_CELLS along a side. */
    static final float CELL_METRES = 4;
    private static final int MAX_CELLS = 256;
    private static final int MAX_LAYERS = 64;
    /** Azimuths searched for the horizon; each search walks outwards in steps growing by STEP_GROWTH up to REACH. */
    static final int DIRECTIONS = 16;
    private static final float REACH_METRES = 300;
    private static final float STEP_GROWTH = 1.25f;

    private BoardSkyVisibility() { }

    /**
     * The board's tops and the volume's frame, all in world units: {@code heights} the tops; {@code floors} the level each
     * cell's centre stands at, its hex's surface or the top of a structure covering it, without the tops' half cell of
     * reach. Both NaN off the board.
     */
    record Field(int width, int height, int layers, float x, float y, float z, float cell, float layer,
          float[] heights, float[] floors) {
        /**
         * Consecutive samples for each direction, in quadrant order. Each triple holds XY offsets in cells and
         * distance in world units. Both searches round only after adding the offsets to the receiver's cell.
         */
        float[] rays() {
            float reach = BoardRelief.metres(REACH_METRES) / cell;
            int steps = 0;
            for (float step = 1; step <= reach; step *= STEP_GROWTH) { steps++; }
            float[] samples = new float[DIRECTIONS * steps * 3];
            int at = 0;
            for (int d = 0; d < DIRECTIONS; d++) {
                // A half step gives each quarter the same number of whole azimuths.
                float angle = (d + .5f) * MathUtils.PI2 / DIRECTIONS;
                float cos = MathUtils.cos(angle), sin = MathUtils.sin(angle);
                for (float step = 1; step <= reach; step *= STEP_GROWTH) {
                    samples[at++] = cos * step;
                    samples[at++] = sin * step;
                    samples[at++] = step * cell;
                }
            }
            return samples;
        }
    }

    /**
     * The hexes' surfaces and what stands on their structures (a building, fuel tank or industrial plant: its kit, height
     * and connections follow its features; a collapse changes them), and the board geometry that places them.
     */
    static long signature(BoardScene scene) {
        long result = Float.floatToIntBits(BoardGeometry.level()) * 31L + Float.floatToIntBits(BoardGeometry.width());
        for (BoardScene.Tile tile : scene.tiles()) {
            result = result * 31 + tile.coords().hashCode();
            result = result * 31 + Float.floatToIntBits(BoardGeometry.surfaceZ(tile));
            if (tile.cover().structure() != 0) { result = result * 31 + tile.features().hashCode(); }
        }
        return result;
    }

    /** Projected structure cells. A fringe shades the next cell without raising the floor of an alley. */
    record Roof(int start, int width, float top, byte[] coverage) {
        private static final byte FRINGE = 1, SOLID = 2;

        long bytes() { return 128L + coverage.length; }

        void add(int stride, float[] heights, float[] floors) {
            for (int row = start, i = 0; i < coverage.length; row += stride) {
                for (int at = row; at < row + width; at++, i++) {
                    if (coverage[i] != 0 && floors[at] < top) {
                        heights[at] = Math.max(heights[at], top);
                        if (coverage[i] == SOLID) { floors[at] = top; }
                    }
                }
            }
        }
    }

    static Field field(BoardScene scene) { return field(scene, null); }

    /**
     * The board's tops at the cells' centres, and the layers that span them: the hexes' surfaces, raised to the top of a
     * structure's body (BoardObstacles#structures) where it reaches within half a cell of the centre, so a wall thinner
     * than a cell still counts and the ground between a building and its hex's edge stays ground. The floors take a
     * body's top only where it covers the centre, so an alley that reach fills keeps its ground. Worker thread.
     */
    static Field field(BoardScene scene, Map<Coords, Roof> roofs) {
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (BoardScene.Tile tile : scene.tiles()) {
            float x = BoardGeometry.centerX(tile.coords()), y = BoardGeometry.centerY(tile.coords());
            minX = Math.min(minX, x - BoardGeometry.width() / 2);
            maxX = Math.max(maxX, x + BoardGeometry.width() / 2);
            minY = Math.min(minY, y - BoardGeometry.height() / 2);
            maxY = Math.max(maxY, y + BoardGeometry.height() / 2);
        }
        float cell = Math.max(BoardRelief.metres(CELL_METRES), Math.max(maxX - minX, maxY - minY) / MAX_CELLS);
        int width = Math.max(1, (int) Math.ceil((maxX - minX) / cell));
        int height = Math.max(1, (int) Math.ceil((maxY - minY) / cell));
        float[] heights = new float[width * height];
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                BoardScene.Tile tile = BoardGeometry.tile(scene, minX + (i + .5f) * cell, minY + (j + .5f) * cell);
                heights[j * width + i] = tile == null ? Float.NaN : BoardGeometry.surfaceZ(tile);
            }
        }
        float[] floors = heights.clone();
        for (BoardScene.Tile tile : scene.tiles()) {
            if (tile.cover().structure() == 0) { continue; }
            var retained = roofs == null ? null : roofs.get(tile.coords());
            if (retained != null) {
                retained.add(width, heights, floors);
                continue;
            }
            var bodies = BoardObstacles.structures(scene, tile);
            for (var body : bodies) {
                var roof = project(body, minX, minY, cell, width, height);
                if (roof == null) { continue; }
                roof.add(width, heights, floors);
                if (roofs != null && bodies.size() == 1) { roofs.put(tile.coords(), roof); }
            }
        }
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        for (float z : heights) {
            // NaN, off the board, never wins a comparison.
            if (z < low) { low = z; }
            if (z > high) { high = z; }
        }
        // From a level under the lowest surface to two above the highest, where the whole sky shows.
        float bottom = low - BoardGeometry.level(), top = high + 2 * BoardGeometry.level();
        int layers = MathUtils.clamp((int) Math.ceil((top - bottom) / (BoardGeometry.level() / 2)) + 1, 2, MAX_LAYERS);
        return new Field(width, height, layers, minX + cell / 2, minY + cell / 2, bottom, cell,
              (top - bottom) / (layers - 1), heights, floors);
    }

    private static Roof project(BoardObstacles.Footprint body, float minX, float minY, float cell, int width, int height) {
        var box = body.bounds();
        int left = Math.max(0, (int) Math.ceil((box.min.x - minX) / cell - 1));
        int right = Math.min(width - 1, (int) Math.floor((box.max.x - minX) / cell));
        int bottom = Math.max(0, (int) Math.ceil((box.min.y - minY) / cell - 1));
        int top = Math.min(height - 1, (int) Math.floor((box.max.y - minY) / cell));
        if (left > right || bottom > top) { return null; }
        int stride = right - left + 1;
        byte[] coverage = new byte[stride * (top - bottom + 1)];
        var points = body.triangles();
        for (int n = 0; n < points.size(); n += 3) {
            Vector3 a = points.get(n), b = points.get(n + 1), c = points.get(n + 2);
            // The cells whose centres lie within half a cell of the triangle's bounds.
            int i0 = Math.max(left, (int) Math.ceil((Math.min(a.x, Math.min(b.x, c.x)) - minX) / cell - 1));
            int i1 = Math.min(right, (int) Math.floor((Math.max(a.x, Math.max(b.x, c.x)) - minX) / cell));
            int j0 = Math.max(bottom, (int) Math.ceil((Math.min(a.y, Math.min(b.y, c.y)) - minY) / cell - 1));
            int j1 = Math.min(top, (int) Math.floor((Math.max(a.y, Math.max(b.y, c.y)) - minY) / cell));
            for (int j = j0; j <= j1; j++) {
                for (int i = i0; i <= i1; i++) {
                    int at = (j - bottom) * stride + i - left;
                    if (coverage[at] == Roof.SOLID) { continue; }
                    float x = minX + (i + .5f) * cell, y = minY + (j + .5f) * cell;
                    if (BoardObstacles.Footprint.near(a, b, c, x, y, 0)) { coverage[at] = Roof.SOLID; }
                    else if (coverage[at] == 0 && BoardObstacles.Footprint.near(a, b, c, x, y, cell / 2)) {
                        coverage[at] = Roof.FRINGE;
                    }
                }
            }
        }
        return new Roof(bottom * width + left, stride, body.high(), coverage);
    }
}
