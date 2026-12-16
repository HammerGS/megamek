/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Objects;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Affine2;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.Widget;
import megamek.client.ui.gdx.UiTip;
import org.megamek.render.vulkan.VulkanSprites;

/** Scene2D's orthographic stage, in painter's order. The window owns the sprite renderer and its textures. */
final class VulkanHudBatch implements Batch, UiTip.Renderer {
    private static final int QUAD = V4 + 1;
    private final VulkanSprites sprites;
    final VulkanTooltips tooltips = new VulkanTooltips();
    VulkanSection section;
    private final float[] vertices = new float[256 * QUAD];
    private final Color color = new Color(Color.WHITE);
    private float packed = Color.WHITE_FLOAT_BITS;
    private final Matrix4 projection = new Matrix4();
    private final Matrix4 transform = new Matrix4();
    private final Matrix4 combined = new Matrix4();
    private final Affine2 pixels = new Affine2();
    private final Affine2 pose = new Affine2();
    private boolean drawing, clipped;
    private int width, height, clipX, clipY, clipWidth, clipHeight;
    private int textureId, used;

    VulkanHudBatch(VulkanSprites sprites) { this.sprites = sprites; }

    @Override public Widget tooltip(UiTip tip, Stage stage) {
        return tooltips.new Body(tip, stage, pixels);
    }

    void resize(int width, int height) {
        if (this.width == width && this.height == height) { return; }
        flush();
        this.width = width;
        this.height = height;
        projection.setToOrtho2D(0, 0, width, height);
        scissor(0, 0, width, height);
        if (drawing) { updatePixels(); }
    }

    void scissor(boolean enabled) {
        if (clipped != enabled) {
            flush();
            clipped = enabled;
        }
    }

    /** ScissorStack supplies its intersection in framebuffer pixels, measured from the bottom left. */
    void scissor(int x, int y, int w, int h) {
        if (clipped) { flush(); }
        clipX = Math.max(0, x);
        clipY = Math.max(0, y);
        clipWidth = Math.max(0, Math.min(width, x + w) - clipX);
        clipHeight = Math.max(0, Math.min(height, y + h) - clipY);
    }

    /** Board annotations are projected to the camera's viewport, independent of the HUD scale. */
    void beginPixels(Camera camera) {
        projection.setToOrtho2D(0, 0, camera.viewportWidth, camera.viewportHeight);
        transform.idt();
        setColor(Color.WHITE);
        begin();
    }

    @Override
    public void begin() {
        if (drawing) { throw new IllegalStateException("HUD batch already drawing"); }
        updatePixels();
        drawing = true;
    }

    @Override
    public void end() {
        if (!drawing) { throw new IllegalStateException("HUD batch not drawing"); }
        flush();
        drawing = false;
    }

    @Override public boolean isDrawing() { return drawing; }
    @Override public Matrix4 getProjectionMatrix() { return projection; }
    @Override public Matrix4 getTransformMatrix() { return transform; }

    @Override
    public void setProjectionMatrix(Matrix4 matrix) {
        projection.set(matrix);
        if (drawing) { updatePixels(); }
    }

    @Override
    public void setTransformMatrix(Matrix4 matrix) {
        transform.set(matrix);
        if (drawing) { updatePixels(); }
    }

    /** Match UiTheme's pixel snapping. Previously emitted vertices already have their stage transforms baked in. */
    private void updatePixels() {
        pixels.set(combined.set(projection).mul(transform));
        pixels.m02 += 1;
        pixels.m12 += 1;
        pixels.preScale(width * .5f, height * .5f);
    }

    @Override public Color getColor() { return color; }
    @Override public float getPackedColor() { return packed; }
    @Override public void setColor(Color value) { packed = color.set(value).toFloatBits(); }
    @Override public void setColor(float r, float g, float b, float a) { packed = color.set(r, g, b, a).toFloatBits(); }

