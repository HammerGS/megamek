/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.IntBuffer;
import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.glutils.GLOnlyTextureData;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.ScreenUtils;

/**
 * The faded texels of cutouts, blended whatever order they draw in (weighted blended order-independent transparency,
 * McGuire and Bavoil 2013; cutout-fade.glsl), for every view that draws a cutout. They add up in targets of their own,
 * tested against the scene's depth, which they share; a full-view step then lays the result over the scene. How much a
 * pixel covers is exact, the layers multiplying as in life; its colour is an average in which nearer layers count more.
 * Everything adds, so it needs no per-target blending and works from GL 3.3.
 */
final class GpuCutoutFade implements Disposable {
    private final IntBuffer query = BufferUtils.newIntBuffer(16);
    private final Vector3 corner = new Vector3();
    private final GpuWaterDepth glassDepth = new GpuWaterDepth();
    /** Whose resolve program and quad it draws with: its own, or those of the view it borrows them from. */
    private final GpuCutoutFade owner;
    private final Mesh quad;
    private ShaderProgram program;
    private int framebuffer;
    private Texture colour, opticalDepth;

    GpuCutoutFade() {
        owner = this;
        quad = GpuAtmosphere.screenQuad();
        program = GpuShaderManager.program(() -> GpuAtmosphere.shader("cutout-fade.frag"), next -> program = next);
    }

    /**
     * Targets of its own, for a view whose size differs from {@code owner}'s, and {@code owner}'s resolve program and
     * quad, read through it (a reloaded program follows) and disposed only by it: nothing more links.
     */
    GpuCutoutFade(GpuCutoutFade owner) {
        this.owner = owner;
        quad = null;
    }

    /** Whether this cutout's faded texels blend after its solid ones (GpuModelMaterial#fade). */
    static boolean fades(Material material) {
        var surface = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
        return surface != null && surface.fade == 1;
    }

