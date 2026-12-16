/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.g2d.Batch;

/** Layout container. Picking and painting observe the same validated child bounds. */
public non-sealed class WidgetGroup extends Group implements Layout {
    @Override
    protected void childrenChanged() {
        invalidateHierarchy();
    }

    @Override
    protected void sizeChanged() {
        invalidate();
    }

    @Override
    public Actor hit(float x, float y, boolean touchableOnly) {
        validate();
        return super.hit(x, y, touchableOnly);
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        validate();
        super.draw(batch, parentAlpha);
    }
}
