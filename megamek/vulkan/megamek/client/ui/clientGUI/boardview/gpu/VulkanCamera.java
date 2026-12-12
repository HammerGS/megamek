/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import org.megamek.render.InstancePass;

/** Render-thread snapshot of the board camera and directional light for drawing and instance culling. */
final class VulkanCamera {
    // View projection, eye, LOD clock and three light rows fit in 128 push-constant bytes.
    final float[] camera = new float[32];
    final float[] planes = new float[InstancePass.PLANE_FLOATS], lightPlanes = new float[InstancePass.PLANE_FLOATS];
    private final OrthographicCamera sun = new OrthographicCamera();

    /** Refresh just the view. The LOD clock at 19 and the light projection are independent of the camera. */
    void update(BoardCamera board) {
        System.arraycopy(board.camera.combined.val, 0, camera, 0, 16);
        camera[16] = board.camera.position.x;
        camera[17] = board.camera.position.y;
        camera[18] = board.camera.position.z;
        GpuIndirectInstances.sidePlanes(board.camera, planes);
    }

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

    /** Ray through the center of a framebuffer pixel, with (0, 0) at the top left. */
    static Ray ray(BoardCamera board, int x, int y, int width, int height) {
        float nx = 2 * (x + .5f) / width - 1;
        float ny = 1 - 2 * (y + .5f) / height;
        // The board uses [-1, 1] clip depth. Only the vertex shader converts it to Vulkan's depth range.
        var inverse = board.camera.invProjectionView;
        var ray = new Ray();
        ray.origin.set(nx, ny, -1).prj(inverse);
        ray.direction.set(nx, ny, 1).prj(inverse).sub(ray.origin).nor();
        return ray;
    }
}
