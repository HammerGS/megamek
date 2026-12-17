/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.glutils.HdpiUtils;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.Disposable;
import megamek.client.ui.widgets.Affine;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Color;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;

/** The OpenGL renderer's batch: libGDX sprites drawn to the bound framebuffer. */
public final class GdxBatch implements Batch, Disposable {
    private final SpriteBatch sprites;
    private final Color tint = new Color();
    private final com.badlogic.gdx.graphics.Color passed = new com.badlogic.gdx.graphics.Color();
    private final Affine projection = new Affine();
    private final Affine transform = new Affine();
    private final Matrix4 matrix = new Matrix4();
    private final com.badlogic.gdx.graphics.g2d.TextureRegion turned = new com.badlogic.gdx.graphics.g2d.TextureRegion();

    public GdxBatch() {
        this(new SpriteBatch());
    }

    public GdxBatch(int size, ShaderProgram shader) {
        this(new SpriteBatch(size, shader));
    }

    private GdxBatch(SpriteBatch sprites) {
        this.sprites = sprites;
        // As the sprites start out: one unit to a window pixel.
        projection.setToOrtho(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
    }

    /** For what only OpenGL draws: a pass with its own shader or blending. */
    public SpriteBatch sprites() { return sprites; }

    @Override public void begin() { sprites.begin(); }
    @Override public void end() { sprites.end(); }
    @Override public int width() { return Gdx.graphics.getBackBufferWidth(); }
    @Override public int height() { return Gdx.graphics.getBackBufferHeight(); }

    @Override
    public Color getColor() {
        var color = sprites.getColor();
        tint.r = color.r;
        tint.g = color.g;
        tint.b = color.b;
        tint.a = color.a;
        return tint;
    }

    @Override
    public void setColor(Color tint) {
        passed.r = tint.r;
        passed.g = tint.g;
        passed.b = tint.b;
        passed.a = tint.a;
        sprites.setColor(passed);
    }

    @Override public void setColor(float r, float g, float b, float a) { sprites.setColor(r, g, b, a); }
    @Override public float getPackedColor() { return sprites.getPackedColor(); }
    @Override public void setPackedColor(float packed) { sprites.setPackedColor(packed); }
    @Override public Affine getProjection() { return projection; }
    @Override public Affine getTransform() { return transform; }

    /** The sprites land on the near plane, as an orthographic camera from depth 0 would put them. */
    @Override
    public void setProjection(Affine value) {
        matrix(projection.set(value)).val[Matrix4.M23] = -1;
        sprites.setProjectionMatrix(matrix);
    }

    @Override
    public void setTransform(Affine value) {
        sprites.setTransformMatrix(matrix(transform.set(value)));
    }

    private Matrix4 matrix(Affine flat) {
        matrix.idt();
        matrix.val[Matrix4.M00] = flat.m00;
        matrix.val[Matrix4.M01] = flat.m01;
        matrix.val[Matrix4.M03] = flat.m02;
        matrix.val[Matrix4.M10] = flat.m10;
        matrix.val[Matrix4.M11] = flat.m11;
        matrix.val[Matrix4.M13] = flat.m12;
        return matrix;
    }

    @Override
    public void clip(int x, int y, int width, int height) {
        sprites.flush();
        Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        HdpiUtils.glScissor(x, y, width, height);
    }

    @Override
    public void unclip() {
        sprites.flush();
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
    }

    @Override
    public void draw(Texture texture, float[] vertices, int offset, int count) {
        sprites.draw(GdxTexture.gdx(texture), vertices, offset, count);
    }

    @Override
    public void draw(Texture texture, float x, float y, float width, float height) {
        sprites.draw(GdxTexture.gdx(texture), x, y, width, height);
    }

    @Override
    public void draw(Texture texture, float x, float y, float width, float height, float u, float v, float u2,
          float v2) {
        sprites.draw(GdxTexture.gdx(texture), x, y, width, height, u, v, u2, v2);
    }

    @Override
    public void draw(Texture texture, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation, int sourceX, int sourceY, int sourceWidth, int sourceHeight,
          boolean flipX, boolean flipY) {
        sprites.draw(GdxTexture.gdx(texture), x, y, originX, originY, width, height, scaleX, scaleY, rotation,
              sourceX, sourceY, sourceWidth, sourceHeight, flipX, flipY);
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float width, float height) {
        sprites.draw(GdxTexture.gdx(region.getTexture()), x, y, width, height, region.getU(), region.getV2(),
              region.getU2(), region.getV());
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation) {
        turned.setTexture(GdxTexture.gdx(region.getTexture()));
        turned.setU(region.getU());
        turned.setV(region.getV());
        turned.setU2(region.getU2());
        turned.setV2(region.getV2());
        sprites.draw(turned, x, y, originX, originY, width, height, scaleX, scaleY, rotation);
    }

    @Override public void dispose() { sprites.dispose(); }
}
