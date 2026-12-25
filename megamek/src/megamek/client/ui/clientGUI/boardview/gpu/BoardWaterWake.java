/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Rectangle;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import megamek.common.board.Coords;

/**
 * Persistent surface marks shared by both renderers. Foam and churn drift downstream and fade.
 * The lee and cut tiles follow the current poses. Only the touched rectangle needs a transfer.
 */
final class BoardWaterWake {
    /** Texels along the board's longer side, and the finest texel in metres. */
    static final int SIZE = 512;
    private static final float FINEST_METRES = 1;
    /** Seconds over which foam and churn fade to 1/e. */
    private static final float FOAM_SECONDS = 3f, CHURN_SECONDS = 2f;
    /** Compare by identity. Still water has its own shared current and a null texel has yet to be looked up. */
    private static final BoardFlow.Current DRY = new BoardFlow.Current(0, 0);

    final Rectangle dirty = new Rectangle();
    private final Rectangle packed = new Rectangle();
    private float driftX, driftY;
    private boolean clear;
    private int width, height;
    private float texel, originX, originY;
    private float[] foam, churn;
    private BoardFlow.Current[] flow;
    // Sparse trails can be far apart. Only rows within the current's reach need advection.
    private int[] first, last;
    // Only the active patch needs scratch space. The advection pass finishes before the new lee and line are drawn.
    private float[] lee, line;
    private ByteBuffer bytes;
    /** The scene and currents the texels' ground was looked up on. */
    private BoardScene scene;
    private List<BoardScene.Tile> tiles;
    private Map<Coords, BoardFlow.Current> currents;
    /** The texel rectangle holding anything, inclusive; empty when x0 > x1. */
    private int x0 = 1, y0 = 1, x1 = 0, y1 = 0;
    /** World XY to the map's UV: scale XY, offset XY. */
    final float[] mapping = new float[4];

    int width() { return width; }
    int height() { return height; }
    boolean active() { return x0 <= x1; }

    /** Tightly packed RGBA8 for dirty, valid until the next update. */
    ByteBuffer pixels() { return bytes.rewind(); }

    /** A rewind discards the future trail. Keep its bounds so the next upload also erases those texels. */
    void clearOnNextUpdate() { clear = active(); }

    /** A replacement image has none of the old texels, even if the first pose packs exactly the same bytes. */
    void invalidateUpload() { packed.setBounds(0, 0, 0, 0); }

