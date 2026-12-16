/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.concurrent.Future;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.utils.Disposable;

/** Offscreen renderer for cards without shipped artwork. Only finished RGBA pixels cross onto the UI thread. */
interface GpuEditorPreviews extends Disposable {
    Future<byte[]> terrain(Supplier<BoardScene> scene, boolean theme);
    Future<byte[]> model(String asset, int sides, int tracks, boolean top);

    void cache(String id, byte[] rgba, int width, int height);

    void reload();

    default Texture texture(String id, byte[] rgba, int width, int height) {
        var image = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            image.getPixels().put(rgba).flip();
            var texture = new Texture(image);
            texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            if (id != null) { cache(id, rgba, width, height); }
            return texture;
        } finally { image.dispose(); }
    }
}
