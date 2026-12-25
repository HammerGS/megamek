/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** A surface texture role and its image key. Embedded images share the same lookup as files. */
final class ModelTexture {
    static final int USAGE_DIFFUSE = 0;
    static final int USAGE_NORMAL = 1;
    static final int USAGE_AMBIENT = 2;
    static final int USAGE_EMISSIVE = 3;
    static final int USAGE_METALLIC_ROUGHNESS = 4;
    static final int USAGE_HEIGHT = 5;

    final int usage;
    final String fileName;

    ModelTexture(int usage, String fileName) {
        this.usage = usage;
        this.fileName = fileName;
    }
}