    /** Follows the board's tiles, then fades, drifts and marks the map. */
    void update(BoardScene scene, Map<Coords, BoardFlow.Current> currents, GpuWaders waders, float wind, float windX,
          float windY, float clock, float delta) {
        dirty.setBounds(0, 0, 0, 0);
        if (scene == null || (!active() && waders.count == 0)) { return; }
        if (tiles != scene.tiles() || this.currents != currents) {
            cover(scene);
            this.currents = currents;
            driftX = 0;
            driftY = 0;
            for (var current : currents.values()) {
                driftX = Math.max(driftX, Math.abs(current.u()) * BoardGeometry.width());
                driftY = Math.max(driftY, Math.abs(current.v()) * BoardGeometry.height());
            }
        }
        this.scene = scene;
        if (clear) { delta = 0; }
        // Include downstream destinations beyond last frame's rectangle, even after the unit leaves.
        int dx = Math.min(width, (int) Math.ceil(driftX * delta / texel));
        int dy = Math.min(height, (int) Math.ceil(driftY * delta / texel));
        int ax0 = active() ? x0 - dx : width, ay0 = active() ? y0 - dy : height;
        int ax1 = active() ? x1 + dx : -1, ay1 = active() ? y1 + dy : -1;
        for (int i = 0; i < waders.count; i++) {
            float reach = Math.max(waders.shapes[i * 4], waders.shapes[i * 4 + 1]) * 2.5f;
            ax0 = Math.min(ax0, column(waders.bodies[i * 4] - reach));
            ax1 = Math.max(ax1, column(waders.bodies[i * 4] + reach));
            ay0 = Math.min(ay0, row(waders.bodies[i * 4 + 1] - reach));
            ay1 = Math.max(ay1, row(waders.bodies[i * 4 + 1] + reach));
        }
        ax0 = Math.max(ax0, 0);
        ay0 = Math.max(ay0, 0);
        ax1 = Math.min(ax1, width - 1);
        ay1 = Math.min(ay1, height - 1);
        if (ax0 > ax1 || ay0 > ay1) { return; }
        dirty.setBounds(ax0, ay0, ax1 - ax0 + 1, ay1 - ay0 + 1);
        int cells = dirty.width * dirty.height;
        if (line == null || line.length < cells) {
            int capacity = Math.min(width * height, 2 * cells);
            lee = new float[capacity];
            line = new float[capacity];
            bytes = ByteBuffer.allocateDirect(capacity * Integer.BYTES);
        }
        if (clear) {
            for (int y = y0; y <= y1; y++) {
                Arrays.fill(foam, y * width + x0, y * width + x1 + 1, 0);
                Arrays.fill(churn, y * width + x0, y * width + x1 + 1, 0);
            }
            clear = false;
        } else if (active()) {
            fadeAndDrift(delta, dx, dy, lee, line);
        }
        Arrays.fill(lee, 0, cells, 0);
        Arrays.fill(line, 0, cells, 0);
        for (int i = 0; i < waders.count; i++) { mark(waders, i, wind, windX, windY, clock); }
        // The region holding anything now; what it no longer holds is uploaded as zeros once more.
        int nx0 = width, ny0 = height, nx1 = -1, ny1 = -1, local = 0;
        for (int y = ay0; y <= ay1; y++) {
            first[y] = width;
            last[y] = -1;
            for (int x = ax0; x <= ax1; x++, local++) {
                int t = y * width + x;
                if (foam[t] > .004f || churn[t] > .004f || lee[local] > .004f || line[local] > .004f) {
                    first[y] = Math.min(first[y], x);
                    last[y] = x;
                } else {
                    foam[t] = 0;
                    churn[t] = 0;
                    lee[local] = 0;
                    line[local] = 0;
                }
            }
            if (last[y] >= 0) {
                nx0 = Math.min(nx0, first[y]);
                nx1 = Math.max(nx1, last[y]);
                ny0 = Math.min(ny0, y);
                ny1 = y;
            }
        }
        pack(ax0, ay0, ax1, ay1);
        x0 = nx0;
        y0 = ny0;
        x1 = nx1;
        y1 = ny1;
    }

    /** Fades the region and carries it along the surface current (semi-Lagrangian, bilinear). */
    private void fadeAndDrift(float delta, int dx, int dy, float[] scratchFoam, float[] scratchChurn) {
        float keepFoam = (float) Math.exp(-delta / FOAM_SECONDS), keepChurn = (float) Math.exp(-delta / CHURN_SECONDS);
        boolean drift = dx > 0 || dy > 0;
        int columns = dirty.width, rows = dirty.height, axLimit = dirty.x + columns - 1;
        if (drift) {
            for (int y = 0; y < rows; y++) {
                int start = (dirty.y + y) * width + dirty.x;
                System.arraycopy(foam, start, scratchFoam, y * columns, columns);
                System.arraycopy(churn, start, scratchChurn, y * columns, columns);
            }
        }
        float scaleX = -BoardGeometry.width(), scaleY = BoardGeometry.height();
        for (int y = dirty.y; y < dirty.y + rows; y++) {
            // Trace the rows that can reach y in this step. Outside their expanded span both channels are zero.
            int left = width, right = -1;
            for (int row = Math.max(y0, y - dy); row <= Math.min(y1, y + dy); row++) {
                left = Math.min(left, first[row]);
                right = Math.max(right, last[row]);
            }
            if (right < 0) { continue; }
            for (int x = Math.max(dirty.x, left - dx); x <= Math.min(axLimit, right + dx); x++) {
                int t = y * width + x;
                var velocity = current(t);
                if (velocity == DRY) {
                    foam[t] = 0;
                    churn[t] = 0;
                } else if (!drift || velocity == BoardFlow.Current.STILL) {
                    foam[t] *= keepFoam;
                    churn[t] *= keepChurn;
                } else {
                    float sx = x - velocity.u() * scaleX * delta / texel;
                    float sy = y - velocity.v() * scaleY * delta / texel;
                    int ix = (int) Math.floor(sx), iy = (int) Math.floor(sy);
                    float fx = sx - ix, fy = sy - iy;
                    ix -= dirty.x;
                    iy -= dirty.y;
                    foam[t] = sample(scratchFoam, ix, iy, fx, fy, columns, rows) * keepFoam;
                    churn[t] = sample(scratchChurn, ix, iy, fx, fy, columns, rows) * keepChurn;
                }
            }
        }
    }

