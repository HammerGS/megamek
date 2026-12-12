/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** A bit per selectable structure level. Geometry shared by several levels belongs to all their masks. */
final class VulkanLod {
    static final int NEAR = 1, MIDDLE = 2, FAR = 4, MACHINES = 8, FINE = 16;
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
