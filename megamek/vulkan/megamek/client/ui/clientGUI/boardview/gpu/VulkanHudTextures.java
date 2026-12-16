/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static com.badlogic.gdx.graphics.GL20.*;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import org.megamek.render.vulkan.VulkanSprites;

/** The Scene2D skin's texture and clipping calls. No GL context or GL objects are created. */
final class VulkanHudTextures implements InvocationHandler {
    private static final int SWIZZLE_R = 0x8E42, SWIZZLE_B = 0x8E44, SWIZZLE_A = 0x8E45;

    private static final class Page {
        final int id;
        int width, height, format;
        int anisotropy = 1;
        int min = GL_NEAREST, mag = GL_NEAREST, maxLevel = Integer.MAX_VALUE;
        boolean mipmaps, repeatU, repeatV;
        ByteBuffer pixels;

        Page(int id) { this.id = id; }

        int mipLimit() {
            return mipmaps && min != GL_NEAREST && min != GL_LINEAR ? maxLevel : 0;
        }

        boolean linear() {
            return mag == GL_LINEAR || min == GL_LINEAR || min == GL_LINEAR_MIPMAP_LINEAR
                  || min == GL_LINEAR_MIPMAP_NEAREST;
        }
    }

    private final VulkanSprites sprites;
    private final VulkanHudBatch batch;
    private final GL20 api = (GL20) Proxy.newProxyInstance(GL20.class.getClassLoader(),
          new Class<?>[] { GL20.class }, this);
    private final Map<Integer, Page> pages = new HashMap<>();
    private final Set<Page> pending = new HashSet<>();
    private int nextId, alignment = 4;
    private Page bound;

    VulkanHudTextures(VulkanSprites sprites, VulkanHudBatch batch) {
        this.sprites = sprites;
        this.batch = batch;
    }

    GL20 api() { return api; }

