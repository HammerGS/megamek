/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import java.util.Locale;

import com.badlogic.gdx.graphics.Color;
import megamek.client.ui.design.HudFonts;
import megamek.client.ui.design.HudPalette;

/** Shared card colours and typography available without a graphics context. */
public final class UiDefaults {
    public static final Color TEXT = new Color(Integer.rotateLeft(HudPalette.TEXT, 8));
    public static final Color MUTED = new Color(Integer.rotateLeft(HudPalette.MUTED, 8));
    public static final Color PANEL = new Color(Integer.rotateLeft(HudPalette.PANEL, 8));
    public static final Color LINE = new Color(Integer.rotateLeft(HudPalette.LINE, 8));
    public static final String ROBOTO = HudFonts.Face.REGULAR.path;

    private UiDefaults() { }

    public static Color alpha(Color token, float opacity) {
        return new Color(token.r, token.g, token.b, opacity);
    }

    static Color rgba(int red, int green, int blue, float alpha) {
        return new Color(red / 255f, green / 255f, blue / 255f, alpha);
    }

    public static String upper(String text) { return text.toUpperCase(Locale.ROOT); }
}
