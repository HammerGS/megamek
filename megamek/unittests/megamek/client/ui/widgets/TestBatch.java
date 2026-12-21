/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.nio.FloatBuffer;
import java.util.IdentityHashMap;
import java.util.Map;

import org.megamek.render.math.Color;

/** A batch that draws nothing: it keeps the tint and transforms a stage sets and counts the quads of each page. */
public final class TestBatch implements Batch {
    private final Host window;
    private final Color tint = new Color(1, 1, 1, 1);
    private final Affine projection = new Affine();
    private final Affine transform = new Affine();
    private final Map<Texture, Integer> quads = new IdentityHashMap<>();

    public TestBatch(Host window) {
        this.window = window;
    }

    /** The quads handed over from {@code page} so far, such as the glyphs of a text from its font's page. */
    public int quads(Texture page) {
        return quads.getOrDefault(page, 0);
    }

    @Override public void begin() { }
    @Override public void end() { }
    @Override public int width() { return window.width(); }
    @Override public int height() { return window.height(); }
    @Override public Color getColor() { return tint; }
    @Override public void setColor(Color color) { tint.set(color); }
    @Override public void setColor(float r, float g, float b, float a) { tint.set(r, g, b, a); }
    @Override public float getPackedColor() { return tint.toFloatBits(); }
    @Override public void setPackedColor(float packed) { Color.abgr8888ToColor(tint, packed); }
    @Override public Affine getProjection() { return projection; }
    @Override public void setProjection(Affine value) { projection.set(value); }
    @Override public Affine getTransform() { return transform; }
    @Override public void setTransform(Affine value) { transform.set(value); }
    @Override public void additive(boolean enabled) { }
    @Override public void clip(int x, int y, int width, int height) { }
    @Override public void unclip() { }

    @Override
    public void draw(Texture texture, float[] vertices, int offset, int count) {
        quads.merge(texture, count / QUAD, Integer::sum);
    }

    @Override
    public void draw(Texture texture, float x, float y, float width, float height) {
        quads.merge(texture, 1, Integer::sum);
    }

    @Override
    public void draw(Texture texture, float x, float y, float width, float height, float u, float v, float u2,
          float v2) {
        quads.merge(texture, 1, Integer::sum);
    }

    @Override
    public void draw(Texture texture, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation, int sourceX, int sourceY, int sourceWidth, int sourceHeight,
          boolean flipX, boolean flipY) {
        quads.merge(texture, 1, Integer::sum);
    }

    @Override
    public void drawSignal(TextureRegion region, float x, float y, float width, float height, FloatBuffer reception) {
        draw(region, x, y, width, height);
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float width, float height) {
        quads.merge(region.getTexture(), 1, Integer::sum);
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation) {
        quads.merge(region.getTexture(), 1, Integer::sum);
    }
}
