/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Image;
import java.awt.image.BufferedImage;
import java.util.Map;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.PerspectiveCamera;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.graphics.g3d.environment.DirectionalLight;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.ScreenUtils;
import jakarta.annotation.Nullable;
import megamek.client.ui.tileset.EntityImage;
import megamek.client.ui.tileset.MMStaticDirectoryManager;
import megamek.client.ui.tileset.MekTileset;
import megamek.common.units.Entity;
import megamek.common.util.ImageUtil;

/**
 * One unit's meeple on a hex of its own, for screens outside a game: the board's token (its artwork, paint, size and
 * daylight) on a turntable. GL thread, but {@link #prepare}; owns its textures, models and buffers.
 */
public final class GpuMeeplePreview implements Disposable {
    /** A unit's heading toward the viewer, in degrees clockwise from north as the board turns units. */
    static final float FACING_VIEWER = 180;
    /** How thick the hex is, in levels. */
    static final float BASE_LEVELS = .7f;
    /** The rim's share of the hex's radius. */
    private static final float RIM = .045f;
    private static final float FIELD_OF_VIEW = 28;
    /** Where the camera looks from: south of the hex and above it. */
    private static final Vector3 VIEW = new Vector3(0, -1, 1.05f).nor();

    /** A unit as the board would show it: its token artwork and paint, read off the GL thread. */
    public static final class Token {
        final BoardScene.Pixels pixels;
        final UnitModelState state;
        final float height;

        private Token(BoardScene.Pixels pixels, UnitModelState state, float height) {
            this.pixels = pixels;
            this.state = state;
            this.height = height;
        }
    }

    private final GpuTextures<BoardScene.Pixels> textures = new GpuTextures<>(false, true);
    private final GpuUnitCamouflage camouflage = new GpuUnitCamouflage();
    private final GpuEnvironmentLighting environmentLighting = new GpuEnvironmentLighting();
    private final Model base;
    private final ModelInstance hex;
    private ModelBatch batch;
    private GpuSceneDisplay display;
    private Environment light;
    private GpuUnitModel visual;
    private ModelInstance token;
    private final Vector3 tokenScale = new Vector3();
    private float tokenLift;
    private FrameBuffer scene;
    private FrameBuffer image;
    private TextureRegion picture;

    /** {@code ground}: the hex's top; {@code side}: its walls; {@code rim}: the line around its top. */
    public GpuMeeplePreview(Color ground, Color side, Color rim) {
        base = hexBase(ground, side, rim);
        hex = new ModelInstance(base);
        GpuGlsl.offscreen(() -> display = new GpuSceneDisplay());
    }

    /**
     * The unit's token as the board draws it: its tileset artwork, painted in the entity's camouflage. Null when the
     * tileset has no artwork for it. Any thread: it reads the images.
     */
    public static @Nullable Token prepare(Entity entity) {
        MekTileset tileset = MMStaticDirectoryManager.getMekTileset();
        Image base = tileset == null ? null : tileset.imageFor(entity);
        Image painted = base == null ? null
              : EntityImage.createIcon(base, entity.getCamouflage(), entity).loadPreviewImage(false);
        return painted == null ? null : prepare(entity, ImageUtil.convertToBufferedImage(painted));
    }

    /**
     * The unit's token: {@code image} is its artwork as the board's tileset draws it, painted already ({@code
     * EntityImage}); the walls take the entity's camouflage. Any thread: it reads the camouflage's image.
     */
    public static Token prepare(Entity entity, BufferedImage image) {
        var state = UnitModelState.capture(entity);
        var appearance = new UnitCamouflage().resolve(state.appearance());
        return new Token(new BoardScene.Pixels(image), new UnitModelState(state.structure(), appearance, state.pose()),
              Math.max(1, entity.height() + 1));
    }

    /** Shows this token from now on; null shows the hex alone. */
    public void show(@Nullable Token shown) {
        if (visual != null) {
            visual.dispose();
            visual = null;
            token = null;
        }
        if (shown == null) {
            textures.update(Map.of());
            return;
        }
        textures.update(Map.of(shown.pixels, shown.pixels));
        visual = GpuUnitModel.meeple(shown.pixels, textures.region(shown.pixels));
        token = new ModelInstance(visual.instance.model);
        MeepleVisual.appearance(token, visual, shown.state.appearance(), -1, 0, camouflage, null);
        var scale = MeepleAnimator.restScale(shown.state, shown.height);
        token.transform.setToScaling(scale);
        MeepleAnimator.stand(token, 0);
        tokenScale.set(scale);
        tokenLift = token.transform.getTranslation(new Vector3()).z;
    }

