/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.math.collision.BoundingBox;

/** A bit per selectable structure level. Geometry shared by several levels belongs to all their masks. */
final class VulkanLod {
    static final int NEAR = 1, MIDDLE = 2, FAR = 4, MACHINES = 8, FINE = 16;

    /** Keep each plant and its pipework at the same detail level within a prepared chunk. */
    static final class Group {
        final BoundingBox box = new BoundingBox().inf();
        boolean hasStructures;
        private final VulkanLod structures = new VulkanLod();
        private float pixels;

        float pixels() { return pixels; }

        boolean select(BoardCamera board, float parallel, float now, boolean dissolve, float[] masks, int at) {
            if (!board.perspective()) {
                pixels = parallel;
                return false;
            }
            pixels = 1 / BoardCamera.worldUnitsPerPixel(board.camera, box);
            if (!hasStructures) { return false; }
            structures.update(pixels, now, dissolve);
            if (masks[at] == structures.current && masks[at + 1] == structures.previous
                  && masks[at + 2] == structures.began) { return false; }
            masks[at] = structures.current;
            masks[at + 1] = structures.previous;
            masks[at + 2] = structures.began;
            return true;
        }
    }

    private int level;
    private boolean fine;
    private int current, previous;
    private float began, clock;

    /** Finish a pair before accepting the latest zoom. A fresh view or a replay rewind has no outgoing frame. */
    void update(float pixelsPerUnit, float now, boolean dissolve) {
        boolean instant = current == 0 || now <= 0 || now < clock;
        clock = now;
        if (dissolve && !instant && previous != 0 && now < began + TreeLod.DISSOLVE) { return; }
        level = BoardIndustrial.level(pixelsPerUnit, instant ? 0 : level);
        fine = BoardIndustrial.finePipes(BoardGeometry.width() * pixelsPerUnit, !instant && fine);
        int next = fine ? FINE : 1 << level;
        previous = instant || !dissolve || current == next ? 0 : current;
        began = previous == 0 ? 0 : now;
        current = next;
    }

    int current() { return current; }
    int previous() { return previous; }
    float began() { return began; }
}
