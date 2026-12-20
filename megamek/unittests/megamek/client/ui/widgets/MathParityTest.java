/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/** Independent numeric checks for widget animation, positions, hit boxes and picture sizing. */
class MathParityTest {
    @Test
    void curvesIncludeBothEndsAndInterpolateDescendingRanges() {
        for (int step = 0; step <= 64; step++) {
            float t = step / 64f;
            check(Interpolation.LINEAR, t, t);
            check(Interpolation.SMOOTH, t, 3 * t * t - 2 * t * t * t);
            check(Interpolation.POW2_OUT, t, 2 * t - t * t);
            check(Interpolation.POW3_OUT, t, 3 * t - 3 * t * t + t * t * t);
        }
    }

    private static void check(Interpolation curve, float t, float expected) {
        assertEquals(expected, curve.apply(t));
        assertEquals(12.5f - 15.5f * expected, curve.apply(12.5f, -3, t));
    }

    @Test
    void pointsHandleZeroLengthNegativeAnglesAndQuarterTurns() {
        var p = new Vector2(3, 4);
        var q = new Vector2(-2, .5f);
        assertEquals(25, p.len2());
        assertEquals(-4, p.dot(q));
        assertEquals(53.1301, p.angleDeg(), .0001);
        assertEquals(270, new Vector2(0, -1).angleDeg());
        assertFalse(p.isZero());
        assertTrue(new Vector2().nor().isZero());
        assertTrue(new Vector2(.25f, .5f).isZero(.5f));
        assertFalse(new Vector2(.5f, .5f).isZero(.5f));
        assertEquals(new Vector2(.6f, .8f), p.cpy().nor());
        assertEquals(new Vector2(0, 4.75f), p.cpy().mulAdd(q, 1.5f));
        assertEquals(new Vector2(.5f, 2.25f), p.cpy().lerp(q, .5f));
        assertEquals(new Vector2(-4, 3), p.cpy().rotate90(1));
        assertEquals(new Vector2(4, -3), p.cpy().rotate90(-1));
    }

    @Test
    void boxEdgesContainPointsButTouchingBoxesDoNotOverlap() {
        var box = new Rectangle(3, 4, 10, 6);
        assertEquals(new Vector2(8, 7), box.getCenter(new Vector2()));
        assertTrue(box.contains(3, 4));
        assertTrue(box.contains(13, 10));
        assertFalse(box.contains(13.1f, 10));
        assertFalse(box.overlaps(new Rectangle(13, 4, 1, 1)));
        var other = new Rectangle(-2, 5, 6, 8);
        assertTrue(box.overlaps(other));
        box.merge(other);
        assertEquals(new Rectangle(-2, 4, 15, 9), box);
    }

    @Test
    void picturesRespectFrameAndSourceAspectRatios() {
        float[][] sizes = { { 84, 72, 54, 54 }, { 3, 7, 100, 20 }, { 640, 480, 133.5f, 91.25f }, { 16, 16, 16, 16 } };
        for (float[] size : sizes) {
            float w = size[0], h = size[1], frameW = size[2], frameH = size[3];
            assertEquals(frameW, Scaling.STRETCH.width(w, h, frameW, frameH));
            assertEquals(frameH, Scaling.STRETCH.height(w, h, frameW, frameH));
            assertEquals(w, Scaling.NONE.width(w, h, frameW, frameH));
            assertEquals(h, Scaling.NONE.height(w, h, frameW, frameH));
            float fit = Math.min(frameW / w, frameH / h);
            float fill = Math.max(frameW / w, frameH / h);
            assertEquals(w * fit, Scaling.FIT.width(w, h, frameW, frameH));
            assertEquals(h * fit, Scaling.FIT.height(w, h, frameW, frameH));
            assertEquals(w * fill, Scaling.FILL.width(w, h, frameW, frameH));
            assertEquals(h * fill, Scaling.FILL.height(w, h, frameW, frameH));
        }
    }
}
