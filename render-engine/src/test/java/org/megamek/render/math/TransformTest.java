/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class TransformTest {
    @Test
    void affineProductsAndBoundsIncludeAllCornersWithMirroringAndShear() {
        var random = new Random(712);
        for (int iteration = 0; iteration < 512; iteration++) {
            var a = pose(random);
            var b = pose(random).scale(-1, 1, 1);
            var composed = a.cpy().mul(b);
            var reversed = b.cpy().mulLeft(a);
            var enclosing = new BoundingBox().inf();
            var original = new BoundingBox(new Vector3(-3, -1, -4), new Vector3(2, 5, 7));
            var outline = new OrientedBoundingBox(original, composed);
            for (int i = 0; i < 8; i++) {
                var p = new Vector3((i & 4) == 0 ? -3 : 2, (i & 2) == 0 ? -1 : 5, (i & 1) == 0 ? -4 : 7);
                var expected = p.cpy().mul(b).mul(a);
                var corner = outline.corner(i, new Vector3());
                assertTrue(expected.epsilonEquals(corner, .0001f));
                assertEquals(corner, p.mul(reversed));
                enclosing.ext(corner);
            }
            var grouped = new BoundingBox().inf().ext(original, composed);
            assertEquals(enclosing.min, grouped.min);
            assertEquals(enclosing.max, grouped.max);
            var added = new BoundingBox(original).mul(a);
            grouped.ext(original, a);
            var combined = new BoundingBox(enclosing).ext(added);
            assertEquals(combined.min, grouped.min);
            assertEquals(combined.max, grouped.max);
            original.mul(composed);
            assertEquals(enclosing.min, original.min);
            assertEquals(enclosing.max, original.max);
        }
    }

    private static Matrix4 pose(Random random) {
        var axis = new Vector3(random.nextFloat(), random.nextFloat(), random.nextFloat());
        var size = new Vector3(.5f + random.nextFloat(), 1 + random.nextFloat(), 2 + random.nextFloat());
        return new Matrix4(axis.cpy().scl(20), new Quaternion(axis, random.nextFloat() * 360), size);
    }

    @Test
    void localScalesSurviveRotationAndNormalStaysPerpendicular() {
        var scale = new Vector3(2, 1, 4);
        var rotation = new Quaternion(new Vector3(1, 2, -1), 123);
        var model = new Matrix4(new Vector3(21, 10, -12), rotation, scale);
        assertTrue(scale.epsilonEquals(model.getScale(new Vector3()), 1e-5f));
        assertEquals(1, Math.abs(rotation.dot(model.getRotation(new Quaternion(), true))), 1e-5);
        var tangent = new Vector3(1, -2, 3).rot(model);
        var normal = new Vector3(2, 1, 0).mul(new Matrix3().set(model).inv().transpose());
        assertEquals(0, normal.dot(tangent), 1e-5);
        assertTrue(new Vector3(1, 2, 3).mul(model).mul(model.inv()).epsilonEquals(1, 2, 3, 1e-5f));
    }

    @Test
    void projectionAndInverseReturnTheSameWorldPointAndSingularInputIsUntouched() {
        var view = new Matrix4().setToLookAt(new Vector3(15, 0, 8), Vector3.Zero, Vector3.Z);
        var projection = new Matrix4().setToProjection(1, 500, 67, 1.5f).mul(view);
        var inverse = projection.cpy().inv();
        var point = new Vector3(-1, 5, 3);
        assertTrue(point.cpy().prj(projection).prj(inverse).epsilonEquals(point, .0001f));
        var flat = new Matrix4().setToScaling(1, 2, 0);
        assertFalse(Matrix4.inv(flat.val));
        assertEquals(2, flat.getScaleY());
    }
}