    @Override
    public void setPackedColor(float value) {
        Color.abgr8888ToColor(color, value);
        packed = value;
    }

    @Override
    public void flush() {
        if (used == 0) { return; }
        if (!clipped) {
            sprites.quads(textureId, vertices, 0, used, 0, 0, width, height);
        } else if (clipWidth > 0 && clipHeight > 0) {
            sprites.quads(textureId, vertices, 0, used, clipX, clipY, clipWidth, clipHeight);
        }
        used = 0;
    }

    private void use(Texture texture) {
        use(texture.getTextureObjectHandle());
    }

    private void use(int id) {
        if (!drawing) { throw new IllegalStateException("Draw outside HUD batch"); }
        if (textureId != id || used == vertices.length) { flush(); }
        textureId = id;
    }

    void view(int id, float x, float y, float width, float height) {
        use(id);
        vertex(x, y, packed, 0, 1);
        vertex(x, y + height, packed, 0, 0);
        vertex(x + width, y + height, packed, 1, 0);
        vertex(x + width, y, packed, 1, 1);
    }

    void strip(int id, float x, float y, Vector2 a, Vector2 b, float bottom, float scale, float low, float high) {
        use(id);
        float ay = Math.max(bottom, a.y), by = Math.max(bottom, b.y);
        vertex(x + a.x, y + bottom, low, a.x * scale, -bottom * scale);
        vertex(x + a.x, y + ay, high, a.x * scale, -ay * scale);
        vertex(x + b.x, y + by, high, b.x * scale, -by * scale);
        vertex(x + b.x, y + bottom, low, b.x * scale, -bottom * scale);
    }

    private void vertex(float x, float y, float abgr, float u, float v) {
        vertices[used++] = pixels.m00 * x + pixels.m01 * y + pixels.m02;
        vertices[used++] = pixels.m10 * x + pixels.m11 * y + pixels.m12;
        vertices[used++] = abgr;
        vertices[used++] = u;
        vertices[used++] = v;
    }

    /** Glyphs, sprites and nine-patches already carry individual vertex colors. Preserve the caller's cache. */
    @Override
    public void draw(Texture texture, float[] data, int offset, int count) {
        Objects.checkFromIndexSize(offset, count, data.length);
        if (count % QUAD != 0) { throw new IllegalArgumentException("Expected complete sprite quads"); }
        use(texture);
        for (int i = offset; i < offset + count; i += 5) {
            if (used == vertices.length) { flush(); }
            vertex(data[i], data[i + 1], data[i + 2], data[i + 3], data[i + 4]);
        }
    }

    /** Opposite UV corners, optionally with the axes exchanged for a quarter-turned atlas region. */
    private void quad(Texture texture, Affine2 local, float w, float h, float u, float v, float u2, float v2,
          boolean exchange) {
        use(texture);
        float x = local.m02, y = local.m12;
        float rightX = local.m00 * w, rightY = local.m10 * w;
        float upX = local.m01 * h, upY = local.m11 * h;
        vertex(x, y, packed, u, v);
        vertex(x + upX, y + upY, packed, exchange ? u2 : u, exchange ? v : v2);
        vertex(x + rightX + upX, y + rightY + upY, packed, u2, v2);
        vertex(x + rightX, y + rightY, packed, exchange ? u : u2, exchange ? v2 : v);
    }

    private void place(float x, float y, float ox, float oy, float sx, float sy, float rotation) {
        pose.setToTrnRotScl(x + ox, y + oy, rotation, sx, sy).translate(-ox, -oy);
    }

    @Override
    public void draw(Texture texture, float x, float y) {
        draw(texture, x, y, texture.getWidth(), texture.getHeight());
    }

    @Override
    public void draw(Texture texture, float x, float y, float w, float h) {
        draw(texture, x, y, w, h, 0, 1, 1, 0);
    }

    @Override
    public void draw(Texture texture, float x, float y, float w, float h, float u, float v, float u2, float v2) {
        quad(texture, pose.setToTranslation(x, y), w, h, u, v, u2, v2, false);
    }

