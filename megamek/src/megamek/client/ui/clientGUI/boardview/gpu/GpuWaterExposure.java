/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Disposable;
import megamek.common.board.Coords;

/**
 * Coarse directional wind fetch: how far open water runs from each point toward the west, east, south and north.
 * Four linear sweeps, rebuilt only when water coverage or elevations change. The board continues beyond its edge as
 * copies of its edge hexes, as the shore field already assumes: a lake or sea that reaches the edge has unlimited fetch
 * across it, never a bank, while a river leaving the board stays as narrow as it was. The lower half of the same
 * texture holds how far each point lies from the nearest land, which turns the water's tone from the coast's to the
 * open sea's (water-wave.glsl's waterOffshore).
 */
final class GpuWaterExposure implements Disposable {
    private static final int LAND = Integer.MIN_VALUE;
    /** Metres of open water encoded; water-wave.glsl's WATER_FETCH. Swell needs several hundred metres to grow. */
    static final float FETCH_METRES = 600;
    /** Metres from land encoded; water-wave.glsl's WATER_OFFSHORE. Further out the sea is the open sea. */
    static final float OFFSHORE_METRES = 480;
    private List<BoardScene.Tile> previous;
    private int[] levels;
    private boolean[] land;
    private Texture texture;
    private int width, height;
    final float[] mapping = new float[4];

    Texture texture() { return texture; }

    void update(BoardScene scene) {
        if (texture != null && (scene == null || previous == scene.tiles())) { return; }
        int w = scene == null ? 1 : scene.width() + 2, h = scene == null ? 1 : scene.height() * 2 + 4;
        int[] next = new int[w * h];
        Arrays.fill(next, LAND);
        boolean[] dry = new boolean[w * h];
        if (scene != null) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    // Texels beyond the board repeat the nearest edge hex.
                    int col = Math.clamp(x - 1, 0, scene.width() - 1);
                    int row = Math.clamp(Math.round((y - 1 - (col & 1)) * .5f), 0, scene.height() - 1);
                    BoardScene.Tile tile = scene.tile(new Coords(col, row));
                    if (tile == null) { continue; }
                    dry[y * w + x] = !tile.liquid().present() || tile.liquid().molten();
                    boolean open = tile.liquid().present() && !tile.liquid().molten() && !tile.frozen();
                    // The canonical rounded drop handles its own flow. Suppress wind swell smoothly before it.
                    for (int d = 0; open && d < 6; d++) {
                        var neighbor = scene.tile(tile.coords().translated(d));
                        if (neighbor != null && tile.liquid().connects(neighbor.liquid())
                              && neighbor.elevation() != tile.elevation()) { open = false; }
                    }
                    next[y * w + x] = open ? tile.elevation() : LAND;
                }
            }
        }
        previous = scene == null ? null : scene.tiles();
        if (texture != null && w == width && h == height && Arrays.equals(next, levels) && Arrays.equals(dry, land)) {
            return;
        }
        float stepX = BoardGeometry.width() * .75f, stepY = BoardGeometry.height() * .5f;
        byte[] fetch = fetch(next, w, h, stepX / BoardRelief.metres(1), stepY / BoardRelief.metres(1));
        byte[] offshore = offshore(dry, w, h, stepX / BoardRelief.metres(1), stepY / BoardRelief.metres(1));
        var pixels = new Pixmap(w, 2 * h, Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(fetch).put(offshore).flip();
            if (texture != null) { texture.dispose(); }
            texture = new Texture(pixels);
            texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        } finally { pixels.dispose(); }
        // Texel centres are at each column centre, with two rows per hex (odd columns offset one row).
        float firstX = BoardGeometry.width() * .5f - stepX;
        float firstY = -BoardGeometry.height() * .5f + stepY;
        // The fetch is the texture's upper half; the distance from land lies half a texture below it.
        mapping[0] = 1 / (stepX * w); mapping[1] = -1 / (stepY * 2 * h);
        mapping[2] = (.5f - firstX / stepX) / w; mapping[3] = (.5f + firstY / stepY) / (2 * h);
        levels = next; land = dry; width = w; height = h;
    }

    /**
     * RG fetch from the west/east, BA from the south/north, over {@link #FETCH_METRES}. A sweep that enters the lattice
     * over open water starts at the full fetch, since that water runs on beyond the board; land or a different pool
     * level stops it.
     */
    static byte[] fetch(int[] levels, int width, int height, float stepX, float stepY) {
        byte[] result = new byte[levels.length * 4];
        for (int channel = 0; channel < 4; channel++) {
            boolean reverse = channel == 1 || channel == 2;
            int stride = channel < 2 ? 1 : width;
            float step = channel < 2 ? stepX : stepY;
            float[] distance = new float[levels.length];
            for (int scan = 0; scan < levels.length; scan++) {
                int i = reverse ? levels.length - 1 - scan : scan;
                int from = i + (reverse ? stride : -stride);
                boolean edge = channel < 2 ? (reverse ? i % width == width - 1 : i % width == 0)
                      : from < 0 || from >= levels.length;
                if (levels[i] != LAND) {
                    distance[i] = edge ? FETCH_METRES : levels[from] == levels[i]
                          ? Math.min(FETCH_METRES, distance[from] + step) : 0;
                }
                result[i * 4 + channel] = (byte) Math.round(distance[i] * 255 / FETCH_METRES);
            }
        }
        return result;
    }

    /**
     * The distance from the nearest land in every channel, over {@link #OFFSHORE_METRES}: two chamfer sweeps over the
     * lattice. Water beyond the lattice runs on, so no land lies there.
     */
    static byte[] offshore(boolean[] dry, int width, int height, float stepX, float stepY) {
        float diagonal = (float) Math.hypot(stepX, stepY);
        float[] distance = new float[dry.length];
        for (int i = 0; i < dry.length; i++) { distance[i] = dry[i] ? 0 : OFFSHORE_METRES; }
        for (int pass = 0; pass < 2; pass++) {
            int back = pass == 0 ? -1 : 1;
            for (int scan = 0; scan < dry.length; scan++) {
                int i = pass == 0 ? scan : dry.length - 1 - scan, x = i % width, row = i / width + back;
                if (x + back >= 0 && x + back < width) {
                    distance[i] = Math.min(distance[i], distance[i + back] + stepX);
                }
                if (row < 0 || row >= height) { continue; }
                int beside = row * width + x;
                distance[i] = Math.min(distance[i], distance[beside] + stepY);
                if (x > 0) { distance[i] = Math.min(distance[i], distance[beside - 1] + diagonal); }
                if (x < width - 1) { distance[i] = Math.min(distance[i], distance[beside + 1] + diagonal); }
            }
        }
        byte[] result = new byte[dry.length * 4];
        for (int i = 0; i < dry.length; i++) {
            Arrays.fill(result, i * 4, i * 4 + 4, (byte) Math.round(distance[i] * 255 / OFFSHORE_METRES));
        }
        return result;
    }

    @Override
    public void dispose() {
        if (texture != null) { texture.dispose(); }
        texture = null; previous = null; levels = null; land = null;
    }
}
