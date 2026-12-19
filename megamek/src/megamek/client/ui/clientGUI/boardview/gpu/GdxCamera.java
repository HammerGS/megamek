/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/**
 * OpenGL only: a board {@link Camera} as libGDX's batches, shaders and sorters take one. It derives nothing of its own:
 * {@link #of} copies the board camera into it, so a board camera changed while a batch draws is handed over again.
 */
final class GdxCamera extends com.badlogic.gdx.graphics.Camera {
    /** The board camera this one copies. */
    final Camera source;

    private GdxCamera(Camera source) { this.source = source; }

    /** The camera's libGDX twin, holding what the camera holds now. */
    static GdxCamera of(Camera camera) {
        if (camera.openGl == null) { camera.openGl = new GdxCamera(camera); }
        camera.openGl.update();
        return camera.openGl;
    }

    /** The board camera behind the camera of a batch or a shader; null when that is no board camera's twin. */
    static Camera source(com.badlogic.gdx.graphics.Camera camera) {
        return camera instanceof GdxCamera twin ? twin.source : null;
    }

    @Override
    public void update() {
        update(true);
    }

    @Override
    public void update(boolean updateFrustum) {
        position.set(source.position);
        direction.set(source.direction);
        up.set(source.up);
        projection.set(source.projection);
        view.set(source.view);
        combined.set(source.combined);
        invProjectionView.set(source.invProjectionView);
        near = source.near;
        far = source.far;
        viewportWidth = source.viewportWidth;
        viewportHeight = source.viewportHeight;
        for (int i = 0; i < frustum.planes.length; i++) { frustum.planes[i].set(source.frustum.planes[i]); }
        for (int i = 0; i < frustum.planePoints.length; i++) { frustum.planePoints[i].set(source.frustum.planePoints[i]); }
    }
}