    private static float sample(float[] grid, int x, int y, float fx, float fy, int columns, int rows) {
        return lerp(lerp(at(grid, x, y, columns, rows), at(grid, x + 1, y, columns, rows), fx),
              lerp(at(grid, x, y + 1, columns, rows), at(grid, x + 1, y + 1, columns, rows), fx), fy);
    }

    private static float at(float[] grid, int x, int y, int columns, int rows) {
        return x < 0 || y < 0 || x >= columns || y >= rows ? 0 : grid[y * columns + x];
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    /**
     * One unit's marks, in its footprint's frame (GpuWaders): its cut tile, the pile on the face the water presses on,
     * churn and foam shed from the sides and stern as the flow separates, surf on the windward face, and the lee.
     */
    private void mark(GpuWaders waders, int i, float wind, float windX, float windY, float clock) {
        float cx = waders.bodies[i * 4], cy = waders.bodies[i * 4 + 1], radius = waders.bodies[i * 4 + 2];
        float a = Math.max(waders.shapes[i * 4], 1e-3f), b = Math.max(waders.shapes[i * 4 + 1], 1e-3f);
        float axisX = waders.shapes[i * 4 + 2], axisY = waders.shapes[i * 4 + 3];
        float sx = waders.flows[i * 4], sy = waders.flows[i * 4 + 1];
        float piled = waders.flows[i * 4 + 2], flowing = waders.flows[i * 4 + 3];
        float windy = exposure(wind), surf = surf(windy, clock, cx, cy), half = waders.cutHalf(i);
        boolean hull = (waders.multiHex & (1 << i)) != 0;
        // The waterline where the cut has nothing: a thin band just outside the footprint.
        float waterline = .15f * radius, rim = .08f * radius + .5f * texel;
        // The lee: downwind of the unit, as wide as it across the wind, widening and filling in over 2.5 radii.
        float acrossWindX = -windY, acrossWindY = windX;
        float leeHalf = (float) Math.hypot(a * (acrossWindX * axisX + acrossWindY * axisY),
              b * (-acrossWindX * axisY + acrossWindY * axisX));
        float reach = Math.max(a, b) * 2.5f;
        int mx0 = Math.max(column(cx - reach), 0), mx1 = Math.min(column(cx + reach), width - 1);
        int my0 = Math.max(row(cy - reach), 0), my1 = Math.min(row(cy + reach), height - 1);
        for (int y = my0; y <= my1; y++) {
            for (int x = mx0; x <= mx1; x++) {
                int t = y * width + x;
                if (current(t) == DRY) { continue; }
                int local = (y - dirty.y) * dirty.width + x - dirty.x;
                float dx = originX + (x + .5f) * texel - cx, dy = originY + (y + .5f) * texel - cy;
                if (Math.abs(dx) < half && Math.abs(dy) < half) { line[local] = Math.max(line[local], .1f); }
                float qx = dx * axisX + dy * axisY, qy = -dx * axisY + dy * axisX;
                float gx = qx / (a * a), gy = qy / (b * b), g = (float) Math.hypot(gx, gy);
                float stretch = (float) Math.hypot(qx / a, qy / b);
                float outside = g > 1e-6f ? (stretch - 1) * stretch / g : -Math.min(a, b);
                if (outside < -.3f * radius) { continue; }
                // The outward normal in world axes, and how it faces the flow and the wind.
                float nx = g > 1e-6f ? (gx * axisX - gy * axisY) / g : 1;
                float ny = g > 1e-6f ? (gx * axisY + gy * axisX) / g : 0;
                float facing = nx * sx + ny * sy, ahead = Math.max(-facing, 0);
                float windward = Math.max(-(nx * windX + ny * windY), 0);
                float near = (float) Math.exp(-Math.max(outside, 0) / (.5f * radius));
                if (!hull) {
                    float off = (outside - waterline) / rim;
                    line[local] = Math.max(line[local], (float) Math.exp(-off * off));
                }
                float shed = Math.max(Math.max(facing, 0), 1 - Math.abs(facing)) * near * flowing;
                // Large hulls only deposit a trailing wake here. The posed cut supplies bow and windward foam.
                if (hull) { shed *= Math.max(facing, 0); }
                float f = hull ? shed : Math.max(Math.max(ahead * ahead * near * piled, shed),
                      (float) Math.pow(windward, 1.5) * near * surf);
                foam[t] = Math.max(foam[t], Math.min(f, 1));
                float down = dx * windX + dy * windY, abreast = dx * acrossWindX + dy * acrossWindY;
                if (windy > 0 && down > 0 && outside > 0) {
                    float wide = leeHalf * (1 + .5f * down / reach);
                    float shade = (float) Math.exp(-2 * abreast * abreast / (wide * wide))
                          * (1 - smooth(0, reach, down));
                    lee[local] = Math.max(lee[local], shade * windy);
                }
                churn[t] = Math.max(churn[t], Math.min(shed, 1));
            }
        }
    }

    /** Start breaking in a breeze, leaving headroom for gusts even in strong wind. */
    static float exposure(float wind) {
        return smooth(.05f, .3f, wind) * (.45f + .55f * wind);
    }

    /** Anchor the wave phase to the water. Nearby hulls share crests even as their atlas slots change. */
    static float surf(float exposure, float clock, float x, float y) {
        float phase = (.11f * x + .07f * y) / BoardRelief.metres(1);
        return exposure * (.6f + .4f * (float) Math.sin(clock * 1.3f - phase));
    }

    static float smooth(float edge0, float edge1, float x) {
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0, 1);
        return t * t * (3 - 2 * t);
    }

