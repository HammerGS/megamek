/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.Matrix4;

/** One render-owned camera retaining the same pose when its projection changes. */
final class BoardProjectionCamera extends Camera {
    /** How far the orbit pivot lies ahead along the view; BoardCamera sets it as it places the camera. */
    float pivotDepth;

    BoardProjectionCamera() { fieldOfView = BoardCamera.DEFAULT_FIELD_OF_VIEW; }

    /**
     * The perspective camera's distance from its orbit pivot: where its field of view spans as many world units per
     * pixel as the orthographic zoom does. Both projections then show the pivot's plane at one scale, so switching
     * between them or changing the field of view does not jump the view in or out.
     */
    float distance() {
        return viewportHeight * zoom / (2 * (float) Math.tan(Math.toRadians(fieldOfView / 2)));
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
            updateFrustum();
        }
    }

    /** Editor previews and side views need both the pick inverse and frustum after positioning their camera. */
    static void updateForPicking(Camera camera) {
        camera.update(false);
        camera.invProjectionView.set(camera.combined).inv();
        camera.updateFrustum();
    }
}
