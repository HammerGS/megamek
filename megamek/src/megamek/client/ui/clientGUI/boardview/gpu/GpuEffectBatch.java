/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;

import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

/** Bounded, reusable quad stream for the Vulkan effects passes. */
final class GpuEffectBatch {
    private static final int STRIDE = 8;
    private static final float[] EMPTY = new float[0];
    private final int capacity;
    private final Vector3 quadWidth = new Vector3(), quadLength = new Vector3(), quadOrigin = new Vector3();
    private float[] vertices = EMPTY;
    private int offset;

    GpuEffectBatch(int capacity) {
        this.capacity = capacity;
    }

    void begin() { offset = 0; }

    void billboard(Camera camera, Vector3 center, float radius, float kind, float alpha) {
        billboard(camera, center, radius, kind, alpha, Color.WHITE_FLOAT_BITS);
    }

    void billboard(Camera camera, Vector3 center, float radius, float kind, float alpha, float tint) {
        quadWidth.set(camera.direction).crs(camera.up).nor().scl(radius);
        quadLength.set(camera.up).scl(radius);
        quad(center, quadWidth, quadLength, -1, kind, alpha, tint);
    }

    /** A camera-facing streak; an end-on view retains a small head instead of collapsing to zero area. */
    void ribbon(Camera camera, Vector3 start, Vector3 finish, float width, float kind, float alpha) {
        ribbon(camera, start, finish, width, kind, alpha, Color.WHITE_FLOAT_BITS);
    }

    /** The same streak in {@code tint} (packed; its program decides what the colour means). */
    void ribbon(Camera camera, Vector3 start, Vector3 finish, float width, float kind, float alpha, float tint) {
        quadLength.set(finish).sub(start);
        if (quadLength.isZero(.001f)) { return; }
        quadWidth.set(quadLength).crs(camera.direction);
        if (quadWidth.len2() < quadLength.len2() * .0001f) {
            quadWidth.set(camera.direction).crs(camera.up);
            quadLength.set(camera.up).scl(width * 2);
            quadOrigin.set(finish).mulAdd(quadLength, -.5f);
        } else { quadOrigin.set(start); }
        quadWidth.nor().scl(width);
        quad(quadOrigin, quadWidth, quadLength, 0, kind, alpha, tint);
    }

    void quad(Vector3 origin, Vector3 width, Vector3 length, float from, float kind, float alpha) {
        quad(origin, width, length, from, kind, alpha, Color.WHITE_FLOAT_BITS);
    }

    private void quad(Vector3 origin, Vector3 width, Vector3 length, float from, float kind, float alpha, float tint) {
        if (alpha <= 0 || offset == capacity * 4 * STRIDE) { return; }
        if (offset == vertices.length) {
            // A few visible streaks need only a few KiB. Bound growth by the existing batch limit.
            int next = Math.min(capacity * 4 * STRIDE, offset == 0 ? 32 * 4 * STRIDE : 2 * offset);
            vertices = Arrays.copyOf(vertices, next);
        }
        for (int corner = 0; corner < 4; corner++) {
            float x = corner == 1 || corner == 2 ? 1 : -1;
            float y = corner < 2 ? from : 1;
            vertices[offset++] = origin.x + width.x * x + length.x * y;
            vertices[offset++] = origin.y + width.y * x + length.y * y;
            vertices[offset++] = origin.z + width.z * x + length.z * y;
            vertices[offset++] = x;
            vertices[offset++] = y;
            vertices[offset++] = kind;
            vertices[offset++] = alpha;
            vertices[offset++] = tint;
        }
    }

    int size() { return offset / (4 * STRIDE); }

    /** Borrowed until the next begin. Each quad uses four vertices of xyz, uv, kind, alpha and packed tint. */
    float[] vertices() { return vertices; }
}
