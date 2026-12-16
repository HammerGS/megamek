/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.g2d.Batch;

/** Artwork that can rotate about a point inside its bounds, such as the dial and busy indicator. */
public interface TransformDrawable {
    void draw(Batch batch, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation);
}
