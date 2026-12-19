/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.badlogic.gdx.math.Matrix4;
import org.junit.jupiter.api.Test;

/** The OpenGL fallback's sprites still take libGDX matrices: a flat transform has to place points where they do. */
class AffineTest {
    private static void assertSame(Matrix4 expected, Affine actual, float tolerance) {
        assertEquals(expected.val[Matrix4.M00], actual.m00, tolerance);
        assertEquals(expected.val[Matrix4.M01], actual.m01, tolerance);
        assertEquals(expected.val[Matrix4.M03], actual.m02, tolerance);
        assertEquals(expected.val[Matrix4.M10], actual.m10, tolerance);
        assertEquals(expected.val[Matrix4.M11], actual.m11, tolerance);
        assertEquals(expected.val[Matrix4.M13], actual.m12, tolerance);
    }

    @Test
    void movingScalingAndCombiningGiveLibGdxsValues() {
        var expected = new Matrix4().setToOrtho2D(0, 0, 1707, 960);
        var view = new Affine().setToOrtho(1707, 960);
        assertSame(expected, view, 0);

        var group = new Matrix4().translate(13.5f, -7, 0).scale(1.5f, .75f, 1).translate(-3, 4.25f, 0);
        var own = new Affine().translate(13.5f, -7).scale(1.5f, .75f).translate(-3, 4.25f);
        assertSame(group, own, 0);
        assertSame(new Matrix4(expected).mul(group), new Affine().set(view).mul(own), 0);
        assertEquals(view.x(40, 60), new com.badlogic.gdx.math.Vector3(40, 60, 0).prj(expected).x);
        assertEquals(view.y(40, 60), new com.badlogic.gdx.math.Vector3(40, 60, 0).prj(expected).y);
    }

    @Test
    void turningStaysWithinAHairOfLibGdxs() {
        for (float degrees : new float[] { -90, 20, 133.5f, 270 }) {
            var expected = new Matrix4().translate(40, 60, 0).rotate(0, 0, 1, degrees).scale(2, 3, 1);
            assertSame(expected, new Affine().translate(40, 60).rotate(degrees).scale(2, 3), 1e-6f);
        }
        // A quarter turn is exact here: upright text stays on whole pixels.
        var quarter = new Affine().rotate(-90);
        assertEquals(0, quarter.m00, 1e-7f);
        assertEquals(1, quarter.m01);
    }
}
