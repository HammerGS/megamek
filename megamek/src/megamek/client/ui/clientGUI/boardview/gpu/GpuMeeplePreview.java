/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Image;
import java.awt.image.BufferedImage;

import jakarta.annotation.Nullable;
import megamek.client.ui.tileset.EntityImage;
import megamek.client.ui.tileset.MMStaticDirectoryManager;
import megamek.client.ui.tileset.MekTileset;
import megamek.client.ui.toolkit.UiScene;
import megamek.client.ui.widgets.TextureRegion;
import megamek.common.units.Entity;
import megamek.common.util.ImageUtil;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** A single painted board token on a rotating hex. Only token preparation runs outside the GPU thread. */
public final class GpuMeeplePreview implements UiScene.Resource {
    static final float BASE_LEVELS = .7f;
    static final float FIELD_OF_VIEW = 28;
    static final float TANGENT = (float) Math.tan(Math.toRadians(FIELD_OF_VIEW * .5));
    static final Vector3 VIEW = new Vector3(0, -1, 1.05f).nor();

    /** Artwork, paint and contour prepared together on the loader thread. Multiple pieces can share a token. */
    public static final class Token {
        final BoardScene.Pixels pixels;
        final @Nullable UnitModelState.Camo camo;
        final Vector3 scale;
        final float[] vertices;
        final Color wall = new Color();
        final Color underside = new Color();
        final float centerX;
        final float centerY;
        final float spanX;
        final float spanY;

        private Token(BoardScene.Pixels pixels, UnitModelState state, float height) {
            this.pixels = pixels;
            camo = new UnitCamouflage().resolve(state.appearance()).camo();
            scale = MeepleAnimator.restScale(state, height);
            var pose = GpuUnitModel.meeple(pixels).restPose();
            var parts = pose.joint(MeepleVisual.ROOT).parts;
            var bounds = pose.local();
            centerX = bounds.getCenterX();
            centerY = bounds.getCenterY();
            spanX = 2 / Math.max(.001f, bounds.getWidth());
            spanY = 2 / Math.max(.001f, bounds.getHeight());
            // A single draw covers both caps and every wall, even when their combined index range exceeds 16 bits.
            int count = 0;
            for (var part : parts) {
                count += part.count();
            }
            vertices = new float[count * GpuStandee.STRIDE];
            int at = 0;
            for (var part : parts) {
                var geometry = part.geometry();
                var finish = part.finish();
                if ("paint".equals(part.material())) {
                    wall.set(finish.red(), finish.green(), finish.blue(), 1);
                } else if ("underside".equals(part.material())) {
                    underside.set(finish.red(), finish.green(), finish.blue(), 1);
                }
                for (int i = part.first(); i < part.first() + part.count(); i++) {
                    System.arraycopy(geometry.vertices(), geometry.offset(i), vertices, at, GpuStandee.STRIDE);
                    at += GpuStandee.STRIDE;
                }
            }
            if (camo != null && camo.image() == null) {
                Color.rgb888ToColor(wall, camo.rgb());
                wall.set(GpuColor.linear(wall));
            }
        }

        float height() {
            return vertices.length == 0 ? 0 : MeepleVisual.HEIGHT * scale.z;
        }
    }

    private final MeepleDisplay display;
    private final Camera camera = Camera.perspective();
    private final Matrix4 base = new Matrix4();
    private final Matrix4 placement = new Matrix4();
    private @Nullable MeepleDisplay.Visual visual;
    private float lastTurn = Float.NaN;

    /** Linear RGB for the hex's top, its walls and the narrow rim around it. */
    public GpuMeeplePreview(Color ground, Color side, Color rim) {
        display = new MeepleDisplay(ground, side, rim, rim, true);
    }

    /** Resolve the painted artwork and contour off the render thread. Null means no tile was available. */
    public static @Nullable Token prepare(Entity entity) {
        MekTileset tileset = MMStaticDirectoryManager.getMekTileset();
        Image base = tileset == null ? null : tileset.imageFor(entity);
        Image painted = base == null ? null
              : EntityImage.createIcon(base, entity.getCamouflage(), entity).loadPreviewImage(false);
        return painted == null ? null : prepare(entity, ImageUtil.convertToBufferedImage(painted));
    }

    /** Prepare an already painted image. The walls use the entity's camouflage. */
    public static Token prepare(Entity entity, BufferedImage image) {
        var pixels = new BoardScene.Pixels(image);
        return new Token(pixels, UnitModelState.capture(entity), Math.max(1, entity.height() + 1));
    }

    /** Shows this token from now on. Null shows the hex alone. */
    public void show(@Nullable Token shown) {
        if (shown == (visual == null ? null : visual.token)) {
            return;
        }
        if (visual != null) {
            visual.dispose();
        }
        visual = shown == null ? null : display.new Visual(shown);
        lastTurn = Float.NaN;
    }

    /** Draws a clockwise turn from facing the viewer. The returned picture is owned by this preview. */
    public TextureRegion render(int width, int height, float turn) {
        width = Math.max(1, width);
        height = Math.max(1, height);
        boolean resized = !display.matches(width, height);
        if (lastTurn != turn || resized) {
            if (Float.isNaN(lastTurn) || resized) {
                frame(width, height);
            }
            base.setToRotation(Vector3.Z, -turn);
            display.begin(camera, width, height);
            try {
                display.base(base, false, 1);
                if (visual != null) {
                    visual.place(placement, 0, 0, turn);
                    visual.draw(placement, 1, 1);
                }
            } finally {
                display.end();
            }
            lastTurn = turn;
        }
        return display.picture();
    }

    private void frame(int width, int height) {
        float radius = BoardGeometry.width() * .5f;
        float tall = display.top + (visual == null ? 0 : visual.token.height());
        var center = new Vector3(0, 0, tall * .4f);
        float reach = (float) Math.sqrt(radius * radius + tall * tall * .36f);
        float tangent = TANGENT * Math.min(1, (float) width / height);
        float distance = reach * (float) Math.sqrt(1 + 1 / (tangent * tangent));
        aim(camera, width, height, center, distance, false);
    }

    static void aim(Camera camera, int width, int height, Vector3 target, float distance, boolean picking) {
        camera.fieldOfView = FIELD_OF_VIEW;
        camera.viewportWidth = width;
        camera.viewportHeight = height;
        camera.up.set(Vector3.Z);
        camera.position.set(target).mulAdd(VIEW, distance);
        camera.lookAt(target);
        camera.near = distance / 20;
        camera.far = distance * 4;
        camera.update(picking);
    }

    @Override
    public void dispose() {
        show(null);
        display.dispose();
    }
}
