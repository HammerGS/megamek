/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.environment.DirectionalShadowLight;
import com.badlogic.gdx.graphics.g3d.environment.ShadowMap;
import com.badlogic.gdx.graphics.g3d.shaders.BaseShader;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.GLFrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.IntArray;
import org.lwjgl.opengl.GL32;

/**
 * The sun's depth maps for terrain, models and fog, through libGDX's existing shadow texture binding: two square maps
 * of one size in one texture, the near map (the light's own camera) in its lower half and the outer map ({@link #far})
 * in its upper half (GpuTerrainShadows#drawLayers, surface-lighting.glsl's shadowAtlas).
 */
final class GpuShadowLight extends DirectionalShadowLight {
    /** The map's coarser levels (levels): a penumbra wider than the finest tent reads one (contactShadow). */
    static final int LEVELS = 3;
    private final ShaderProgram levelProgram;
    private final Mesh levelQuad = GpuAtmosphere.screenQuad();
    private final int levelFramebuffer = Gdx.gl.glGenFramebuffer();
    /** The near map's camera: the texture's lower half. */
    final SlabCamera near = new SlabCamera();
    /** The outer map's camera: the texture's upper half. */
    final SlabCamera far = new SlabCamera();
    /** The outer map's projection into the texture's upper half, for fog, which reads the texture whole. */
    private final Matrix4 farInTexture = new Matrix4();

    /**
     * Two maps of {@code texels} a side; near and far as SlabCamera reads them: the slab's top and bottom heights, or
     * distances along a lower light.
     */
    GpuShadowLight(int texels, float viewportWidth, float viewportHeight, float near, float far) {
        super(texels, 2 * texels, viewportWidth, viewportHeight, near, far);
        this.near.texels = texels;
        this.far.texels = texels;
        this.near.viewportWidth = viewportWidth;
        this.near.viewportHeight = viewportHeight;
        this.near.near = near;
        this.near.far = far;
        fbo.dispose();
        fbo = levelled(depthBuffer(texels, 2 * texels));
        // The binder applies this descriptor too; setting only Texture's filter would be overwritten by libGDX. Every
        // lookup names its level, so the finest compares exactly as without levels.
        textureDesc.minFilter = Texture.TextureFilter.MipMapLinearNearest;
        textureDesc.magFilter = Texture.TextureFilter.Linear;
        levelProgram = GpuGlsl.compile("GPU shadow levels", "", GpuShaderSource.read("atmosphere.vert"),
              GpuShaderSource.read("shadow-levels.frag"));
    }

    /** Two maps of {@code texels} a side in place of the current ones, whose depth is lost. */
    void resize(int texels) {
        fbo.dispose();
        fbo = levelled(depthBuffer(texels, 2 * texels));
        near.texels = texels;
        far.texels = texels;
    }

    /** The near map's projection: what libGDX's shadow uniform and the lit programs read as the light's own. */
    @Override
    public Matrix4 getProjViewTrans() { return near.combined; }

    /** The outer map moved: its projection into the texture's upper half follows. */
    void farMoved() {
        farInTexture.setToTranslationAndScaling(0, .5f, 0, 1, .5f, 1).mul(far.combined);
    }

    /** The projection fog reads the maps through: the outer map's, in its half of the texture. */
    static Matrix4 fogProjection(ShadowMap map) {
        return map instanceof GpuShadowLight light ? light.farInTexture : map.getProjViewTrans();
    }

