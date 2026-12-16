/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Scaling;

/** Text with a fixed-size check mark. */
public final class CheckBox extends TextButton {
    public static final class CheckBoxStyle extends TextButtonStyle {
        private final Drawable off;
        private final Drawable on;

        public CheckBoxStyle(Drawable off, Drawable on, BitmapFont font, Color color) {
            this.off = off;
            this.on = on;
            this.font = font;
            fontColor = color;
        }
    }

    private final Image image;

    public CheckBox(String text, Skin skin, String name) {
        super(text, skin.get(name, CheckBoxStyle.class));
        setSkin(skin);
        clearChildren();
        image = new Image(getStyle().off, Scaling.none);
        getLabel().setAlignment(Align.left);
        add(image);
        add(getLabel());
        setSize(getPrefWidth(), getPrefHeight());
    }

    @Override public CheckBoxStyle getStyle() { return (CheckBoxStyle) super.getStyle(); }
    public Image getImage() { return image; }
    public Cell<Image> getImageCell() { return getCell(image); }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        image.setDrawable(isChecked() ? getStyle().on : getStyle().off);
        super.draw(batch, parentAlpha);
    }
}