    /** Coalesce all glyph and atlas edits made during layout and drawing into one upload per changed page. */
    void upload() {
        if (pending.isEmpty()) { return; }
        for (var page : pending) {
            var format = page.format == GL30.GL_RED ? VulkanSprites.Format.COVERAGE8 : VulkanSprites.Format.RGBA8;
            sprites.upload(page.id, page.width, page.height, format, page.pixels, page.mipLimit(),
                  page.linear(), page.repeatU, page.repeatV, page.anisotropy);
        }
        pending.clear();
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "toString" -> { return "VulkanHudTextures"; }
            case "hashCode" -> { return System.identityHashCode(proxy); }
            case "equals" -> { return proxy == args[0]; }
            case "glGetFloatv" -> {
                require((int) args[0] == GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, method);
                var result = (FloatBuffer) args[1];
                result.put(result.position(), sprites.maxAnisotropy());
            }
            case "glGenTexture" -> {
                var page = new Page(++nextId);
                pages.put(page.id, page);
                return page.id;
            }
            case "glDeleteTexture" -> {
                var page = pages.remove((int) args[0]);
                if (page != null) {
                    if (page == bound) { bound = null; }
                    pending.remove(page);
                    sprites.remove(page.id);
                }
            }
            case "glActiveTexture" -> require((int) args[0] == GL_TEXTURE0, method);
            case "glBindTexture" -> {
                require((int) args[0] == GL_TEXTURE_2D, method);
                int id = (int) args[1];
                bound = pages.get(id);
                if (id != 0 && bound == null) { throw new IllegalStateException("Unknown HUD texture " + id); }
            }
            case "glPixelStorei" -> {
                int value = (int) args[1];
                require((int) args[0] == GL_UNPACK_ALIGNMENT
                      && (value == 1 || value == 2 || value == 4 || value == 8), method);
                alignment = value;
            }
            case "glTexImage2D", "glTexSubImage2D" -> {
                boolean patch = method.getName().equals("glTexSubImage2D");
                require((int) args[1] == 0 && (patch || (int) args[5] == 0)
                      && (int) args[7] == GL_UNSIGNED_BYTE && args[8] instanceof ByteBuffer, method);
                image(texture(args), patch, args);
            }
            case "glGenerateMipmap" -> {
                var page = texture(args);
                if (!page.mipmaps) {
                    page.mipmaps = true;
                    changed(page);
                }
            }
            case "glTexParameteri", "glTexParameterf" ->
                parameter(texture(args), (int) args[1], ((Number) args[2]).intValue());
            case "glViewport" -> {
                // The Vulkan pass already covers the entire HUD framebuffer.
                require((int) args[0] == 0 && (int) args[1] == 0, method);
            }
            case "glEnable", "glDisable" -> {
                require((int) args[0] == GL_SCISSOR_TEST, method);
                batch.scissor(method.getName().equals("glEnable"));
            }
            case "glScissor" -> batch.scissor((int) args[0], (int) args[1], (int) args[2], (int) args[3]);
            default -> throw new UnsupportedOperationException("Unexpected HUD call " + method);
        }
        return null;
    }

    private static void require(boolean supported, Method method) {
        if (!supported) { throw new UnsupportedOperationException("HUD arguments for " + method.getName()); }
    }

    private Page texture(Object[] args) {
        if ((int) args[0] != GL_TEXTURE_2D || bound == null) { throw new IllegalStateException("No bound HUD page"); }
        return bound;
    }

    private void changed(Page page) {
        if (page.pixels != null) { pending.add(page); }
    }

    private void parameter(Page page, int key, int value) {
        int mipLimit = page.mipLimit();
        boolean linear = page.linear(), repeatU = page.repeatU, repeatV = page.repeatV;
        switch (key) {
            case GL_TEXTURE_MIN_FILTER -> page.min = value;
            case GL_TEXTURE_MAG_FILTER -> page.mag = value;
            case GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T -> {
                if (value != GL_CLAMP_TO_EDGE && value != GL_REPEAT) {
                    throw new UnsupportedOperationException("HUD texture wrap " + value);
                }
                if (key == GL_TEXTURE_WRAP_S) { page.repeatU = value == GL_REPEAT; }
                else { page.repeatV = value == GL_REPEAT; }
            }
            case GL_TEXTURE_MAX_ANISOTROPY_EXT -> {
                // The lobby's cached GL limit can differ from the presentation device's.
                int level = Math.clamp(value, 1, sprites.maxAnisotropy());
                if (page.anisotropy != level) {
                    page.anisotropy = level;
                    changed(page);
                }
            }
            case GL30.GL_TEXTURE_MAX_LEVEL -> {
                if (value < 0) { throw new IllegalArgumentException("Negative HUD mip level"); }
                page.maxLevel = value;
            }
            default -> {
                // The sprite fragment shader supplies UiTheme.Coverage's white RGB and red-channel alpha.
                if (page.format == GL30.GL_RED && (key >= SWIZZLE_R && key <= SWIZZLE_B && value == GL_ONE
                      || key == SWIZZLE_A && value == GL30.GL_RED)) { return; }
                throw new UnsupportedOperationException("HUD texture parameter " + key + "=" + value);
            }
        }
        if (linear != page.linear() || repeatU != page.repeatU || repeatV != page.repeatV
              || mipLimit != page.mipLimit()) {
            changed(page);
        }
    }

    // Pixmaps can be disposed as soon as glTexImage2D returns. Preserve the source position and the unedited
    // part of the page when a packed icon and its duplicated border are replaced.
    private void image(Page page, boolean patch, Object[] args) {
        int x = patch ? (int) args[2] : 0, y = patch ? (int) args[3] : 0;
        int w = (int) args[patch ? 4 : 3], h = (int) args[patch ? 5 : 4];
        int format = (int) args[6];
        int bytes = switch (format) {
            case GL_RGBA -> 4;
            case GL30.GL_RED -> 1;
            default -> throw new UnsupportedOperationException("HUD pixel format " + format);
        };
        if (w < 0 || h < 0) { throw new IllegalArgumentException("Invalid HUD image size"); }
        if (patch && (w == 0 || h == 0)) { return; }
        var source = (ByteBuffer) args[8];
        int row = Math.multiplyExact(w, bytes);
        int stride = Math.addExact(row, alignment - 1) & -alignment;
        if (row == 0 || h == 0 || source.remaining() < (long) (h - 1) * stride + row) {
            throw new IllegalArgumentException("Missing HUD pixels on page " + page.id);
        }
        if (!patch) {
            int size = Math.multiplyExact(row, h);
            if (page.pixels == null || page.pixels.capacity() != size) { page.pixels = ByteBuffer.allocate(size); }
            page.width = w;
            page.height = h;
            page.format = format;
        } else if (page.format != format || x < 0 || y < 0 || w > page.width - x || h > page.height - y) {
            throw new IllegalArgumentException("Invalid HUD subimage on page " + page.id);
        }
        if (row == stride && w == page.width) {
            page.pixels.put(y * row, source, source.position(), row * h);
        } else {
            for (int line = 0; line < h; line++) {
                page.pixels.put(((y + line) * page.width + x) * bytes, source, source.position() + line * stride, row);
            }
        }
        changed(page);
    }
}
