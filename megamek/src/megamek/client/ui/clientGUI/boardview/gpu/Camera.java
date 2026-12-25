/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.Frustum;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/**
 * A view of the board's world: where the eye stands and how it projects, with the matrices and the frustum that
 * {@link #update} derives from them. It reads no window: a viewport is the size its caller names. Clip depth runs
 * from -1 to 1 here, for picking and culling. VulkanCamera maps the projection to reversed depth for drawing.
 */
public class Camera {
    Camera() { }

    public final Vector3 position = new Vector3();
    public final Vector3 direction = new Vector3(0, 0, -1);
    public final Vector3 up = new Vector3(0, 1, 0);
    public final Matrix4 projection = new Matrix4();
    public final Matrix4 view = new Matrix4();
    /** The projection times the view. */
    public final Matrix4 combined = new Matrix4();
    /** Clip space back to the world, as of the last update that asked for the frustum. */
    public final Matrix4 invProjectionView = new Matrix4();
    public float near = 1;
    public float far = 100;
    public float viewportWidth;
    public float viewportHeight;
    public final Frustum frustum = new Frustum();
    /** Orthographic: the world units one viewport unit spans. */
    public float zoom = 1;
    /** Actual scene pixels per viewport pixel. Picking and UI projection stay at full resolution. */
    float sceneScale = 1;
    boolean perspective;
    /** Perspective: the vertical field of view, in degrees. */
    public float fieldOfView = 67;
    private final Vector3 scratch = new Vector3();
    private final Ray ray = new Ray(new Vector3(), new Vector3());

    /** An orthographic camera whose depth starts at the eye. */
    public static Camera orthographic() {
        var camera = new Camera();
        camera.near = 0;
        return camera;
    }

    /** An orthographic camera over a viewport of this size, updated. */
    public static Camera orthographic(float viewportWidth, float viewportHeight) {
        var camera = orthographic();
        camera.viewportWidth = viewportWidth;
        camera.viewportHeight = viewportHeight;
        camera.update();
        return camera;
    }

    public static Camera perspective() {
        var camera = new Camera();
        camera.perspective = true;
        return camera;
    }

    /** A perspective camera over a viewport of this size, updated. */
    public static Camera perspective(float fieldOfView, float viewportWidth, float viewportHeight) {
        var camera = perspective();
        camera.fieldOfView = fieldOfView;
        camera.viewportWidth = viewportWidth;
        camera.viewportHeight = viewportHeight;
        camera.update();
        return camera;
    }

    public void update() {
        update(true);
    }

    /** Derives the matrices from the pose and the projection; the pick inverse and the frustum only when asked. */
    public void update(boolean updateFrustum) {
        if (perspective) {
            projection.setToProjection(Math.abs(near), Math.abs(far), fieldOfView, viewportWidth / viewportHeight);
        } else {
            projection.setToOrtho(zoom * -viewportWidth / 2, zoom * (viewportWidth / 2), zoom * -(viewportHeight / 2),
                  zoom * viewportHeight / 2, near, far);
        }
        // Adding a unit direction to a distant eye position would round away part of the viewing angle.
        view.setToLookAt(direction, up);
        view.translate(-position.x, -position.y, -position.z);
        combined.set(projection);
        Matrix4.mul(combined.val, view.val);
        if (updateFrustum) {
            invProjectionView.set(combined);
            Matrix4.inv(invProjectionView.val);
            updateFrustum();
        }
    }

    /** Unprojects both clip faces into the frustum's corners and planes, including any screen offset or crop. */
    void updateFrustum() {
        var corners = frustum.planePoints;
        for (int face = 0; face < 2; face++) {
            int first = face * 4;
            float z = face == 0 ? -1 : 1;
            corners[first].set(-1, -1, z).prj(invProjectionView);
            corners[first + 1].set(1, -1, z).prj(invProjectionView);
            corners[first + 2].set(1, 1, z).prj(invProjectionView);
            corners[first + 3].set(-1, 1, z).prj(invProjectionView);
        }
        // Inward normals. Picking tests near first and instance culling consumes the last four planes.
        var planes = frustum.planes;
        planes[0].set(corners[1], corners[0], corners[2]); // near
        planes[1].set(corners[4], corners[5], corners[7]); // far
        planes[2].set(corners[0], corners[4], corners[3]); // left
        planes[3].set(corners[5], corners[1], corners[6]); // right
        planes[4].set(corners[2], corners[3], corners[6]); // top
        planes[5].set(corners[4], corners[0], corners[1]); // bottom
    }

    /** Turns the camera towards a point, keeping its up vector at right angles to the new direction. */
    public void lookAt(float x, float y, float z) {
        scratch.set(x, y, z).sub(position).nor();
        if (scratch.isZero()) { return; }
        float dot = scratch.dot(up);
        if (Math.abs(dot - 1) < 0.000000001f) {
            up.set(direction).scl(-1);
        } else if (Math.abs(dot + 1) < 0.000000001f) {
            up.set(direction);
        }
        direction.set(scratch);
        normalizeUp();
    }

    public void lookAt(Vector3 target) {
        lookAt(target.x, target.y, target.z);
    }

    /** Makes the up vector unit length and at right angles to the direction. */
    public void normalizeUp() {
        scratch.set(direction).crs(up);
        up.set(scratch).crs(direction).nor();
    }

    /**
     * Moves a world point to a viewport of this size and origin, in place: x right and y up from the viewport's lower
     * left corner, z from 0 at the near plane to 1 at the far one.
     */
    public Vector3 project(Vector3 point, float x, float y, float width, float height) {
        point.prj(combined);
        point.x = width * (point.x + 1) / 2 + x;
        point.y = height * (point.y + 1) / 2 + y;
        point.z = (point.z + 1) / 2;
        return point;
    }

    /**
     * The ray from the near plane through a point of a viewport of this size, x right and y up from its lower left
     * corner. Each call returns the same ray, overwritten.
     */
    public Ray pickRay(float x, float y, float width, float height) {
        float clipX = (2 * x) / width - 1, clipY = (2 * y) / height - 1;
        ray.origin.set(clipX, clipY, -1).prj(invProjectionView);
        ray.direction.set(clipX, clipY, 1).prj(invProjectionView).sub(ray.origin).nor();
        return ray;
    }
}
