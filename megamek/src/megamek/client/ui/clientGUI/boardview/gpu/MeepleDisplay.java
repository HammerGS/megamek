/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import jakarta.annotation.Nullable;
import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.toolkit.UiScene;
import megamek.client.ui.toolkit.UiScene.Blend;
import megamek.client.ui.toolkit.UiScene.Depth;
import megamek.client.ui.toolkit.UiScene.Mesh;
import megamek.client.ui.toolkit.UiScene.Program;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;
import org.megamek.render.FloatArray;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

/** One offscreen view, with shared paint and a single mesh for every hex on it. */
final class MeepleDisplay implements UiScene.Resource {
    private static final float RIM = .045f;
    final float top = GpuMeeplePreview.BASE_LEVELS * BoardGeometry.level();
    private final Mesh hex = hexBase(top);
    private final Program base = UiScene.program(GpuMeeplePreview.class, "meeple-base");
    private final Program piece = UiScene.program(GpuMeeplePreview.class, "meeple-piece");
    private final Color rim;
    private final Color selectedRim;
    private final Map<BoardScene.Pixels, Image> images = new HashMap<>();
    private UiScene.Target target;
    private TextureRegion picture;

    MeepleDisplay(Color ground, Color side, Color rim, Color selectedRim, boolean lit) {
        this.rim = rim;
        this.selectedRim = selectedRim;
        var lighting = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        light(piece, lighting);
        light(base, lighting);
        base.uniform("u_lit", lit ? 1 : 0);
        color(base, "u_ground", ground);
        color(base, "u_side", side);
        piece.uniform("u_height", MeepleVisual.HEIGHT);
    }

    private static void light(Program shader, BoardAtmosphere.Lighting lighting) {
        shader.uniform("u_sun", lighting.direction());
        color(shader, "u_direct", lighting.direct());
        color(shader, "u_ambient", lighting.ambient());
        shader.uniform("u_exposure", lighting.adaptation());
    }

    private static void color(Program shader, String name, Color color) {
        shader.uniform(name, color.r, color.g, color.b);
    }

    boolean matches(int width, int height) {
        return target != null && target.getWidth() == width && target.getHeight() == height;
    }

    void begin(Camera camera, int width, int height) {
        if (!matches(width, height)) {
            if (target != null) {
                target.dispose();
            }
            target = UiScene.target(width, height);
            picture = new TextureRegion(target);
        }
        base.uniform("u_view", camera.combined);
        piece.uniform("u_view", camera.combined);
        piece.uniform("u_eye", camera.position);
        target.begin();
    }

    void base(Matrix4 pose, boolean selected, float opacity) {
        base.uniform("u_model", pose);
        base.uniform("u_opacity", opacity);
        color(base, "u_rim", selected ? selectedRim : rim);
        base.draw(hex, Blend.OPAQUE, Depth.WRITE);
    }

    void end() {
        target.end();
    }

    TextureRegion picture() {
        return picture;
    }

    /** Different designs in the same force often share their camouflage and markings. */
    private final class Image {
        final BoardScene.Pixels pixels;
        final Texture texture;
        int users;

        Image(BoardScene.Pixels pixels) {
            this.pixels = pixels;
            int count = pixels.width() * pixels.height();
            ByteBuffer bytes = ByteBuffer.allocateDirect(count * Integer.BYTES);
            pixels.writeRgba(bytes.asIntBuffer(), 0, count);
            texture = UiPixels.rgba(pixels.width(), pixels.height(), bytes, Texture.Filter.MIPMAP);
        }

        void release() {
            if (--users == 0) {
                images.remove(pixels);
                texture.dispose();
            }
        }
    }

    private Image retain(BoardScene.Pixels pixels) {
        Image page = images.computeIfAbsent(pixels, Image::new);
        page.users++;
        return page;
    }

    /** All placements of a token share one copy of its contour and textures. */
    final class Visual implements UiScene.Resource {
        final GpuMeeplePreview.Token token;
        private final Mesh mesh;
        private final Image artwork;
        private final @Nullable Image pattern;
        private final @Nullable Image stripe;
        private final float cos;
        private final float sinX;
        private final float sinY;

