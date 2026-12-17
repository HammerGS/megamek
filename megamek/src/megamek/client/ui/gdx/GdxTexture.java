/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.graphics.Texture.TextureFilter;
import megamek.client.ui.widgets.Texture;

/** A libGDX texture as a HUD page. Disposing the page disposes the texture. */
public final class GdxTexture implements Texture {
    private final com.badlogic.gdx.graphics.Texture texture;

    public GdxTexture(com.badlogic.gdx.graphics.Texture texture) {
        this.texture = texture;
    }

    /** The libGDX texture behind a HUD page, for what draws it without a HUD batch. */
    public static com.badlogic.gdx.graphics.Texture gdx(Texture page) {
        return ((GdxTexture) page).texture;
    }

    @Override public int getWidth() { return texture.getWidth(); }
    @Override public int getHeight() { return texture.getHeight(); }

    @Override
    public Filter getFilter() {
        return switch (texture.getMinFilter()) {
            case Nearest -> texture.getMagFilter() == TextureFilter.Linear ? Filter.LINEAR : Filter.NEAREST;
            case Linear -> Filter.LINEAR;
            default -> Filter.MIPMAP;
        };
    }

    @Override
    public void setFilter(Filter filter) {
        switch (filter) {
            case NEAREST -> texture.setFilter(TextureFilter.Nearest, TextureFilter.Nearest);
            case LINEAR -> texture.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            case MIPMAP -> texture.setFilter(TextureFilter.MipMapLinearLinear, TextureFilter.Linear);
        }
    }

    @Override public void dispose() { texture.dispose(); }
}
