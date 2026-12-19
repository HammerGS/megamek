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
 * Four linear sweeps, rebuilt when water coverage, elevations or the skyline change. The board continues beyond its edge as
 * copies of its edge hexes, as the shore field already assumes: a lake or sea that reaches the edge has unlimited fetch
 * across it, never a bank, while a river leaving the board stays as narrow as it was. The lower half of the same
 * texture holds distance offshore (R) and the nearby and distant skyline (GB) for wind shelter.
 */
final class GpuWaterExposure implements Disposable {
    private static final int LAND = Integer.MIN_VALUE;
    /** Metres of open water encoded; water-wave.glsl's WATER_FETCH. Swell needs several hundred metres to grow. */
    static final float FETCH_METRES = 600;
    /** Metres from land encoded; water-wave.glsl's WATER_OFFSHORE. Further out the sea is the open sea. */
    static final float OFFSHORE_METRES = 480;
    private List<BoardScene.Tile> previous;
    private Lattice cached;
    private Texture texture;
    final float[] mapping = new float[4];

    /** Two tightly packed RGBA8 halves, fetch first. Height and world-to-UV mapping span the whole texture. */
    record Prepared(int width, int height, byte[] fetch, byte[] offshore, float[] mapping) { }

    private record Lattice(int width, int height, int[] levels, boolean[] land, byte[] skyline) {
        boolean same(Lattice other) {
            return other != null && width == other.width && height == other.height
                  && Arrays.equals(levels, other.levels) && Arrays.equals(land, other.land)
                  && Arrays.equals(skyline, other.skyline);
        }

        Prepared pixels() {
            float stepX = BoardGeometry.width() * .75f, stepY = BoardGeometry.height() * .5f;
            float dx = stepX / BoardRelief.metres(1), dy = stepY / BoardRelief.metres(1);
            // Texel centres follow column centres, with two rows per hex and odd columns offset one row.
            float firstX = BoardGeometry.width() * .5f - stepX;
            float firstY = -BoardGeometry.height() * .5f + stepY;
            float[] mapping = { 1 / (stepX * width), -1 / (stepY * 2 * height),
                  (.5f - firstX / stepX) / width, (.5f + firstY / stepY) / (2 * height) };
            var coast = offshore(land, width, height, dx, dy);
            // Distant samples span several hexes. Keep a narrow tower between two probes
            // visible, with a lower shoulder so a grazing wind only partly loses its chop.
            for (int i = 0; i < skyline.length; i++) {
                int x = i % width, y = i / width;
                int top = Byte.toUnsignedInt(skyline[i]);
                int peak = top;
                for (int row = Math.max(0, y - 1); row <= Math.min(height - 1, y + 1); row++) {
                    for (int col = Math.max(0, x - 1); col <= Math.min(width - 1, x + 1); col++) {
                        peak = Math.max(peak, Byte.toUnsignedInt(skyline[row * width + col]));
                    }
                }
                coast[i * 4 + 1] = skyline[i];
                coast[i * 4 + 2] = (byte) Math.max(top, peak - 1);
            }
            return new Prepared(width, 2 * height, fetch(levels, width, height, dx, dy), coast, mapping);
        }
    }

    /** Pure CPU preparation for renderers that upload the field with the board revision. */
    static Prepared prepare(BoardScene scene) {
        return lattice(scene).pixels();
    }

    private static Lattice lattice(BoardScene scene) {
        int w = scene == null ? 1 : scene.width() + 2, h = scene == null ? 1 : scene.height() * 2 + 4;
        int[] next = new int[w * h];
        Arrays.fill(next, LAND);
        boolean[] dry = new boolean[w * h];
        byte[] skyline = new byte[w * h];
        if (scene != null) {
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    // Texels beyond the board repeat the nearest edge hex.
                    int col = Math.clamp(x - 1, 0, scene.width() - 1);
                    int row = Math.clamp(Math.round((y - 1 - (col & 1)) * .5f), 0, scene.height() - 1);
                    BoardScene.Tile tile = scene.tile(new Coords(col, row));
                    if (tile == null) { continue; }
                    // Absolute levels, biased like the board elevation texture. The current
                    // cover owns surviving storeys; the permanent footing can outlive them.
                    float roof = Math.max(0, tile.cover().height());
                    for (var feature : tile.features()) {
                        if (!feature.ruined() && (feature.kind() == BoardScene.FeatureKind.BUILDING
                              || feature.kind() == BoardScene.FeatureKind.INDUSTRIAL
                              || feature.kind() == BoardScene.FeatureKind.FUEL_TANK)) {
                            roof = Math.max(roof, feature.elevation() + feature.height());
                        }
                    }
                    skyline[y * w + x] = (byte) Math.clamp(tile.elevation() + Math.round(roof) + 64, 0, 255);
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
        return new Lattice(w, h, next, dry, skyline);
    }

    Texture texture() { return texture; }

    void update(BoardScene scene) {
        if (texture != null && (scene == null || previous == scene.tiles())) { return; }
        Lattice next = lattice(scene);
        previous = scene == null ? null : scene.tiles();
        if (next.same(cached)) { return; }
        Prepared data = next.pixels();
        var pixels = new Pixmap(data.width(), data.height(), Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(data.fetch()).put(data.offshore()).flip();
            if (texture != null) { texture.dispose(); }
            texture = new Texture(pixels);
            texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        } finally { pixels.dispose(); }
        System.arraycopy(data.mapping(), 0, mapping, 0, mapping.length);
        cached = next;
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
     * The distance from the nearest land in red, over {@link #OFFSHORE_METRES}: two chamfer sweeps over the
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
            result[i * 4] = (byte) Math.round(distance[i] * 255 / OFFSHORE_METRES);
        }
        return result;
    }

    @Override
    public void dispose() {
        if (texture != null) { texture.dispose(); }
        texture = null; previous = null; cached = null;
    }
}
