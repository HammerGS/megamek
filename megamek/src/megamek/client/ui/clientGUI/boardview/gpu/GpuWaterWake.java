/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Disposable;
import megamek.common.board.Coords;

/**
 * The water units stir, as one small world-space map over the board that the water shader reads once (u_waterWake):
 * foam coverage in red, churn in green, the calm of a unit's lee in blue and, in alpha, where a unit's cut tile lies
 * (GpuWaterCut, 0.1) and its waterline band round its footprint, which the water draws where the cut has nothing
 * (the Tactical View's icons; both this frame's alone). Each frame the map fades and drifts with the surface
 * current, then every unit in the water (GpuWaders) leaves its marks on it (near the body the water draws its cut's
 * instead): foam piled on the face the water presses on (the relative flow's, or the wind's), and churn and foam
 * shed from its sides and stern. So a unit's trail is what it has left behind, drifting and fading, also once it has
 * stepped out; the water draws that foam as its own whitecaps and the churn as its own agitation (water-pool.glsl).
 * Built on the CPU over the region the units touch and uploaded as that region; no texture read back, no program of
 * its own. Render thread only.
 */
final class GpuWaterWake implements Disposable {
    /** Texels along the board's longer side, and the finest texel in metres. */
    private static final int SIZE = 512;
    private static final float FINEST_METRES = 1;
    /** Seconds over which foam and churn fade to 1/e. */
    private static final float FOAM_SECONDS = 3f, CHURN_SECONDS = 2f;
    /** A texel's ground, looked up the first time a unit's marks or trail reach it (#water). */
    private static final byte UNKNOWN = 0, WATER = 1, DRY = 2;

    private Texture texture;
    private int width, height;
    private float texel, originX, originY;
    private float[] foam, churn, lee, line, scratchFoam, scratchChurn, currentX, currentY;
    private byte[] ground;
    private ByteBuffer bytes;
    /** The scene and currents the texels' ground was looked up on. */
    private BoardScene scene;
    private List<BoardScene.Tile> tiles;
    private Map<Coords, BoardFlow.Current> currents;
    /** The texel rectangle holding anything, inclusive; empty when x0 > x1. */
    private int x0 = 1, y0 = 1, x1 = 0, y1 = 0;
    /** World XY to the map's UV: scale XY, offset XY. */
    final float[] mapping = new float[4];

    /** The map, or one empty texel before the first board (its mapping is then all zero). */
    Texture texture() {
        if (texture == null) { texture = texture(1, 1); }
        return texture;
    }

    /** Follows the board's tiles, then fades, drifts and marks the map. */
    void update(BoardScene scene, Map<Coords, BoardFlow.Current> currents, GpuWaders waders, float wind, float windX,
          float windY, float clock, float delta) {
        if (scene == null) { return; }
        if (tiles != scene.tiles() || this.currents != currents || ground == null) { cover(scene); }
        this.scene = scene;
        this.currents = currents;
        if (x0 > x1 && waders.count == 0) { return; }
        boolean empty = x0 > x1;
        int ax0 = empty ? Integer.MAX_VALUE : x0, ay0 = empty ? Integer.MAX_VALUE : y0;
        int ax1 = empty ? -1 : x1, ay1 = empty ? -1 : y1;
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
        fadeAndDrift(ax0, ay0, ax1, ay1, delta);
        // The lee and the cut tiles are this frame's alone.
        for (int y = ay0; y <= ay1; y++) {
            Arrays.fill(lee, y * width + ax0, y * width + ax1 + 1, 0);
            Arrays.fill(line, y * width + ax0, y * width + ax1 + 1, 0);
        }
        for (int i = 0; i < waders.count; i++) { mark(waders, i, wind, windX, windY, clock); }
        // The region holding anything now; what it no longer holds is uploaded as zeros once more.
        int nx0 = width, ny0 = height, nx1 = -1, ny1 = -1;
        for (int y = ay0; y <= ay1; y++) {
            for (int x = ax0; x <= ax1; x++) {
                int t = y * width + x;
                if (foam[t] > .004f || churn[t] > .004f || lee[t] > .004f || line[t] > .004f) {
                    nx0 = Math.min(nx0, x);
                    nx1 = Math.max(nx1, x);
                    ny0 = Math.min(ny0, y);
                    ny1 = Math.max(ny1, y);
                } else {
                    foam[t] = 0;
                    churn[t] = 0;
                }
            }
        }
        upload(ax0, ay0, ax1, ay1);
        x0 = nx0;
        y0 = ny0;
        x1 = nx1;
        y1 = ny1;
    }