    private int column(float worldX) { return (int) Math.floor((worldX - originX) / texel); }

    private int row(float worldY) { return (int) Math.floor((worldY - originY) / texel); }

    /** All texels on a hex share the same board current. */
    private BoardFlow.Current current(int t) {
        if (flow[t] == null) {
            float x = originX + (t % width + .5f) * texel, y = originY + (t / width + .5f) * texel;
            BoardScene.Tile tile = BoardGeometry.tile(scene, x, y);
            boolean open = tile != null && tile.liquid().present() && !tile.liquid().molten() && !tile.frozen();
            flow[t] = open ? currents.getOrDefault(tile.coords(), BoardFlow.Current.STILL) : DRY;
        }
        return flow[t];
    }

    /**
     * The grid over the board's hexes. A board of the same extent keeps its map and marks (a building that falls
     * elsewhere leaves the trails alone); only its texels' ground is looked up again.
     */
    private void cover(BoardScene scene) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (BoardScene.Tile tile : scene.tiles()) {
            float x = BoardGeometry.centerX(tile.coords()), y = BoardGeometry.centerY(tile.coords());
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
        }
        float margin = BoardGeometry.width();
        minX -= margin;
        minY -= margin;
        maxX += margin;
        maxY += margin;
        float size = Math.max(Math.max(maxX - minX, maxY - minY) / SIZE, BoardRelief.metres(FINEST_METRES));
        int columns = Math.clamp((int) Math.ceil((maxX - minX) / size), 1, SIZE);
        int rows = Math.clamp((int) Math.ceil((maxY - minY) / size), 1, SIZE);
        tiles = scene.tiles();
        if (flow != null && columns == width && rows == height && size == texel && minX == originX
              && minY == originY) {
            Arrays.fill(flow, null);
            return;
        }
        texel = size;
        width = columns;
        height = rows;
        originX = minX;
        originY = minY;
        int n = width * height;
        foam = new float[n];
        churn = new float[n];
        flow = new BoardFlow.Current[n];
        first = new int[height];
        last = new int[height];
        lee = null;
        line = null;
        bytes = null;
        clear = false;
        invalidateUpload();
        mapping[0] = 1 / (texel * width);
        mapping[1] = 1 / (texel * height);
        mapping[2] = -originX / (texel * width);
        mapping[3] = -originY / (texel * height);
        x0 = 1;
        y0 = 1;
        x1 = 0;
        y1 = 0;
    }

    /** R foam, G churn, B lee, A footprint and cut presence. Avoid re-uploading a stationary pose. */
    private void pack(int ax0, int ay0, int ax1, int ay1) {
        boolean changed = !packed.equals(dirty);
        bytes.clear();
        int local = 0;
        for (int y = ay0; y <= ay1; y++) {
            for (int x = ax0; x <= ax1; x++, local++) {
                int t = y * width + x;
                int rgba = unit(foam[t]) << 24 | unit(churn[t]) << 16 | unit(lee[local]) << 8 | unit(line[local]);
                if (!changed && bytes.getInt(bytes.position()) != rgba) { changed = true; }
                bytes.putInt(rgba);
            }
        }
        bytes.flip();
        if (changed) { packed.setBounds(dirty); }
        else { dirty.setBounds(0, 0, 0, 0); }
    }

    private static int unit(float value) { return Math.round(Math.min(value, 1) * 255); }
}
