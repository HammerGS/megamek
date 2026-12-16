/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.graphics.g2d.Batch;
import megamek.client.ui.widgets.ChangeListener.ChangeEvent;

/** A clickable grid. Subclasses can override activation for command buttons with external state. */
public class Button extends Table implements Disableable {
    public static class ButtonStyle {
        public Drawable up;
        public Drawable down;
        public Drawable over;
        public Drawable focused;
        public Drawable checked;
        public Drawable checkedDown;
        public Drawable checkedOver;
        public Drawable disabled;

        public ButtonStyle() {
        }

        public ButtonStyle(ButtonStyle style) {
            up = style.up;
            down = style.down;
            over = style.over;
            focused = style.focused;
            checked = style.checked;
            checkedDown = style.checkedDown;
            checkedOver = style.checkedOver;
            disabled = style.disabled;
        }
    }

    private final ClickListener click = new ClickListener() {
        @Override
        public void clicked(InputEvent event, float x, float y) {
            if (!isDisabled()) {
                activate();
            }
        }
    };
    private ButtonStyle style;
    private boolean disabled;
    private boolean checked;
    private boolean programmatic = true;
    ButtonGroup<?> group;

    public Button(Skin skin, String name) {
        this(skin.get(name, ButtonStyle.class));
        setSkin(skin);
    }

    public Button(ButtonStyle style) {
        this.style = style;
        setTouchable(Touchable.enabled);
        addListener(click);
        setBackground(style.up);
        setSize(getPrefWidth(), getPrefHeight());
    }

    public ButtonStyle getStyle() { return style; }

    public void setStyle(ButtonStyle value) {
        style = value;
        setBackground(getBackgroundDrawable());
        invalidateHierarchy();
    }

    @Override public boolean isDisabled() { return disabled; }
    @Override public void setDisabled(boolean value) { disabled = value; }
    public boolean isChecked() { return checked; }
    public boolean isOver() { return click.isOver(); }
    public boolean isPressed() { return click.showPressed(); }
    public ButtonGroup<?> getButtonGroup() { return group; }
    public void setProgrammaticChangeEvents(boolean value) { programmatic = value; }

    public void setChecked(boolean value) {
        change(value, programmatic);
    }

    public void toggle() {
        setChecked(!isChecked());
    }

    protected void activate() {
        change(!checked, true);
    }

    private void change(boolean value, boolean notify) {
        if (checked == value) {
            return;
        }
        if (group == null) {
            applyChecked(value, notify);
        } else if (value) {
            group.select(this, notify);
        }
    }

    boolean applyChecked(boolean value, boolean notify) {
        boolean old = checked;
        checked = value;
        if (old != value && notify && fire(new ChangeEvent())) {
            checked = old;
            return false;
        }
        return true;
    }

    /** Text and artwork follow the same state precedence. A selected face survives ordinary hover. */
    protected final <T> T appearance(T up, T down, T over, T focused, T selected, T selectedDown,
          T selectedOver, T inactive) {
        if (isDisabled() && inactive != null) {
            return inactive;
        }
        if (isPressed()) {
            if (isChecked() && selectedDown != null) {
                return selectedDown;
            }
            if (down != null) {
                return down;
            }
        }
        if (isOver()) {
            if (isChecked() && selectedOver != null) {
                return selectedOver;
            }
            if (over != null && (!isChecked() || selected == null)) {
                return over;
            }
        }
        if (isChecked() && selected != null) {
            return selected;
        }
        return hasKeyboardFocus() && focused != null ? focused : up;
    }

    protected Drawable getBackgroundDrawable() {
        return appearance(style.up, style.down, style.over, style.focused, style.checked, style.checkedDown,
              style.checkedOver, style.disabled);
    }

    @Override public float getMinWidth() { return getPrefWidth(); }
    @Override public float getMinHeight() { return getPrefHeight(); }

    @Override
    public float getPrefWidth() {
        float width = super.getPrefWidth();
        if (style.up != null) { width = Math.max(width, style.up.getMinWidth()); }
        if (style.down != null) { width = Math.max(width, style.down.getMinWidth()); }
        if (style.checked != null) { width = Math.max(width, style.checked.getMinWidth()); }
        return width;
    }

    @Override
    public float getPrefHeight() {
        float height = super.getPrefHeight();
        if (style.up != null) { height = Math.max(height, style.up.getMinHeight()); }
        if (style.down != null) { height = Math.max(height, style.down.getMinHeight()); }
        if (style.checked != null) { height = Math.max(height, style.checked.getMinHeight()); }
        return height;
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        setBackground(getBackgroundDrawable());
        super.draw(batch, parentAlpha);
    }
}
