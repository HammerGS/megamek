/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import org.megamek.render.math.Color;

/** Linear material colours and image bindings, available to both unit and terrain builders. */
final class ModelMaterial {
    final String id;
    final Color diffuse;
    Color emissive;
    final List<ModelTexture> textures = new ArrayList<>(4);

    ModelMaterial(String id, Color diffuse) {
        this.id = id;
        this.diffuse = diffuse;
    }

    String texture(int usage) {
        for (var texture : textures) {
            if (texture.usage == usage) { return texture.fileName; }
        }
        return null;
    }
}
