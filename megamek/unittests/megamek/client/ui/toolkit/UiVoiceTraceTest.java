/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Color;

/** A speaker's voice trace and the comm feed it drives, on the widget batch. */
class UiVoiceTraceTest {
    private static final Color CYAN = new Color(0, 1, 1, 1);
    private static final Color ORANGE = new Color(0xffa500ff);
    private static final float FRAME = 1 / 60f;

    private static UiSignalFeed feed(UiSignalFeed.Signal signal, boolean motion) {
        return new UiSignalFeed(null, null, 100, 140, CYAN, ORANGE, signal,
              motion);
    }

    private static void run(UiVoiceTrace trace, float seconds) {
        for (float time = 0; time < seconds; time += FRAME) {
            trace.act(FRAME);
        }
    }

    @Test
    void theVoiceRisesWhileSpeakingAndSinksAfter() {
        UiVoiceTrace trace = new UiVoiceTrace(null, 100, 16, CYAN, true);
        float loudest = 0;

        trace.speaking(true);
        for (int i = 0; i < 120; i++) {
            trace.act(FRAME);
            loudest = Math.max(loudest, trace.level());
        }
        trace.speaking(false);
        run(trace, 1);

        assertTrue(loudest > .2f, "the voice rises while speaking");
        assertTrue(trace.level() < .01f, "and sinks after");
    }

    @Test
    void withoutMotionTheTraceStaysFlat() {
        UiVoiceTrace trace = new UiVoiceTrace(null, 100, 16, CYAN, false);

        trace.speaking(true);
        run(trace, 1);

        assertFalse(trace.speaking());
        assertEquals(0, trace.level());
    }

    @Test
    void theFeedTunesInAndSettlesAtOnceWhenSkipped() {
        UiSignalFeed tuning = feed(UiSignalFeed.Signal.CLEAN, true);

        assertFalse(tuning.booted());
        tuning.settle();

        assertTrue(tuning.booted());
        assertTrue(feed(UiSignalFeed.Signal.CLEAN, false).booted(), "without motion it shows tuned in");
    }

    @Test
    void staticAndGlitchesUseTheSharedBatchAndRespectReducedMotion() {
        Texture portrait = mock(Texture.class);
        when(portrait.getWidth()).thenReturn(100);
        when(portrait.getHeight()).thenReturn(140);
        Texture atlas = mock(Texture.class);
        when(atlas.getWidth()).thenReturn(1);
        when(atlas.getHeight()).thenReturn(1);
        var signal = new UiSignalFeed.Signal(.2f, 5, .1f, .3f, .4f, 1, 2, 2, 4, 8, 12, .8f);
        for (boolean motion : new boolean[] { true, false }) {
            var feed = new UiSignalFeed(new TextureRegion(portrait), new TextureRegion(atlas),
                  100, 140, CYAN, ORANGE, signal, motion);
            var batch = new TestBatch(null);
            batch.setColor(ORANGE);
            feed.setSize(100, 140);
            feed.settle();
            feed.act(.125f);
            feed.draw(batch, .8f);
            assertEquals(ORANGE, batch.getColor());
            int slices = batch.quads(portrait);
            assertTrue(motion ? slices >= 2 && slices <= 3 : slices == 1);
            // Tint, 28 scanlines and 12 frame pieces. Motion adds the bar, glitch line and bounded static.
            assertEquals(motion ? 299 : 41, batch.quads(atlas));
        }
    }

    @Test
    void roughnessGrowsWithStaticAndGlitches() {
        UiSignalFeed.Signal rough = new UiSignalFeed.Signal(.22f, 2, .3f, .105f, .44f, .2f, 2, 5, 20, 8, 32, .8f);

        assertEquals(0, feed(UiSignalFeed.Signal.CLEAN, true).roughness());
        assertEquals(1, feed(rough, true).roughness());
    }
}
