/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.PerspectiveCamera;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Plane;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.ScreenUtils;
import com.badlogic.gdx.utils.TimeUtils;
import jakarta.annotation.Nullable;
import megamek.common.board.Coords;

/**
 * Many units' meeples, each on a hex of its own, laid out on a table for screens outside a game: the board's tokens
 * ({@link GpuMeeplePreview#prepare}) on loose hexes, seen from the south and above. A piece can show faded, as a
 * ghost, and its hex can carry the selection's rim. GL thread; owns its textures, models and buffers.
 *
 * <p>The tokens build a few a frame and rise from their hexes as each is ready, so a large force never stalls a
 * frame.</p>
 */
public final class GpuMeepleTable implements Disposable {
    private static final float FIELD_OF_VIEW = 28;
    /** Where the camera looks from: south of the table and above it, as the single preview does. */
    private static final Vector3 VIEW = new Vector3(0, -1, 1.05f).nor();
    /** How much of a hex's footprint its base takes, to leave a gap between neighbours. */
    private static final float BASE_SHARE = .92f;
    /** How long a frame may spend building tokens, in milliseconds; at least one builds each frame. */
    private static final long BUILD_BUDGET_MILLIS = 6;
    /** The share of the remaining way the framing closes in a second. */
    private static final float FRAMING_RATE = 9;
    /** A unit's heading toward the viewer, in degrees clockwise from north as the board turns units. */
    private static final float FACING_VIEWER = 180;

    /** A unit on the table: {@code key} names it between shows, {@code token} is what stands on hex {@code hex}. */
    public record Piece(Object key, @Nullable GpuMeeplePreview.Token token, Coords hex) {}

    /** A token's model, shared by every piece that shows it. */
    private static final class Visual {
        GpuUnitModel model;
        final Vector3 scale = new Vector3();
        float lift;
    }

    /** A piece as drawn: its hex and, once built, its token. */
    private static final class Placed {
        Piece piece;
        final ModelInstance base;
        final ModelInstance selectedBase;
        final GpuUnitShader.Shown baseShown = new GpuUnitShader.Shown();
        @Nullable ModelInstance token;
        @Nullable GpuUnitShader.Shown tokenShown;
        float opacity = 1;
        boolean selected;

        Placed(Piece piece, Model base, Model selectedBase) {
            this.piece = piece;
            this.base = new ModelInstance(base);
            this.selectedBase = new ModelInstance(selectedBase);
            this.base.userData = baseShown;
            this.selectedBase.userData = baseShown;
        }
    }

    private final GpuTextures<BoardScene.Pixels> textures = new GpuTextures<>(false, true);
    private final GpuUnitCamouflage camouflage = new GpuUnitCamouflage();
    private final GpuEnvironmentLighting environmentLighting = new GpuEnvironmentLighting();
    private final Model base;
    private final Model selectedBase;
    private final Map<GpuMeeplePreview.Token, Visual> visuals = new IdentityHashMap<>();
    private final Map<Object, Placed> placed = new LinkedHashMap<>();
    private final List<Placed> drawOrder = new ArrayList<>();
    private boolean texturesStale;
    private ModelBatch batch;
    private GpuSceneDisplay display;
    private Environment light;
    private FrameBuffer scene;
    private FrameBuffer image;
    private TextureRegion picture;
    /** The world rectangle shown, and the one the framing eases toward; empty until framed. */
    private final Rectangle framed = new Rectangle();
    private final Rectangle framing = new Rectangle();
    private boolean hasFrame;
    private long framedAt;
    private PerspectiveCamera camera;
    private int cameraWidth;
    private int cameraHeight;

