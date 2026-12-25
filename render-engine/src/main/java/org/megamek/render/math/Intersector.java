/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import java.util.List;

/** Picking and overlap queries. All scratch values belong to the call or its caller. */
public final class Intersector {
    private Intersector() { }

    /** Nearest forward intersection, measured along the ray in the mesh's own frame. */
    public static float meshDistance(Ray ray, List<Vector3> triangles) {
        float nearest = Float.POSITIVE_INFINITY;
        for (int i = 0; i < triangles.size(); i += 3) {
            float t = triangleDistance(ray, triangles.get(i), triangles.get(i + 1), triangles.get(i + 2));
            if (t < nearest) { nearest = t; }
        }
        return nearest;
    }

    /**
     * Two-sided Möller–Trumbore. A ray in the plane of a wall must pass through to the roof or floor.
     * Keep all scratch local because editor placement and live picking can overlap.
     */
    public static float triangleDistance(Ray ray, Vector3 a, Vector3 b, Vector3 c) {
        float bx = b.x - a.x, by = b.y - a.y, bz = b.z - a.z;
        float cx = c.x - a.x, cy = c.y - a.y, cz = c.z - a.z;
        var d = ray.direction;
        float px = d.y * cz - d.z * cy, py = d.z * cx - d.x * cz, pz = d.x * cy - d.y * cx;
        float det = bx * px + by * py + bz * pz;
        if (Math.abs(det) < 1e-6f) { return Float.POSITIVE_INFINITY; }
        float x = ray.origin.x - a.x, y = ray.origin.y - a.y, z = ray.origin.z - a.z;
        float u = (x * px + y * py + z * pz) / det;
        if (u < 0 || u > 1) { return Float.POSITIVE_INFINITY; }
        float qx = y * bz - z * by, qy = z * bx - x * bz, qz = x * by - y * bx;
        float v = (d.x * qx + d.y * qy + d.z * qz) / det;
        if (v < 0 || u + v > 1) { return Float.POSITIVE_INFINITY; }
        float t = (cx * qx + cy * qy + cz * qz) / det;
        return t >= 0 ? t : Float.POSITIVE_INFINITY;
    }

    public static boolean intersectRayTriangle(Ray ray, Vector3 a, Vector3 b, Vector3 c, Vector3 hit) {
        return mark(ray, triangleDistance(ray, a, b, c), hit);
    }

    public static boolean intersectRayTriangles(Ray ray, List<Vector3> triangles, Vector3 hit) {
        return mark(ray, meshDistance(ray, triangles), hit);
    }

    private static boolean mark(Ray ray, float distance, Vector3 hit) {
        if (!Float.isFinite(distance)) { return false; }
        if (hit != null) { ray.getEndPoint(hit, distance); }
        return true;
    }

    public static boolean intersectRayPlane(Ray ray, Plane plane, Vector3 hit) {
        float dot = plane.normal.dot(ray.direction), from = plane.distance(ray.origin);
        if (dot == 0) { return from == 0 && mark(ray, 0, hit); }
        float t = -from / dot;
        return t >= 0 && mark(ray, t, hit);
    }

    public static boolean intersectRayBoundsFast(Ray ray, BoundingBox box) {
        return intersectRayBounds(ray, box, null);
    }

    /** Intersect the three slabs. A parallel ray on a face must not produce 0/0 at an edge. */
    public static boolean intersectRayBounds(Ray ray, BoundingBox box, Vector3 hit) {
        float start = 0, end = Float.POSITIVE_INFINITY;
        Vector3 o = ray.origin, d = ray.direction, min = box.min, max = box.max;
        if (d.x == 0) {
            if (o.x < min.x || o.x > max.x) { return false; }
        } else {
            float a = (min.x - o.x) / d.x, b = (max.x - o.x) / d.x;
            start = Math.max(start, Math.min(a, b));
            end = Math.max(a, b);
            if (end < start) { return false; }
        }
        if (d.y == 0) {
            if (o.y < min.y || o.y > max.y) { return false; }
        } else {
            float a = (min.y - o.y) / d.y, b = (max.y - o.y) / d.y;
            start = Math.max(start, Math.min(a, b));
            end = Math.min(end, Math.max(a, b));
            if (end < start) { return false; }
        }
        if (d.z == 0) {
            if (o.z < min.z || o.z > max.z) { return false; }
        } else {
            float a = (min.z - o.z) / d.z, b = (max.z - o.z) / d.z;
            start = Math.max(start, Math.min(a, b));
            end = Math.min(end, Math.max(a, b));
            if (end < start) { return false; }
        }
        if (hit != null) {
            ray.getEndPoint(hit, start);
            hit.set(Math.clamp(hit.x, min.x, max.x), Math.clamp(hit.y, min.y, max.y), Math.clamp(hit.z, min.z, max.z));
        }
        return true;
    }

