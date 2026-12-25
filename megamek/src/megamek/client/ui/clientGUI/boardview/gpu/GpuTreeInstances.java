/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.megamek.render.FloatArray;
import org.megamek.render.math.Matrix4;

/** Groups complete Vulkan instance records by species and screen-space detail. */
final class GpuTreeInstances {
    private static final int DISSOLVE = 7;

    private GpuTreeInstances() { }

    /**
     * One chunk's trees, grouped by species, largest first, so the trees that take one detail level at a scale
     * ({@link #detail}) lie in one run.
     */
    static final class Stand {
        final Map<String, FloatArray> trees = new LinkedHashMap<>();
        /** Each species' trees' bounding diagonals, in world units, in their order. */
        private final Map<String, FloatArray> diameters = new HashMap<>();
        /** Each species' first tree at each detail level, then its count ({@link TreeLod#LEVELS} + 1 entries). */
        private final Map<String, int[]> starts = new HashMap<>();
        /** Each species' trees at each detail level: copies of its runs, new only where a run changed. */
        private final Map<String, FloatArray[]> levels = new HashMap<>();
        /** The species with trees dissolving between levels. */
        private final Map<String, Dissolve> dissolves = new HashMap<>();
        private float pixelsPerUnit, now, duration, settles;
        /** Each tree's level in a split, reused. */
        private int[] own = new int[0];
        /** Incremented when a draw may need new records. */
        int runs;

        /** A species' trees between two levels: the level each leaves (-1: none) and when it began to (clock seconds). */
        private static final class Dissolve {
            final int[] leaving;
            final float[] began;

            Dissolve(int trees) {
                leaving = new int[trees];
                Arrays.fill(leaving, -1);
                began = new float[trees];
            }
        }

        /** Copy a complete record now. Only the dissolve time changes in the runs built from it. */
        void add(String species, float diameter, float[] packed, int offset) {
            Objects.checkFromIndexSize(offset, INSTANCE_FLOATS, packed.length);
            FloatArray sizes = diameters.computeIfAbsent(species, key -> new FloatArray());
            int at = sizes.size;
            while (at > 0 && sizes.get(at - 1) < diameter) { at--; }
            int count = sizes.size;
            FloatArray placed = trees.computeIfAbsent(species, key -> new FloatArray());
            int first = at * INSTANCE_FLOATS;
            sizes.setSize(count + 1);
            placed.setSize(placed.size + INSTANCE_FLOATS);
            if (at < count) {
                System.arraycopy(sizes.items, at, sizes.items, at + 1, count - at);
                System.arraycopy(placed.items, first, placed.items, first + INSTANCE_FLOATS, (count - at) * INSTANCE_FLOATS);
            }
            sizes.items[at] = diameter;
            System.arraycopy(packed, offset, placed.items, first, INSTANCE_FLOATS);
            levels.remove(species);
            runs++;
        }

        /** A replay rewind starts a new view without the previous zoom's hysteresis or dissolve times. */
        void resetLevels() {
            starts.clear();
            levels.clear();
            dissolves.clear();
        }

        /**
         * Each tree at the level its own diameter asks at this scale ({@link TreeLod#level}), past each threshold's
         * hysteresis from its level at the last scale. A larger tree never takes a coarser level than a smaller one.
         * A tree that changes level dissolves from one into the other over {@code duration} seconds of the clock
         * ({@code now}, positive): it draws at both, which keep complementary pixels in the shader, and holds
         * the level it takes until the dissolve ends. Returns when the last dissolve ends, 0 if none: a call from then
         * on drops the levels they left. With {@code duration} 0 trees switch at once, and dissolves end; so they do
         * across a cut from the last scale ({@link TreeLod#cut}).
         */
        float detail(float pixelsPerUnit, float now, float duration) {
            // The same scale with every species split and nothing dissolving changes nothing: a still perspective view
            // asks every frame.
            boolean unchanged = pixelsPerUnit == this.pixelsPerUnit && dissolves.isEmpty()
                  && levels.size() == trees.size();
            if (TreeLod.cut(this.pixelsPerUnit, pixelsPerUnit)) { duration = 0; }
            this.pixelsPerUnit = pixelsPerUnit;
            this.now = now;
            this.duration = duration;
            settles = 0;
            if (unchanged) { return 0; }
            for (String species : trees.keySet()) { split(species); }
            return settles;
        }

        /** A species' trees at each detail level at the last scale. */
        FloatArray[] levels(String species) {
            FloatArray[] result = levels.get(species);
            return result != null ? result : split(species);
        }