    /**
     * The outer map's projection for lit programs (surface-lighting.glsl's shadowMatrix). A plain shadow map is one
     * map for both: its own projection.
     */
    static void registerFar(BaseShader shader) {
        shader.register("u_shadowFarProjViewTrans", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                ShadowMap map = renderable.environment == null ? null : renderable.environment.shadowMap;
                if (map != null) {
                    target.set(id, map instanceof GpuShadowLight light ? light.far.combined : map.getProjViewTrans());
                }
            }
        });
    }

    /** One square map's depth into the texture at row {@code y}: the near map at 0, the outer map at its texels. */
    static void copyLayer(FrameBuffer from, FrameBuffer to, int y) {
        DepthBuffer.copyLayer(from, to, y);
    }

    /** The map with room for its coarser levels, undefined until levels() writes them. */
    private static FrameBuffer levelled(FrameBuffer buffer) {
        buffer.getColorBufferTexture().bind();
        for (int level = 1; level <= LEVELS; level++) {
            Gdx.gl.glTexImage2D(GL20.GL_TEXTURE_2D, level, GL30.GL_DEPTH_COMPONENT16, Math.max(1, buffer.getWidth() >> level),
                  Math.max(1, buffer.getHeight() >> level), 0, GL20.GL_DEPTH_COMPONENT, GL20.GL_UNSIGNED_SHORT, null);
        }
        Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAX_LEVEL, LEVELS);
        return buffer;
    }

    /**
     * Writes the coarser levels from the finest, after the map changed: each keeps one texel of every two by two of the
     * level above (shadow-levels.frag). Here the map is read as plain depth, its base level the one above the level
     * written, which stays within the levels a complete framebuffer may attach, and filtered without levels, so only that
     * base is read; the framebuffer, viewport, scissor and depth state it found are restored. {@code runs}: the finest
     * level's rectangles that changed (x0, y0, x1, y1 texels, on 64-texel tiles, so each holds whole texels of every
     * level), each level written there alone; null for all of it.
     */
    void levels(IntArray runs) {
        var state = BufferUtils.newIntBuffer(16);
        Gdx.gl.glGetIntegerv(GL20.GL_FRAMEBUFFER_BINDING, state);
        int framebuffer = state.get(0);
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, state);
        int x = state.get(0), y = state.get(1), width = state.get(2), height = state.get(3);
        Gdx.gl.glGetIntegerv(GL20.GL_DEPTH_FUNC, state);
        int depthFunc = state.get(0);
        boolean depthTest = Gdx.gl.glIsEnabled(GL20.GL_DEPTH_TEST), cull = Gdx.gl.glIsEnabled(GL20.GL_CULL_FACE);
        boolean blend = Gdx.gl.glIsEnabled(GL20.GL_BLEND), scissor = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glGetIntegerv(GL20.GL_SCISSOR_BOX, state);
        int scissorX = state.get(0), scissorY = state.get(1), scissorWidth = state.get(2), scissorHeight = state.get(3);
        var mask = BufferUtils.newByteBuffer(16);
        Gdx.gl.glGetBooleanv(GL20.GL_DEPTH_WRITEMASK, mask);
        boolean depthMask = mask.get(0) != 0;
        Texture depth = fbo.getColorBufferTexture();
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, levelFramebuffer);
        var none = BufferUtils.newIntBuffer(1);
        none.put(GL20.GL_NONE).flip();
        Gdx.gl30.glDrawBuffers(1, none);
        Gdx.gl30.glReadBuffer(GL20.GL_NONE);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthFunc(GL20.GL_ALWAYS);
        Gdx.gl.glDepthMask(true);
        depth.bind(0);
        Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_COMPARE_MODE, GL20.GL_NONE);
        Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL20.GL_TEXTURE_MIN_FILTER, GL20.GL_NEAREST);
        levelProgram.bind();
        levelProgram.setUniformi("u_depth", 0);
        for (int level = 1; level <= LEVELS; level++) {
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_BASE_LEVEL, level - 1);
            Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL20.GL_DEPTH_ATTACHMENT, GL20.GL_TEXTURE_2D,
                  depth.getTextureObjectHandle(), level);
            Gdx.gl.glViewport(0, 0, Math.max(1, depth.getWidth() >> level), Math.max(1, depth.getHeight() >> level));
            if (runs == null) {
                levelQuad.render(levelProgram, GL20.GL_TRIANGLES);
                continue;
            }
            // The quad bound once for the level's rectangles, each one draw within its scissor.
            Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
            levelQuad.bind(levelProgram);
            for (int i = 0; i < runs.size; i += 4) {
                int x0 = runs.get(i) >> level, y0 = runs.get(i + 1) >> level;
                Gdx.gl.glScissor(x0, y0, (runs.get(i + 2) >> level) - x0, (runs.get(i + 3) >> level) - y0);
                levelQuad.render(levelProgram, GL20.GL_TRIANGLES, 0, levelQuad.getNumIndices(), false);
            }
            levelQuad.unbind(levelProgram);
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        }
        // Detached, so a resize's deleted map is not kept alive by this framebuffer.
        Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL20.GL_DEPTH_ATTACHMENT, GL20.GL_TEXTURE_2D, 0, 0);
        Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_BASE_LEVEL, 0);
        Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL20.GL_TEXTURE_MIN_FILTER, depth.getMinFilter().getGLEnum());
        Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_COMPARE_MODE, GL30.GL_COMPARE_REF_TO_TEXTURE);
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, framebuffer);
        Gdx.gl.glViewport(x, y, width, height);
        Gdx.gl.glDepthFunc(depthFunc);
        Gdx.gl.glDepthMask(depthMask);
        if (!depthTest) { Gdx.gl.glDisable(GL20.GL_DEPTH_TEST); }
        if (cull) { Gdx.gl.glEnable(GL20.GL_CULL_FACE); }
        if (blend) { Gdx.gl.glEnable(GL20.GL_BLEND); }
        Gdx.gl.glScissor(scissorX, scissorY, scissorWidth, scissorHeight);
        if (scissor) { Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST); }
    }

    @Override
    public void dispose() {
        super.dispose();
        levelProgram.dispose();
        levelQuad.dispose();
        Gdx.gl.glDeleteFramebuffer(levelFramebuffer);
    }

    /**
     * The shadow pass's map texels across (shadow-depth.frag), from the light's camera it draws with; another camera
     * (the outline depth) takes the smallest map's.
     */
    static void register(BaseShader shader) {
        shader.register("u_shadowTexels", new BaseShader.GlobalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                target.set(id, (float) (GdxCamera.source(target.camera) instanceof SlabCamera slab ? slab.texels
                      : GpuTerrainShadows.MIN_RESOLUTION));
            }
        });
    }

    /** Caches copy only depth, with exactly the light's attachment format and normal framebuffer ownership. */
    static FrameBuffer depthBuffer(int width, int height) {
        var builder = new GLFrameBuffer.FrameBufferBuilder(width, height);
        builder.addDepthTextureAttachment(GL30.GL_DEPTH_COMPONENT16, GL20.GL_UNSIGNED_SHORT);
        return new DepthBuffer(builder);
    }

    @Override
    public void begin() {
        // Clear the complete texture, including its maps' unoccluded borders, after screen passes disabled depth
        // writes; then draw into the near map, the lower half, a texel of its edge left clear.
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glDepthMask(true);
        Gdx.gl.glClearDepthf(1);
        super.begin();
        int texels = fbo.getWidth();
        Gdx.gl.glViewport(0, 0, texels, texels);
        Gdx.gl.glScissor(1, 1, texels - 2, texels - 2);
        depthClamp(true);
    }

    @Override
    public void end() {
        depthClamp(false);
        super.end();
    }

    /**
     * Casters outside the slab (SlabCamera) still cast, at its top or bottom: depth clamping keeps what the slab's planes
     * would clip.
     */
    static void depthClamp(boolean enabled) {
        if (enabled) { Gdx.gl.glEnable(GL32.GL_DEPTH_CLAMP); }
        else { Gdx.gl.glDisable(GL32.GL_DEPTH_CLAMP); }
    }

    /**
     * Whether a light along {@code direction} (normalized) takes the slab (SlabCamera): every light the world-fixed sun
     * and moon cast, down to a little below the sun's lowest. A lower one, only the camera-relative light, keeps depth
     * along the light: over its long slab, the drift between a comparison's texels would need a bias that lifts shadows
     * off their casters.
     */
    static boolean slab(Vector3 direction) {
        return direction.z <= BoardAtmosphere.LOWEST_SUN_Z * .98f;
    }

    /**
     * An orthographic light camera whose depth measures height across the casters' slab instead of distance along the
     * light: its {@code near} and {@code far} are the world heights of the slab's top (depth 0) and bottom (depth 1).
     * Along every ray of light depth still grows away from the sun, so the map compares as before, while its precision
     * spans the slab's height rather than the board's whole extent along the light. Across the map it is the light's own
     * orthographic projection. A light that does not take the slab (slab) is a plain orthographic camera.
     */
    static final class SlabCamera extends Camera {
        /** Texels across the map this camera fits (GpuTerrainShadows.resolution). */
        int texels = GpuTerrainShadows.MIN_RESOLUTION;

        SlabCamera() { near = 0; }

        @Override
        void update(boolean updateFrustum) {
            if (!slab(direction)) {
                super.update(updateFrustum);
                return;
            }
            super.update(false);
            float scale = 2 / (near - far);
            float[] m = combined.val;
            m[Matrix4.M20] = 0;
            m[Matrix4.M21] = 0;
            m[Matrix4.M22] = -scale;
            m[Matrix4.M23] = scale * near - 1;
            if (updateFrustum) {
                invProjectionView.set(combined).inv();
                frustum.update(invProjectionView);
            }
        }
    }

    /**
     * Copies depth inside each rectangle of runs (x0, y0, x1, y1 texels, four values each) from a square map into the
     * texture's square at row {@code y}, as copyLayer copies the whole square.
     */
    static void copyDepth(FrameBuffer from, FrameBuffer to, IntArray runs, int y) {
        DepthBuffer.copy(from, to, runs, y);
    }

    /** Copies the depth texels from x0, y0 to x1, y1 of {@code from} into {@code to} from {@code x}, {@code y} on. */
    static void moveDepth(FrameBuffer from, FrameBuffer to, int x0, int y0, int x1, int y1, int x, int y) {
        DepthBuffer.move(from, to, x0, y0, x1, y1, x, y);
    }

    /** libGDX 1.14.2 otherwise attaches a lone texture as COLOR_ATTACHMENT0, even for a depth specification. */
    private static final class DepthBuffer extends FrameBuffer {
        DepthBuffer(GLFrameBuffer.FrameBufferBuilder builder) { super(builder); }

        static void copy(FrameBuffer from, FrameBuffer to, IntArray runs, int y) {
            Gdx.gl.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, from.getFramebufferHandle());
            Gdx.gl.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, to.getFramebufferHandle());
            for (int i = 0; i < runs.size; i += 4) {
                int x0 = runs.get(i), y0 = runs.get(i + 1), x1 = runs.get(i + 2), y1 = runs.get(i + 3);
                Gdx.gl30.glBlitFramebuffer(x0, y0, x1, y1, x0, y0 + y, x1, y1 + y, GL20.GL_DEPTH_BUFFER_BIT,
                      GL20.GL_NEAREST);
            }
            Gdx.gl.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, defaultFramebufferHandle);
            Gdx.gl.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, defaultFramebufferHandle);
        }

        static void move(FrameBuffer from, FrameBuffer to, int x0, int y0, int x1, int y1, int x, int y) {
            // A blit honours the scissor.
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
            Gdx.gl.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, from.getFramebufferHandle());
            Gdx.gl.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, to.getFramebufferHandle());
            Gdx.gl30.glBlitFramebuffer(x0, y0, x1, y1, x, y, x + x1 - x0, y + y1 - y0, GL20.GL_DEPTH_BUFFER_BIT,
                  GL20.GL_NEAREST);
            Gdx.gl.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, defaultFramebufferHandle);
            Gdx.gl.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, defaultFramebufferHandle);
        }

        static void copyLayer(FrameBuffer from, FrameBuffer to, int y) {
            int size = from.getWidth();
            // A blit honours the scissor: the whole square is copied.
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
            Gdx.gl.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, from.getFramebufferHandle());
            Gdx.gl.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, to.getFramebufferHandle());
            Gdx.gl30.glBlitFramebuffer(0, 0, size, size, 0, y, size, y + size, GL20.GL_DEPTH_BUFFER_BIT,
                  GL20.GL_NEAREST);
            Gdx.gl.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, defaultFramebufferHandle);
            Gdx.gl.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, defaultFramebufferHandle);
        }

        @Override
        protected Texture createTexture(FrameBufferTextureAttachmentSpec specification) {
            Texture texture = super.createTexture(specification);
            texture.bind();
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_COMPARE_MODE, GL30.GL_COMPARE_REF_TO_TEXTURE);
            Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_COMPARE_FUNC, GL20.GL_LEQUAL);
            return texture;
        }

        @Override
        protected void attachFrameBufferColorTexture(Texture texture) {
            Gdx.gl.glFramebufferTexture2D(GL20.GL_FRAMEBUFFER, GL20.GL_DEPTH_ATTACHMENT, GL20.GL_TEXTURE_2D,
                  texture.getTextureObjectHandle(), 0);
            var none = BufferUtils.newIntBuffer(1);
            none.put(GL20.GL_NONE).flip();
            Gdx.gl30.glDrawBuffers(1, none);
            Gdx.gl30.glReadBuffer(GL20.GL_NONE);
        }
    }
}
