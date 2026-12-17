/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.Rectangle;

/**
 * A clipped list or strip. One axis scrolls, the other fits the viewport. Wheel and
 * keyboard commands move a target, while painting, picking and row culling share the
 * same pixel-aligned visible position. Vertical distances start at the top of the list.
 */
public final class ScrollPane extends WidgetGroup {
    public enum Axis { VERTICAL, HORIZONTAL, NONE }

    public static final class ScrollPaneStyle {
        public Drawable background;
        public Drawable vScroll;
        public Drawable vScrollKnob;
        public Drawable hScroll;
        public Drawable hScrollKnob;

        public ScrollPaneStyle() {
        }

        public ScrollPaneStyle(ScrollPaneStyle source) {
            background = source.background;
            vScroll = source.vScroll;
            vScrollKnob = source.vScrollKnob;
            hScroll = source.hScroll;
            hScrollKnob = source.hScrollKnob;
        }
    }

    private final Rectangle view = new Rectangle();
    private final Rectangle cull = new Rectangle();
    private final Rectangle bar = new Rectangle();
    private final Rectangle thumb = new Rectangle();
    private ScrollPaneStyle style;
    private Axis axis = Axis.VERTICAL;
    private boolean overlay;
    private boolean fade = true;
    private float barTime;
    private float limit;
    private float target;
    private float visible;
    private int dragging = -1;

    public ScrollPane(Actor content, Skin skin, String name) {
        style = skin.get(name, ScrollPaneStyle.class);
        setActor(content);
        addCaptureListener(new BarInput());
        addListener(new InputListener() {
            @Override
            public boolean scrolled(InputEvent event, float x, float y, float dx, float dy) {
                validate();
                if (limit == 0) {
                    return false;
                }
                float amount = isScrollX() && dx != 0 ? dx : dy;
                if (amount == 0) {
                    return false;
                }
                float page = pageSize();
                float step = Math.min(page, Math.max(.9f * page, .1f * limit) / 4);
                moveTo(target + amount * step);
                showBar();
                event.stop();
                return true;
            }
        });
    }

    public Actor getActor() { return hasChildren() ? getChild(0) : null; }
    public ScrollPaneStyle getStyle() { return style; }

    public void setActor(Actor content) {
        if (content != getActor()) {
            clearChildren();
            if (content != null) {
                addActor(content);
            }
        }
    }

    public void setStyle(ScrollPaneStyle style) {
        this.style = style;
        invalidateHierarchy();
    }

    public void setAxis(Axis axis) {
        if (this.axis != axis) {
            this.axis = axis;
            target = visible = limit = 0;
            invalidateHierarchy();
        }
    }

    public void setFadeScrollBars(boolean fade) {
        this.fade = fade;
    }

    public void setScrollbarsOnTop(boolean overlay) {
        this.overlay = overlay;
        invalidateHierarchy();
    }

    public boolean isScrollX() { return axis == Axis.HORIZONTAL && limit > 0; }
    public boolean isScrollY() { return axis == Axis.VERTICAL && limit > 0; }
    public boolean isDragging() { return dragging >= 0; }
    public float getScrollHeight() { return view.height; }
    public float getMaxY() { return isScrollY() ? limit : 0; }
    public float getScrollX() { return isScrollX() ? target : 0; }
    public float getScrollY() { return isScrollY() ? target : 0; }
    public float getVisualScrollY() { return isScrollY() ? visible : 0; }

    private float pageSize() {
        return axis == Axis.HORIZONTAL ? view.width : view.height;
    }

    private void moveTo(float amount) {
        target = Math.clamp(amount, 0, limit);
    }

    public void setScrollX(float amount) {
        if (axis == Axis.HORIZONTAL) {
            moveTo(amount);
        }
    }

    public void setScrollY(float amount) {
        if (axis == Axis.VERTICAL) {
            moveTo(amount);
        }
    }

    public void setScrollPercentY(float fraction) {
        setScrollY(fraction * limit);
    }

    public void updateVisualScroll() {
        visible = target;
        positionContent();
    }

