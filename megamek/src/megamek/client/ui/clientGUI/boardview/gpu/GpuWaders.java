/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;
import megamek.common.board.Coords;

/**
 * Units standing partly in open water, as the water sees them each frame (BoardWaterWake marks the water with them):
 * where each crosses the surface, the shape of its footprint there, how fast it moves and how fast the water runs past
 * it. A unit wholly under the surface or clear above it stirs nothing. Every unit's motion is followed, in the water
 * or not, so one walking in arrives with its speed.
 */
final class GpuWaders {
    /** Most units the water reacts to at once. */
    static final int MAX = 12;
    /** Dimensions of the per-unit water cross-sections in the atlas, with a margin around the footprint. */
    static final int TILES = 4, TILE = 128;
    static final float CUT_HALF = 2.25f;
    /** The waterline's width and the reach of the foam near the unit, in its mean footprint radius... */
    private static final float BAND = .1f, NEAR = .5f;
    /** ...and at least these metres. */
    private static final float BAND_METRES = .35f, NEAR_METRES = 1.2f;
    /** Share of a unit's horizontal extent that meets the water: legs and hulls, not arms and turrets. */
    private static final float BODY = .4f;
    /** How quickly the measured motion and the current at the unit follow, per second; it smooths away jitter. */
    private static final float SMOOTHING = 6;
    /** The fastest the water sees a unit wade, metres per second: movement playback is time-compressed. */
    private static final float MAX_WADE_METRES = 8;

    /** Per unit: centre x and y, its footprint's mean radius and the drawn water's height, in world units. */
    final float[] bodies = new float[MAX * 4];
    /** Per unit: its model, whose cut at the water GpuWaterCut draws. */
    final ModelInstance[] instances = new ModelInstance[MAX];
    /**
     * Per unit: the direction the water runs past it (the current less its own motion), x and y, how hard it piles
     * on the face it presses on (by its dynamic head) and how hard it sheds from the sides and stern, 0 to 1.
     */
    final float[] flows = new float[MAX * 4];
    /** Per unit: its footprint, an ellipse: half-axes along its first and second axis, and the first's direction. */
    final float[] shapes = new float[MAX * 4];
    int count;
    /** Slots for large hulls and their parts. Their contact comes from the mesh, never a per-part oval. */
    int multiHex;

    private static final class Motion {
        int frame;
        float x, y, vx, vy, cx, cy;
    }

    private final Map<Object, Motion> movement = new HashMap<>();
    private int frame, tracked;

    /** OpenGL instances keep their identities. The Vulkan renderer can reassign a pose to another unit. */
    void update(BoardScene scene, Map<Coords, BoardFlow.Current> currents, List<? extends ModelInstance> units,
          List<BoundingBox> bounds, float delta) {
        begin();
        for (int i = 0; i < units.size() && scene != null; i++) {
            var instance = units.get(i);
            add(scene, currents, instance, instance, bounds.get(i), delta);
        }
        end();
    }

    void begin() {
        frame++;
        tracked = 0;
        count = 0;
        multiHex = 0;
    }

    /** Follow a posed unit by its stable key, including on land. Return its cut tile or -1 outside the surface. */
    int add(BoardScene scene, Map<Coords, BoardFlow.Current> currents, Object key, ModelInstance instance,
          BoundingBox box, float delta) {
        float x = box.getCenterX(), y = box.getCenterY();
        BoardScene.Tile tile = BoardGeometry.tile(scene, x, y);
        boolean water = tile != null && tile.liquid().present() && !tile.liquid().molten() && !tile.frozen();
        var current = water ? currents.getOrDefault(tile.coords(), BoardFlow.Current.STILL) : BoardFlow.Current.STILL;
        float wx = -current.u() * BoardGeometry.width(), wy = current.v() * BoardGeometry.height();
        var state = movement.get(key);
        if (state == null) {
            state = new Motion();
            movement.put(key, state);
            state.cx = wx;
            state.cy = wy;
        } else if (delta > 0) {
            float follow = Math.min(1, SMOOTHING * delta);
            state.vx += ((x - state.x) / delta - state.vx) * follow;
            state.vy += ((y - state.y) / delta - state.vy) * follow;
            state.cx += (wx - state.cx) * follow;
            state.cy += (wy - state.cy) * follow;
        }
        state.x = x;
        state.y = y;
        state.frame = frame;
        tracked++;
        if (!water || count == MAX) { return -1; }
        float surface = BoardGeometry.waterZ(tile);
        if (box.min.z >= surface || box.max.z <= surface) { return -1; }
        int at = count * 4;
        footprint(instance, at);
        bodies[at] = x;
        bodies[at + 1] = y;
        bodies[at + 2] = (float) Math.sqrt(shapes[at] * shapes[at + 1]);
        bodies[at + 3] = surface;
        instances[count] = instance;
        // Playback is time-compressed. Cap the speed through the water before applying the current.
        float speed = (float) Math.hypot(state.vx, state.vy), cap = BoardRelief.metres(MAX_WADE_METRES);
        float ux = state.cx - (speed > cap ? state.vx * cap / speed : state.vx);
        float uy = state.cy - (speed > cap ? state.vy * cap / speed : state.vy);
        float flow = (float) Math.hypot(ux, uy), flowMetres = flow / BoardRelief.metres(1);
        flows[at] = flow > 1e-4f ? ux / flow : 0;
        flows[at + 1] = flow > 1e-4f ? uy / flow : 0;
        flows[at + 2] = BoardWaterWake.smooth(.02f, .2f, flowMetres * flowMetres / (2 * 9.81f));
        flows[at + 3] = BoardWaterWake.smooth(.2f, 1.5f, flowMetres);
        return count++;
    }

