/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Rectangle;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import org.megamek.render.InstancePass;

/** Render-thread snapshot of the board camera and directional light for drawing and instance culling. */
final class VulkanCamera {
    // View projection, eye, LOD clock and three light rows fit in 128 push-constant bytes.
    final float[] camera = new float[32];
    float annotationLift;
    final float[] planes = new float[InstancePass.PLANE_FLOATS], lightPlanes = new float[InstancePass.PLANE_FLOATS];
    private final Camera sun = Camera.orthographic();
    private final Vector3 corner = new Vector3();

    /** Refresh just the view. The LOD clock at 19 and the light projection are independent of the camera. */
    void update(BoardCamera board) {
        var view = board.camera;
        project(view, view.perspective, camera);
        // Convert the annotation offset from clip depth [-w,w] to reversed depth [w,0].
        annotationLift = -.5f * view.projection.val[10] * VulkanTactical.PLANE_SEE_THROUGH_LEVELS * BoardGeometry.level();
        sidePlanes(board.camera, planes);
    }

    /** The instance compute pass clips against the four side planes, excluding near and far. */
    static void sidePlanes(Camera camera, float[] planes) {
        for (int side = 0; side < 4; side++) {
            var plane = camera.frustum.planes[side + 2];
            planes[side * 4] = plane.normal.x;
            planes[side * 4 + 1] = plane.normal.y;
            planes[side * 4 + 2] = plane.normal.z;
            planes[side * 4 + 3] = plane.d;
        }
    }

    static void project(Camera view, boolean perspective, float[] camera) {
        System.arraycopy(view.combined.val, 0, camera, 0, 16);
        // Native reversed depth keeps thin road coats distinct from ground even with the flight near plane.
        // For perspective, construct z = near * (far - w) / (far - near) directly. Subtracting the
        // rounded OpenGL clip z from w would already have lost the low bits at large distances.
        if (perspective) {
            float scale = view.near / (view.far - view.near);
            for (int i = 2; i < 16; i += 4) { camera[i] = -scale * camera[i + 1]; }
            camera[14] += scale * view.far;
        } else {
            for (int i = 2; i < 16; i += 4) { camera[i] = .5f * (camera[i + 1] - camera[i]); }
        }
        camera[16] = view.position.x;
        camera[17] = view.position.y;
        camera[18] = view.position.z;
    }

    /** Linear irradiance divided by pi, with the shadow strength and exposure in the spare components. */
    static float[] illumination(BoardAtmosphere.Lighting light, BoardAtmosphere.Settings settings) {
        var sun = light.direct();
        var sky = light.ambient();
        var wind = settings.effects().windVector(new Vector3());
        return new float[] { sun.r, sun.g, sun.b, light.shadowStrength(), sky.r, sky.g, sky.b,
              light.exposure(settings.exposure()), wind.x, wind.y, wind.z, BoardAtmosphere.wetness(settings),
              wind.x, wind.y, 0, 0 };
    }

    float lightSpan() { return sun.viewportWidth; }

    void light(Vector3 center, float span, Vector3 directionToSun) {
        sun.viewportWidth = sun.viewportHeight = span;
        sun.position.set(directionToSun).nor().scl(span);
        sun.direction.set(sun.position).nor().scl(-1);
        sun.position.add(center);
        sun.up.set(Math.abs(sun.direction.z) > .9999f ? Vector3.Y : Vector3.Z);
        sun.normalizeUp();
        sun.near = 0;
        sun.far = 2 * span;
        sun.update(false);
        lightRows();
    }

