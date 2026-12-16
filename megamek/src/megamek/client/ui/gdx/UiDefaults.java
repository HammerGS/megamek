/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import java.util.Locale;

import com.badlogic.gdx.graphics.Color;

/** Shared card colours and typography. Loading these values needs neither a graphics context nor FreeType. */
public final class UiDefaults {
    public static final Color TEXT = Color.valueOf("F1F4F0");
    public static final Color MUTED = Color.valueOf("9AA6A3");
    public static final Color PANEL = rgba(18, 24, 26, .92f);
    public static final Color LINE = rgba(255, 255, 255, .08f);
    public static final String ROBOTO = "Roboto/Roboto-VariableFont_wdth,wght.ttf";

    private UiDefaults() { }

    public static Color alpha(Color token, float opacity) {
        return new Color(token.r, token.g, token.b, opacity);
    }

    static Color rgba(int red, int green, int blue, float alpha) {
        return new Color(red / 255f, green / 255f, blue / 255f, alpha);
    }

    public static String upper(String text) { return text.toUpperCase(Locale.ROOT); }
}
