/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.Objects;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.utils.Align;

/**
 * A HUD caption. Measurement uses the full text so an ellipsized caption can grow
 * back to its natural width. The face draws the retained lines at the display scale.
 */
public class Label extends Widget {
    public static class LabelStyle {
        public UiFont font;
        public Color fontColor;
        public Drawable background;

        public LabelStyle(UiFont font, Color color) {
            this.font = font;
            fontColor = color;
        }

        public LabelStyle(LabelStyle source) {
            this(source.font, source.fontColor == null ? null : new Color(source.fontColor));
            background = source.background;
        }
    }

    private TextLayout glyphs;
    private float inkX, inkY;
    private final Color tint = new Color();
    private LabelStyle style;
    private String text;
    private int alignment = Align.left;
    private boolean wrap;
    private boolean ellipsis;
    private float scale;
    private boolean measured;
    private float preferredWidth;
    private float preferredHeight;
    private float lastHeight;

    public Label(CharSequence text, Skin skin, String name) {
        this(text, skin.get(name, LabelStyle.class));
    }

    public Label(CharSequence text, LabelStyle style) {
        this.text = Objects.toString(text, "");
        setStyle(style);
        if (!this.text.isEmpty()) {
            setSize(getPrefWidth(), getPrefHeight());
        }
    }

    public LabelStyle getStyle() { return style; }
    public String getText() { return text; }
    public TextLayout getTextLayout() { validate(); return glyphs; }
    public boolean getWrap() { return wrap; }
    public float getFontScaleX() { return scale == 0 ? 1 : scale; }
    public float getFontScaleY() { return getFontScaleX(); }

    public void setStyle(LabelStyle value) {
        style = value;
        invalidateHierarchy();
    }

    public boolean textEquals(CharSequence value) {
        return value != null && text.contentEquals(value);
    }

    public void setText(CharSequence value) {
        if (!textEquals(value)) {
            text = Objects.toString(value, "");
            invalidateHierarchy();
        }
    }

    public void setFontScale(float factor) {
        if (scale != factor) {
            scale = factor;
            invalidateHierarchy();
        }
    }

    public void setAlignment(int value) {
        if (alignment != value) {
            alignment = value;
            invalidate();
        }
    }

    public void setWrap(boolean value) {
        if (wrap != value) {
            wrap = value;
            invalidateHierarchy();
        }
    }

    public void setEllipsis(boolean value) {
        if (value != ellipsis) {
            ellipsis = value;
            invalidateHierarchy();
        }
    }

    @Override
    public void invalidate() {
        measured = false;
        super.invalidate();
    }

    @Override
    public float getPrefWidth() {
        if (wrap) {
            return 0;
        }
        measure();
        return preferredWidth;
    }

    @Override
    public float getPrefHeight() {
        measure();
        return preferredHeight;
    }

    private void measure() {
        if (!measured) {
            typeset(false);
            measured = true;
        }
    }

    @Override
    public void layout() {
        if (wrap && !ellipsis) {
            float height = getPrefHeight();
            if (height != lastHeight) {
                lastHeight = height;
                if (getParent() instanceof Layout parent) {
                    parent.invalidateHierarchy();
                }
            }
        }
        typeset(true);
    }

    private void typeset(boolean paint) {
        UiFont font = style.font;
        float units = scale == 0 ? font.scale() : scale;
        Drawable art = style.background;
        float padX = art == null ? 0 : art.getLeftWidth() + art.getRightWidth();
        float padY = art == null ? 0 : art.getTopHeight() + art.getBottomHeight();
        float width = getWidth() - padX;
        boolean reflow = wrap && !ellipsis;
        if (!paint) {
            var full = font.layout(text, 0, text.length(), units, width, Align.left, reflow, false);
            preferredWidth = full.width() + padX;
            preferredHeight = full.height() - 2 * font.descent * units + padY;
            if (art != null) {
                preferredWidth = Math.max(preferredWidth, art.getMinWidth());
                preferredHeight = Math.max(preferredHeight, art.getMinHeight());
            }
            return;
        }
        inkX = art == null ? 0 : art.getLeftWidth();
        inkY = art == null ? 0 : art.getBottomHeight();
        float height = getHeight() - padY;
        if (reflow || text.indexOf('\n') >= 0) {
            var block = font.layout(text, 0, text.length(), units, width, Align.left, reflow, ellipsis);
            if (!Align.isLeft(alignment)) {
                inkX += (width - block.width()) * (Align.isRight(alignment) ? 1 : .5f);
            }
            width = block.width();
        }
        glyphs = font.layout(text, 0, text.length(), units, width, alignment, reflow, ellipsis);
        if (Align.isTop(alignment)) {
            inkY += height + font.descent * units;
        } else if (Align.isBottom(alignment)) {
            inkY += glyphs.height() - font.descent * units;
        } else {
            inkY += (height + glyphs.height()) / 2;
        }
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        validate();
        tint.set(getColor());
        tint.a *= parentAlpha;
        if (style.background != null) {
            batch.setColor(tint);
            style.background.draw(batch, getX(), getY(), getWidth(), getHeight());
        }
        if (style.fontColor != null) {
            tint.mul(style.fontColor);
        }
        style.font.draw(batch, glyphs, getX() + inkX, getY() + inkY, tint);
    }
}