    public void scrollTo(float x, float y, float width, float height) {
        scrollTo(x, y, width, height, false, false);
    }

    public void scrollTo(float x, float y, float width, float height, boolean centerX, boolean centerY) {
        validate();
        if (isScrollY()) {
            float top = limit + view.height - y;
            moveTo(centerY ? top + (height - view.height) / 2
                  : Math.min(top, Math.max(target, top + height - view.height)));
        } else if (isScrollX()) {
            moveTo(centerX ? x + (width - view.width) / 2
                  : target < x ? x : Math.min(target, x + width - view.width));
        }
    }

    @Override public float getMinWidth() { return 0; }
    @Override public float getMinHeight() { return 0; }

    public float getScrollBarWidth() {
        return isScrollY() ? Math.max(style.vScroll == null ? 0 : style.vScroll.getMinWidth(),
              style.vScrollKnob == null ? 0 : style.vScrollKnob.getMinWidth()) : 0;
    }

    private float barHeight() {
        return isScrollX() ? Math.max(style.hScroll == null ? 0 : style.hScroll.getMinHeight(),
              style.hScrollKnob == null ? 0 : style.hScrollKnob.getMinHeight()) : 0;
    }

    @Override
    public float getPrefWidth() {
        float width = Value.PREF_WIDTH.get(getActor());
        Drawable frame = style.background;
        if (frame != null) {
            width = Math.max(frame.getMinWidth(), width + frame.getLeftWidth() + frame.getRightWidth());
        }
        return width + getScrollBarWidth();
    }

    @Override
    public float getPrefHeight() {
        float height = Value.PREF_HEIGHT.get(getActor());
        Drawable frame = style.background;
        if (frame != null) {
            height = Math.max(frame.getMinHeight(), height + frame.getTopHeight() + frame.getBottomHeight());
        }
        return height + barHeight();
    }

    @Override
    public void layout() {
        Actor content = getActor();
        Drawable frame = style.background;
        float left = frame == null ? 0 : frame.getLeftWidth();
        float bottom = frame == null ? 0 : frame.getBottomHeight();
        float width = Math.max(0, getWidth() - left - (frame == null ? 0 : frame.getRightWidth()));
        float height = Math.max(0, getHeight() - bottom - (frame == null ? 0 : frame.getTopHeight()));
        view.set(left, bottom, width, height);
        limit = switch (axis) {
            case VERTICAL -> Math.max(0, Value.PREF_HEIGHT.get(content) - height);
            case HORIZONTAL -> Math.max(0, Value.PREF_WIDTH.get(content) - width);
            case NONE -> 0;
        };
        if (isScrollY()) {
            float strip = getScrollBarWidth();
            bar.set(left + width - strip, bottom, strip, height);
            if (!overlay) {
                view.width = Math.max(0, width - strip);
            }
        } else if (isScrollX()) {
            float strip = barHeight();
            bar.set(left, bottom, width, strip);
            if (!overlay) {
                view.y += strip;
                view.height = Math.max(0, height - strip);
            }
        } else {
            bar.set(0, 0, 0, 0);
        }
        target = Math.min(target, limit);
        visible = Math.min(visible, limit);
        if (content != null) {
            content.setSize(view.width + (isScrollX() ? limit : 0), view.height + getMaxY());
            positionContent();
            if (content instanceof Layout layout) {
                layout.validate();
            }
        }
    }

