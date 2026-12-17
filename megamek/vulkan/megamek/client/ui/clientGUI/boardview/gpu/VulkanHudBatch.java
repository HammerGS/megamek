/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Objects;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.Affine2;
import com.badlogic.gdx.math.Vector2;
import megamek.client.ui.gdx.UiTip;
import megamek.client.ui.widgets.Affine;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Color;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;
import megamek.client.ui.widgets.Widget;
import org.megamek.render.vulkan.VulkanSprites;

/** The orthographic HUD stage, in painter's order. The window owns the sprite renderer and its textures. */
final class VulkanHudBatch implements Batch, UiTip.Renderer {
    private final VulkanSprites sprites;
    final VulkanTooltips tooltips = new VulkanTooltips();
    VulkanSection section;
    private final float[] vertices = new float[256 * QUAD];
    private final Color color = new Color(Color.WHITE);
    private float packed = Color.WHITE_FLOAT_BITS;
    private final Affine projection = new Affine();
    private final Affine transform = new Affine();
    /** Positions to the target's pixels from its lower left corner. */
    private final Affine pixels = new Affine();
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
        projection.setToOrtho(width, height);
        if (drawing) { updatePixels(); }
    }

    @Override public int width() { return width; }
    @Override public int height() { return height; }

    /** The stage's pixels are the target's here: the window is sized in framebuffer pixels. */
    @Override
    public void clip(int x, int y, int w, int h) {
        flush();
        clipped = true;
        clipX = Math.max(0, x);
        clipY = Math.max(0, y);
        clipWidth = Math.max(0, Math.min(width, x + w) - clipX);
        clipHeight = Math.max(0, Math.min(height, y + h) - clipY);
    }

    @Override
    public void unclip() {
        if (clipped) {
            flush();
            clipped = false;
        }
    }

    /** Board annotations are projected to the camera's viewport, independent of the HUD scale. */
    void beginPixels(Camera camera) {
        projection.setToOrtho(camera.viewportWidth, camera.viewportHeight);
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

    @Override public Affine getProjection() { return projection; }
    @Override public Affine getTransform() { return transform; }

    @Override
    public void setProjection(Affine value) {
        projection.set(value);
        if (drawing) { updatePixels(); }
    }

    @Override
    public void setTransform(Affine value) {
        transform.set(value);
        if (drawing) { updatePixels(); }
    }

    /** Match UiTheme's pixel snapping. Previously emitted vertices already have their stage transforms baked in. */
    private void updatePixels() {
        pixels.set(projection).mul(transform);
        float halfWidth = width * .5f;
        float halfHeight = height * .5f;
        pixels.m00 *= halfWidth;
        pixels.m01 *= halfWidth;
        pixels.m02 = (pixels.m02 + 1) * halfWidth;
        pixels.m10 *= halfHeight;
        pixels.m11 *= halfHeight;
        pixels.m12 = (pixels.m12 + 1) * halfHeight;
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

    private void flush() {
        if (used == 0) { return; }
        if (!clipped) {
            sprites.quads(textureId, vertices, 0, used, 0, 0, width, height);
        } else if (clipWidth > 0 && clipHeight > 0) {
            sprites.quads(textureId, vertices, 0, used, clipX, clipY, clipWidth, clipHeight);
        }
        used = 0;
    }

    private void use(Texture texture) {
        use(VulkanHudTextures.id(texture));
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

    /** Opposite UV corners. */
    private void quad(Texture texture, Affine2 local, float w, float h, float u, float v, float u2, float v2) {
        use(texture);
        float x = local.m02, y = local.m12;
        float rightX = local.m00 * w, rightY = local.m10 * w;
        float upX = local.m01 * h, upY = local.m11 * h;
        vertex(x, y, packed, u, v);
        vertex(x + upX, y + upY, packed, u, v2);
        vertex(x + rightX + upX, y + rightY + upY, packed, u2, v2);
        vertex(x + rightX, y + rightY, packed, u2, v);
    }

    private void place(float x, float y, float ox, float oy, float sx, float sy, float rotation) {
        pose.setToTrnRotScl(x + ox, y + oy, rotation, sx, sy).translate(-ox, -oy);
    }

    @Override
    public void draw(Texture texture, float x, float y, float w, float h) {
        draw(texture, x, y, w, h, 0, 1, 1, 0);
    }

    @Override
    public void draw(Texture texture, float x, float y, float w, float h, float u, float v, float u2, float v2) {
        quad(texture, pose.setToTranslation(x, y), w, h, u, v, u2, v2);
    }

    @Override
    public void draw(Texture texture, float x, float y, float ox, float oy, float w, float h,
          float sx, float sy, float rotation, int srcX, int srcY, int srcWidth, int srcHeight,
          boolean flipX, boolean flipY) {
        place(x, y, ox, oy, sx, sy, rotation);
        float du = 1f / texture.getWidth(), dv = 1f / texture.getHeight();
        float u = srcX * du, u2 = (srcX + srcWidth) * du;
        float v = (srcY + srcHeight) * dv, v2 = srcY * dv;
        quad(texture, pose, w, h, flipX ? u2 : u, flipY ? v2 : v, flipX ? u : u2, flipY ? v : v2);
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

    private void draw(TextureRegion region, float w, float h, Affine2 local) {
        quad(region.getTexture(), local, w, h, region.getU(), region.getV2(), region.getU2(), region.getV());
    }

    void dispose() { tooltips.close(); }
}
