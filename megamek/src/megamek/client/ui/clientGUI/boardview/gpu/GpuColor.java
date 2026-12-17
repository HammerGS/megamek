/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Color;

/** Exact sRGB input/output boundaries; matches color-space.glsl. Alpha and material data are never transformed. */
final class GpuColor {
    private GpuColor() { }

    static float linear(float display) {
        float c = Math.max(0, display);
        return c <= .04045f ? c / 12.92f : (float) Math.pow((c + .055f) / 1.055f, 2.4);
    }

    static float display(float linear) {
        float c = Math.max(0, linear);
        return c <= .0031308f ? c * 12.92f : 1.055f * (float) Math.pow(c, 1 / 2.4) - .055f;
    }

    /** Quantize a filtered channel. Only the RGB channels of a colour texture need sRGB encoding. */
    static byte quantize(float value, boolean srgb) {
        return (byte) Math.round(Math.clamp(srgb ? display(value) : value, 0f, 1f) * 255);
    }

    static Color linear(Color display) {
        Color result = linear(display.r, display.g, display.b);
        result.a = display.a;
        return result;
    }

    /** A HUD colour as the board's renderers take it. */
    static Color gdx(megamek.client.ui.widgets.Color hud) {
        Color result = new Color();
        result.r = hud.r;
        result.g = hud.g;
        result.b = hud.b;
        result.a = hud.a;
        return result;
    }

    /** A board colour as the HUD takes it. */
    static megamek.client.ui.widgets.Color hud(Color board) {
        var result = new megamek.client.ui.widgets.Color();
        result.r = board.r;
        result.g = board.g;
        result.b = board.b;
        result.a = board.a;
        return result;
    }

    /** {@code color} at another opacity. */
    static Color alpha(Color color, float opacity) {
        return new Color(color.r, color.g, color.b, opacity);
    }

    static Color linear(float r, float g, float b) {
        Color result = new Color();
        result.r = linear(r);
        result.g = linear(g);
        result.b = linear(b);
        result.a = 1;
        return result;
    }
}