    private void positionContent() {
        Actor content = getActor();
        if (content == null) {
            return;
        }
        float left = isScrollX() ? (int) visible : 0;
        float bottom = isScrollY() ? (int) (limit - visible) : 0;
        content.setPosition(view.x - left, view.y - bottom);
        if (content instanceof Group group) {
            group.setCullingArea(cull.set(left, bottom, view.width, view.height));
        }
        Drawable grip = isScrollY() ? style.vScrollKnob : style.hScrollKnob;
        if (limit == 0 || grip == null) {
            thumb.set(0, 0, 0, 0);
            return;
        }
        float page = pageSize();
        float minimum = isScrollY() ? grip.getMinHeight() : grip.getMinWidth();
        float length = Math.min(page, Math.max(minimum, (int) (page * page / (page + limit))));
        float fraction = visible / limit;
        if (isScrollY()) {
            thumb.set(bar.x + bar.width - grip.getMinWidth(), bar.y + (int) ((1 - fraction) * (page - length)),
                  grip.getMinWidth(), length);
        } else {
            thumb.set(bar.x + (int) (fraction * (page - length)), bar.y, length, grip.getMinHeight());
        }
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        if (!isDragging()) {
            barTime = Math.max(0, barTime - delta);
        }
        if (visible != target) {
            float distance = target - visible;
            float step = Math.max(200, Math.abs(distance) * 7) * delta;
            visible = Math.abs(distance) <= step ? target : visible + Math.copySign(step, distance);
            positionContent();
        }
    }

    private void showBar() {
        barTime = 2;
    }

    private boolean barVisible() {
        return limit > 0 && (!fade || barTime > 0);
    }

    @Override
    public Actor hit(float x, float y, boolean touchableOnly) {
        if (!isVisible() || x < 0 || y < 0 || x >= getWidth() || y >= getHeight()) {
            return null;
        }
        validate();
        if ((barVisible() && bar.contains(x, y)) || !view.contains(x, y)) {
            return !touchableOnly || isTouchable() ? this : null;
        }
        return super.hit(x, y, touchableOnly);
    }

    @Override
    protected void drawChildren(Batch batch, float parentAlpha) {
        var color = getColor();
        float alpha = color.a * parentAlpha;
        if (style.background != null) {
            batch.setColor(color.r, color.g, color.b, alpha);
            style.background.draw(batch, 0, 0, getWidth(), getHeight());
        }
        Stage stage = getStage();
        if (stage != null && hasChildren() && stage.clip(view.x, view.y, view.width, view.height)) {
            try {
                super.drawChildren(batch, parentAlpha);
            } finally {
                stage.endClip();
            }
        }
        if (barVisible()) {
            float opacity = fade ? Math.min(1, barTime) : 1;
            batch.setColor(color.r, color.g, color.b, alpha * opacity);
            Drawable track = isScrollY() ? style.vScroll : style.hScroll;
            Drawable grip = isScrollY() ? style.vScrollKnob : style.hScrollKnob;
            if (track != null) {
                track.draw(batch, bar.x, bar.y, bar.width, bar.height);
            }
            if (grip != null) {
                grip.draw(batch, thumb.x, thumb.y, thumb.width, thumb.height);
            }
        }
    }

    private final class BarInput extends InputListener {
        private float offset;

        @Override
        public boolean mouseMoved(InputEvent event, float x, float y) {
            showBar();
            return false;
        }

        @Override
        public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
            if (limit == 0 || button != Input.Buttons.LEFT || isDragging()) {
                return false;
            }
            if (getStage() != null) {
                getStage().setScrollFocus(ScrollPane.this);
            }
            // A list can start auto-scrolling on a press and drag without a mouseMoved event.
            showBar();
            if (!bar.contains(x, y)) {
                return false;
            }
            event.stop();
            if (thumb.contains(x, y)) {
                dragging = pointer;
                offset = isScrollY() ? y - thumb.y : x - thumb.x;
            } else {
                boolean advance = isScrollY() ? y < thumb.y : x > thumb.x;
                moveTo(target + (advance ? pageSize() : -pageSize()));
            }
            return true;
        }

        @Override
        public void touchDragged(InputEvent event, float x, float y, int pointer) {
            if (pointer != dragging) {
                return;
            }
            float travel = pageSize() - (isScrollY() ? thumb.height : thumb.width);
            if (travel > 0) {
                float along = isScrollY() ? travel - (y - offset - bar.y) : x - offset - bar.x;
                moveTo(limit * along / travel);
                updateVisualScroll();
            }
        }

        @Override
        public void touchUp(InputEvent event, float x, float y, int pointer, int button) {
            if (pointer == dragging) {
                dragging = -1;
            }
        }
    }
}
