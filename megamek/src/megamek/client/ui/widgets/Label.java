/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.Objects;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.BitmapFontCache;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.utils.Align;

/**
 * A HUD caption. Measurement uses the full text so an ellipsized caption can grow
 * back to its natural width. Painting uses the theme font's pixel-snapped cache.
 */
public class Label extends Widget {
    public static class LabelStyle {
        public BitmapFont font;
        public Color fontColor;
        public Drawable background;

        public LabelStyle(BitmapFont font, Color color) {
            this.font = font;
            fontColor = color;
        }

        public LabelStyle(LabelStyle source) {
            this(source.font, source.fontColor == null ? null : new Color(source.fontColor));
            background = source.background;
        }
    }

    private final GlyphLayout glyphs = new GlyphLayout();
    private final Color tint = new Color();
    private LabelStyle style;
    private BitmapFontCache cache;
    private String text;
    private int alignment = Align.left;
    private boolean wrap;
    private String ellipsis;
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
    public GlyphLayout getGlyphLayout() { return glyphs; }
    public boolean getWrap() { return wrap; }
    public float getFontScaleX() { return scale == 0 ? 1 : scale; }
    public float getFontScaleY() { return getFontScaleX(); }

    public void setStyle(LabelStyle value) {
        style = value;
        cache = value.font.newFontCache();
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
        if (value != (ellipsis != null)) {
            ellipsis = value ? "..." : null;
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
        if (wrap && ellipsis == null) {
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
        BitmapFont font = style.font;
        var data = font.getData();
        float previousX = data.scaleX;
        float previousY = data.scaleY;
        if (scale != 0) {
            data.setScale(scale);
        }
        try {
            Drawable art = style.background;
            float padX = art == null ? 0 : art.getLeftWidth() + art.getRightWidth();
            float padY = art == null ? 0 : art.getTopHeight() + art.getBottomHeight();
            float width = getWidth() - padX;
            boolean reflow = wrap && ellipsis == null;
            if (!paint) {
                var measure = new GlyphLayout();
                measure.setText(font, text, Color.WHITE, reflow ? width : 0, Align.left, reflow);
                preferredWidth = measure.width + padX;
                preferredHeight = measure.height - 2 * font.getDescent() + padY;
                measure.reset();
                if (art != null) {
                    preferredWidth = Math.max(preferredWidth, art.getMinWidth());
                    preferredHeight = Math.max(preferredHeight, art.getMinHeight());
                }
                return;
            }
            float x = art == null ? 0 : art.getLeftWidth();
            float y = art == null ? 0 : art.getBottomHeight();
            float height = getHeight() - padY;
            float ink = font.getCapHeight();
            if (reflow || text.indexOf('\n') >= 0) {
                glyphs.setText(font, text, 0, text.length(), Color.WHITE, width, Align.left, reflow, ellipsis);
                ink = glyphs.height;
                if (!Align.isLeft(alignment)) {
                    x += (width - glyphs.width) * (Align.isRight(alignment) ? 1 : .5f);
                }
                width = glyphs.width;
            }
            if (Align.isTop(alignment)) {
                y += height + font.getDescent();
            } else if (Align.isBottom(alignment)) {
                y += ink - font.getDescent();
            } else {
                y += (height + ink) / 2;
            }
            glyphs.setText(font, text, 0, text.length(), Color.WHITE, width, alignment, reflow, ellipsis);
            cache.setText(glyphs, x, y);
        } finally {
            // The type scale is shared. A local caption size must never leak to the next widget.
            if (scale != 0) {
                data.setScale(previousX, previousY);
            }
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
        cache.tint(tint);
        cache.setPosition(getX(), getY());
        cache.draw(batch);
    }
}
