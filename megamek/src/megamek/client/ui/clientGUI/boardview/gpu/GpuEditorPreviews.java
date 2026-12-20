/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.widgets.Texture;

/** Offscreen renderer for cards without shipped artwork. Only finished RGBA pixels cross onto the UI thread. */
interface GpuEditorPreviews {
    /** GPU thread: frees the renderer's targets and cancels previews still wanted. */
    void dispose();

    Future<byte[]> terrain(Supplier<BoardScene> scene, boolean theme);
    Future<byte[]> model(String asset, int sides, int tracks, boolean top);

    void cache(String id, byte[] rgba, int width, int height);

    void reload();

    default Texture texture(String id, byte[] rgba, int width, int height) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(rgba.length).put(rgba).flip();
        var texture = UiPixels.rgba(width, height, pixels, Texture.Filter.LINEAR);
        if (id != null) { cache(id, rgba, width, height); }
        return texture;
    }
}