    /**
     * A cutout's faded texels: they add up, write no depth, and a texel its solid draw kept fails the depth test. The
     * programs are the solid draw's: only values differ, so nothing more links.
     */
    static Material fadeMaterial(Material material) {
        Material result = new Material(material);
        result.set(material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE).fadePass(),
              new BlendingAttribute(true, GL20.GL_ONE, GL20.GL_ONE, 1), new DepthTestAttribute(GL20.GL_LESS, false),
              new FloatAttribute(FloatAttribute.AlphaTest, .02f));
        return result;
    }

    /**
     * Faded texels and glass in their true order, pixel by pixel: {@code fades} draws them once, those behind the
     * nearest glass into the sums and those in front of it into sums of their own ({@link #split}); the first sums go
     * over the scene, the glass over them, the others over it. The nearest glass's depth has a target of its own, as
     * the water's has, so the scene's depth keeps what lies beneath; only the frames that show glass and faded texels
     * pay for this. With {@code fades} null, nothing fades: the glass draws once.
     */
    void renderWithGlass(ModelBatch batch, Camera camera, Environment environment, List<ModelInstance> panes, Runnable fades) {
        if (fades == null) {
            if (!panes.isEmpty()) { draw(batch, camera, environment, panes); }
            return;
        }
        if (panes.isEmpty()) {
            fades.run();
            return;
        }
        int scene = glassDepth.begin();
        depthWrites(panes, true);
        try {
            draw(batch, camera, environment, panes);
        } finally {
            depthWrites(panes, false);
            Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, scene);
        }
        GpuModelMaterial.fadeGlass = glassDepth.texture();
        GpuModelMaterial.fadeSide = 1;
        split(() -> draw(batch, camera, environment, panes));
        try {
            fades.run();
        } finally {
            GpuModelMaterial.fadeGlass = null;
            GpuModelMaterial.fadeSide = 0;
            // No flush laid sums over the scene (none to lay, or the window bound): the glass still draws.
            Runnable left = glass;
            glass = null;
            if (left != null) { left.run(); }
        }
    }

    /** What draws between the two sums while glass splits them ({@link #split}); null while it does not. */
    private Runnable glass;
    /** The sums of the faded texels in front of the nearest glass, made the first time glass splits a flush. */
    private Texture frontColour, frontOpticalDepth;

    /**
     * Until the next flush ends, the faded texels in front of the nearest glass (GpuModelMaterial#fadeGlass) add up
     * apart; that flush lays the others over the scene, then {@code glass} draws, then those in front.
     */
    void split(Runnable glass) { this.glass = glass; }

    private static void draw(ModelBatch batch, Camera camera, Environment environment, List<ModelInstance> panes) {
        batch.begin(camera);
        for (ModelInstance pane : panes) { batch.render(pane, environment); }
        batch.end();
    }

    private static void depthWrites(List<ModelInstance> panes, boolean writes) {
        for (ModelInstance pane : panes) {
            for (Material material : pane.materials) { material.get(DepthTestAttribute.class, DepthTestAttribute.Type).depthMask = writes; }
        }
    }

    /** The faded texels of objects a view draws one by one, within these bounds, over its finished scene. */
    void render(ModelBatch batch, Camera camera, Environment environment, List<ModelInstance> instances, BoundingBox bounds) {
        boolean any = false;
        batch.begin(camera);
        for (Renderable part : GpuTerrainDepth.snapshot(instances)) {
            if (!fades(part.material)) { continue; }
            part.material = fadeMaterial(part.material);
            part.shader = null;
            part.environment = environment;
            batch.render(part);
            any = true;
        }
        if (any) { flush(batch, camera, bounds, null); }
        else { batch.end(); }
    }

    /** {@code area} ({@link #cover}) holding no part of the view yet. */
    static float[] none(float[] area) {
        area[0] = area[1] = Float.POSITIVE_INFINITY;
        area[2] = area[3] = Float.NEGATIVE_INFINITY;
        return area;
    }

    /** {@code area} ({@link #cover}) as the whole view. */
    static void whole(float[] area) {
        area[0] = area[1] = -1;
        area[2] = area[3] = 1;
    }

    /**
     * Extends {@code area}, a part of the view in normalised device coordinates (least x and y, then greatest), by
     * where {@code box} lies in it; to the whole view where a corner lies at or behind the eye.
     */
    static void cover(float[] area, Camera camera, BoundingBox box) {
        float[] m = camera.combined.val;
        for (int index = 0; index < 8; index++) {
            float x = (index & 1) == 0 ? box.min.x : box.max.x, y = (index & 2) == 0 ? box.min.y : box.max.y,
                  z = (index & 4) == 0 ? box.min.z : box.max.z;
            float w = m[Matrix4.M30] * x + m[Matrix4.M31] * y + m[Matrix4.M32] * z + m[Matrix4.M33];
            if (!(w > 1e-6f)) {
                whole(area);
                return;
            }
            float across = (m[Matrix4.M00] * x + m[Matrix4.M01] * y + m[Matrix4.M02] * z + m[Matrix4.M03]) / w;
            float up = (m[Matrix4.M10] * x + m[Matrix4.M11] * y + m[Matrix4.M12] * z + m[Matrix4.M13]) / w;
            area[0] = Math.min(area[0], across);
            area[1] = Math.min(area[1], up);
            area[2] = Math.max(area[2], across);
            area[3] = Math.max(area[3], up);
        }
    }

    /**
     * Ends the batch, whose gathered parts are faded texels within these bounds, and lays them over the bound scene. The
     * window's depth cannot be shared, so nothing shows when the window is bound. The sums are laid over the scene
     * within {@code area} alone ({@link #cover}; null for the whole view), where they all lie.
     */
    void flush(ModelBatch batch, Camera camera, BoundingBox bounds, float[] area) {
        // Weight falls with depth over what is in view: nearer layers lead, within what a half float can hold.
        float near = 1, far = 0;
        for (int index = 0; index < 8; index++) {
            corner.set((index & 1) == 0 ? bounds.min.x : bounds.max.x, (index & 2) == 0 ? bounds.min.y : bounds.max.y,
                  (index & 4) == 0 ? bounds.min.z : bounds.max.z).prj(camera.combined);
            float depth = corner.z * .5f + .5f;
            near = Math.min(near, depth);
            far = Math.max(far, depth);
        }
        GpuModelMaterial.fadeDepth[0] = near;
        GpuModelMaterial.fadeDepth[1] = Math.min(.2f * (camera.far - camera.near) / BoardRelief.metres(1), 20 / Math.max(far - near, 1e-6f));
        int scene = begin(area);
        if (scene < 0) { Gdx.gl.glColorMask(false, false, false, false); }
        try {
            batch.end();
        } finally {
            if (scene < 0) { Gdx.gl.glColorMask(true, true, true, true); }
            else { end(scene); }
        }
    }

    /**
     * Binds the sums cleared, for the additive draws, which with the resolve keep to {@code area} ({@link #flush}),
     * and returns the framebuffer that was bound, for {@link #end}; -1, with nothing bound, when that has no depth to
     * share.
     */
    int begin(float[] area) {
        query.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_FRAMEBUFFER_BINDING, query);
        int scene = query.get(0);
        if (scene == 0) { return -1; }
        // Through LWJGL's core entry: libGDX routes this query to EXT_framebuffer_object, which a core context on macOS
        // lacks, and LWJGL then aborts the JVM (GpuLinearOverlay asks the same way).
        int type = org.lwjgl.opengl.GL30C.glGetFramebufferAttachmentParameteri(GL20.GL_FRAMEBUFFER,
              GL20.GL_DEPTH_ATTACHMENT, GL20.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (type != GL20.GL_TEXTURE && type != GL20.GL_RENDERBUFFER) { return -1; }
        int depth = org.lwjgl.opengl.GL30C.glGetFramebufferAttachmentParameteri(GL20.GL_FRAMEBUFFER,
              GL20.GL_DEPTH_ATTACHMENT, GL20.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        query.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, query);
        int left = query.get(0), bottom = query.get(1), across = query.get(2), up = query.get(3);
        int width = left + across, height = bottom + up;
        // The largest scene seen: a window that shrinks keeps its targets.
        if (colour == null || colour.getWidth() < width || colour.getHeight() < height) {
            create(colour == null ? width : Math.max(width, colour.getWidth()), colour == null ? height : Math.max(height, colour.getHeight()));
        }
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, framebuffer);
        // Every time: a rebuilt scene's depth can reuse the old one's name, while this target still holds the old image.
        if (type == GL20.GL_TEXTURE) {
            Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL20.GL_DEPTH_ATTACHMENT, GL20.GL_TEXTURE_2D, depth, 0);
        } else {
            Gdx.gl.glFramebufferRenderbuffer(GL20.GL_FRAMEBUFFER, GL20.GL_DEPTH_ATTACHMENT, GL20.GL_RENDERBUFFER, depth);
        }
        if (Gdx.gl.glCheckFramebufferStatus(GL20.GL_FRAMEBUFFER) != GL20.GL_FRAMEBUFFER_COMPLETE) {
            Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, scene);
            throw new IllegalStateException("GPU cutout fade target is incomplete");
        }
        if (glass != null && frontColour == null) {
            frontColour = target(colour.getWidth(), colour.getHeight(), GL30.GL_RGBA16F, GL20.GL_RGBA);
            frontOpticalDepth = target(colour.getWidth(), colour.getHeight(), GL30.GL_R16F, GL30.GL_RED);
            Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT2, GL20.GL_TEXTURE_2D,
                  frontColour.getTextureObjectHandle(), 0);
            Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT3, GL20.GL_TEXTURE_2D,
                  frontOpticalDepth.getTextureObjectHandle(), 0);
        }
        // The sums in front of the glass take their texels only while glass splits them (cutout-fade.glsl).
        Gdx.gl30.glDrawBuffers(glass != null ? 4 : 2, buffers);
        // Whole: a clear of part of a target misses the fast clear (Iris Xe), which costs more than the area saves.
        ScreenUtils.clear(0, 0, 0, 0, false);
        if (area != null && area[0] <= area[2] && area[1] <= area[3]) {
            keepTo((int) Math.floor(left + (area[0] + 1) * .5f * across) - 1,
                  (int) Math.floor(bottom + (area[1] + 1) * .5f * up) - 1,
                  (int) Math.ceil(left + (area[2] + 1) * .5f * across) + 1,
                  (int) Math.ceil(bottom + (area[3] + 1) * .5f * up) + 1);
        }
        return scene;
    }

    /** The sums' attachments, the first two drawn always, the last two while glass splits them. */
    private final IntBuffer buffers = BufferUtils.newIntBuffer(4).put(GL20.GL_COLOR_ATTACHMENT0)
          .put(GL30.GL_COLOR_ATTACHMENT1).put(GL30.GL_COLOR_ATTACHMENT2).put(GL30.GL_COLOR_ATTACHMENT3).flip();
    /** The scissor found before a flush kept to its area: whether it was on, then its box (x, y, width, height). */
    private final IntBuffer outerScissor = BufferUtils.newIntBuffer(16);
    private boolean outerScissorOn, scissored;
    /** The flush's own scissor box (x, y, width, height). */
    private final int[] ownScissor = new int[4];

    /** Draws only from x0, y0 up to x1, y1 (window pixels), within any scissor already on, until {@link #end}. */
    private void keepTo(int x0, int y0, int x1, int y1) {
        outerScissorOn = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        outerScissor.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_SCISSOR_BOX, outerScissor);
        if (outerScissorOn) {
            x0 = Math.max(x0, outerScissor.get(0));
            y0 = Math.max(y0, outerScissor.get(1));
            x1 = Math.min(x1, outerScissor.get(0) + outerScissor.get(2));
            y1 = Math.min(y1, outerScissor.get(1) + outerScissor.get(3));
        }
        ownScissor[0] = x0;
        ownScissor[1] = y0;
        ownScissor[2] = Math.max(x1 - x0, 0);
        ownScissor[3] = Math.max(y1 - y0, 0);
        scissored = true;
        useScissor(true);
    }

    /** The flush's own scissor, or the one it found. */
    private void useScissor(boolean own) {
        if (own) {
            Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
            Gdx.gl.glScissor(ownScissor[0], ownScissor[1], ownScissor[2], ownScissor[3]);
        } else {
            Gdx.gl.glScissor(outerScissor.get(0), outerScissor.get(1), outerScissor.get(2), outerScissor.get(3));
            if (!outerScissorOn) { Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST); }
        }
    }

    /**
     * Lays the sums over the scene, which is bound again, and gives back the scissor the flush found; while glass
     * splits them, those behind it, then the glass, then those in front.
     */
    void end(int scene) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, scene);
        lay(colour, opticalDepth);
        if (glass != null) {
            Runnable panes = glass;
            glass = null;
            if (scissored) { useScissor(false); }
            panes.run();
            if (scissored) { useScissor(true); }
            lay(frontColour, frontOpticalDepth);
        }
        if (scissored) {
            useScissor(false);
            scissored = false;
        }
    }

    /** Lays one pair of sums over the bound scene. */
    private void lay(Texture sums, Texture depths) {
        GpuAtmosphere.screenState();
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFuncSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA);
        ShaderProgram resolve = owner.program;
        resolve.bind();
        depths.bind(1);
        resolve.setUniformi("u_fadeOpticalDepth", 1);
        sums.bind(0);
        resolve.setUniformi("u_fadeColour", 0);
        owner.quad.render(resolve, GL20.GL_TRIANGLES);
        Gdx.gl.glDisable(GL20.GL_BLEND);
    }

    private void create(int width, int height) {
        disposeTargets();
        colour = target(width, height, GL30.GL_RGBA16F, GL20.GL_RGBA);
        opticalDepth = target(width, height, GL30.GL_R16F, GL30.GL_RED);
        framebuffer = Gdx.gl.glGenFramebuffer();
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, framebuffer);
        Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL20.GL_COLOR_ATTACHMENT0, GL20.GL_TEXTURE_2D,
              colour.getTextureObjectHandle(), 0);
        Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT1, GL20.GL_TEXTURE_2D,
              opticalDepth.getTextureObjectHandle(), 0);
        IntBuffer buffers = BufferUtils.newIntBuffer(2);
        buffers.put(GL20.GL_COLOR_ATTACHMENT0).put(GL30.GL_COLOR_ATTACHMENT1).flip();
        Gdx.gl30.glDrawBuffers(2, buffers);
    }

    private static Texture target(int width, int height, int format, int channels) {
        Texture texture = new Texture(new GLOnlyTextureData(width, height, 0, format, channels, GL20.GL_FLOAT));
        texture.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
        texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        return texture;
    }

    private void disposeTargets() {
        if (framebuffer != 0) { Gdx.gl.glDeleteFramebuffer(framebuffer); }
        framebuffer = 0;
        if (colour != null) { colour.dispose(); }
        colour = null;
        if (opticalDepth != null) { opticalDepth.dispose(); }
        opticalDepth = null;
        if (frontColour != null) { frontColour.dispose(); }
        frontColour = null;
        if (frontOpticalDepth != null) { frontOpticalDepth.dispose(); }
        frontOpticalDepth = null;
    }

    @Override
    public void dispose() {
        disposeTargets();
        glassDepth.dispose();
        if (owner == this) {
            quad.dispose();
            GpuShaderManager.dispose(program);
        }
    }
}