        private FloatArray[] split(String species) {
            FloatArray sizes = diameters.get(species), all = trees.get(species);
            int[] previous = starts.get(species);
            // New or changed trees start from the nearest level, as a new chunk's did, and dissolve from none.
            if (previous != null && previous[TreeLod.LEVELS] != sizes.size) { previous = null; }
            if (previous == null) { dissolves.remove(species); }
            Dissolve dissolve = dissolves.get(species);
            float[] thresholds = TreeLod.pixels(species);
            boolean unchanged = previous != null;
            if (unchanged && dissolve == null && sizes.size > 2 * TreeLod.LEVELS
                  && sameRanges(sizes, thresholds, previous)) {
                return levels.get(species);
            }
            if (own.length < sizes.size) { own = new int[sizes.size]; }
            for (int i = 0, was = 0; i < sizes.size; i++) {
                while (previous != null && was < TreeLod.LEVELS - 1 && i >= previous[was + 1]) { was++; }
                boolean holding = holds(dissolve, i);
                if (holding) { settles = Math.max(settles, dissolve.began[i] + duration); }
                else if (dissolve != null && dissolve.leaving[i] >= 0) { unchanged = false; }
                own[i] = holding ? was
                      : TreeLod.level(thresholds, sizes.get(i) * pixelsPerUnit, was);
                unchanged &= own[i] == was;
            }
            // Most zoom steps cross no threshold for this species. Reuse its runs without allocating a new split.
            if (unchanged) { return levels.get(species); }
            // A larger tree never takes a coarser level than a smaller one: the others give way to the trees that hold.
            for (int i = 0, floor = 0; dissolve != null && i < sizes.size; i++) {
                if (holds(dissolve, i)) { floor = own[i]; } else { own[i] = Math.max(own[i], floor); }
            }
            for (int i = sizes.size - 1, ceiling = TreeLod.LEVELS - 1; dissolve != null && i >= 0; i--) {
                if (holds(dissolve, i)) { ceiling = own[i]; } else { own[i] = Math.min(own[i], ceiling); }
            }
            int[] next = new int[TreeLod.LEVELS + 1];
            int level = 0;
            for (int i = 0; i < sizes.size; i++) {
                while (level < own[i]) { next[++level] = i; }
            }
            while (level < TreeLod.LEVELS) { next[++level] = sizes.size; }
            // The levels whose runs a dissolve that begins or ends changes, as bits.
            int changed = 0;
            for (int i = 0, was = 0, is = 0; previous != null && i < sizes.size; i++) {
                while (was < TreeLod.LEVELS - 1 && i >= previous[was + 1]) { was++; }
                while (is < TreeLod.LEVELS - 1 && i >= next[is + 1]) { is++; }
                int leaving = dissolve == null ? -1 : dissolve.leaving[i];
                boolean begins = was != is && duration > 0 && now > 0;
                if (!begins && (leaving < 0 || holds(dissolve, i))) { continue; }
                changed |= 1 << is | (leaving >= 0 ? 1 << leaving : 0);
                if (begins) {
                    if (dissolve == null) { dissolves.put(species, dissolve = new Dissolve(sizes.size)); }
                    dissolve.began[i] = now;
                    dissolve.leaving[i] = was;
                    changed |= 1 << was;
                } else {
                    dissolve.leaving[i] = -1;
                }
            }
            boolean dissolving = false;
            for (int i = 0; dissolve != null && i < sizes.size; i++) {
                if (dissolve.leaving[i] < 0) { continue; }
                dissolving = true;
                settles = Math.max(settles, dissolve.began[i] + duration);
            }
            if (!dissolving) { dissolves.remove(species); }
            FloatArray[] old = levels.get(species), result = new FloatArray[TreeLod.LEVELS];
            for (int lod = 0; lod < TreeLod.LEVELS; lod++) {
                if (old != null && previous != null && (changed & 1 << lod) == 0 && previous[lod] == next[lod]
                      && previous[lod + 1] == next[lod + 1]) {
                    result[lod] = old[lod];
                    continue;
                }
                int count = (next[lod + 1] - next[lod]) * INSTANCE_FLOATS;
                FloatArray run = new FloatArray(Math.max(count, 1));
                run.addAll(all.items, next[lod] * INSTANCE_FLOATS, count);
                // A dissolving tree draws at the level it takes from when it began, and at the one it leaves until it ends.
                for (int i = next[lod]; dissolving && i < next[lod + 1]; i++) {
                    if (dissolve.leaving[i] >= 0) {
                        run.items[(i - next[lod]) * INSTANCE_FLOATS + DISSOLVE] = dissolve.began[i];
                    }
                }
                for (int i = 0; dissolving && i < sizes.size; i++) {
                    if (dissolve.leaving[i] != lod) { continue; }
                    run.addAll(all.items, i * INSTANCE_FLOATS, INSTANCE_FLOATS);
                    run.items[run.size - INSTANCE_FLOATS + DISSOLVE] = -dissolve.began[i];
                }
                result[lod] = run;
            }
            starts.put(species, next);
            levels.put(species, result);
            if (old == null || !Arrays.equals(old, result)) { runs++; }
            return result;
        }

