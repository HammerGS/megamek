/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;

/** Successful board presentations per second, sampled on the window thread with the unclamped clock. */
final class GpuFrameRate {
    static final int LOW_SECONDS = 5;
    private static final long SECOND = 1_000_000_000L;
    private record Sample(long end, int fps) { }

    private final ArrayDeque<Sample> recent = new ArrayDeque<>(LOW_SECONDS);
    private long start;
    private int frames = -1;
    private int low = -1;

    int fps() { return recent.isEmpty() ? 0 : recent.getLast().fps(); }
    int low() { return low; }

    void reset() {
        recent.clear();
        frames = low = -1;
    }

    void presented(long now) {
        // The first presentation establishes a baseline. Count only complete frame intervals.
        if (++frames == 0) {
            start = now;
            return;
        }
        long elapsed = now - start;
        if (elapsed < SECOND) { return; }
        int fps = (int) Math.round(frames * (double) SECOND / elapsed);
        recent.addLast(new Sample(now, fps));
        while (now - recent.getFirst().end() >= LOW_SECONDS * SECOND) { recent.removeFirst(); }
        low = fps;
        for (var sample : recent) { low = Math.min(low, sample.fps()); }
        start = now;
        frames = 0;
    }
}
