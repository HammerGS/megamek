/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class GpuFrameRateTest {
    private static final long SECOND = 1_000_000_000L;
    private final GpuFrameRate rate = new GpuFrameRate();

    @Test
    void alternatingFastAndSlowFramesProduceOneStableReading() {
        rate.presented(0);
        for (int i = 0; i < 30; i++) {
            long start = i * SECOND / 30;
            rate.presented(start + 3_000_000);
            assertEquals(0, rate.fps());
            rate.presented((i + 1) * SECOND / 30);
        }
        assertEquals(60, rate.fps());
        assertEquals(60, rate.low());
        rate.presented(SECOND + 2_000_000);
        assertEquals(60, rate.fps());
    }

    @Test
    void slowSecondDropsOutEvenWhenCurrentRateIsUnchanged() {
        rate.presented(0);
        second(0, 30);
        for (int i = 1; i < 5; i++) {
            second(i, 60);
            assertEquals(60, rate.fps());
            assertEquals(30, rate.low());
        }
        second(5, 60);
        assertEquals(60, rate.low());
    }

    @Test
    void realStallsCountButSuspensionStartsAFreshSample() {
        rate.presented(0);
        for (int i = 1; i <= 30; i++) { rate.presented(i * SECOND / 60); }
        rate.presented(SECOND + SECOND / 4);
        assertEquals(25, rate.fps());
        rate.reset();
        rate.presented(90 * SECOND);
        assertEquals(0, rate.fps());
        assertEquals(-1, rate.low());
        second(90, 144);
        assertEquals(144, rate.fps());
        assertEquals(144, rate.low());
    }

    private void second(int start, int frames) {
        for (int i = 1; i <= frames; i++) {
            rate.presented(start * SECOND + i * SECOND / frames);
        }
    }
}