    @Override
    public void draw(Texture texture, float x, float y, int srcX, int srcY, int srcWidth, int srcHeight) {
        draw(texture, x, y, srcWidth, srcHeight, srcX, srcY, srcWidth, srcHeight, false, false);
    }

    @Override
    public void draw(Texture texture, float x, float y, float w, float h, int srcX, int srcY,
          int srcWidth, int srcHeight, boolean flipX, boolean flipY) {
        draw(texture, x, y, 0, 0, w, h, 1, 1, 0, srcX, srcY, srcWidth, srcHeight, flipX, flipY);
    }

    @Override
    public void draw(Texture texture, float x, float y, float ox, float oy, float w, float h,
          float sx, float sy, float rotation, int srcX, int srcY, int srcWidth, int srcHeight,
          boolean flipX, boolean flipY) {
        place(x, y, ox, oy, sx, sy, rotation);
        float du = 1f / texture.getWidth(), dv = 1f / texture.getHeight();
        float u = srcX * du, u2 = (srcX + srcWidth) * du;
        float v = (srcY + srcHeight) * dv, v2 = srcY * dv;
        quad(texture, pose, w, h, flipX ? u2 : u, flipY ? v2 : v, flipX ? u : u2, flipY ? v : v2, false);
    }

    @Override
    public void draw(TextureRegion region, float x, float y) {
        draw(region, x, y, region.getRegionWidth(), region.getRegionHeight());
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float w, float h) {
        draw(region, w, h, pose.setToTranslation(x, y));
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float ox, float oy,
          float w, float h, float sx, float sy, float rotation) {
        place(x, y, ox, oy, sx, sy, rotation);
        draw(region, w, h, pose);
    }

    @Override
    public void draw(TextureRegion region, float w, float h, Affine2 local) {
        quad(region.getTexture(), local, w, h, region.getU(), region.getV2(), region.getU2(), region.getV(), false);
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float ox, float oy, float w, float h, float sx, float sy,
          float rotation, boolean clockwise) {
        place(x, y, ox, oy, sx, sy, rotation);
        float u = region.getU(), v = region.getV(), u2 = region.getU2(), v2 = region.getV2();
        quad(region.getTexture(), pose, w, h, clockwise ? u2 : u, clockwise ? v2 : v,
              clockwise ? u : u2, clockwise ? v : v2, true);
    }

    @Override public ShaderProgram getShader() { return null; }

    @Override
    public void setShader(ShaderProgram shader) {
        if (shader != null) { throw new UnsupportedOperationException("Custom HUD shaders require a Vulkan pipeline"); }
    }

    @Override public boolean isBlendingEnabled() { return true; }
    @Override public void enableBlending() { }
    @Override public void disableBlending() { throw new UnsupportedOperationException("HUD requires blending"); }
    @Override public int getBlendSrcFunc() { return GL20.GL_SRC_ALPHA; }
    @Override public int getBlendDstFunc() { return GL20.GL_ONE_MINUS_SRC_ALPHA; }
    @Override public int getBlendSrcFuncAlpha() { return GL20.GL_ONE; }
    @Override public int getBlendDstFuncAlpha() { return GL20.GL_ONE_MINUS_SRC_ALPHA; }

    @Override
    public void setBlendFunction(int src, int dst) {
        setBlendFunctionSeparate(src, dst, src, dst);
    }

    @Override
    public void setBlendFunctionSeparate(int src, int dst, int srcAlpha, int dstAlpha) {
        if (src != getBlendSrcFunc() || dst != getBlendDstFunc() || dstAlpha != getBlendDstFuncAlpha()
              || srcAlpha != getBlendSrcFuncAlpha() && srcAlpha != GL20.GL_SRC_ALPHA) {
            throw new UnsupportedOperationException("HUD sprites require straight alpha blending");
        }
    }

    @Override public void dispose() { tooltips.close(); }
}