        /** Within each settled level the diameters are sorted and have the same hysteresis. Check only the ends. */
        private boolean sameRanges(FloatArray sizes, float[] thresholds, int[] previous) {
            for (int level = 0; level < TreeLod.LEVELS; level++) {
                int first = previous[level], last = previous[level + 1] - 1;
                if (first > last) { continue; }
                if (TreeLod.level(thresholds, sizes.get(first) * pixelsPerUnit, level) != level
                      || TreeLod.level(thresholds, sizes.get(last) * pixelsPerUnit, level) != level) {
                    return false;
                }
            }
            return true;
        }

        /** Whether a species' tree is dissolving: it holds its level until the dissolve ends. */
        private boolean holds(Dissolve dissolve, int tree) {
            return dissolve != null && dissolve.leaving[tree] >= 0 && now - dissolve.began[tree] < duration;
        }
    }

    /**
     * Whether a tree's instance data can hold this transform: a place, a turn about z, one positive scale along x and y
     * and a positive vertical scale. Tilted, mirrored, sheared or unevenly stretched placements cannot be instanced in a
     * stand, whose lists keep the counter-clockwise front face.
     */
    static boolean placeable(Matrix4 transform) {
        return placeable(transform, false);
    }

    /**
     * Whether an object or module part's instance data can hold this transform: a {@link #placeable} one or its mirror
     * image, drawn with the front face flipped. Tilted, sheared or
     * unevenly stretched placements cannot be instanced.
     */
    static boolean instanceable(Matrix4 transform) {
        return placeable(transform, true);
    }

    private static boolean placeable(Matrix4 transform, boolean mirrors) {
        float[] m = transform.val;
        double x = Math.hypot(m[Matrix4.M00], m[Matrix4.M10]), y = Math.hypot(m[Matrix4.M01], m[Matrix4.M11]);
        double tolerance = 1e-4 * Math.max(x, Math.abs(m[Matrix4.M22]));
        double turn = m[Matrix4.M00] * m[Matrix4.M11] - m[Matrix4.M01] * m[Matrix4.M10];
        return x > 0 && m[Matrix4.M22] > 0 && Math.abs(x - y) <= tolerance
              && Math.abs(m[Matrix4.M02]) <= tolerance && Math.abs(m[Matrix4.M12]) <= tolerance
              && Math.abs(m[Matrix4.M20]) <= tolerance && Math.abs(m[Matrix4.M21]) <= tolerance
              // Perpendicular x and y columns: a turn, or with a negative determinant a turn of a mirror image; not a shear.
              && Math.abs(m[Matrix4.M00] * m[Matrix4.M01] + m[Matrix4.M10] * m[Matrix4.M11]) <= tolerance * x
              && (turn > 0 || mirrors && turn < 0)
              && m[Matrix4.M30] == 0 && m[Matrix4.M31] == 0 && m[Matrix4.M32] == 0 && m[Matrix4.M33] == 1;
    }

    /** Whether the transform reflects, which reverses its triangles' winding. */
    static boolean mirrored(Matrix4 transform) {
        return transform.det3x3() < 0;
    }

    /**
     * The x column gives the turn and the horizontal scale; a mirror image's y column is the turned y axis reversed,
     * which the scale's sign carries. The last lane holds the dissolve start time, initially zero.
     */
    static void append(FloatArray data, Matrix4 transform) {
        float[] m = transform.val;
        float horizontal = (float) Math.hypot(m[Matrix4.M00], m[Matrix4.M10]);
        // Two four-float adds: the varargs addAll would allocate an array per instance, every pass.
        data.add(m[Matrix4.M03], m[Matrix4.M13], m[Matrix4.M23], mirrored(transform) ? -horizontal : horizontal);
        data.add(m[Matrix4.M00] / horizontal, m[Matrix4.M10] / horizontal, m[Matrix4.M22], 0);
    }
}
