/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

/** The board still animates and scales with libGDX's curves and rules: the HUD's own have to give the same values. */
class MathParityTest {
    @Test
    void curvesFollowLibGdxs() {
        var curves = Map.of(Interpolation.LINEAR, com.badlogic.gdx.math.Interpolation.linear,
              Interpolation.SMOOTH, com.badlogic.gdx.math.Interpolation.smooth,
              Interpolation.POW2_OUT, com.badlogic.gdx.math.Interpolation.pow2Out,
              Interpolation.POW3_OUT, com.badlogic.gdx.math.Interpolation.pow3Out);
        curves.forEach((own, gdx) -> {
            for (int step = 0; step <= 64; step++) {
                float part = step / 64f;
                assertEquals(gdx.apply(part), own.apply(part));
                assertEquals(gdx.apply(12.5f, -3, part), own.apply(12.5f, -3, part));
            }
        });
    }

    @Test
    void picturesScaleAsLibGdxScalesThem() {
        var rules = Map.of(Scaling.STRETCH, com.badlogic.gdx.utils.Scaling.stretch,
              Scaling.FIT, com.badlogic.gdx.utils.Scaling.fit, Scaling.FILL, com.badlogic.gdx.utils.Scaling.fill,
              Scaling.NONE, com.badlogic.gdx.utils.Scaling.none);
        float[][] sizes = { { 84, 72, 54, 54 }, { 3, 7, 100, 20 }, { 640, 480, 133.5f, 91.25f }, { 16, 16, 16, 16 } };
        rules.forEach((own, gdx) -> {
            for (float[] size : sizes) {
                var expected = gdx.apply(size[0], size[1], size[2], size[3]);
                assertEquals(expected.x, own.width(size[0], size[1], size[2], size[3]));
                assertEquals(expected.y, own.height(size[0], size[1], size[2], size[3]));
            }
        });
    }
}
