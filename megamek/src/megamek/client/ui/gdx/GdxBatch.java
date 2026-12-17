/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.HdpiUtils;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.Disposable;
import megamek.client.ui.widgets.Batch;

/** The OpenGL renderer's batch: libGDX sprites drawn to the bound framebuffer. */
public final class GdxBatch implements Batch, Disposable {
    private final SpriteBatch sprites;

    public GdxBatch() {
        this(new SpriteBatch());
    }

    public GdxBatch(int size, ShaderProgram shader) {
        this(new SpriteBatch(size, shader));
    }

    private GdxBatch(SpriteBatch sprites) {
        this.sprites = sprites;
    }

    /** For what only OpenGL draws: a pass with its own shader or blending. */
    public SpriteBatch sprites() { return sprites; }

    @Override public void begin() { sprites.begin(); }
    @Override public void end() { sprites.end(); }
    @Override public int width() { return Gdx.graphics.getBackBufferWidth(); }
    @Override public int height() { return Gdx.graphics.getBackBufferHeight(); }
    @Override public Color getColor() { return sprites.getColor(); }
    @Override public void setColor(Color tint) { sprites.setColor(tint); }
    @Override public void setColor(float r, float g, float b, float a) { sprites.setColor(r, g, b, a); }
    @Override public float getPackedColor() { return sprites.getPackedColor(); }
    @Override public void setPackedColor(float packed) { sprites.setPackedColor(packed); }
    @Override public Matrix4 getProjectionMatrix() { return sprites.getProjectionMatrix(); }
    @Override public void setProjectionMatrix(Matrix4 projection) { sprites.setProjectionMatrix(projection); }
    @Override public Matrix4 getTransformMatrix() { return sprites.getTransformMatrix(); }
    @Override public void setTransformMatrix(Matrix4 transform) { sprites.setTransformMatrix(transform); }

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
        sprites.draw(texture, vertices, offset, count);
    }

    @Override
    public void draw(Texture texture, float x, float y, float width, float height) {
        sprites.draw(texture, x, y, width, height);
    }

    @Override
    public void draw(Texture texture, float x, float y, float width, float height, float u, float v, float u2,
          float v2) {
        sprites.draw(texture, x, y, width, height, u, v, u2, v2);
    }

    @Override
    public void draw(Texture texture, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation, int sourceX, int sourceY, int sourceWidth, int sourceHeight,
          boolean flipX, boolean flipY) {
        sprites.draw(texture, x, y, originX, originY, width, height, scaleX, scaleY, rotation, sourceX, sourceY,
              sourceWidth, sourceHeight, flipX, flipY);
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float width, float height) {
        sprites.draw(region, x, y, width, height);
    }

    @Override
    public void draw(TextureRegion region, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation) {
        sprites.draw(region, x, y, originX, originY, width, height, scaleX, scaleY, rotation);
    }

    @Override public void dispose() { sprites.dispose(); }
}
