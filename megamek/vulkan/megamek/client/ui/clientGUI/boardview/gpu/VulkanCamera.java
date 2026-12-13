/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Rectangle;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.OrthographicCamera;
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
    private final OrthographicCamera sun = new OrthographicCamera();
    private final Vector3 corner = new Vector3();

    /** Refresh just the view. The LOD clock at 19 and the light projection are independent of the camera. */
    void update(BoardCamera board) {
        var view = board.camera;
        System.arraycopy(view.combined.val, 0, camera, 0, 16);
        // Native reversed depth keeps thin road coats distinct from ground even with the flight near plane.
        // For perspective, construct z = near * (far - w) / (far - near) directly. Subtracting the
        // rounded OpenGL clip z from w would already have lost the low bits at large distances.
        if (view.perspective) {
            float scale = view.near / (view.far - view.near);
            for (int i = 2; i < 16; i += 4) { camera[i] = -scale * camera[i + 1]; }
            camera[14] += scale * view.far;
        } else {
            for (int i = 2; i < 16; i += 4) { camera[i] = .5f * (camera[i + 1] - camera[i]); }
        }
        // GpuTactical.renderPlanes shifts clip depth before conversion from [-w,w] to [w,0].
        annotationLift = -.5f * view.projection.val[10] * GpuTactical.PLANE_SEE_THROUGH_LEVELS * BoardGeometry.level();
        camera[16] = board.camera.position.x;
        camera[17] = board.camera.position.y;
        camera[18] = board.camera.position.z;
        GpuIndirectInstances.sidePlanes(board.camera, planes);
    }

    /** Linear irradiance divided by pi, with the shadow strength and exposure in the spare components. */
    static float[] illumination(BoardAtmosphere.Lighting light, float stops) {
        var sun = light.direct();
        var sky = light.ambient();
        return new float[] { sun.r, sun.g, sun.b, light.shadowStrength(), sky.r, sky.g, sky.b, light.exposure(stops) };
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
        sun.update();
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 4; col++) {
                camera[20 + row * 4 + col] = sun.combined.val[col * 4 + row];
            }
        }
        GpuIndirectInstances.sidePlanes(sun, lightPlanes);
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
