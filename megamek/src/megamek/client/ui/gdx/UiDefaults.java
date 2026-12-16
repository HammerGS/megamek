/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.graphics.Color;
import megamek.client.ui.design.HudPalette;

/** Scene2D colours available without a graphics context. */
public final class UiDefaults {
    public static final Color TEXT = color(HudPalette.TEXT);
    public static final Color MUTED = color(HudPalette.MUTED);
    public static final Color PANEL = color(HudPalette.PANEL);
    public static final Color LINE = color(HudPalette.LINE);
    public static final Color RAIL = color(HudPalette.RAIL);
    public static final Color CORNER = color(HudPalette.CORNER);
    public static final Color ACCENT = color(HudPalette.ACCENT);
    public static final Color QUIET = color(HudPalette.QUIET);
    public static final Color HOVER = color(HudPalette.HOVER);
    public static final Color AMBER = color(HudPalette.AMBER);
    public static final Color MINT = color(HudPalette.MINT);
    public static final Color TRACK = color(HudPalette.TRACK);

    private UiDefaults() { }

    public static Color color(int argb) { return new Color(Integer.rotateLeft(argb, 8)); }

    public static Color alpha(Color token, float opacity) {
        return new Color(token.r, token.g, token.b, opacity);
    }

    static Color rgba(int red, int green, int blue, float alpha) {
        return new Color(red / 255f, green / 255f, blue / 255f, alpha);
    }
}
