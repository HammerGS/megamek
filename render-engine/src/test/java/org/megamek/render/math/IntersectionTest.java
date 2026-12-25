/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class IntersectionTest {
    @Test
    void parallelRayExactlyOnAnEdgeCanHitABox() {
        var box = new BoundingBox(new Vector3(-1, -2, -3), new Vector3(1, 2, 3));
        var ray = new Ray(new Vector3(1, -2, 6), new Vector3(0, 0, -1));
        var hit = new Vector3();
        assertTrue(Intersector.intersectRayBounds(ray, box, hit));
        assertEquals(new Vector3(1, -2, 3), hit);
        ray.origin.x = Math.nextUp(1f);
        assertFalse(Intersector.intersectRayBoundsFast(ray, box));
        ray.origin.setZero();
        assertTrue(Intersector.intersectRayBounds(ray, box, hit));
        assertTrue(hit.isZero());
    }

    @Test
    void rayInTheWallPlanePassesThroughButCanHitAnEdgeFromEitherSide() {
        var ray = new Ray(new Vector3(.5f, .5f, 1), new Vector3(0, 0, -1));
        var hit = new Vector3();
        assertTrue(Intersector.intersectRayTriangle(ray, Vector3.X, Vector3.Y, Vector3.Zero, hit));
        assertEquals(new Vector3(.5f, .5f, 0), hit);
        assertTrue(Intersector.intersectRayTriangle(ray, Vector3.Y, Vector3.X, Vector3.Zero, hit));
        ray.direction.set(Vector3.X);
        ray.origin.set(hit);
        assertFalse(Intersector.intersectRayTriangle(ray, Vector3.X, Vector3.Y, Vector3.Zero, hit));
    }

    @Test
    void separationUnwedgesAContainedFootprintAndTracksMoves() {
        var small = new Polygon(new float[] { -1, -1, -1, 1, 1, 1, 1, -1 });
        var large = new Polygon(new float[] { -4, -5, 4, -5, 4, 5, -4, 5 });
        small.setPosition(2, 0);
        var separation = new Intersector.MinimumTranslationVector();
        assertTrue(Intersector.overlapConvexPolygons(small, large, separation));
        assertEquals(3, separation.depth, .0001f);
        assertEquals(1, separation.normal.x, .0001f);
        small.setPosition(5.1f, 0);
        assertFalse(Intersector.overlapConvexPolygons(small, large));
        small.setRotation(45);
        assertTrue(Intersector.overlapConvexPolygons(small, large));
    }
}