    /**
     * Crop the directional light in XY only. The full depth interval keeps off-camera casters, and the same
     * transform maps the interpolated board shadow coordinate to this view without a second vertex varying.
     */
    boolean fitShadow(BoardCamera board, VulkanCamera whole, int size, boolean high, float[] crop) {
        var view = board.camera;
        float pixel = view.zoom;
        if (board.firstPerson()) {
            // Flight keeps the old orbit pivot for the return trip. Follow the ground in front of the eye instead.
            corner.set(view.position).mulAdd(view.direction, 3 * BoardGeometry.width());
            pixel = BoardCamera.worldUnitsPerPixel(view, corner);
        } else {
            corner.set(board.focus);
        }
        float required = size * ShadowGrid.NEAR_PIXELS * pixel * (high ? .5f : 1);
        float span = whole.lightSpan();
        // Fade out before the two maps have the same resolution.
        crop[3] = Math.clamp((span / required - 1.25f) * 2, 0, 1);
        if (crop[3] == 0) {
            crop[2] = 0;
            return false;
        }
        var source = whole.sun;
        corner.prj(source.combined);
        boolean keep = crop[2] > 0 && ShadowGrid.keepsTexel(lightSpan(), required);
        float side = keep ? lightSpan() : ShadowGrid.ladderExtent(required, size);
        float scale = span / side;
        // Blend about the actual focus, including while reusing a map. Across a snapped refit only the texel
        // address changes. The outer radius leaves room for the full allowed move and the sample footprint.
        crop[4] = corner.x * scale;
        crop[5] = corner.y * scale;
        float margin = 2 * ShadowGrid.NEAR_KEEP;
        crop[6] = .72f - margin;
        crop[7] = .98f - margin;
        if (keep && Math.abs(crop[4] + crop[0]) <= margin && Math.abs(crop[5] + crop[1]) <= margin) { return false; }
        crop[0] = -Math.round(crop[4] * size * .5f) * (2f / size);
        crop[1] = -Math.round(crop[5] * size * .5f) * (2f / size);
        crop[2] = scale;
        sun.viewportWidth = sun.viewportHeight = side;
        sun.position.set(source.position);
        sun.direction.set(source.direction);
        sun.near = source.near;
        sun.far = source.far;
        float[] matrix = sun.combined.set(source.combined).val;
        for (int col = 0; col < 16; col += 4) {
            matrix[col] *= scale;
            matrix[col + 1] *= scale;
        }
        matrix[12] += crop[0];
        matrix[13] += crop[1];
        lightRows();
        return true;
    }

    private void lightRows() {
        sun.invProjectionView.set(sun.combined).inv();
        sun.updateFrustum();
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 4; col++) {
                camera[20 + row * 4 + col] = sun.combined.val[col * 4 + row];
            }
        }
        sidePlanes(sun, lightPlanes);
    }

    void shadowArea(BoundingBox box, int size, Rectangle area) {
        project(sun, box, size, size, 0, area);
    }

    /** Conservative framebuffer bounds, including the furthest displaced texture read and edge rounding. */
    void project(Camera view, BoundingBox box, int width, int height, int radius, Rectangle area) {
        float left = width, top = height, right = 0, bottom = 0;
        for (int i = 0; i < 8; i++) {
            corner.set((i & 1) == 0 ? box.min.x : box.max.x, (i & 2) == 0 ? box.min.y : box.max.y,
                  (i & 4) == 0 ? box.min.z : box.max.z);
            // A box crossing the perspective eye plane cannot be bounded by its projected corners.
            if (corner.dot(view.direction) - view.position.dot(view.direction) <= view.near) {
                area.setBounds(0, 0, width, height);
                return;
            }
            corner.prj(view.combined);
            float x = (corner.x + 1) * .5f * width;
            float y = (1 - corner.y) * .5f * height;
            left = Math.min(left, x);
            right = Math.max(right, x);
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
        }
        if (right <= 0 || left >= width || bottom <= 0 || top >= height) {
            area.setBounds(0, 0, 0, 0);
            return;
        }
        int x = (int) Math.max(0, Math.floor(left) - radius - 1);
        int y = (int) Math.max(0, Math.floor(top) - radius - 1);
        int endX = (int) Math.min(width, Math.ceil(right) + radius + 1);
        int endY = (int) Math.min(height, Math.ceil(bottom) + radius + 1);
        area.setBounds(x, y, endX - x, endY - y);
    }

    /** Top-left framebuffer coordinates and native reversed depth to board space. */
    static float[] pixelToWorld(Matrix4 result, float[] projection, int width, int height) {
        return result.set(projection).inv().translate(-1, 1, 0).scale(2f / width, -2f / height, 1).val;
    }

    /** Ray through the center of a framebuffer pixel, with (0, 0) at the top left. */
    static Ray ray(BoardCamera board, int x, int y, int width, int height) {
        float nx = 2 * (x + .5f) / width - 1;
        float ny = 1 - 2 * (y + .5f) / height;
        var ray = new Ray();
        if (board.perspective()) {
            ray.direction.set(board.perspectiveDirection(nx, ny));
            ray.origin.set(board.camera.position).mulAdd(ray.direction, board.camera.near);
            ray.direction.nor();
            return ray;
        }
        // The shared camera keeps its original [-1, 1] clip depth for picking and culling.
        var inverse = board.camera.invProjectionView;
        ray.origin.set(nx, ny, -1).prj(inverse);
        ray.direction.set(nx, ny, 1).prj(inverse).sub(ray.origin).nor();
        return ray;
    }
}
