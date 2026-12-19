/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Set;

import com.badlogic.gdx.math.collision.BoundingBox;

/** Structure levels and field dressing share the draw mask used by the GPU visibility pass. */
final class VulkanLod {
    static final int NEAR = 1, MIDDLE = 2, FAR = 4, MACHINES = 8, FINE = 16;
    static final int SHRUBS = 32, STONES = 64;
    // Authored shells occupy the next five bits. Slabs are present at all display levels.
    static final int FLOORS = 1 << 12;
    static final int FINE_STONES = 1 << 13;

    static int authored(int levels) { return levels << 7; }
    // Shadow and reflection passes use a single mask. Give small placements their own levels there too.
    static int small(int levels) { return levels << 14; }
    static int display(int level) { return level | authored(level) | small(level) | FLOORS; }

    /** Equal-sized objects in a chunk can share a transition. The editor can pin a small object independently. */
    record Placed(float side, boolean small, String id) { }

    /** Keep each plant and its pipework at the same detail level within a prepared chunk. */
    static final class Group {
        final BoundingBox box;
        final Placed placed;
        final int index;
        boolean hasStructures;
        boolean hidden;
        float stoneDiameter, shrubDiameter;
        private final VulkanLod structures = new VulkanLod();
        private float pixels;
        private int scatter;

        Group() { this(new BoundingBox().inf(), null, -1); }

        Group(BoundingBox box, Placed placed, int index) {
            this.box = box;
            this.placed = placed;
            this.index = index;
            hasStructures = placed != null;
        }

        float pixels() { return pixels; }
        boolean stones() { return (scatter & STONES) != 0; }

        boolean visibility(boolean hideSmall, Set<String> pinned) {
            boolean hide = hideSmall && placed != null && placed.small()
                  && (placed.id() == null || !pinned.contains(placed.id()));
            if (hidden == hide) { return false; }
            hidden = hide;
            return true;
        }

        // Smaller casters cannot be resolved by a whole-board shadow map.
        int casters(float texels) {
            return (stoneDiameter * texels >= 2 ? STONES : 0) | (shrubDiameter * texels >= 2 ? SHRUBS : 0);
        }

        void measure(BoardCamera board, float parallel, float sceneScale, boolean dressing) {
            pixels = board.perspective() ? sceneScale / BoardCamera.worldUnitsPerPixel(board.camera, box) : parallel;
            boolean visible = stoneDiameter * pixels >= (stones() ? 1 : 1.5f);
            scatter = dressing ? SHRUBS | (visible ? STONES : 0) : 0;
        }

        boolean select(VulkanLod parallel, float now, boolean dissolve, float[] masks, int at) {
            if (!hasStructures && shrubDiameter == 0 && stoneDiameter == 0) { return false; }
            boolean levels = hasStructures || stoneDiameter > 0;
            boolean shared = levels && parallel != null && placed == null;
            if (levels && !shared) { structures.update(pixels, now, dissolve, placed); }
            var lod = shared ? parallel : structures;
            // Shrubs carry their own per-instance timestamps. Stones use the shared dissolve.
            int current = hidden ? 0 : lod.current(scatter), previous = hidden ? 0 : lod.previous(scatter);
            if (masks[at] == current && masks[at + 1] == previous && masks[at + 2] == lod.began) { return false; }
            masks[at] = current;
            masks[at + 1] = previous;
            masks[at + 2] = lod.began;
            return true;
        }
    }

    private int level;
    private boolean fine;
    private int current, previous;
    private float began, clock;

    void update(float pixelsPerUnit, float now, boolean dissolve) {
        update(pixelsPerUnit, now, dissolve, null);
    }

    /** Finish a pair before accepting the latest zoom. A fresh view or a replay rewind has no outgoing frame. */
    private void update(float pixelsPerUnit, float now, boolean dissolve, Placed placed) {
        boolean instant = current == 0 || now <= 0 || now < clock;
        clock = now;
        if (dissolve && !instant && previous != 0 && now < began + TreeLod.DISSOLVE) { return; }
        if (placed == null) {
            level = BoardIndustrial.level(pixelsPerUnit, instant ? 0 : level);
            fine = BoardIndustrial.finePipes(BoardGeometry.width() * pixelsPerUnit, !instant && fine);
        } else {
            level = TreeLod.prop(placed.side(), pixelsPerUnit, instant ? 0 : level, placed.small());
        }
        int next = fine ? FINE : 1 << level;
        previous = instant || !dissolve || current == next ? 0 : current;
        began = previous == 0 ? 0 : now;
        current = next;
    }

    // The coarser authored roofs can be taller than the near shell and cast stripes onto it.
    // Shadow maps outlive the camera LOD. Use the real roof there, without the interior slabs.
    int casters(int scatter, boolean hideSmall) {
        return current | authored(NEAR) | (hideSmall ? 0 : small(current)) | dressing(current, scatter);
    }
    int current() { return display(current); }
    int current(int scatter) { return display(current) | dressing(current, scatter); }
    int previous(int scatter) { return previous == 0 ? 0 : display(previous) | dressing(previous, scatter); }

    // At the fine threshold a typical loose stone spans about 15 pixels. Reuse the chunk's
    // hysteresis and complementary dissolve, including when the chunk has no buildings.
    private static int dressing(int level, int scatter) {
        if (level == FINE && (scatter & STONES) != 0) { return (scatter & ~STONES) | FINE_STONES; }
        return scatter;
    }
    float began() { return began; }
}