    /**
     * Draws the hex, and the token on it, turned {@code turn} degrees clockwise from facing the viewer, into a picture
     * {@code width} by {@code height} pixels. Its background is clear and its colours are premultiplied by their
     * coverage: draw it with {@code GL_ONE, GL_ONE_MINUS_SRC_ALPHA}. Borrowed until the next call; null until a
     * program it draws with has linked.
     */
    public @Nullable TextureRegion render(int width, int height, float turn) {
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
            batch = new ModelBatch(GpuShaderManager.provider("Meeple preview", GpuUnitShader::provider));
            light = lighting(environmentLighting);
        }
        var lighting = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        float top = BASE_LEVELS * BoardGeometry.level();
        if (token != null) {
            token.transform.setToTranslation(0, 0, top + tokenLift).rotate(Vector3.Z, -FACING_VIEWER - turn)
                  .scale(tokenScale.x, tokenScale.y, tokenScale.z);
        }
        var camera = camera(width, height);
        hex.transform.setToRotation(Vector3.Z, -turn);
        int skipped = GpuShaderProvider.unlinkedDraws();
        scene.begin();
        try {
            Gdx.gl.glDepthMask(true);
            ScreenUtils.clear(0, 0, 0, 0, true);
            batch.begin(camera);
            try {
                batch.render(hex, light);
                if (token != null) {
                    batch.render(token, light);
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

    private PerspectiveCamera camera(int width, int height) {
        var camera = new PerspectiveCamera(FIELD_OF_VIEW, width, height);
        float radius = BoardGeometry.width() * .5f;
        float tall = BASE_LEVELS * BoardGeometry.level();
        if (token != null) {
            // Its upright extent, which a turn about the vertical leaves alone
            tall += UnitBounds.world(token).getDepth();
        }
        var center = new Vector3(0, 0, tall * .4f);
        float reach = (float) Math.sqrt(radius * radius + tall * tall * .36f);
        float vertical = FIELD_OF_VIEW * .5f * MathUtils.degreesToRadians;
        float horizontal = (float) Math.atan(Math.tan(vertical) * width / height);
        float distance = reach / (float) Math.sin(Math.min(vertical, horizontal));
        camera.up.set(Vector3.Z);
        camera.position.set(center).mulAdd(VIEW, distance);
        camera.lookAt(center);
        camera.near = distance / 20;
        camera.far = distance * 4;
        camera.update();
        return camera;
    }

    /** The board's default daylight, as a model batch lights by; {@code environmentLighting} is its owner's. */
    static Environment lighting(GpuEnvironmentLighting environmentLighting) {
        var lighting = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        var result = new Environment();
        environmentLighting.set(lighting);
        result.set(environmentLighting);
        GpuEnvironmentLighting.applySwitches(result, BoardSwitches.BASE);
        result.set(ColorAttribute.createAmbientLight(lighting.ambient()));
        result.add(new DirectionalLight().set(lighting.direct(), lighting.direction()));
        return result;
    }

    /** A board hex, centred on the origin, standing from z = 0 to its thickness. */
    static Model hexBase(Color ground, Color side, Color rim) {
        float thickness = BASE_LEVELS * BoardGeometry.level();
        var corners = new Vector3[6];
        var inner = new Vector3[6];
        for (int k = 0; k < 6; k++) {
            corners[k] = BoardGeometry.modelCorner(k).scl(BoardGeometry.hexScale()).add(0, 0, thickness);
            inner[k] = new Vector3(corners[k]).scl(1 - RIM, 1 - RIM, 1);
        }
        var builder = new ModelBuilder();
        builder.begin();
        long attributes = VertexAttributes.Usage.Position | VertexAttributes.Usage.Normal;
        MeshPartBuilder top = builder.part("top", GL20.GL_TRIANGLES, attributes, paint("ground", ground));
        var centre = new Vector3(0, 0, thickness);
        for (int k = 0; k < 6; k++) {
            top.triangle(vertex(centre, Vector3.Z), vertex(inner[k], Vector3.Z), vertex(inner[(k + 1) % 6], Vector3.Z));
        }
        MeshPartBuilder edge = builder.part("rim", GL20.GL_TRIANGLES, attributes, paint("rim", rim));
        for (int k = 0; k < 6; k++) {
            int next = (k + 1) % 6;
            edge.rect(vertex(inner[k], Vector3.Z), vertex(corners[k], Vector3.Z), vertex(corners[next], Vector3.Z),
                  vertex(inner[next], Vector3.Z));
        }
        MeshPartBuilder walls = builder.part("walls", GL20.GL_TRIANGLES, attributes, paint("side", side));
        for (int k = 0; k < 6; k++) {
            var a = corners[k];
            var b = corners[(k + 1) % 6];
            var normal = new Vector3(a.x + b.x, a.y + b.y, 0).nor();
            walls.rect(vertex(new Vector3(a.x, a.y, 0), normal), vertex(new Vector3(b.x, b.y, 0), normal),
                  vertex(b, normal), vertex(a, normal));
        }
        return builder.end();
    }

    private static MeshPartBuilder.VertexInfo vertex(Vector3 position, Vector3 normal) {
        return new MeshPartBuilder.VertexInfo().setPos(position).setNor(normal);
    }

    private static Material paint(String id, Color color) {
        return new Material(id, ColorAttribute.createDiffuse(color), new GpuLinearColors(),
              IntAttribute.createCullFace(GL20.GL_NONE));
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
        show(null);
        releaseBuffers();
        textures.dispose();
        camouflage.dispose();
        base.dispose();
        if (batch != null) {
            batch.dispose();
        }
        if (display != null) {
            display.dispose();
        }
        environmentLighting.dispose();
    }
}
