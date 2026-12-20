/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Future;

import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegionDrawable;
import megamek.common.Configuration;
import megamek.common.board.BoardBillboard;
import megamek.common.board.RailRoute;
import megamek.logging.MMLogger;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Vector3;

/** Queue visible model cards on the editor renderer, retiring textures as cards leave the page. */
final class GpuEditorModelPreviews {
    private static final MMLogger LOGGER = MMLogger.create(GpuEditorModelPreviews.class);
    /** A model; for a route asset its layout of {@code sides} and {@code tracks}, from above when {@code top}. */
    private record Request(String asset, int sides, int tracks, boolean top, Image target) { }
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    static final int CARD_WIDTH = 128, CARD_HEIGHT = 96;
    static final int SCALE = 2;
    static final int WIDTH = SCALE * CARD_WIDTH, HEIGHT = SCALE * CARD_HEIGHT;
    static final int STRAIGHT = RailRoute.side(0) | RailRoute.side(3);
    private final Map<Image, Texture> cards = new HashMap<>();
    private Future<byte[]> pixels;
    private Request current;

    /** A preview of the model, as a palette entry places it; a route's shows a N-S straight. */
    void add(String asset, Image target) {
        queue.add(new Request(asset, STRAIGHT, 0, false, target));
    }

    /** A route of {@code kind} on its flat carrier with these sides and track pieces, seen from above (the junction card). */
    void add(RailRoute.Kind kind, int sides, int tracks, Image target) {
        queue.add(new Request(kind.asset, sides, tracks, true, target));
    }

    /** The previews still to draw. */
    int pending() { return queue.size() + (current == null ? 0 : 1); }

    /** Retire off-page cards before admitting more work to the shared preview queue. */
    void update(GpuEditorPreviews renderer, Map<Image, String> drawing) {
        cards.entrySet().removeIf(entry -> {
            if (entry.getKey().getStage() != null) { return false; }
            entry.getValue().dispose();
            return true;
        });
        if (current != null && current.target().getStage() == null) {
            pixels.cancel(false);
            pixels = null;
            current = null;
        }
        if (pixels != null && pixels.isDone()) {
            try {
                var texture = renderer.texture(drawing.get(current.target()), pixels.get(), WIDTH, HEIGHT);
                cards.put(current.target(), texture);
                current.target().setDrawable(new TextureRegionDrawable(texture));
                current.target().setUserObject("Ready");
            } catch (Exception failure) {
                LOGGER.warn(failure, "No editor preview of {}", current.asset());
                current.target().setUserObject(megamek.client.ui.toolkit.UiKit.text("BoardEditor.noPreview"));
            }
            current = null;
            pixels = null;
        }
        while (current == null && !queue.isEmpty()) {
            var next = queue.removeFirst();
            if (next.target().getStage() == null) { continue; }
            current = next;
            pixels = renderer.model(next.asset(), next.sides(), next.tracks(), next.top());
        }
    }

    static RigidGlb.Data model(String asset) {
        File root = new File(Configuration.dataDir(), "models/board");
        if (BoardBillboard.ASSET.equals(asset)) { return BoardBillboardMesh.preview(); }
        if (asset.startsWith("buildings/")) {
            if (megamek.common.board.BuildingVolumes.of(asset).present()) { return (RigidGlb.Data) GpuAuthoredBuilding.preview(asset); }
            File custom = megamek.common.board.TilesetScenery.customBuildingFile(asset);
            // A design stands alone, two levels high: one of each module, its closed sides' pieces.
            if (custom.isFile()) {
                return ConnectedKit.model(GpuBuilding.kit(asset, custom, 1, true), 0, 2, new int[6], 0, 0, asset);
            }
        }
        var textures = asset.startsWith("buildings/") ? root.getParentFile() : root;
        return (RigidGlb.Data) RigidGlb.loadLods(RigidGlb.source(root, asset), textures.toPath(), 1).getFirst();
    }

    static Camera camera(BoundingBox bounds, boolean top) {
        Vector3 center = bounds.getCenter(new Vector3());
        float radius = Math.max(1, bounds.getDimensions(new Vector3()).len() / 2);
        var camera = Camera.perspective();
        camera.fieldOfView = 35;
        camera.viewportWidth = CARD_WIDTH;
        camera.viewportHeight = CARD_HEIGHT;
        // A junction is read from above, north up; a model from the palette's three-quarter view.
        camera.up.set(top ? Vector3.Y : Vector3.Z);
        var eye = top ? new Vector3(0, -.25f, 1) : new Vector3(1, -1.3f, 1);
        // Keep the ends of a straight track inside a 35 degree vertical field of view.
        camera.position.set(center).mulAdd(eye.nor(), radius * (top ? 3.55f : 3.7f));
        camera.lookAt(center);
        camera.near = radius / 100;
        camera.far = radius * 10;
        BoardProjectionCamera.updateForPicking(camera);
        return camera;
    }

    void clear() {
        queue.clear();
        current = null;
        if (pixels != null) { pixels.cancel(false); pixels = null; }
        cards.forEach((image, texture) -> { image.setDrawable(null); texture.dispose(); });
        cards.clear();
    }

    void dispose() { clear(); }
}