        Visual(GpuMeeplePreview.Token token) {
            this.token = token;
            mesh = new Mesh(3, 3, 2).sharedVertices(token.vertices);
            artwork = retain(token.pixels);
            var camo = token.camo;
            pattern = camo == null || camo.image() == null ? null : retain(camo.image());
            var marker = camo == null ? null : camo.marker();
            stripe = marker == null || marker.image() == null ? null : retain(marker.image());
            if (pattern != null) {
                double radians = Math.toRadians(camo.rotation());
                float scale = .5f * camo.density();
                float sin = (float) Math.sin(radians) * scale;
                float aspect = pattern.pixels.width() / (float) pattern.pixels.height();
                cos = (float) Math.cos(radians) * scale;
                sinX = sin * aspect;
                sinY = -sin / aspect;
            } else {
                cos = sinX = sinY = 0;
            }
        }

        void place(Matrix4 transform, float x, float y, float turn) {
            var scale = token.scale;
            transform.setToTranslation(x, y, top).rotate(Vector3.Z, -180 - turn).scale(scale.x, scale.y, scale.z);
        }

        void draw(Matrix4 pose, float opacity, float built) {
            piece.uniform("u_model", pose);
            piece.image("u_art", artwork.texture);
            piece.image("u_pattern", pattern == null ? artwork.texture : pattern.texture);
            piece.image("u_marker", stripe == null ? artwork.texture : stripe.texture);
            piece.uniform("u_patternRotation", cos, sinX, sinY, cos);
            piece.uniform("u_bounds", token.centerX, token.centerY, token.spanX, token.spanY);
            piece.uniform("u_style", pattern == null ? 0 : 1, stripe == null ? 0 : 1, opacity, built);
            color(piece, "u_wall", token.wall);
            color(piece, "u_underside", token.underside);
            piece.draw(mesh, Blend.OPAQUE, Depth.WRITE);
        }

        @Override
        public void dispose() {
            mesh.dispose();
            artwork.release();
            if (pattern != null) {
                pattern.release();
            }
            if (stripe != null) {
                stripe.release();
            }
        }
    }

    /** Position and outward normal, followed by 0 for the top, 1 for the rim and 2 for a wall. */
    private static Mesh hexBase(float top) {
        var data = new FloatArray(6 * 15 * 7);
        var corners = new Vector3[6];
        var inner = new Vector3[6];
        for (int k = 0; k < 6; k++) {
            corners[k] = BoardGeometry.modelCorner(k).scl(BoardGeometry.hexScale()).add(0, 0, top);
            inner[k] = new Vector3(corners[k]).scl(1 - RIM, 1 - RIM, 1);
        }
        var center = new Vector3(0, 0, top);
        var normal = new Vector3();
        for (int k = 0; k < 6; k++) {
            int next = (k + 1) % 6;
            var a = corners[k];
            var b = corners[next];
            triangle(data, center, inner[k], inner[next], Vector3.Z, 0);
            triangle(data, inner[k], a, b, Vector3.Z, 1);
            triangle(data, b, inner[next], inner[k], Vector3.Z, 1);
            normal.set(a.x + b.x, a.y + b.y, 0).nor();
            var footA = new Vector3(a.x, a.y, 0);
            var footB = new Vector3(b.x, b.y, 0);
            triangle(data, footA, footB, b, normal, 2);
            triangle(data, b, a, footA, normal, 2);
        }
        return new Mesh(3, 3, 1).sharedVertices(data.items);
    }

    private static void triangle(FloatArray data, Vector3 a, Vector3 b, Vector3 c, Vector3 normal, float part) {
        data.add(a.x, a.y, a.z);
        data.add(normal.x, normal.y, normal.z, part);
        data.add(b.x, b.y, b.z);
        data.add(normal.x, normal.y, normal.z, part);
        data.add(c.x, c.y, c.z);
        data.add(normal.x, normal.y, normal.z, part);
    }

    @Override
    public void dispose() {
        if (target != null) {
            target.dispose();
        }
        base.dispose();
        piece.dispose();
        hex.dispose();
    }
}