    public static boolean isPointInTriangle(Vector3 p, Vector3 a, Vector3 b, Vector3 c) {
        float ux = b.x - a.x, uy = b.y - a.y, uz = b.z - a.z;
        float vx = c.x - a.x, vy = c.y - a.y, vz = c.z - a.z;
        float px = p.x - a.x, py = p.y - a.y, pz = p.z - a.z;
        float uu = Vector3.len2(ux, uy, uz), vv = Vector3.len2(vx, vy, vz);
        float uv = ux * vx + uy * vy + uz * vz;
        float pu = px * ux + py * uy + pz * uz, pv = px * vx + py * vy + pz * vz;
        float u = pu * vv - pv * uv, v = pv * uu - pu * uv, det = uu * vv - uv * uv;
        return det > 0 && u >= 0 && v >= 0 && u + v <= det;
    }

    public static boolean isPointInTriangle(Vector2 p, Vector2 a, Vector2 b, Vector2 c) {
        return isPointInTriangle(p.x, p.y, a.x, a.y, b.x, b.y, c.x, c.y);
    }

    public static boolean isPointInTriangle(float x, float y, float ax, float ay, float bx, float by,
          float cx, float cy) {
        float u = (bx - ax) * (y - ay) - (by - ay) * (x - ax);
        float v = (cx - bx) * (y - by) - (cy - by) * (x - bx);
        float w = (ax - cx) * (y - cy) - (ay - cy) * (x - cx);
        return (u >= 0 && v >= 0 && w >= 0 || u <= 0 && v <= 0 && w <= 0) && (u != 0 || v != 0 || w != 0);
    }

    public static boolean isPointInPolygon(float[] points, int offset, int count, float x, float y) {
        boolean inside = false;
        int end = offset + count;
        for (int i = offset, j = end - 2; i < end; j = i, i += 2) {
            float ay = points[j + 1], by = points[i + 1];
            if ((ay > y) != (by > y) && x < points[j] + (points[i] - points[j]) * (y - ay) / (by - ay)) {
                inside = !inside;
            }
        }
        return inside;
    }

    public static boolean intersectSegments(float ax, float ay, float bx, float by, float cx, float cy,
          float dx, float dy, Vector2 hit) {
        float u = bx - ax, v = by - ay, s = dx - cx, t = dy - cy;
        float det = u * t - v * s;
        if (det == 0) { return false; }
        float a = ((cx - ax) * t - (cy - ay) * s) / det;
        float b = ((cx - ax) * v - (cy - ay) * u) / det;
        if (a < 0 || a > 1 || b < 0 || b > 1) { return false; }
        if (hit != null) { hit.set(ax + a * u, ay + a * v); }
        return true;
    }

    public static final class MinimumTranslationVector {
        public final Vector2 normal = new Vector2();
        public float depth;
    }

    public static boolean overlapConvexPolygons(Polygon a, Polygon b) {
        return overlapConvexPolygons(a, b, null);
    }

    /** Test both sets of edge normals. When requested, return the smallest displacement of a out of b. */
    public static boolean overlapConvexPolygons(Polygon a, Polygon b, MinimumTranslationVector separation) {
        float[] left = a.getTransformedVertices(), right = b.getTransformedVertices();
        if (left.length < 6 || right.length < 6) { return false; }
        if (separation != null) { separation.depth = Float.POSITIVE_INFINITY; }
        return overlapsOnEdges(left, right, separation, 1) && overlapsOnEdges(right, left, separation, -1);
    }

    private static boolean overlapsOnEdges(float[] a, float[] b, MinimumTranslationVector result, float sign) {
        for (int i = 0, j = a.length - 2; i < a.length; j = i, i += 2) {
            float x = a[j + 1] - a[i + 1], y = a[i] - a[j];
            if (x == 0 && y == 0) { continue; }
            float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
            for (int k = 0; k < a.length; k += 2) {
                float p = a[k] * x + a[k + 1] * y;
                lo = Math.min(lo, p);
                hi = Math.max(hi, p);
            }
            float min = Float.POSITIVE_INFINITY, max = Float.NEGATIVE_INFINITY;
            for (int k = 0; k < b.length; k += 2) {
                float p = b[k] * x + b[k + 1] * y;
                min = Math.min(min, p);
                max = Math.max(max, p);
            }
            if (min > hi || max < lo) { return false; }
            if (result != null) {
                float inverseLength = 1 / Vector2.len(x, y);
                float forward = max - lo, backward = hi - min;
                float depth = Math.min(forward, backward) * inverseLength;
                if (depth < result.depth) {
                    result.depth = depth;
                    result.normal.set(x, y).scl((forward < backward ? sign : -sign) * inverseLength);
                }
            }
        }
        return true;
    }
}
