/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Map;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.board.Coords;

/** Shoreline selection and the water heights, depths and tints carried by terrain vertices. */
final class TerrainShore {
    private TerrainShore() { }

    static final String BEACH_MATERIAL = "beach-ground";

    /** The tile itself when it holds open water that can cover a face; frozen, molten and dry tiles do not. */
    static BoardScene.Tile openWater(BoardScene.Tile tile) {
        return tile != null && tile.liquid().present() && !tile.liquid().molten() && !tile.frozen() ? tile : null;
    }

    /** Open clear water (neither frozen nor molten, the clear palette): what a beach and a body of open water are of. */
    static boolean clearWater(BoardScene.Tile tile) {
        return openWater(tile) != null && GpuWaterShader.palette(tile.liquid()) == GpuWaterShader.CLEAR;
    }

    /**
     * Whether a hex holds still water: open clear water whose surface current (GpuWaterShader#surfaceCurrents, in hex
     * widths a second) is slower than .05, where the surface's own measure of running water (water-pool.glsl's flowing)
     * crosses one half. Where it is open water too ({@link #openWaters}), its shore is a beach, sand down to a shelf
     * under the water; running water, a pond and a small lake keep the soil bank's earth and
     * gravel.
     */
    static boolean stillWater(BoardScene.Tile tile, Map<Coords, BoardFlow.Current> currents) {
        if (!clearWater(tile)) { return false; }
        BoardFlow.Current current = currents.getOrDefault(tile.coords(), BoardFlow.Current.STILL);
        // A river's tail passes through exactly .05 (surfaceCurrents' fade): that hex runs, whatever the rounding.
        return GpuWaterShader.speed(current) < .0499f;
    }

    /**
     * The hexes of open water: every connected body of clear water at one level that holds a hex three or more hex
     * steps from the nearest hex that is not its water (land, another liquid, ice, another level). Beyond the board
     * the water runs on. A sea or a large lake is open water; a river arm, a pond and a small lake are not.
     */
    static BitSet openWaters(BoardScene scene) {
        // Only the first two rings from land disqualify a seed. No distance field is needed offshore.
        BitSet coastal = new BitSet(scene.tiles().size());
        for (var tile : scene.tiles()) {
            if (!clearWater(tile)) { continue; }
            for (int direction = 0; direction < 6; direction++) {
                var next = scene.neighbor(tile, direction);
                if (next == null || (next.elevation() == tile.elevation() && clearWater(next))) { continue; }
                coastal.set(scene.index(tile.coords()));
                for (int side = 0; side < 6; side++) {
                    var inner = scene.neighbor(tile, side);
                    if (clearWater(inner) && inner.elevation() == tile.elevation()) {
                        coastal.set(scene.index(inner.coords()));
                    }
                }
                break;
            }
        }
        // One offshore seed opens its entire connected body, including any narrow inlets.
        BitSet open = new BitSet(scene.tiles().size());
        ArrayDeque<BoardScene.Tile> queue = new ArrayDeque<>();
        for (var seed : scene.tiles()) {
            if (!clearWater(seed)) { continue; }
            int start = scene.index(seed.coords());
            if (coastal.get(start) || open.get(start)) { continue; }
            open.set(start);
            queue.add(seed);
            while (!queue.isEmpty()) {
                var tile = queue.remove();
                for (int direction = 0; direction < 6; direction++) {
                    var next = scene.neighbor(tile, direction);
                    if (!clearWater(next) || next.elevation() != seed.elevation()) { continue; }
                    int index = scene.index(next.coords());
                    if (!open.get(index)) {
                        open.set(index);
                        queue.add(next);
                    }
                }
            }
        }
        return open;
    }

    /** Only the first ring can contribute a sandy shore to this tile. */
    static boolean nearBeach(BoardScene scene, BoardScene.Tile tile, Map<Coords, BoardFlow.Current> currents,
          BitSet open) {
        for (int direction = -1; direction < 6; direction++) {
            var next = direction < 0 ? tile : scene.neighbor(tile, direction);
            if (next != null && (next.groundCover().sand() > 0
                  || (open.get(scene.index(next.coords())) && stillWater(next, currents)))) { return true; }
        }
        return false;
    }

    /** Append the same centre and first ring as Coords.allAtDistanceOrLess(1), starting northwest. */
    static void appendBeach(BoardScene scene, BoardScene.Tile tile, Map<Coords, BoardFlow.Current> currents,
          BitSet open, FloatArray edges) {
        appendBank(scene, tile, currents, open, edges);
        for (int side = 0; side < 6; side++) {
            appendBank(scene, scene.neighbor(tile, (side + 5) % 6), currents, open, edges);
        }
    }

    /** Store the midpoint in metres, water level and edge slope. An offset of four confines sand to existing cover. */
    static void appendBank(BoardScene scene, BoardScene.Tile land, Map<Coords, BoardFlow.Current> currents,
          BitSet open, FloatArray edges) {
        if (!BoardSurfaceBlend.natural(land)
              || (land.surface() != BoardScene.Surface.GRASS && land.surface() != BoardScene.Surface.DIRT
              && land.surface() != BoardScene.Surface.TROPICAL && land.surface() != BoardScene.Surface.DESERT
              && land.groundCover().sand() == 0)) { return; }
        float metre = BoardRelief.metres(1);
        for (int edge = 0; edge < 6; edge++) {
            BoardScene.Tile water = scene.neighbor(land, BoardGeometry.edgeDirection(edge));
            if (water == null || !clearWater(water) || land.elevation() < water.elevation()
                  || land.elevation() > water.elevation() + 1) { continue; }
            boolean beach = open.get(scene.index(water.coords())) && stillWater(water, currents);
            if (!beach && (land.groundCover().sand() == 0 || land.elevation() != water.elevation())) { continue; }
            Vector3 a = BoardGeometry.corner(land.coords(), 0, edge);
            Vector3 b = BoardGeometry.corner(land.coords(), 0, edge + 1);
            edges.add((a.x + b.x) / (2 * metre), (a.y + b.y) / (2 * metre), water.elevation(),
                  Math.signum((b.x - a.x) * (b.y - a.y)) + (beach ? 0 : 4));
        }
    }

    /** Depth-zero ownership in the sign of an otherwise nonnegative shore distance; no extra vertex channel. */
    static float shoreRim(float distance, BoardScene.Tile water) {
        return water.waterDepth() == 0 ? -1 - distance : distance;
    }

    /** Ground's otherwise unused blue range holds the fractional water level, preserving sloped-bed optics. */
    static Color waterColor(float occlusion, float waterHeight, float tint) {
        float level = (waterHeight + BoardGeometry.hexScale()) / BoardGeometry.level();
        return setWaterLevel(new Color(occlusion, 0, 0, tint), level);
    }

    static Color setWaterLevel(Color data, float level) {
        float whole = (float) Math.floor(level);
        data.g = Math.clamp((whole + 64) / 255f, 0, 1);
        data.b = (level - whole) / 8;
        return data;
    }

    /**
     * The tint of a water hex's ground: below a quarter, which tells the shader to wet it and tint it under the hex's
     * water. It packs the water's palette with the nearest step's height in levels, up to seven, as terrain-sculpt.frag
     * unpacks them; packed colours keep only even alpha bytes.
     */
    static float shoreTint(float palette, float levels) {
        return (16 * palette + 1 + 2 * Math.clamp(levels, 0, 7)) / 255f;
    }
}