    void end() {
        Arrays.fill(instances, count, MAX, null);
        if (tracked < movement.size()) { movement.values().removeIf(state -> state.frame != frame); }
    }

    /** Half the width of the tile holding this unit's cross-section in world space. */
    float cutHalf(int i) { return CUT_HALF * Math.max(shapes[i * 4], shapes[i * 4 + 1]); }

    /** World-to-tile transform, wind-driven surf and filter levels for waterlines and foam. */
    void cutParameters(int i, float wind, float windX, float windY, float clock,
          float[] tiles, int tileOffset, float[] winds, int windOffset) {
        float radius = bodies[i * 4 + 2], half = cutHalf(i), texel = 2 * half / TILE;
        // Keep the contact band measured in metres as the vessel grows across more hexes.
        if ((multiHex & (1 << i)) != 0) { radius = Math.min(radius, BoardRelief.metres(7)); }
        tiles[tileOffset] = bodies[i * 4] - half;
        tiles[tileOffset + 1] = bodies[i * 4 + 1] - half;
        tiles[tileOffset + 2] = 1 / (2 * half);
        tiles[tileOffset + 3] = lod(2 * Math.max(BAND * radius, BoardRelief.metres(BAND_METRES)) / texel);
        winds[windOffset] = windX;
        winds[windOffset + 1] = windY;
        winds[windOffset + 2] = BoardWaterWake.surf(BoardWaterWake.exposure(wind), clock,
              bodies[i * 4], bodies[i * 4 + 1]);
        winds[windOffset + 3] = lod(Math.max(NEAR * radius, BoardRelief.metres(NEAR_METRES)) / texel);
    }

    /** The mip level whose texel spans {@code texels} of the finest. */
    private static float lod(float texels) {
        return (float) (Math.log(Math.max(texels, 1)) / Math.log(2));
    }

    /** Project the two most nearly horizontal model axes onto the water plane. */
    private void footprint(ModelInstance instance, int at) {
        var local = UnitBounds.local(instance);
        float[] m = instance.transform.val;
        int up = Matrix4.M00;
        if (vertical(m, Matrix4.M01) > vertical(m, up)) { up = Matrix4.M01; }
        if (vertical(m, Matrix4.M02) > vertical(m, up)) { up = Matrix4.M02; }
        int first = up == Matrix4.M00 ? Matrix4.M01 : Matrix4.M00;
        int second = up == Matrix4.M02 ? Matrix4.M01 : Matrix4.M02;
        float a = first == Matrix4.M00 ? local.getWidth() : local.getHeight();
        float b = second == Matrix4.M01 ? local.getHeight() : local.getDepth();
        float firstLevel = (float) Math.hypot(m[first], m[first + 1]);
        float secondLevel = (float) Math.hypot(m[second], m[second + 1]);
        float floor = 2 * BoardGeometry.hexScale();
        shapes[at] = Math.max(BODY * a * firstLevel, floor);
        shapes[at + 1] = Math.max(BODY * b * secondLevel, floor);
        shapes[at + 2] = m[first] / Math.max(firstLevel, 1e-6f);
        shapes[at + 3] = m[first + 1] / Math.max(firstLevel, 1e-6f);
    }

    private static float vertical(float[] matrix, int column) {
        float x = matrix[column], y = matrix[column + 1], z = matrix[column + 2];
        return Math.abs(z) / ((float) Math.sqrt(x * x + y * y + z * z) + 1e-6f);
    }
}
