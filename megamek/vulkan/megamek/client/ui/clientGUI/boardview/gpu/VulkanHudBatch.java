/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.FloatBuffer;
import java.util.Objects;

import megamek.client.ui.toolkit.UiTip;
import megamek.client.ui.widgets.Affine;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;
import megamek.client.ui.widgets.Widget;
import org.megamek.render.math.Color;
import org.megamek.render.vulkan.VulkanSprites;

/** The orthographic HUD stage, in painter's order. The window owns the sprite renderer and its textures. */
final class VulkanHudBatch implements Batch, UiTip.Renderer, AutoCloseable {
    private final VulkanSprites sprites;
    private VulkanSprites.Filter signal;
    final VulkanTooltips tooltips = new VulkanTooltips();
    VulkanSection section;
    private final float[] vertices = new float[256 * QUAD];
    private final Color color = new Color(Color.WHITE);
    private float packed = Color.WHITE_FLOAT_BITS;
    private final Affine projection = new Affine();
    private final Affine transform = new Affine();
    /** Positions to the target's pixels from its lower left corner. */
    private final Affine pixels = new Affine();
    private final Affine pose = new Affine();
    private boolean drawing, clipped, additive;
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
        additive = false;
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

    @Override
    public void additive(boolean enabled) {
        if (additive != enabled) {
            flush();
            additive = enabled;
        }
    }

    void flush() {
        if (used == 0) { return; }
        if (!clipped) {
            sprites.quads(textureId, vertices, 0, used, 0, 0, width, height, additive);
        } else if (clipWidth > 0 && clipHeight > 0) {
            sprites.quads(textureId, vertices, 0, used, clipX, clipY, clipWidth, clipHeight, additive);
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
        rectangle(id, x, y, width, height, 0, 1, 1, 0);
    }

    void strip(int id, float x, float y, float ax, float ay, float bx, float by, float bottom, float scale,
          float low, float high) {
        use(id);
        ay = Math.max(bottom, ay);
        by = Math.max(bottom, by);
        vertex(x + ax, y + bottom, low, ax * scale, -bottom * scale);
        vertex(x + ax, y + ay, high, ax * scale, -ay * scale);
        vertex(x + bx, y + by, high, bx * scale, -by * scale);
        vertex(x + bx, y + bottom, low, bx * scale, -bottom * scale);
    }

    private void vertex(float x, float y, float abgr, float u, float v) {
        vertices[used++] = pixels.x(x, y);
        vertices[used++] = pixels.y(x, y);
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

    /** Most HUD rectangles only use the stage transform. */
    private void rectangle(int id, float x, float y, float w, float h, float u, float v, float u2, float v2) {
        use(id);
        vertex(x, y, packed, u, v);
        vertex(x, y + h, packed, u, v2);
        vertex(x + w, y + h, packed, u2, v2);
        vertex(x + w, y, packed, u2, v);
    }

    private void placed(Texture texture, float w, float h, float u, float v, float u2, float v2) {
        use(texture);
        float x = pose.m02, y = pose.m12;
        float rightX = pose.m00 * w, rightY = pose.m10 * w;
        float upX = pose.m01 * h, upY = pose.m11 * h;
        vertex(x, y, packed, u, v);
        vertex(x + upX, y + upY, packed, u, v2);
        vertex(x + rightX + upX, y + rightY + upY, packed, u2, v2);
        vertex(x + rightX, y + rightY, packed, u2, v);
    }

    private void place(float x, float y, float ox, float oy, float sx, float sy, float rotation) {
        pose.idt().translate(x + ox, y + oy).rotate(rotation).scale(sx, sy).translate(-ox, -oy);
    }

    @Override
    public void draw(Texture texture, float x, float y, float w, float h) {
        draw(texture, x, y, w, h, 0, 1, 1, 0);
    }

    @Override
    public void draw(Texture texture, float x, float y, float w, float h, float u, float v, float u2, float v2) {
        rectangle(VulkanHudTextures.id(texture), x, y, w, h, u, v, u2, v2);
    }

    @Override
    public void draw(Texture texture, float x, float y, float ox, float oy, float w, float h,
          float sx, float sy, float rotation, int srcX, int srcY, int srcWidth, int srcHeight,
          boolean flipX, boolean flipY) {
        place(x, y, ox, oy, sx, sy, rotation);
        float du = 1f / texture.getWidth(), dv = 1f / texture.getHeight();
        float u = srcX * du, u2 = (srcX + srcWidth) * du;
        float v = (srcY + srcHeight) * dv, v2 = srcY * dv;
        placed(texture, w, h, flipX ? u2 : u, flipY ? v2 : v, flipX ? u : u2, flipY ? v : v2);
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float w, float h) {
        draw(region.getTexture(), x, y, w, h, region.getU(), region.getV2(), region.getU2(), region.getV());
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float ox, float oy,
          float w, float h, float sx, float sy, float rotation) {
        place(x, y, ox, oy, sx, sy, rotation);
        placed(region.getTexture(), w, h, region.getU(), region.getV2(), region.getU2(), region.getV());
    }

    @Override
    public void drawSignal(TextureRegion region, float x, float y, float w, float h, FloatBuffer reception) {
        if (clipped && (clipWidth <= 0 || clipHeight <= 0)) { return; }
        if (signal == null) {
            try {
                signal = sprites.new Filter(VulkanSpirv.shader("signal.frag"));
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not load the transmission shader", failure);
            }
        }
        flush();
        draw(region, x, y, w, h);
        signal.quad(textureId, vertices, clipped ? clipX : 0, clipped ? clipY : 0,
              clipped ? clipWidth : width, clipped ? clipHeight : height, reception);
        used = 0;
    }

    @Override
    public void close() {
        if (signal != null) { signal.close(); }
        tooltips.close();
    }
}
