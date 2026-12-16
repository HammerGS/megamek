/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** A window's shipped faces. Loading by file keeps the HUD independent of installed system fonts. */
public final class HudFonts {
    private final File directory;
    private final Map<String, Font> faces = new HashMap<>();

    public HudFonts(File directory) {
        this.directory = directory;
    }

    public Font face(String path) {
        return faces.computeIfAbsent(path, this::read);
    }

    private Font read(String path) {
        File file = new File(directory, path);
        try {
            return Font.createFont(Font.TRUETYPE_FONT, file);
        } catch (FontFormatException | IOException ex) {
            throw new IllegalStateException("Cannot load HUD font " + file, ex);
        }
    }
}