    /** Fades the region and carries it along the surface current (semi-Lagrangian, bilinear). */
    private void fadeAndDrift(int ax0, int ay0, int ax1, int ay1, float delta) {
        float keepFoam = (float) Math.exp(-delta / FOAM_SECONDS), keepChurn = (float) Math.exp(-delta / CHURN_SECONDS);
        for (int y = ay0; y <= ay1; y++) {
            System.arraycopy(foam, y * width + ax0, scratchFoam, y * width + ax0, ax1 - ax0 + 1);
            System.arraycopy(churn, y * width + ax0, scratchChurn, y * width + ax0, ax1 - ax0 + 1);
        }
        for (int y = ay0; y <= ay1; y++) {
            for (int x = ax0; x <= ax1; x++) {
                int t = y * width + x;
                // Nothing marks dry ground (nor water that has frozen since).
                if (!water(t)) {
                    foam[t] = 0;
                    churn[t] = 0;
                    continue;
                }
                float sx = x - currentX[t] * delta / texel, sy = y - currentY[t] * delta / texel;
                int ix = (int) Math.floor(sx), iy = (int) Math.floor(sy);
                float fx = sx - ix, fy = sy - iy;
                foam[t] = sample(scratchFoam, ix, iy, fx, fy, ax0, ay0, ax1, ay1) * keepFoam;
                churn[t] = sample(scratchChurn, ix, iy, fx, fy, ax0, ay0, ax1, ay1) * keepChurn;
            }
        }
    }

    private float sample(float[] grid, int ix, int iy, float fx, float fy, int ax0, int ay0, int ax1, int ay1) {
        return lerp(lerp(at(grid, ix, iy, ax0, ay0, ax1, ay1), at(grid, ix + 1, iy, ax0, ay0, ax1, ay1), fx),
              lerp(at(grid, ix, iy + 1, ax0, ay0, ax1, ay1), at(grid, ix + 1, iy + 1, ax0, ay0, ax1, ay1), fx), fy);
    }

