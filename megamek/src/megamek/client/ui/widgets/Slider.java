/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.Input.Buttons;
import com.badlogic.gdx.graphics.g2d.Batch;
import megamek.client.ui.widgets.ChangeListener.ChangeEvent;

/** Horizontal, stepped control used by the board settings, editor and lobby. */
public final class Slider extends Widget implements Disableable {
    public static final class SliderStyle {
        public Drawable background;
        public Drawable disabledBackground;
        public Drawable knob;
        public Drawable knobOver;
        public Drawable knobDown;
        public Drawable disabledKnob;
        public Drawable knobBefore;
        public Drawable disabledKnobBefore;

        public SliderStyle() {
        }

        public SliderStyle(Drawable track, Drawable thumb) {
            background = track;
            knob = thumb;
        }

        public SliderStyle(SliderStyle style) {
            this(style.background, style.knob);
            disabledBackground = style.disabledBackground;
            knobOver = style.knobOver;
            knobDown = style.knobDown;
            disabledKnob = style.disabledKnob;
            knobBefore = style.knobBefore;
            disabledKnobBefore = style.disabledKnobBefore;
        }
    }

    private float min;
    private float max;
    private final float step;
    private float value;
    private SliderStyle style;
    private boolean disabled;
    private boolean programmatic = true;
    private int pointer = -1;
    private boolean hover;

    public Slider(float min, float max, float step, Skin skin, String name) {
        this(min, max, step, skin.get(name, SliderStyle.class));
    }

    public Slider(float min, float max, float step, SliderStyle style) {
        this.min = min;
        this.max = max;
        this.step = step;
        value = min;
        this.style = style;
        setSize(getPrefWidth(), getPrefHeight());
        addListener(new Input());
    }

    public SliderStyle getStyle() { return style; }
    public float getMinValue() { return min; }
    public float getMaxValue() { return max; }
    public float getStepSize() { return step; }
    public float getValue() { return value; }
    public boolean isDragging() { return pointer != -1; }
    @Override public boolean isDisabled() { return disabled; }
    @Override public void setDisabled(boolean value) { disabled = value; }
    public void setProgrammaticChangeEvents(boolean enabled) { programmatic = enabled; }

    public void setStyle(SliderStyle value) {
        style = value;
        invalidateHierarchy();
    }

    public void setRange(float min, float max) {
        this.min = min;
        this.max = max;
        if (value < min || value > max) {
            setValue(value);
        }
    }

    public boolean setValue(float value) {
        return change(value, programmatic);
    }

    private boolean change(float proposed, boolean notify) {
        float next = Math.clamp(Math.round(proposed / step) * step, min, max);
        if (next == value) {
            return false;
        }
        float previous = value;
        value = next;
        if (notify && fire(new ChangeEvent())) {
            value = previous;
            return false;
        }
        return true;
    }

    @Override public float getPrefWidth() { return 140; }

    @Override
    public float getPrefHeight() {
        return Math.max(style.background.getMinHeight(), style.knob.getMinHeight());
    }

    private float travel(Drawable track) {
        return Math.max(0, getWidth() - track.getLeftWidth() - track.getRightWidth() - style.knob.getMinWidth());
    }

    private boolean slide(float x) {
        Drawable track = style.background;
        float dx = x - track.getLeftWidth() - style.knob.getMinWidth() / 2;
        float room = travel(track);
        float fraction = room == 0 ? 0 : dx / room;
        return change(min + (max - min) * fraction, true);
    }

    private Drawable thumb() {
        if (disabled && style.disabledKnob != null) { return style.disabledKnob; }
        if (isDragging() && style.knobDown != null) { return style.knobDown; }
        if (hover && style.knobOver != null) { return style.knobOver; }
        return style.knob;
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        var color = getColor();
        batch.setColor(color.r, color.g, color.b, color.a * parentAlpha);
        Drawable track = disabled && style.disabledBackground != null ? style.disabledBackground : style.background;
        Drawable fill = disabled && style.disabledKnobBefore != null ? style.disabledKnobBefore : style.knobBefore;
        Drawable thumb = thumb();
        float left = getX() + track.getLeftWidth();
        float mid = getY() + getHeight() / 2;
        float percent = max == min ? 0 : (value - min) / (max - min);
        float center = style.knob.getMinWidth() / 2 + travel(track) * percent;
        track.draw(batch, getX(), Math.round(mid - track.getMinHeight() / 2), Math.round(getWidth()),
              Math.round(track.getMinHeight()));
        if (fill != null) {
            fill.draw(batch, (float) Math.floor(left), (float) Math.floor(mid - fill.getMinHeight() / 2),
                  (float) Math.ceil(center), (float) Math.ceil(fill.getMinHeight()));
        }
        thumb.draw(batch, (float) Math.floor(left + center - thumb.getMinWidth() / 2),
              (float) Math.floor(mid - thumb.getMinHeight() / 2),
              (float) Math.ceil(thumb.getMinWidth()), (float) Math.ceil(thumb.getMinHeight()));
    }

    private final class Input extends InputListener {
        @Override
        public boolean touchDown(InputEvent event, float x, float y, int id, int button) {
            if (disabled || isDragging() || button != Buttons.LEFT) {
                return false;
            }
            pointer = id;
            slide(x);
            return true;
        }

        @Override
        public void touchDragged(InputEvent event, float x, float y, int id) {
            if (pointer == id && !disabled) {
                slide(x);
            }
        }

        @Override
        public void touchUp(InputEvent event, float x, float y, int id, int button) {
            if (pointer == id) {
                pointer = -1;
                // Even if the last move already snapped to this step, observers need a release to commit edits.
                if (disabled || event.isTouchFocusCancel() || !slide(x)) {
                    fire(new ChangeEvent());
                }
            }
        }

        @Override
        public void enter(InputEvent event, float x, float y, int pointer, Actor from) {
            if (pointer == -1) { hover = true; }
        }

        @Override
        public void exit(InputEvent event, float x, float y, int pointer, Actor to) {
            if (pointer == -1) { hover = false; }
        }
    }
}
