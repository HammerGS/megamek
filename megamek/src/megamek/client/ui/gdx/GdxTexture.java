/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import java.nio.ByteBuffer;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.utils.GdxRuntimeException;

/** The OpenGL renderer's HUD page: a libGDX texture. Disposing the page disposes the texture. */
public final class GdxTexture implements UiPixels.Page {
    private static final int SWIZZLE_R = 0x8E42, SWIZZLE_G = 0x8E43, SWIZZLE_B = 0x8E44, SWIZZLE_A = 0x8E45;

    /** Pixels that upload themselves. A kept page's survive the upload, for edits and context restoration. */
    private static final class Pixels implements TextureData {
        final int width;
        final int height;
        final UiPixels.Format format;
        final int levels;
        final boolean kept;
        ByteBuffer pixels;

        Pixels(int width, int height, UiPixels.Format format, ByteBuffer pixels, int levels, boolean kept) {
            this.width = width;
            this.height = height;
            this.format = format;
            this.pixels = pixels;
            this.levels = levels;
            this.kept = kept;
        }

        int glFormat() { return format == UiPixels.Format.COVERAGE ? GL30.GL_RED : GL20.GL_RGBA; }

        @Override
        public void consumeCustomData(int target) {
            int internal = switch (format) {
                case RGBA -> GL20.GL_RGBA;
                case SCENE -> GL30.GL_SRGB8_ALPHA8;
                case COVERAGE -> GL30.GL_R8;
            };
            Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
            Gdx.gl.glTexImage2D(target, 0, internal, width, height, 0, glFormat(), GL20.GL_UNSIGNED_BYTE, pixels);
            if (!kept) { pixels = null; }
            if (format == UiPixels.Format.COVERAGE) {
                // Transparent white around the glyph, with the stored coverage as alpha.
                Gdx.gl.glTexParameteri(target, SWIZZLE_R, GL20.GL_ONE);
                Gdx.gl.glTexParameteri(target, SWIZZLE_G, GL20.GL_ONE);
                Gdx.gl.glTexParameteri(target, SWIZZLE_B, GL20.GL_ONE);
                Gdx.gl.glTexParameteri(target, SWIZZLE_A, GL30.GL_RED);
            }
            if (levels > 0) {
                if (levels != UiPixels.ALL_LEVELS) {
                    Gdx.gl.glTexParameteri(target, GL30.GL_TEXTURE_MAX_LEVEL, levels);
                }
                Gdx.gl.glGenerateMipmap(target);
            }
        }

        @Override public TextureDataType getType() { return TextureDataType.Custom; }
        @Override public boolean isPrepared() { return true; }
        @Override public void prepare() { }
        @Override public Pixmap consumePixmap() { throw new GdxRuntimeException("Direct image uploads itself"); }
        @Override public boolean disposePixmap() { return false; }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }

        @Override
        public Pixmap.Format getFormat() {
            return format == UiPixels.Format.COVERAGE ? Pixmap.Format.Alpha : Pixmap.Format.RGBA8888;
        }

        @Override public boolean isManaged() { return kept; }
        @Override public boolean useMipMaps() { return levels > 0; }
    }

    private final com.badlogic.gdx.graphics.Texture texture;

    /** A texture made elsewhere, such as an offscreen target's, shown by the HUD. */
    public GdxTexture(com.badlogic.gdx.graphics.Texture texture) {
        this.texture = texture;
    }

    static UiPixels.Page page(int width, int height, UiPixels.Format format, ByteBuffer pixels, int levels,
          int anisotropy, boolean kept) {
        var texture = new com.badlogic.gdx.graphics.Texture(new Pixels(width, height, format, pixels, levels, kept));
        if (anisotropy > 1) { texture.setAnisotropicFilter(anisotropy); }
        return new GdxTexture(texture);
    }

    /** The libGDX texture behind a HUD page, for what draws it without a HUD batch. */
    public static com.badlogic.gdx.graphics.Texture gdx(megamek.client.ui.widgets.Texture page) {
        return ((GdxTexture) page).texture;
    }

    /** Whether a texture made as a HUD page holds sRGB-encoded scene colours. */
    public static boolean isScene(com.badlogic.gdx.graphics.Texture texture) {
        return texture.getTextureData() instanceof Pixels pixels && pixels.format == UiPixels.Format.SCENE;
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

    @Override
    public void changed(int top, int rows) {
        if (!(texture.getTextureData() instanceof Pixels data) || !data.kept) {
            throw new IllegalStateException("The page does not keep its pixels");
        }
        texture.bind();
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
        Gdx.gl.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, 0, top, data.width, rows, data.glFormat(),
              GL20.GL_UNSIGNED_BYTE, data.pixels.duplicate().position(top * data.width * data.format.bytes));
        if (data.levels > 0) { Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D); }
    }

    @Override public void dispose() { texture.dispose(); }
}
