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
    void pointsAndBoxesFollowLibGdxs() {
        float[][] pairs = { { 3, 4, -2, .5f }, { 0, 0, 1, 0 }, { -7.25f, 1e-3f, 640, -480 }, { 1, 0, 0, 1 } };
        for (float[] pair : pairs) {
            var own = new Vector2(pair[0], pair[1]);
            var other = new Vector2(pair[2], pair[3]);
            var gdx = new com.badlogic.gdx.math.Vector2(pair[0], pair[1]);
            var gdxOther = new com.badlogic.gdx.math.Vector2(pair[2], pair[3]);
            assertEquals(gdx.len2(), own.len2());
            assertEquals(gdx.dot(gdxOther), own.dot(other));
            assertEquals(gdx.angleDeg(), own.angleDeg());
            assertEquals(gdx.isZero(), own.isZero());
            assertEquals(gdx.isZero(.5f), own.isZero(.5f));
            same(gdx.cpy().nor(), own.cpy().nor());
            same(gdx.cpy().mulAdd(gdxOther, 1.5f), own.cpy().mulAdd(other, 1.5f));
            same(gdx.cpy().lerp(gdxOther, .3f), own.cpy().lerp(other, .3f));
            same(gdx.cpy().rotate90(1), own.cpy().rotate90(1));
            same(gdx.cpy().rotate90(-1), own.cpy().rotate90(-1));

            var box = new Rectangle(pair[0], pair[1], 10, 6);
            var otherBox = new Rectangle(pair[2], pair[3], 4, 8);
            var gdxBox = new com.badlogic.gdx.math.Rectangle(pair[0], pair[1], 10, 6);
            var gdxOtherBox = new com.badlogic.gdx.math.Rectangle(pair[2], pair[3], 4, 8);
            assertEquals(gdxBox.overlaps(gdxOtherBox), box.overlaps(otherBox));
            assertEquals(gdxBox.contains(pair[2], pair[3]), box.contains(pair[2], pair[3]));
            same(gdxBox.getCenter(new com.badlogic.gdx.math.Vector2()), box.getCenter(new Vector2()));
            gdxBox.merge(gdxOtherBox);
            box.merge(otherBox);
            assertEquals(new Rectangle(gdxBox.x, gdxBox.y, gdxBox.width, gdxBox.height), box);
        }
    }

    private static void same(com.badlogic.gdx.math.Vector2 expected, Vector2 actual) {
        assertEquals(new Vector2(expected.x, expected.y), actual);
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
