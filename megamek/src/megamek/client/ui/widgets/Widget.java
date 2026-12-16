/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.g2d.Batch;

/** A leaf with an intrinsic size. Custom controls can paint directly after validation. */
public non-sealed class Widget extends Actor implements Layout {
    @Override
    protected void sizeChanged() {
        invalidate();
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        validate();
    }
}