    private float at(float[] grid, int x, int y, int ax0, int ay0, int ax1, int ay1) {
        return x < ax0 || y < ay0 || x > ax1 || y > ay1 ? 0 : grid[y * width + x];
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
        float windy = smooth(.05f, .3f, wind), surf = surf(wind, clock, i), half = GpuWaterCut.half(waders, i);
        // The waterline where the cut has nothing: a thin band just outside the footprint (v11d's).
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
                if (!water(t)) { continue; }
                float dx = originX + (x + .5f) * texel - cx, dy = originY + (y + .5f) * texel - cy;
                if (Math.abs(dx) < half && Math.abs(dy) < half) { line[t] = Math.max(line[t], .1f); }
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
                float off = (outside - waterline) / rim;
                line[t] = Math.max(line[t], (float) Math.exp(-off * off));
                float shed = Math.max(Math.max(facing, 0), 1 - Math.abs(facing)) * near * flowing;
                float f = Math.max(Math.max(ahead * ahead * near * piled, shed),
                      (float) Math.pow(windward, 1.5) * near * surf);
                foam[t] = Math.max(foam[t], Math.min(f, 1));
                float down = dx * windX + dy * windY, abreast = dx * acrossWindX + dy * acrossWindY;
                if (windy > 0 && down > 0 && outside > 0) {
                    float wide = leeHalf * (1 + .5f * down / reach);
                    float shade = (float) Math.exp(-2 * abreast * abreast / (wide * wide))
                          * (1 - smooth(0, reach, down));
                    lee[t] = Math.max(lee[t], shade * windy);
                }
                churn[t] = Math.max(churn[t], Math.min(shed, 1));
            }
        }
    }

    /** The surf the wind raises on wader {@code i}'s windward face now, 0 to 1. */
    static float surf(float wind, float clock, int i) {
        return smooth(.05f, .3f, wind) * (.6f + .4f * (float) Math.sin(clock * 1.3f + i * 2.1f));
    }

    static float smooth(float edge0, float edge1, float x) {
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0, 1);
        return t * t * (3 - 2 * t);
    }

    private int column(float worldX) { return (int) Math.floor((worldX - originX) / texel); }

    private int row(float worldY) { return (int) Math.floor((worldY - originY) / texel); }

    /** True where the texel lies on open water; its ground and current are looked up the first time it is asked. */
    private boolean water(int t) {
        if (ground[t] == UNKNOWN) {
            float x = originX + (t % width + .5f) * texel, y = originY + (t / width + .5f) * texel;
            BoardScene.Tile tile = BoardGeometry.tile(scene, x, y);
            boolean open = tile != null && tile.liquid().present() && !tile.liquid().molten() && !tile.frozen();
            ground[t] = open ? WATER : DRY;
            BoardFlow.Current current = open ? currents.getOrDefault(tile.coords(), BoardFlow.Current.STILL)
                  : BoardFlow.Current.STILL;
            currentX[t] = -current.u() * BoardGeometry.width();
            currentY[t] = current.v() * BoardGeometry.height();
        }
        return ground[t] == WATER;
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
        int columns = Math.max(1, (int) Math.ceil((maxX - minX) / size));
        int rows = Math.max(1, (int) Math.ceil((maxY - minY) / size));
        tiles = scene.tiles();
        if (ground != null && columns == width && rows == height && size == texel && minX == originX
              && minY == originY) {
            Arrays.fill(ground, UNKNOWN);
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
        lee = new float[n];
        line = new float[n];
        scratchFoam = new float[n];
        scratchChurn = new float[n];
        currentX = new float[n];
        currentY = new float[n];
        ground = new byte[n];
        bytes = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder());
        if (texture != null) { texture.dispose(); }
        texture = texture(width, height);
        texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        mapping[0] = 1 / (texel * width);
        mapping[1] = 1 / (texel * height);
        mapping[2] = -originX / (texel * width);
        mapping[3] = -originY / (texel * height);
        x0 = 1;
        y0 = 1;
        x1 = 0;
        y1 = 0;
    }

    private static Texture texture(int width, int height) {
        var pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            pixels.setColor(0, 0, 0, 0);
            pixels.fill();
            // On unit 0, which ModelBatch's binder never assigns: #texture may first be asked mid-draw.
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
            return new Texture(pixels);
        } finally { pixels.dispose(); }
    }

    /** Uploads a texel rectangle of the map: foam in red, churn in green, the lee in blue, the waterline in alpha. */
    private void upload(int ax0, int ay0, int ax1, int ay1) {
        bytes.clear();
        for (int y = ay0; y <= ay1; y++) {
            for (int x = ax0; x <= ax1; x++) {
                int t = y * width + x;
                bytes.put(unit(foam[t])).put(unit(churn[t])).put(unit(lee[t])).put(unit(line[t]));
            }
        }
        bytes.flip();
        texture.bind();
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
        Gdx.gl.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, ax0, ay0, ax1 - ax0 + 1, ay1 - ay0 + 1, GL20.GL_RGBA,
              GL20.GL_UNSIGNED_BYTE, bytes);
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 4);
    }

    private static byte unit(float value) { return (byte) Math.round(Math.min(value, 1) * 255); }

    @Override
    public void dispose() {
        if (texture != null) { texture.dispose(); }
        texture = null;
        ground = null;
        bytes = null;
        scene = null;
        tiles = null;
        currents = null;
    }
}
