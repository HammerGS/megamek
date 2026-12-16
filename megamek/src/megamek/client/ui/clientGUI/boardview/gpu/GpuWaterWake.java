/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Map;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Disposable;
import megamek.common.board.Coords;

/** OpenGL texture for the shared surface disturbance field. */
final class GpuWaterWake implements Disposable {
    private final BoardWaterWake wake = new BoardWaterWake();
    final float[] mapping = wake.mapping;
    private Texture texture;

    /** The map, or one empty texel before the first board (its mapping is then all zero). */
    Texture texture() {
        if (texture == null) { texture = texture(1, 1); }
        return texture;
    }

    /** Follows the board's tiles, then fades, drifts and marks the map. */
    void update(BoardScene scene, Map<Coords, BoardFlow.Current> currents, GpuWaders waders, float wind, float windX,
          float windY, float clock, float delta) {
        wake.update(scene, currents, waders, wind, windX, windY, clock, delta);
        var dirty = wake.dirty;
        if (dirty.isEmpty()) { return; }
        if (texture == null || texture.getWidth() != wake.width() || texture.getHeight() != wake.height()) {
            if (texture != null) { texture.dispose(); }
            texture = texture(wake.width(), wake.height());
            texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        }
        texture.bind();
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
        Gdx.gl.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, dirty.x, dirty.y, dirty.width, dirty.height, GL20.GL_RGBA,
              GL20.GL_UNSIGNED_BYTE, wake.pixels());
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 4);
    }

    private static Texture texture(int width, int height) {
        var pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            pixels.setColor(0, 0, 0, 0);
            pixels.fill();
            // On unit 0, which ModelBatch's binder never assigns: #texture may first be asked mid-draw.
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
            return new Texture(pixels);
        } finally { pixels.dispose(); }
    }

    @Override
    public void dispose() {
        if (texture != null) { texture.dispose(); }
        texture = null;
    }
}
