/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;
import megamek.common.board.Coords;

/**
 * Units standing partly in open water, as the water sees them each frame (GpuWaterWake marks the water with them):
 * where each crosses the surface, the shape of its footprint there, how fast it moves and how fast the water runs past
 * it. A unit wholly under the surface or clear above it stirs nothing. Every unit's motion is followed, in the water
 * or not, so one walking in arrives with its speed.
 */
final class GpuWaders {
    /** Most units the water reacts to at once. */
    static final int MAX = 12;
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
    private final Map<ModelInstance, float[]> previous = new IdentityHashMap<>();
    private final Map<ModelInstance, float[]> next = new IdentityHashMap<>();

    /**
     * Finds the units in open water. {@code units} are the same instances from frame to frame, in step with
     * {@code bounds}, their world bounds this frame; {@code currents} are the board's surface currents.
     */
    void update(BoardScene scene, Map<Coords, BoardFlow.Current> currents, List<ModelInstance> units,
          List<BoundingBox> bounds, float delta) {
        count = 0;
        next.clear();
        for (int i = 0; i < units.size() && scene != null; i++) {
            BoundingBox box = bounds.get(i);
            float x = box.getCenterX(), y = box.getCenterY();
            BoardScene.Tile tile = BoardGeometry.tile(scene, x, y);
            boolean water = tile != null && tile.liquid().present() && !tile.liquid().molten() && !tile.frozen();
            boolean wading = water && box.min.z < BoardGeometry.waterZ(tile) && box.max.z > BoardGeometry.waterZ(tile);
            // The hex's surface current, as the water field encodes it (GpuWaterShader.Pools): hex widths per second.
            BoardFlow.Current current = water ? currents.getOrDefault(tile.coords(), BoardFlow.Current.STILL)
                  : BoardFlow.Current.STILL;
            float wx = -current.u() * BoardGeometry.width(), wy = current.v() * BoardGeometry.height();
            float[] state = previous.get(units.get(i));
            float vx = 0, vy = 0, cx = wx, cy = wy;
            if (state != null) {
                float follow = delta > 0 ? Math.min(1, SMOOTHING * delta) : 0;
                if (delta > 0) {
                    vx = state[2] + ((x - state[0]) / delta - state[2]) * follow;
                    vy = state[3] + ((y - state[1]) / delta - state[3]) * follow;
                } else {
                    vx = state[2];
                    vy = state[3];
                }
                cx = state[4] + (wx - state[4]) * follow;
                cy = state[5] + (wy - state[5]) * follow;
            }
            next.put(units.get(i), new float[] { x, y, vx, vy, cx, cy });
            if (!wading || count == MAX) { continue; }
            // Playback is time-compressed: the water sees at most a fast wade.
            float speed = (float) Math.hypot(vx, vy), cap = BoardRelief.metres(MAX_WADE_METRES);
            float[] shape = footprint(units.get(i));
            bodies[count * 4] = x;
            bodies[count * 4 + 1] = y;
            bodies[count * 4 + 2] = (float) Math.sqrt(shape[0] * shape[1]);
            bodies[count * 4 + 3] = BoardGeometry.waterZ(tile);
            instances[count] = units.get(i);
            System.arraycopy(shape, 0, shapes, count * 4, 4);
            float ux = cx - (speed > cap ? vx * cap / speed : vx), uy = cy - (speed > cap ? vy * cap / speed : vy);
            float flow = (float) Math.hypot(ux, uy), flowMetres = flow / BoardRelief.metres(1);
            flows[count * 4] = flow > 1e-4f ? ux / flow : 0;
            flows[count * 4 + 1] = flow > 1e-4f ? uy / flow : 0;
            flows[count * 4 + 2] = GpuWaterWake.smooth(.02f, .2f, flowMetres * flowMetres / (2 * 9.81f));
            flows[count * 4 + 3] = GpuWaterWake.smooth(.2f, 1.5f, flowMetres);
            count++;
        }
        Arrays.fill(instances, count, MAX, null);
        previous.clear();
        previous.putAll(next);
    }

    /**
     * The footprint at the waterline as an ellipse: the model's own box along its two horizontal axes, turned with the
     * unit, BODY of its extent (legs and hulls, not arms). Half-axes in world units, then the first axis's direction.
     */
    private static float[] footprint(ModelInstance instance) {
        float floor = 2 * BoardGeometry.hexScale();
        BoundingBox local = UnitBounds.local(instance);
        Matrix4 m = instance.transform;
        // The world images of the model's axes; the two most nearly level are its footprint's.
        float[][] axes = { { m.val[Matrix4.M00], m.val[Matrix4.M10], m.val[Matrix4.M20], local.getWidth() },
              { m.val[Matrix4.M01], m.val[Matrix4.M11], m.val[Matrix4.M21], local.getHeight() },
              { m.val[Matrix4.M02], m.val[Matrix4.M12], m.val[Matrix4.M22], local.getDepth() } };
        int up = 0;
        for (int a = 1; a < 3; a++) {
            if (Math.abs(axes[a][2]) / length(axes[a]) > Math.abs(axes[up][2]) / length(axes[up])) { up = a; }
        }
        float[] first = axes[up == 0 ? 1 : 0], second = axes[up == 2 ? 1 : 2];
        float firstLevel = (float) Math.hypot(first[0], first[1]);
        float secondLevel = (float) Math.hypot(second[0], second[1]);
        float a = Math.max(BODY * first[3] * firstLevel, floor), b = Math.max(BODY * second[3] * secondLevel, floor);
        return new float[] { a, b, first[0] / Math.max(firstLevel, 1e-6f), first[1] / Math.max(firstLevel, 1e-6f) };
    }

    private static float length(float[] axis) {
        return (float) Math.sqrt(axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2]) + 1e-6f;
    }
}
