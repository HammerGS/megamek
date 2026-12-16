/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.Matrix4;

/** One render-owned camera retaining the same pose when its projection changes. */
final class BoardProjectionCamera extends Camera {
    public float zoom = 1;
    boolean perspective;
    /** How far the orbit pivot lies ahead along the view; BoardCamera sets it as it places the camera. */
    float pivotDepth;
    float fieldOfView = BoardCamera.DEFAULT_FIELD_OF_VIEW;

    /**
     * The perspective camera's distance from its orbit pivot: where its field of view spans as many world units per
     * pixel as the orthographic zoom does. Both projections then show the pivot's plane at one scale, so switching
     * between them or changing the field of view does not jump the view in or out.
     */
    float distance() {
        return viewportHeight * zoom / (2 * (float) Math.tan(Math.toRadians(fieldOfView / 2)));
    }

    @Override
    public void update() {
        update(true);
    }

    @Override
    public void update(boolean updateFrustum) {
        update(updateFrustum, 0, 0);
    }

    /** Move the projected scene by screen pixels, at every depth. A normal update restores the camera. */
    void update(boolean updateFrustum, float pixelsX, float pixelsY) {
        if (perspective) {
            projection.setToProjection(near, far, fieldOfView, viewportWidth / viewportHeight);
        } else {
            projection.setToOrtho(-viewportWidth * zoom / 2, viewportWidth * zoom / 2,
                  -viewportHeight * zoom / 2, viewportHeight * zoom / 2, near, far);
        }
        if (pixelsX != 0 || pixelsY != 0) {
            // Perspective clip w is -z. Orthographic clip w is one.
            float scale = perspective ? -2 : 2;
            projection.val[perspective ? Matrix4.M02 : Matrix4.M03] += scale * pixelsX / viewportWidth;
            projection.val[perspective ? Matrix4.M12 : Matrix4.M13] += scale * pixelsY / viewportHeight;
        }
        view.setToLookAt(direction, up);
        view.translate(-position.x, -position.y, -position.z);
        combined.set(projection);
        Matrix4.mul(combined.val, view.val);
        if (updateFrustum) {
            invProjectionView.set(combined);
            Matrix4.inv(invProjectionView.val);
            updateFrustum(this);
        }
    }

    /** Editor previews and side views need both the pick inverse and frustum after positioning their camera. */
    static void updateForPicking(Camera camera) {
        camera.update(false);
        camera.invProjectionView.set(camera.combined).inv();
        updateFrustum(camera);
    }

    /** Unproject both clip faces directly into the existing corners, including any screen offset or crop. */
    static void updateFrustum(Camera camera) {
        var corners = camera.frustum.planePoints;
        for (int face = 0; face < 2; face++) {
            int first = face * 4;
            float z = face == 0 ? -1 : 1;
            corners[first].set(-1, -1, z).prj(camera.invProjectionView);
            corners[first + 1].set(1, -1, z).prj(camera.invProjectionView);
            corners[first + 2].set(1, 1, z).prj(camera.invProjectionView);
            corners[first + 3].set(-1, 1, z).prj(camera.invProjectionView);
        }
        // Inward normals. Picking tests near first and instance culling consumes the last four planes.
        var planes = camera.frustum.planes;
        planes[0].set(corners[1], corners[0], corners[2]); // near
        planes[1].set(corners[4], corners[5], corners[7]); // far
        planes[2].set(corners[0], corners[4], corners[3]); // left
        planes[3].set(corners[5], corners[1], corners[6]); // right
        planes[4].set(corners[2], corners[3], corners[6]); // top
        planes[5].set(corners[4], corners[0], corners[1]); // bottom
    }
}
