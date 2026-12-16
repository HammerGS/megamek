/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.g2d.Batch;

/** Two clipped panels sharing a draggable horizontal divider. The split is measured from the top. */
public final class SplitPane extends WidgetGroup {
    public record SplitPaneStyle(Drawable handle, Drawable active) {
        public SplitPaneStyle(Drawable handle) {
            this(handle, handle);
        }
    }

    private final Actor top;
    private final Actor bottom;
    private SplitPaneStyle style;
    private float minimum;
    private float maximum = 1;
    private float split = .5f;
    private boolean over;
    private int dragging = -1;

    public SplitPane(Actor top, Actor bottom, Skin skin, String name) {
        this.top = top;
        this.bottom = bottom;
        style = skin.get(name, SplitPaneStyle.class);
        addActor(top);
        addActor(bottom);
        addListener(new DividerInput());
    }

    public SplitPaneStyle getStyle() { return style; }
    public float getMaxSplitAmount() { return maximum; }
    public float getSplitAmount() { return split; }

    public void setStyle(SplitPaneStyle style) {
        this.style = style;
        invalidateHierarchy();
    }

    public void setMinSplitAmount(float value) {
        minimum = value;
        invalidate();
    }

    public void setMaxSplitAmount(float value) {
        maximum = value;
        invalidate();
    }

    public void setSplitAmount(float value) {
        split = value;
        invalidate();
    }

    @Override
    public float getPrefWidth() {
        return Math.max(Value.PREF_WIDTH.get(top), Value.PREF_WIDTH.get(bottom));
    }

    @Override
    public float getPrefHeight() {
        return Value.PREF_HEIGHT.get(top) + Value.PREF_HEIGHT.get(bottom) + style.handle.getMinHeight();
    }

    @Override
    public float getMinWidth() {
        return Math.max(Value.MIN_WIDTH.get(top), Value.MIN_WIDTH.get(bottom));
    }

    @Override
    public float getMinHeight() {
        return Value.MIN_HEIGHT.get(top) + Value.MIN_HEIGHT.get(bottom) + style.handle.getMinHeight();
    }

    @Override
    public void layout() {
        float room = Math.max(0, getHeight() - style.handle.getMinHeight());
        if (room > 0) {
            float low = Math.max(minimum, Math.min(1, Value.MIN_HEIGHT.get(top) / room));
            float high = Math.min(maximum, Math.max(0, 1 - Value.MIN_HEIGHT.get(bottom) / room));
            // If the minimum sizes conflict, share the shortfall equally.
            split = low <= high ? Math.clamp(split, low, high) : (low + high) * .5f;
        }
        float height = (int) (split * room);
        top.setBounds(0, getHeight() - height, getWidth(), height);
        bottom.setBounds(0, 0, getWidth(), room - height);
        for (Actor child : getChildren()) {
            if (child instanceof Layout layout) {
                layout.validate();
            }
        }
    }

    @Override
    protected void drawChildren(Batch batch, float parentAlpha) {
        var color = getColor();
        float alpha = parentAlpha * color.a;
        Stage stage = getStage();
        if (stage != null) {
            for (Actor child : getChildren()) {
                if (child.isVisible() && stage.clip(0, child.getY(), getWidth(), child.getHeight())) {
                    try {
                        child.draw(batch, alpha);
                    } finally {
                        stage.endClip();
                    }
                }
            }
        }
        batch.setColor(color.r, color.g, color.b, alpha);
        Drawable divider = over || dragging >= 0 ? style.active : style.handle;
        divider.draw(batch, 0, bottom.getHeight(), getWidth(), style.handle.getMinHeight());
    }

    private final class DividerInput extends InputListener {
        private float offset;

        private boolean onHandle(float x, float y) {
            return x >= 0 && x < getWidth() && y >= bottom.getHeight() && y < top.getY();
        }

        @Override
        public boolean mouseMoved(InputEvent event, float x, float y) {
            over = onHandle(x, y);
            return false;
        }

        @Override
        public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
            if (pointer == -1) {
                over = false;
            }
        }

        @Override
        public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
            if (button != Input.Buttons.LEFT || dragging >= 0 || !onHandle(x, y)) {
                return false;
            }
            dragging = pointer;
            offset = top.getY() - y;
            return true;
        }

        @Override
        public void touchDragged(InputEvent event, float x, float y, int pointer) {
            float room = getHeight() - style.handle.getMinHeight();
            if (pointer == dragging && room > 0) {
                setSplitAmount(Math.clamp((getHeight() - y - offset) / room, minimum, maximum));
            }
        }

        @Override
        public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
            if (dragging == pointer) {
                dragging = -1;
                over = !event.isTouchFocusCancel() && onHandle(x, y);
            }
        }
    }
}
