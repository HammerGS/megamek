/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import java.nio.ByteBuffer;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.utils.GdxRuntimeException;
import megamek.client.ui.widgets.Texture;

/** Direct image rows for both HUD renderers. Only editable pages retain their pixels after upload. */
public final class UiPixels implements TextureData {
    private static final int SWIZZLE_R = 0x8E42, SWIZZLE_G = 0x8E43, SWIZZLE_B = 0x8E44, SWIZZLE_A = 0x8E45;
    private final int width;
    private final int height;
    private final int format;
    private final boolean mipmaps;
    private final boolean managed;
    private ByteBuffer pixels;

    private UiPixels(int width, int height, int format, ByteBuffer pixels, boolean mipmaps, boolean managed) {
        this.width = width;
        this.height = height;
        this.format = format;
        this.pixels = pixels;
        this.mipmaps = mipmaps;
        this.managed = managed;
    }

    /** A single upload in RGBA byte order, first row at the top. */
    public static Texture rgba(int width, int height, ByteBuffer pixels, boolean mipmaps) {
        return texture(new UiPixels(width, height, GL20.GL_RGBA, pixels, mipmaps, false));
    }

    private static Texture texture(UiPixels pixels) {
        return new GdxTexture(new com.badlogic.gdx.graphics.Texture(pixels));
    }

    /** A page whose pixels survive context restoration. Only scene artwork has sRGB-encoded colour channels. */
    public static UiPixels page(int width, int height, ByteBuffer pixels, boolean mipmaps, boolean sceneColors) {
        return new UiPixels(width, height, sceneColors ? GL30.GL_SRGB8_ALPHA8 : GL20.GL_RGBA, pixels, mipmaps, true);
    }

    public boolean isSrgb() { return format == GL30.GL_SRGB8_ALPHA8; }

    /** A page of one coverage byte a texel, kept so that its rows can be replaced. */
    static Texture coverage(int width, int height, ByteBuffer pixels, boolean mipmaps) {
        return texture(new UiPixels(width, height, GL30.GL_R8, pixels, mipmaps, true));
    }

    @Override
    public void consumeCustomData(int target) {
        boolean coverage = format == GL30.GL_R8;
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
        Gdx.gl.glTexImage2D(target, 0, format, width, height, 0, coverage ? GL30.GL_RED : GL20.GL_RGBA,
              GL20.GL_UNSIGNED_BYTE, pixels);
        if (!managed) { pixels = null; }
        if (coverage) {
            // Transparent white around the glyph, with the stored coverage as alpha.
            Gdx.gl.glTexParameteri(target, SWIZZLE_R, GL20.GL_ONE);
            Gdx.gl.glTexParameteri(target, SWIZZLE_G, GL20.GL_ONE);
            Gdx.gl.glTexParameteri(target, SWIZZLE_B, GL20.GL_ONE);
            Gdx.gl.glTexParameteri(target, SWIZZLE_A, GL30.GL_RED);
        }
        if (mipmaps) { Gdx.gl.glGenerateMipmap(target); }
    }

    /** Replace whole rows of a page that is already on the GPU. A mask added while drawing changes only a few. */
    static void rows(Texture page, ByteBuffer coverage, int top, int count) {
        GdxTexture.gdx(page).bind();
        Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
        Gdx.gl.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, 0, top, page.getWidth(), count, GL30.GL_RED,
              GL20.GL_UNSIGNED_BYTE, coverage.duplicate().position(top * page.getWidth()));
    }

    /** Upload a kept page again from its first row, with its smaller copies. */
    static void reload(Texture page) {
        var texture = GdxTexture.gdx(page);
        texture.load(texture.getTextureData());
    }

    /**
     * The board text's pages use trilinear/anisotropic sampling through mip 3; deeper levels would average unrelated
     * glyphs together across even their wider margins.
     */
    static void boardText(Texture page) {
        var texture = GdxTexture.gdx(page);
        texture.bind();
        Gdx.gl.glTexParameteri(GL20.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAX_LEVEL, 3);
        texture.setAnisotropicFilter(8);
    }

    @Override public TextureDataType getType() { return TextureDataType.Custom; }
    @Override public boolean isPrepared() { return true; }
    @Override public void prepare() { }
    @Override public Pixmap consumePixmap() { throw new GdxRuntimeException("Direct image uploads itself"); }
    @Override public boolean disposePixmap() { return false; }
    @Override public int getWidth() { return width; }
    @Override public int getHeight() { return height; }
    @Override public Pixmap.Format getFormat() {
        return format == GL30.GL_R8 ? Pixmap.Format.Alpha : Pixmap.Format.RGBA8888;
    }
    @Override public boolean isManaged() { return managed; }
    @Override public boolean useMipMaps() { return mipmaps; }
}
