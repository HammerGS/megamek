/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.utils.Align;

/** A button with a reusable caption. Composite buttons arrange that caption beside their own icons. */
public class TextButton extends Button {
    public static class TextButtonStyle extends ButtonStyle {
        public BitmapFont font;
        public Color fontColor;
        public Color downFontColor;
        public Color overFontColor;
        public Color checkedFontColor;
        public Color checkedDownFontColor;
        public Color checkedOverFontColor;
        public Color disabledFontColor;

        public TextButtonStyle() {
        }

        public TextButtonStyle(Drawable up, Drawable down, Drawable checked, BitmapFont font) {
            this.up = up;
            this.down = down;
            this.checked = checked;
            this.font = font;
        }

        public TextButtonStyle(TextButtonStyle style) {
            super(style);
            font = style.font;
            fontColor = copy(style.fontColor);
            downFontColor = copy(style.downFontColor);
            overFontColor = copy(style.overFontColor);
            checkedFontColor = copy(style.checkedFontColor);
            checkedDownFontColor = copy(style.checkedDownFontColor);
            checkedOverFontColor = copy(style.checkedOverFontColor);
            disabledFontColor = copy(style.disabledFontColor);
        }

        private static Color copy(Color color) {
            return color == null ? null : new Color(color);
        }
    }

    private final Label label;

    public TextButton(String text, Skin skin, String name) {
        this(text, skin.get(name, TextButtonStyle.class));
        setSkin(skin);
    }

    protected TextButton(String text, TextButtonStyle style) {
        super(style);
        label = new Label(text, new Label.LabelStyle(style.font, style.fontColor));
        label.setAlignment(Align.center);
        add(label).grow();
        setSize(getPrefWidth(), getPrefHeight());
    }

    public Label getLabel() { return label; }
    public Cell<Label> getLabelCell() { return getCell(label); }
    public String getText() { return label.getText(); }
    public void setText(String text) { label.setText(text); }

    @Override
    public TextButtonStyle getStyle() {
        return (TextButtonStyle) super.getStyle();
    }

    @Override
    public void setStyle(ButtonStyle style) {
        super.setStyle(style);
        label.setStyle(new Label.LabelStyle(getStyle().font, getStyle().fontColor));
    }

    protected Color getFontColor() {
        var style = getStyle();
        return appearance(style.fontColor, style.downFontColor, style.overFontColor, null, style.checkedFontColor,
              style.checkedDownFontColor, style.checkedOverFontColor, style.disabledFontColor);
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        label.getStyle().fontColor = getFontColor();
        super.draw(batch, parentAlpha);
    }
}