    /**
     * {@code ground}: a hex's top; {@code side}: its walls; {@code rim}: the line around its top, and {@code
     * selectedRim} that of a selected piece's hex. The hexes are unlit: they show these colours as given.
     */
    public GpuMeepleTable(Color ground, Color side, Color rim, Color selectedRim) {
        base = GpuMeeplePreview.hexBase(ground, side, rim);
        selectedBase = GpuMeeplePreview.hexBase(ground, side, selectedRim);
        GpuGlsl.offscreen(() -> display = new GpuSceneDisplay());
    }

    /** The world point at the middle of hex {@code hex}'s top, as the table lays its pieces. */
    public static Vector3 center(Coords hex) {
        return new Vector3(BoardGeometry.centerX(hex), BoardGeometry.centerY(hex),
              GpuMeeplePreview.BASE_LEVELS * BoardGeometry.level());
    }

    /** A hex's width, flat to flat across its corners, in world units. */
    public static float hexWidth() {
        return BoardGeometry.width();
    }

    /** A hex's height, flat side to flat side, in world units. */
    public static float hexHeight() {
        return BoardGeometry.height();
    }

    /**
     * Shows {@code pieces} from now on. A piece whose key was shown before keeps its hex and token, moving to its new
     * place, unless its token changed; the others build and rise in. Pieces no longer shown leave at once.
     */
    public void show(List<Piece> pieces) {
        Map<Object, Placed> next = new LinkedHashMap<>();
        for (Piece piece : pieces) {
            Placed old = placed.remove(piece.key());
            if (old == null) {
                old = new Placed(piece, base, selectedBase);
            } else if (old.piece.token() != piece.token()) {
                old.token = null;
                old.tokenShown = null;
            }
            old.piece = piece;
            next.put(piece.key(), old);
        }
        placed.clear();
        placed.putAll(next);
        Set<GpuMeeplePreview.Token> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Placed piece : placed.values()) {
            if (piece.piece.token() != null) {
                used.add(piece.piece.token());
            }
        }
        boolean dropped = visuals.keySet().removeIf(token -> {
            if (used.contains(token)) {
                return false;
            }
            Visual visual = visuals.get(token);
            if (visual != null && visual.model != null) {
                visual.model.dispose();
            }
            return true;
        });
        texturesStale = dropped || !visuals.keySet().containsAll(used);
        for (GpuMeeplePreview.Token token : used) {
            visuals.computeIfAbsent(token, key -> new Visual());
        }
    }

    /** How piece {@code key} shows: {@code opacity} below 1 draws it faded, {@code selected} rims its hex. */
    public void state(Object key, float opacity, boolean selected) {
        Placed piece = placed.get(key);
        if (piece != null) {
            piece.opacity = MathUtils.clamp(opacity, 0, 1);
            piece.selected = selected;
        }
    }

    /**
     * Frames the world rectangle {@code rect} (x and y on the table's plane) to fill the picture, easing to it unless
     * {@code animate} is false or nothing was framed yet.
     */
    public void frame(Rectangle rect, boolean animate) {
        framing.set(rect);
        if (!animate || !hasFrame) {
            framed.set(rect);
            hasFrame = true;
        }
        framedAt = TimeUtils.nanoTime();
    }

    /** Whether the framing is still easing, or a token still building or rising: the picture changes next frame. */
    public boolean moving() {
        if (hasFrame && !framed.equals(framing)) {
            return true;
        }
        for (Placed piece : placed.values()) {
            if (piece.piece.token() != null && (piece.token == null
                  || GpuUnitShader.Shown.materialized(piece.tokenShown.materializeStart) < 1)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Draws the table into a picture {@code width} by {@code height} pixels. Its background is clear and its colours
     * are premultiplied by their coverage: draw it with {@code GL_ONE, GL_ONE_MINUS_SRC_ALPHA}. Borrowed until the
     * next call; null until a program it draws with has linked.
     */
    public @Nullable TextureRegion render(int width, int height) {
        width = Math.max(1, width);
        height = Math.max(1, height);
        if (scene == null || scene.getWidth() != width || scene.getHeight() != height) {
            releaseBuffers();
            scene = GpuHeatGlow.buffer(width, height, true);
            image = GpuAtmosphere.buffer(width, height, true);
            image.getColorBufferTexture().setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            picture = new TextureRegion(image.getColorBufferTexture());
            picture.flip(false, true);
        }
        if (batch == null) {
            batch = new ModelBatch(GpuShaderManager.provider("Meeple table", GpuUnitShader::provider));
            light = GpuMeeplePreview.lighting(environmentLighting);
        }
        build();
        ease();
        camera = camera(width, height);
        place();
        var lighting = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        int skipped = GpuShaderProvider.unlinkedDraws();
        scene.begin();
        try {
            Gdx.gl.glDepthMask(true);
            ScreenUtils.clear(0, 0, 0, 0, true);
            batch.begin(camera);
            try {
                // What fades hides nothing behind it, so it draws after everything whole
                for (int pass = 0; pass < 2; pass++) {
                    for (Placed piece : drawOrder) {
                        if ((piece.opacity < 1) != (pass == 1) || piece.opacity <= 0) {
                            continue;
                        }
                        // Unlit, so the light's sheen leaves the table as dark as it is given
                        batch.render(piece.selected ? piece.selectedBase : piece.base);
                        if (piece.token != null) {
                            batch.render(piece.token, light);
                        }
                    }
                }
            } finally {
                batch.end();
            }
        } finally {
            scene.end();
        }
        if (GpuShaderProvider.unlinkedDraws() != skipped) {
            return null;
        }
        try {
            display.render(scene, image, lighting.adaptation());
        } finally {
            image.end();
        }
        return picture;
    }

    /**
     * Where world point {@code world} shows in the last picture drawn, in its pixels from its bottom left; null before
     * the first.
     */
    public @Nullable Vector3 project(Vector3 world) {
        if (camera == null) {
            return null;
        }
        return camera.project(new Vector3(world), 0, 0, cameraWidth, cameraHeight);
    }

    /**
     * The key of the piece whose hex is under ({@code x}, {@code y}) in the last picture drawn, in its pixels from
     * its bottom left; null for none.
     */
    public @Nullable Object pick(float x, float y) {
        if (camera == null) {
            return null;
        }
        // The camera reads its y from the window's top, whatever the picture's size
        Ray ray = camera.getPickRay(x, Gdx.graphics.getHeight() - y, 0, 0, cameraWidth, cameraHeight);
        float top = GpuMeeplePreview.BASE_LEVELS * BoardGeometry.level();
        Vector3 hit = new Vector3();
        if (!Intersector.intersectRayPlane(ray, new Plane(Vector3.Z, -top), hit)) {
            return null;
        }
        Object best = null;
        float nearest = BoardGeometry.height() * .5f;
        nearest *= nearest;
        for (Placed piece : placed.values()) {
            Vector3 center = center(piece.piece.hex());
            float distance = Vector3.dst2(hit.x, hit.y, 0, center.x, center.y, 0);
            if (distance <= nearest) {
                nearest = distance;
                best = piece.piece.key();
            }
        }
        return best;
    }

    /** Packs the tokens new to the table, then builds as many as the frame's budget allows. */
    private void build() {
        if (texturesStale) {
            Map<BoardScene.Pixels, BoardScene.Pixels> images = new HashMap<>();
            visuals.keySet().forEach(token -> images.put(token.pixels, token.pixels));
            Set<BoardScene.Pixels> moved = textures.updateRegions(images);
            if (!moved.isEmpty()) {
                // Their meshes hold the old UVs: rebuild them, and the pieces that show them
                visuals.forEach((token, visual) -> {
                    if (visual.model != null && moved.contains(token.pixels)) {
                        visual.model.dispose();
                        visual.model = null;
                    }
                });
                placed.values().forEach(piece -> {
                    Visual visual = piece.piece.token() == null ? null : visuals.get(piece.piece.token());
                    if (visual != null && visual.model == null) {
                        piece.token = null;
                        piece.tokenShown = null;
                    }
                });
            }
            texturesStale = false;
        }
        long start = TimeUtils.millis();
        int index = 0;
        for (Placed piece : placed.values()) {
            index++;
            GpuMeeplePreview.Token token = piece.piece.token();
            if (token == null || piece.token != null) {
                continue;
            }
            if (TimeUtils.timeSinceMillis(start) > BUILD_BUDGET_MILLIS) {
                return;
            }
            Visual visual = visuals.get(token);
            if (visual.model == null) {
                visual.model = GpuUnitModel.meeple(token.pixels, textures.region(token.pixels));
                var probe = new ModelInstance(visual.model.instance.model);
                visual.scale.set(MeepleAnimator.restScale(token.state, token.height));
                probe.transform.setToScaling(visual.scale);
                MeepleAnimator.stand(probe, 0);
                visual.lift = probe.transform.getTranslation(new Vector3()).z;
            }
            var instance = new ModelInstance(visual.model.instance.model);
            MeepleVisual.appearance(instance, visual.model, token.state.appearance(), -1, index, camouflage, null);
            var shown = new GpuUnitShader.Shown();
            instance.userData = shown;
            piece.token = instance;
            piece.tokenShown = shown;
            placeToken(piece);
            BoundingBox bounds = UnitBounds.world(instance);
            shown.bottom = bounds.min.z;
            shown.top = bounds.max.z;
            shown.materializeStart = TimeUtils.millis();
        }
    }

    /** Moves the framing toward the rectangle asked for, by the time since the last frame. */
    private void ease() {
        long now = TimeUtils.nanoTime();
        float seconds = Math.min(.1f, (now - framedAt) / 1e9f);
        framedAt = now;
        if (!hasFrame || framed.equals(framing)) {
            return;
        }
        float share = 1 - (float) Math.exp(-FRAMING_RATE * seconds);
        framed.x += (framing.x - framed.x) * share;
        framed.y += (framing.y - framed.y) * share;
        framed.width += (framing.width - framed.width) * share;
        framed.height += (framing.height - framed.height) * share;
        float close = BoardGeometry.width() * .002f;
        if (Math.abs(framing.x - framed.x) < close && Math.abs(framing.y - framed.y) < close
              && Math.abs(framing.width - framed.width) < close && Math.abs(framing.height - framed.height) < close) {
            framed.set(framing);
        }
    }

    /** Sets each piece on its hex, and orders them far to near for the faded ones to blend over what is behind. */
    private void place() {
        drawOrder.clear();
        for (Placed piece : placed.values()) {
            Vector3 center = center(piece.piece.hex());
            piece.base.transform.setToTranslation(center.x, center.y, 0).scale(BASE_SHARE, BASE_SHARE, 1);
            piece.selectedBase.transform.set(piece.base.transform);
            piece.baseShown.opacity = piece.opacity;
            if (piece.token != null) {
                placeToken(piece);
                piece.tokenShown.opacity = piece.opacity;
            }
            drawOrder.add(piece);
        }
        drawOrder.sort((a, b) -> Float.compare(center(b.piece.hex()).y, center(a.piece.hex()).y));
    }

    private void placeToken(Placed piece) {
        Visual visual = visuals.get(piece.piece.token());
        Vector3 center = center(piece.piece.hex());
        // Facing south, toward the viewer, as the board turns a unit to face the bottom of the map
        piece.token.transform.setToTranslation(center.x, center.y, center.z + visual.lift)
              .rotate(Vector3.Z, -FACING_VIEWER).scale(visual.scale.x, visual.scale.y, visual.scale.z);
    }

    /** A camera from the south that fits the framed rectangle, pieces standing on it included, in the picture. */
    private PerspectiveCamera camera(int width, int height) {
        cameraWidth = width;
        cameraHeight = height;
        var result = new PerspectiveCamera(FIELD_OF_VIEW, width, height);
        result.up.set(Vector3.Z);
        Rectangle rect = hasFrame ? framed : new Rectangle(-1, -1, 2, 2);
        float tall = GpuMeeplePreview.BASE_LEVELS * BoardGeometry.level() + BoardGeometry.width() * .55f;
        Vector3[] corners = {
              new Vector3(rect.x, rect.y, 0), new Vector3(rect.x + rect.width, rect.y, 0),
              new Vector3(rect.x, rect.y + rect.height, 0), new Vector3(rect.x + rect.width, rect.y + rect.height, 0),
              new Vector3(rect.x, rect.y + rect.height, tall),
              new Vector3(rect.x + rect.width, rect.y + rect.height, tall),
              new Vector3(rect.x, rect.y, tall), new Vector3(rect.x + rect.width, rect.y, tall) };
        var target = new Vector3(rect.x + rect.width / 2, rect.y + rect.height / 2, tall * .3f);
        float reach = Math.max(rect.width, rect.height) + BoardGeometry.width();
        // The nearest distance at which every corner shows, then the picture centred on them
        float near = reach * .1f;
        float far = reach * 20;
        float fitted = far;
        for (int step = 0; step < 3; step++) {
            for (int k = 0; k < 24; k++) {
                float distance = (near + far) / 2;
                aim(result, target, distance);
                if (fits(result, corners, width, height)) {
                    far = distance;
                } else {
                    near = distance;
                }
            }
            fitted = far;
            aim(result, target, fitted);
            float minX = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE;
            float minY = Float.MAX_VALUE;
            float maxY = -Float.MAX_VALUE;
            for (Vector3 corner : corners) {
                Vector3 shown = result.project(new Vector3(corner), 0, 0, width, height);
                minX = Math.min(minX, shown.x);
                maxX = Math.max(maxX, shown.x);
                minY = Math.min(minY, shown.y);
                maxY = Math.max(maxY, shown.y);
            }
            // Pixels to world at the target: the view's height there over the picture's
            float perPixel = 2 * fitted * (float) Math.tan(FIELD_OF_VIEW * .5f * MathUtils.degreesToRadians) / height;
            float dx = ((minX + maxX) / 2 - width / 2f) * perPixel;
            float dy = ((minY + maxY) / 2 - height / 2f) * perPixel;
            Vector3 upOnScreen = new Vector3(result.up).nor();
            target.add(dx, 0, 0).mulAdd(upOnScreen, dy);
            near = fitted * .5f;
            far = fitted * 1.5f;
        }
        aim(result, target, fitted);
        return result;
    }

    private static void aim(PerspectiveCamera camera, Vector3 target, float distance) {
        camera.up.set(Vector3.Z);
        camera.position.set(target).mulAdd(VIEW, distance);
        camera.lookAt(target);
        camera.near = distance / 20;
        camera.far = distance * 4;
        camera.update();
    }

    private static boolean fits(PerspectiveCamera camera, Vector3[] corners, int width, int height) {
        for (Vector3 corner : corners) {
            Vector3 shown = camera.project(new Vector3(corner), 0, 0, width, height);
            if (shown.x < 0 || shown.x > width || shown.y < 0 || shown.y > height) {
                return false;
            }
        }
        return true;
    }

    private void releaseBuffers() {
        if (scene != null) {
            scene.dispose();
            scene = null;
        }
        if (image != null) {
            image.dispose();
            image = null;
        }
        picture = null;
    }

    @Override
    public void dispose() {
        show(List.of());
        textures.update(Map.of());
        releaseBuffers();
        textures.dispose();
        camouflage.dispose();
        base.dispose();
        selectedBase.dispose();
        if (batch != null) {
            batch.dispose();
        }
        if (display != null) {
            display.dispose();
        }
        environmentLighting.dispose();
    }
}
