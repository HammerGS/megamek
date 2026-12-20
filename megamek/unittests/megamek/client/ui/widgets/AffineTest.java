/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.geom.AffineTransform;

import org.junit.jupiter.api.Test;

/** Compare the flat widget transform to Java2D's double precision affine transform. */
class AffineTest {
    private static void assertSame(AffineTransform expected, Affine actual) {
        assertEquals(expected.getScaleX(), actual.m00, 1e-6);
        assertEquals(expected.getShearX(), actual.m01, 1e-6);
        assertEquals(expected.getTranslateX(), actual.m02, 1e-6);
        assertEquals(expected.getShearY(), actual.m10, 1e-6);
        assertEquals(expected.getScaleY(), actual.m11, 1e-6);
        assertEquals(expected.getTranslateY(), actual.m12, 1e-6);
    }

    @Test
    void translationScalingAndProjectionComposeInDrawingOrder() {
        var expected = new AffineTransform(2.0 / 1707, 0, 0, 2.0 / 960, -1, -1);
        var view = new Affine().setToOrtho(1707, 960);
        assertSame(expected, view);

        var group = AffineTransform.getTranslateInstance(13.5, -7);
        group.scale(1.5, .75);
        group.translate(-3, 4.25);
        var own = new Affine().translate(13.5f, -7).scale(1.5f, .75f).translate(-3, 4.25f);
        assertSame(group, own);
        expected.concatenate(group);
        assertSame(expected, new Affine().set(view).mul(own));
        assertEquals(80.0 / 1707 - 1, view.x(40, 60), 1e-6);
        assertEquals(120.0 / 960 - 1, view.y(40, 60), 1e-6);
    }

    @Test
    void rotationPreservesTheOriginAndTurnsTheScaledAxes() {
        for (float degrees : new float[] { -90, 20, 133.5f, 270 }) {
            var expected = AffineTransform.getTranslateInstance(40, 60);
            expected.rotate(Math.toRadians(degrees));
            expected.scale(2, 3);
            assertSame(expected, new Affine().translate(40, 60).rotate(degrees).scale(2, 3));
        }
        var quarter = new Affine().rotate(-90);
        assertEquals(0, quarter.m00, 1e-7f);
        assertEquals(1, quarter.m01);
    }
}
