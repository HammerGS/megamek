/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextHitInfo;
import java.awt.font.TextLayout;
import java.text.BreakIterator;
import java.util.Locale;
import java.util.Objects;

import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Single-line prompt field. Caret and selection are UTF-16 offsets at grapheme boundaries. */
final class VulkanTextField {
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);
    private final BreakIterator boundaries = BreakIterator.getCharacterInstance(Locale.ROOT);
    private final Integer min, max;
    private final boolean password;
    final String range;
    private String text;
    private int caret, anchor, start;
    private TextLayout layout;
    private float left, right, origin, ratio;

    VulkanTextField(String initial, Integer min, Integer max) {
        this(initial, min, max, false);
    }

    VulkanTextField(String initial, Integer min, Integer max, boolean password) {
        this.password = password;
        this.min = min;
        this.max = max;
        if (min == null) { range = max == null ? "" : "≤ " + max; }
        else { range = max == null ? "≥ " + min : min + " – " + max; }
        text = Objects.requireNonNullElse(initial, "");
        boundaries.setText(text);
        caret = text.length();
    }

    String text() { return text; }

    void selectAll() {
        anchor = 0;
        caret = text.length();
    }

    boolean valid() {
        if (range.isEmpty()) { return true; }
        try {
            int value = Integer.parseInt(text);
            return (min == null || min <= value) && (max == null || value <= max);
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private boolean allowed(int cp) {
        if (!range.isEmpty()) { return Character.isDigit(cp) || cp == '-' && (min == null || min < 0); }
        return !Character.isISOControl(cp) && cp != 0x2028 && cp != 0x2029;
    }

    /** Both GLFW character events and clipboard text follow the same filter. */
    void insert(String value) {
        if (value == null || value.isEmpty()) { return; }
        var accepted = new StringBuilder();
        value.codePoints().filter(this::allowed).forEach(accepted::appendCodePoint);
        if (!accepted.isEmpty()) { replace(accepted.toString()); }
    }

    private void replace(String value) {
        int low = Math.min(caret, anchor), high = Math.max(caret, anchor);
        text = text.substring(0, low) + value + text.substring(high);
        boundaries.setText(text);
        int end = low + value.length();
        caret = anchor = boundaries.isBoundary(end) ? end : boundaries.following(end);
        layout = null;
    }

    private int previous() { return caret == 0 ? 0 : boundaries.preceding(caret); }
    private int next() { return caret == text.length() ? caret : boundaries.following(caret); }

    void key(int key, int mods, long window) {
        boolean shortcut = (mods & (GLFW_MOD_CONTROL | GLFW_MOD_SUPER)) != 0 && (mods & GLFW_MOD_ALT) == 0;
        boolean shift = (mods & GLFW_MOD_SHIFT) != 0;
        if (shortcut && key == GLFW_KEY_A) {
            selectAll();
        } else if (shortcut && (key == GLFW_KEY_C || key == GLFW_KEY_X)) {
            if (!password && caret != anchor) {
                glfwSetClipboardString(window, text.substring(Math.min(caret, anchor), Math.max(caret, anchor)));
                if (key == GLFW_KEY_X) { replace(""); }
            }
        } else if ((shortcut && key == GLFW_KEY_V) || (shift && key == GLFW_KEY_INSERT)) {
            insert(glfwGetClipboardString(window));
        } else if (key == GLFW_KEY_BACKSPACE || key == GLFW_KEY_DELETE) {
            if (caret == anchor) { anchor = key == GLFW_KEY_BACKSPACE ? previous() : next(); }
            if (caret != anchor) { replace(""); }
        } else {
            switch (key) {
                case GLFW_KEY_HOME -> caret = 0;
                case GLFW_KEY_END -> caret = text.length();
                case GLFW_KEY_LEFT -> caret = !shift && caret != anchor ? Math.min(caret, anchor) : previous();
                case GLFW_KEY_RIGHT -> caret = !shift && caret != anchor ? Math.max(caret, anchor) : next();
                default -> { return; }
            }
            if (!shift) { anchor = caret; }
        }
    }

    void click(float x) {
        if (x < left || x > right || layout == null) { return; }
        int at = start + layout.hitTestChar((x - origin) / ratio, 0).getInsertionIndex();
        caret = anchor = boundaries.isBoundary(at) ? at : boundaries.following(at);
    }

    private float position(int index) {
        if (layout == null) { return 0; }
        int at = Math.clamp(index - start, 0, layout.getCharacterCount());
        return layout.getCaretInfo(TextHitInfo.leading(at))[0] * ratio;
    }

    /** Shape just the neighborhood of the caret, even after a long paste. Clip edge glyphs with their UVs. */
    void draw(VulkanUi.Layer ui, GlyphAtlas atlas, Font font, float x, float y, float width, float scale,
          int color, int edge, boolean focused) {
        ui.rectangle(x, y, width, 34 * scale, 0xff253034);
        ui.rectangle(x, y + 32 * scale, width, 2 * scale, edge);
        left = x + 8 * scale;
        right = x + width - 8 * scale;
        start = caret > 128 ? boundaries.preceding(caret - 127) : 0;
        int end = text.length() - caret > 128 ? boundaries.following(caret + 127) : text.length();
        // TextLayout and the glyph cache must never see a password. Preserve UTF-16 hit-test offsets.
        String shown = password ? "\u2022".repeat(end - start) : text.substring(start, end);
        var run = atlas.layout(font, shown);
        layout = shown.isEmpty() ? null : new TextLayout(shown, font, CONTEXT);
        ratio = layout == null || layout.getAdvance() <= 0 || run.width() <= 0 ? 1 : run.width() / layout.getAdvance();
        float span = right - left, cursor = position(caret);
        origin = left - Math.clamp(cursor - span * .5f, 0, Math.max(0, run.width() - span));
        if (focused && caret != anchor) {
            float other = Math.clamp(origin + position(anchor), left, right);
            ui.rectangle(Math.min(other, origin + cursor), y + 5 * scale, Math.abs(origin + cursor - other),
                  22 * scale, 0xff36665e);
        }
        run.draw(origin, y + 22 * scale, 1, color, (px, py, w, h, u0, v0, u1, v1, tint) -> {
            float a = Math.max(left, px), b = Math.min(right, px + w);
            if (a >= b) { return; }
            float du = (u1 - u0) / w;
            ui.quad(a, py, b - a, h, u0 + (a - px) * du, v0, u1 - (px + w - b) * du, v1, tint);
        });
        if (focused) { ui.rectangle(origin + cursor, y + 5 * scale, Math.max(1, scale), 22 * scale, color); }
    }
}
