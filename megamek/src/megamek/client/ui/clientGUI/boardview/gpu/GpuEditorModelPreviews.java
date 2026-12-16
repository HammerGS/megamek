/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.PerspectiveCamera;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.environment.DirectionalLight;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.ScreenUtils;
import megamek.common.Configuration;
import megamek.common.board.BoardBillboard;
import megamek.common.board.BoardFlag;
import megamek.common.board.RailRoute;
import megamek.logging.MMLogger;

/** A page-sized, disposable preview queue: CPU model decoding off-thread; one upload/render per UI frame. */
final class GpuEditorModelPreviews implements Disposable {
    private static final MMLogger LOGGER = MMLogger.create(GpuEditorModelPreviews.class);
    /** A model; for a route asset its layout of {@code sides} and {@code tracks}, from above when {@code top}. */
    private record Request(String asset, int sides, int tracks, boolean top, Image target) { }
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "board-editor-previews"); thread.setDaemon(true); return thread;
    });
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private final Map<Image, FrameBuffer> images = new HashMap<>();
    static final int CARD_WIDTH = 128, CARD_HEIGHT = 96;
    static final int SCALE = 2;
    static final int WIDTH = SCALE * CARD_WIDTH, HEIGHT = SCALE * CARD_HEIGHT;
    static final int STRAIGHT = RailRoute.side(0) | RailRoute.side(3);
    private final Map<Image, Texture> cards = new HashMap<>();
    private Future<byte[]> pixels;
    private Future<ModelData> pending;
    private Request current;
    /** The current request's model and its textures while a program it draws with still links (GpuShaderProvider). */
    private Model model;
    private final Map<String, Texture> textures = new HashMap<>();
    private ModelBatch batch;
    private GpuCutoutFade cutoutFade;
    private GpuSceneDisplay display;
    private final GpuEnvironmentLighting environmentLighting = new GpuEnvironmentLighting();
    private BoardSwitches switches = BoardSwitches.BASE;

    private Environment lighting() {
        var lighting = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        Environment light = new Environment();
        environmentLighting.set(lighting);
        light.set(environmentLighting);
        GpuEnvironmentLighting.applySwitches(light, switches);
        light.set(ColorAttribute.createAmbientLight(lighting.ambient()));
        light.add(new DirectionalLight().set(lighting.direct(), lighting.direction()));
        return light;
    }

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
                current.target().setUserObject(megamek.client.ui.gdx.UiKit.text("BoardEditor.noPreview"));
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

    /** Borrowed: the preview drawn for {@code target}; null while there is none (GpuEditorThumbnail). */
    FrameBuffer drawn(Image target) { return images.get(target); }

    /** Each frame; {@code switches}: the editor terrain's, which the previews' programs take (their lighting's key). */
    void update(BoardSwitches switches) {
        this.switches = switches;
        queue.removeIf(request -> request.target().getStage() == null);
        images.entrySet().removeIf(entry -> {
            if (entry.getKey().getStage() != null) { return false; }
            entry.getValue().dispose(); return true;
        });
        if (current != null && current.target().getStage() == null) {
            if (pending != null) { pending.cancel(true); }
            pending = null; current = null; release();
        }
        if (pending != null && pending.isDone() || model != null) {
            try {
                if (model == null) {
                    model = ModelTextures.create(pending.get(), textures,
                          (key, color) -> textures.computeIfAbsent((color ? "color:" : "data:") + key, ignored -> color
                                ? GpuColorTexture.create(new FileHandle(key), true)
                                : GpuColorTexture.createData(new FileHandle(key), true)));
                    pending = null;
                }
                // A program it draws with still links: the same model draws again next frame.
                if (render(model, current.top(), current.target())) { current = null; release(); }
            } catch (Exception failure) {
                LOGGER.warn(failure, "No editor preview of {}", current.asset());
                current.target().setUserObject(megamek.client.ui.gdx.UiKit.text("BoardEditor.noPreview"));
                pending = null; current = null; release();
            }
        }
        if (pending == null && current == null && !queue.isEmpty()) {
            current = queue.removeFirst(); String asset = current.asset();
            int sides = current.sides(), tracks = current.tracks();
            pending = worker.submit(() -> {
                var route = RailRoute.Kind.of(asset);
                if (BoardFlag.ASSET.equals(asset)) { return GpuFlag.data(); }
                if (route != null) { return BoardRail.model(BoardRail.flat(route, sides, tracks)); }
                return model(asset);
            });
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

    static PerspectiveCamera camera(BoundingBox bounds, boolean top) {
        Vector3 center = bounds.getCenter(new Vector3());
        float radius = Math.max(1, bounds.getDimensions(new Vector3()).len() / 2);
        var camera = new PerspectiveCamera();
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
        camera.update(false);
        camera.invProjectionView.set(camera.combined).inv();
        BoardProjectionCamera.updateFrustum(camera);
        return camera;
    }

    /** Draws the model's preview into the target; false while a program it draws with still links (GpuShaderProvider). */
    private boolean render(Model model, boolean top, Image target) {
        FrameBuffer image = null;
        FrameBuffer scene = null;
        try {
            ModelInstance instance = new ModelInstance(model);
            BoundingBox bounds = instance.calculateBoundingBox(new BoundingBox());
            PerspectiveCamera camera = camera(bounds, top);
            var lighting = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
            float exposure = lighting.adaptation();
            float backdropScale = GpuSceneRadiance.SCALE / exposure;
            Environment light = lighting();
            if (batch == null) {
                batch = new ModelBatch(GpuShaderManager.provider("Editor model previews", GpuUnitShader::provider));
                cutoutFade = new GpuCutoutFade();
            }
            scene = GpuHeatGlow.buffer(CARD_WIDTH, CARD_HEIGHT, true);
            image = GpuAtmosphere.buffer(CARD_WIDTH, CARD_HEIGHT, true);
            int skipped = GpuShaderProvider.unlinkedDraws();
            scene.begin();
            try {
                Gdx.gl.glDepthMask(true);
                ScreenUtils.clear(GpuColor.linear(.045f) * backdropScale,
                      GpuColor.linear(.06f) * backdropScale,
                      GpuColor.linear(.065f) * backdropScale, 1, true);
                batch.begin(camera);
                try { batch.render(instance, light); } finally { batch.end(); }
                cutoutFade.render(batch, camera, light, List.of(instance), bounds);
            } finally { scene.end(); }
            if (GpuShaderProvider.unlinkedDraws() != skipped) { return false; }
            try {
                if (display == null) { display = new GpuSceneDisplay(); }
                display.render(scene, image, exposure);
            } finally { image.end(); }
            TextureRegion region = new TextureRegion(image.getColorBufferTexture()); region.flip(false, true);
            target.setDrawable(new TextureRegionDrawable(region)); target.setUserObject("Ready"); images.put(target, image); image = null;
            return true;
        } finally {
            if (scene != null) { scene.dispose(); }
            if (image != null) { image.dispose(); }
        }
    }

    /** Releases the current request's model and textures. */
    private void release() {
        if (model != null) { model.dispose(); model = null; }
        textures.values().forEach(Texture::dispose);
        textures.clear();
    }

    void clear() {
        queue.clear();
        if (pending != null) { pending.cancel(true); pending = null; }
        current = null; release();
        images.forEach((image, buffer) -> { image.setDrawable(null); buffer.dispose(); });
        images.clear();
        if (pixels != null) { pixels.cancel(false); pixels = null; }
        cards.forEach((image, texture) -> { image.setDrawable(null); texture.dispose(); });
        cards.clear();
    }
    @Override public void dispose() {
        clear(); worker.shutdownNow();
        if (batch != null) { batch.dispose(); cutoutFade.dispose(); }
        if (display != null) { display.dispose(); }
        environmentLighting.dispose();
    }
}
