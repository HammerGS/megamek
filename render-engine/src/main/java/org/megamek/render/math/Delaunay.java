/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.math;

import org.megamek.render.IntArray;

/**
 * Incremental Delaunay mesh for small clouds of terrain samples. Visit samples in X order, retiring
 * triangles once the sweep has passed their circumcircle. Only the active front needs to be searched.
 */
public final class Delaunay {
    private static final ThreadLocal<Delaunay> WORKER = ThreadLocal.withInitial(Delaunay::new);

    private final IntArray result = new IntArray();
    private final IntArray edges = new IntArray();
    private int[] order = new int[0];
    private double[] x, y;
    private int[] triangles;
    private double[] circles;
    private int active;
    private int count;

    private Delaunay() { }

    /**
     * Clockwise indices into interleaved XY coordinates. The returned stream is borrowed until
     * the next call on this thread. Terrain workers share neither scratch storage nor results.
     */
    public static IntArray triangulate(float[] xy, int length) {
        return WORKER.get().mesh(xy, length / 2);
    }

    private IntArray mesh(float[] xy, int count) {
        result.clear();
        if (count < 3) { return result; }
        this.count = count;
        active = 0;
        if (order.length < count) {
            int capacity = Math.max(64, count + count / 2);
            order = new int[capacity];
            x = new double[capacity + 3];
            y = new double[capacity + 3];
            // Splitting a triangle adds two faces per inserted vertex.
            triangles = new int[3 * (2 * capacity + 1)];
            circles = new double[triangles.length];
        }
        double bottom = Double.POSITIVE_INFINITY, top = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            x[i] = xy[2 * i];
            y[i] = xy[2 * i + 1];
            bottom = Math.min(bottom, y[i]);
            top = Math.max(top, y[i]);
            order[i] = i;
        }
        sort();
        double left = x[order[0]], right = x[order[count - 1]];
        if (left == right || top == bottom) { return result; }

        double cx = (left + right) * .5, cy = (bottom + top) * .5;
        double margin = 128 * Math.max(right - left, top - bottom);
        x[count] = cx - margin;
        x[count + 1] = cx;
        x[count + 2] = cx + margin;
        y[count] = y[count + 2] = cy - margin;
        y[count + 1] = cy + margin;
        triangle(count, count + 1, count + 2);

        for (int k = 0; k < count; k++) {
            int p = order[k];
            if (k > 0 && x[order[k - 1]] == x[p] && y[order[k - 1]] == y[p]) { continue; }
            edges.clear();
            for (int i = active - 3; i >= 0; i -= 3) {
                double dx = x[p] - circles[i], dy = y[p] - circles[i + 1], radius2 = circles[i + 2];
                if (dx > 0 && dx * dx > radius2) {
                    emit(i);
                } else if (dx * dx + dy * dy <= radius2) {
                    int a = triangles[i], b = triangles[i + 1], c = triangles[i + 2];
                    edge(a, b);
                    edge(b, c);
                    edge(c, a);
                } else {
                    continue;
                }
                active -= 3;
                if (active != i) {
                    System.arraycopy(triangles, active, triangles, i, 3);
                    System.arraycopy(circles, active, circles, i, 3);
                }
            }
            for (int i = 0; i < edges.size; i += 2) { triangle(edges.items[i], edges.items[i + 1], p); }
        }
        for (int i = 0; i < active; i += 3) { emit(i); }
        return result;
    }

    // Sort the point indices in place. The lattice has long ordered runs that made the JDK's
    // primitive sort allocate a merge buffer on each tile. Ties on X use Y so duplicates are adjacent.
    private void sort() {
        int gap = 1;
        while (gap < count / 3) { gap = gap * 3 + 1; }
        for (; gap > 0; gap /= 3) {
            for (int i = gap; i < count; i++) {
                int point = order[i], j = i;
                while (j >= gap) {
                    int previous = order[j - gap];
                    if (x[previous] < x[point] || x[previous] == x[point] && y[previous] <= y[point]) { break; }
                    order[j] = previous;
                    j -= gap;
                }
                order[j] = point;
            }
        }
    }

    private void emit(int at) {
        int a = triangles[at], b = triangles[at + 1], c = triangles[at + 2];
        if (a < count && b < count && c < count) { result.add(a, b, c); }
    }

    /** Interior edges of the cavity occur twice in opposite directions. */
    private void edge(int a, int b) {
        for (int i = edges.size - 2; i >= 0; i -= 2) {
            if (edges.items[i] == b && edges.items[i + 1] == a) {
                edges.size -= 2;
                edges.items[i] = edges.items[edges.size];
                edges.items[i + 1] = edges.items[edges.size + 1];
                return;
            }
        }
        edges.add(a, b);
    }

    private void triangle(int a, int b, int c) {
        // Work relative to one corner, since tile coordinates can be large compared to the spacing.
        double ux = x[b] - x[a], uy = y[b] - y[a], vx = x[c] - x[a], vy = y[c] - y[a];
        double det = 2 * (ux * vy - uy * vx);
        if (det == 0) { return; }
        double u2 = ux * ux + uy * uy, v2 = vx * vx + vy * vy;
        double dx = (u2 * vy - v2 * uy) / det, dy = (v2 * ux - u2 * vx) / det;
        circles[active] = x[a] + dx;
        circles[active + 1] = y[a] + dy;
        circles[active + 2] = dx * dx + dy * dy;
        triangles[active] = a;
        triangles[active + 1] = b;
        triangles[active + 2] = c;
        active += 3;
    }
}
