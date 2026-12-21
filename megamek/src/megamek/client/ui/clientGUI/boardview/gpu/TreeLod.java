/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;

/**
 * Screen-pixel budgets for the shared orthographic board, independent of orbit and camera distance: the one rule every
 * board model takes its mesh level by ({@link #level(float[], float, int)}), with thresholds per family. Trees in a
 * stand have five levels by their own diameter: the near mesh, two simpler meshes, the impostor and, below the last
 * threshold, none: the ground takes their crowns' colour there. Scatter plants have three meshes and below
 * the last threshold none ({@link #SCATTER}). Every other prop
 * (buildings, scenery, placed objects) and the effect volumes have three by their larger side ({@link #prop}), a
 * small placed object a fourth ({@link #SMALL_PROPS}).
 */
final class TreeLod {
    private static final float[] PIXELS = { 80, 48, 24, 4 };
    // The near broadleaf mesh has thousands of fine twigs and folded sprays. LOD1 retains its
    // silhouette below 160 px. Moving LOD2 closer also thins the forked birch on oblique views.
    private static final float[] BROADLEAF = { 160, PIXELS[1], PIXELS[2], PIXELS[3] };
    /** A tree's impostor: its last level that draws. */
    static final int IMPOSTOR = 3;
    static final float[] PROPS = { 80, 24 };
    /**
     * A small placed object's levels: the props', and a fourth under 8 pixels. A bench, a sign
     * or a parked car is that small in most views, hundreds at once, and its third level must still pass for the
     * object at 24 pixels (object_lods.py makes the fourth of a file that lacks one).
     */
    static final float[] SMALL_PROPS = { 80, 24, 8 };
    /**
     * A scatter plant's levels by its own diameter (scatter_lods.py keeps each far level's coverage at its threshold):
     * fade out just before the whole-board terrain (TerrainLod.FAR) drops the field entirely.
     */
    static final float[] SCATTER = { 20, 8, 2.5f };
    /**
     * The longest side, in world units, that counts against {@link #PROPS}: five hexes. A giant's parts are small against a
     * hex, not against its whole side, so without this the 1,100-unit HPG would keep all its triangles down to 6 pixels a hex.
     */
    static final float PROPS_SIDE = 415;
    /** Placed decorative objects whose world-box diagonal is under this many hex widths are small. */
    static final float SMALL_OBJECT = .25f;
    /** Small objects hide while a hex is narrower than this on screen, in framebuffer pixels; {@link #level} adds ±10 %. */
    static final float[] SMALL_OBJECTS = { 12 };
    static final int LEVELS = PIXELS.length + 1;
    /** Seconds a tree takes to dissolve from one level into the next. */
    static final float DISSOLVE = .25f;
    static final float HYSTERESIS = 0.1f;

    private TreeLod() { }

    /**
     * A quick pullback can reveal the whole forest before a single close-up dissolve ends.
     * Keep normal fades on the scene clock, but finish a pair within a 1.5x change of scale.
     * This is narrower than the closest pair of tree thresholds (80 and 48 pixels).
     */
    static final class ZoomClock {
        private float lastSeconds, lastScale, offset;

        float update(float seconds, float scale) {
            if (seconds <= 0 || seconds < lastSeconds || scale <= 0 || lastScale <= 0) {
                offset = 0;
            } else if (scale != lastScale && seconds > lastSeconds) {
                double travel = Math.abs(Math.log((double) scale / lastScale)) / Math.log(1.5);
                float advance = DISSOLVE * (float) Math.min(1, travel);
                offset += Math.max(0, advance - (seconds - lastSeconds));
            }
            lastSeconds = seconds;
            lastScale = scale;
            return seconds + offset;
        }
    }

    /**
     * A scale change over twofold in one step is a camera cut. Switch levels immediately on cuts
     * and keep the dissolve for wheel steps and continuous zoom.
     */
    static boolean cut(float from, float to) {
        return from > 0 && to > 0 && Math.max(from / to, to / from) > 2;
    }

    /** Scale the local diagonal as the stand draws it. A world box widens when a tree turns in place. */
    static float diameter(BoundingBox local, Matrix4 placement) {
        float[] m = placement.val;
        float xx = m[Matrix4.M00], xy = m[Matrix4.M10];
        float width = local.getWidth(), height = local.getHeight(), depth = local.getDepth() * m[Matrix4.M22];
        return (float) Math.sqrt((width * width + height * height) * (xx * xx + xy * xy) + depth * depth);
    }

    /** A conservative projected bounding diameter, measured in framebuffer pixels. */
    static int level(float pixels, int previous) {
        return level(PIXELS, pixels, previous);
    }

    /** The level for a diameter against descending thresholds, changing only past each threshold's hysteresis. */
    static int level(float[] thresholds, float pixels, int previous) {
        int level = previous;
        while (level < thresholds.length && pixels < thresholds[level] * (1 - HYSTERESIS)) {
            level++;
        }
        while (level > 0 && pixels > thresholds[level - 1] * (1 + HYSTERESIS)) {
            level--;
        }
        return level;
    }

    /** The thresholds a stand's species takes: a scatter plant's (its file under {@code scatter/}) or a tree's. */
    static float[] pixels(String species) {
        if (species.startsWith("scatter/")) { return SCATTER; }
        return BoardTreeCoverage.broadleaf(species) ? BROADLEAF : PIXELS;
    }

    /** A placed mast counts its height, but a building's kit follows its footprint. */
    static float propSide(BoundingBox world, boolean placed) {
        return Math.max(Math.max(world.getWidth(), world.getHeight()), placed ? world.getDepth() : 0);
    }

    static boolean small(BoundingBox world) {
        float width = world.getWidth(), height = world.getHeight(), depth = world.getDepth();
        float limit = SMALL_OBJECT * BoardGeometry.width();
        return width * width + height * height + depth * depth < limit * limit;
    }

    /** A perspective view has no single screen-space hex width. Keep even the nearest tiny details there. */
    static boolean hideSmall(float pixelsPerUnit, boolean perspective, boolean hidden) {
        return !perspective && level(SMALL_OBJECTS, BoardGeometry.width() * pixelsPerUnit, hidden ? 1 : 0) == 1;
    }

    /** The level of a building or placed object, small or not, with this larger side (world units) at this scale. */
    static int prop(float side, float pixelsPerUnit, int previous, boolean small) {
        return level(small ? SMALL_PROPS : PROPS, Math.min(side, PROPS_SIDE) * pixelsPerUnit, previous);
    }

    static String asset(String name, int level) {
        return MeshLod.name(name, level);
    }
}
