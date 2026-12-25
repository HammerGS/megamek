/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.List;

import org.megamek.render.math.Color;
import org.megamek.render.math.Vector2;

/**
 * One node of the HUD. Geometry is relative to the parent's bottom left.
 * Listeners are immutable snapshots so a callback can change its own subscriptions.
 */
public class Actor {
    private Stage stage;
    private Group parent;
    private String name;
    private Object userObject;
    private boolean visible = true;
    boolean fillParent;
    boolean layoutDirty = true;
    private Touchable touchable = Touchable.enabled;
    private final Color color = new Color(Color.WHITE);
    private float x;
    private float y;
    private float width;
    private float height;
    private float originX;
    private float originY;
    private float scaleX = 1;
    private float scaleY = 1;
    private float rotation;
    private List<EventListener> listeners = List.of();
    private List<EventListener> captureListeners = List.of();
    private List<Action> actions = List.of();

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Object getUserObject() { return userObject; }
    public void setUserObject(Object value) { userObject = value; }
    public Stage getStage() { return stage; }
    protected void setStage(Stage value) { stage = value; }
    public Group getParent() { return parent; }
    void setParent(Group value) { parent = value; }
    public boolean hasParent() { return parent != null; }
    public boolean hasKeyboardFocus() { return stage != null && stage.getKeyboardFocus() == this; }
    public boolean isVisible() { return visible; }
    public void setVisible(boolean value) { visible = value; }
    public Touchable getTouchable() { return touchable; }
    public void setTouchable(Touchable value) { touchable = value; }
    public boolean isTouchable() { return touchable == Touchable.enabled; }
    public Color getColor() { return color; }
    public void setColor(Color value) { color.set(value); }
    public void setColor(float r, float g, float b, float a) { color.set(r, g, b, a); }

    public float getX() { return x; }
    public float getY() { return y; }
    public float getWidth() { return width; }
    public float getHeight() { return height; }
    public float getRight() { return x + width; }
    public float getTop() { return y + height; }
    public float getOriginX() { return originX; }
    public float getOriginY() { return originY; }
    public float getRotation() { return rotation; }
    public float getScaleX() { return scaleX; }
    public float getScaleY() { return scaleY; }

    public void setX(float value) { x = value; }
    public void setY(float value) { y = value; }
    public void setWidth(float value) { setSize(value, height); }
    public void setHeight(float value) { setSize(width, value); }
    public void setRotation(float degrees) { rotation = degrees; }
    public void setScale(float value) { scaleX = scaleY = value; }
    public void setScaleY(float value) { scaleY = value; }

    public void setOrigin(float x, float y) {
        originX = x;
        originY = y;
    }

    public void setOrigin(int align) {
        setOrigin(Align.isLeft(align) ? 0 : Align.isRight(align) ? width : width / 2,
              Align.isBottom(align) ? 0 : Align.isTop(align) ? height : height / 2);
    }

    public void moveBy(float dx, float dy) {
        x += dx;
        y += dy;
    }

    public void setPosition(float x, float y) {
        this.x = x;
        this.y = y;
    }

    public void setSize(float width, float height) {
        if (this.width != width || this.height != height) {
            this.width = width;
            this.height = height;
            sizeChanged();
        }
    }

    public void setBounds(float x, float y, float width, float height) {
        setPosition(x, y);
        setSize(width, height);
    }

    protected void sizeChanged() {
    }

    public boolean ascendantsVisible() {
        return visible && (parent == null || parent.ascendantsVisible());
    }

    public boolean isDescendantOf(Actor ancestor) {
        return this == ancestor || (parent != null && parent.isDescendantOf(ancestor));
    }

    public boolean isAscendantOf(Actor actor) {
        return actor != null && actor.isDescendantOf(this);
    }

    public <T extends Actor> T firstAscendant(Class<T> type) {
        for (Actor node = this; node != null; node = node.parent) {
            if (type.isInstance(node)) {
                return type.cast(node);
            }
        }
        return null;
    }

    public boolean remove() {
        return parent != null && parent.removeActor(this);
    }

    public int getZIndex() {
        return parent == null ? -1 : parent.getChildren().indexOf(this);
    }

    public boolean setZIndex(int index) {
        return parent != null && parent.reorder(this, index);
    }

    public void toFront() { setZIndex(Integer.MAX_VALUE); }
    public void toBack() { setZIndex(0); }

    public Actor hit(float x, float y, boolean touchableOnly) {
        return visible && (!touchableOnly || isTouchable())
              && x >= 0 && x < width && y >= 0 && y < height ? this : null;
    }

    Vector2 parentToLocal(Vector2 point) {
        point.sub(x, y);
        if (rotation != 0 || scaleX != 1 || scaleY != 1) {
            point.sub(originX, originY);
            if (rotation != 0) {
                point.rotateDeg(-rotation);
            }
            point.set(point.x / scaleX, point.y / scaleY).add(originX, originY);
        }
        return point;
    }

    public Vector2 localToAscendantCoordinates(Actor ancestor, Vector2 point) {
        for (Actor node = this; node != null && node != ancestor; node = node.parent) {
            if (node.rotation != 0 || node.scaleX != 1 || node.scaleY != 1) {
                point.sub(node.originX, node.originY).scl(node.scaleX, node.scaleY);
                if (node.rotation != 0) {
                    point.rotateDeg(node.rotation);
                }
                point.add(node.originX, node.originY);
            }
            point.add(node.x, node.y);
        }
        return point;
    }

    public Vector2 stageToLocalCoordinates(Vector2 point) {
        if (parent != null) {
            parent.stageToLocalCoordinates(point);
        }
        return parentToLocal(point);
    }

    public Vector2 localToStageCoordinates(Vector2 point) {
        return localToAscendantCoordinates(null, point);
    }

    public Vector2 localToActorCoordinates(Actor other, Vector2 point) {
        return other.stageToLocalCoordinates(localToStageCoordinates(point));
    }

    public Vector2 localToScreenCoordinates(Vector2 point) {
        return stage == null ? point : stage.stageToScreenCoordinates(localToStageCoordinates(point));
    }

    public void draw(Batch batch, float parentAlpha) {
    }

    protected boolean clipBegin() {
        return clipBegin(x, y, width, height);
    }

    /** Clip to a region in the same coordinates as this actor's bounds. Pair a successful call with clipEnd. */
    protected boolean clipBegin(float x, float y, float width, float height) {
        return stage != null && stage.clip(x, y, width, height);
    }

    protected void clipEnd() {
        stage.endClip();
    }

    public boolean fire(Event event) {
        return event.dispatch(this);
    }

    public List<EventListener> getListeners() { return listeners; }
    public List<EventListener> getCaptureListeners() { return captureListeners; }

    private static <T> List<T> with(List<T> original, T item) {
        if (original.isEmpty()) {
            return List.of(item);
        }
        var next = new ArrayList<>(original);
        next.add(item);
        return List.copyOf(next);
    }

    private static <T> List<T> without(List<T> original, T item) {
        if (!original.contains(item)) {
            return original;
        }
        var next = new ArrayList<>(original);
        next.remove(item);
        return List.copyOf(next);
    }

    public boolean addListener(EventListener listener) {
        if (listeners.contains(listener)) {
            return false;
        }
        listeners = with(listeners, listener);
        return true;
    }

    public boolean removeListener(EventListener listener) {
        var previous = listeners;
        listeners = without(listeners, listener);
        return listeners != previous;
    }

    public boolean addCaptureListener(EventListener listener) {
        if (captureListeners.contains(listener)) {
            return false;
        }
        captureListeners = with(captureListeners, listener);
        return true;
    }

    public boolean removeCaptureListener(EventListener listener) {
        var previous = captureListeners;
        captureListeners = without(captureListeners, listener);
        return captureListeners != previous;
    }

    public List<Action> getActions() { return actions; }
    public boolean hasActions() { return !actions.isEmpty(); }
    public void clearActions() { actions = List.of(); }
    public void addAction(Action action) { actions = with(actions, action); }
    public void removeAction(Action action) { actions = without(actions, action); }

    public void act(float delta) {
        if (!actions.isEmpty()) {
            for (Action action : actions) {
                if (actions.contains(action) && action.act(this, delta)) {
                    removeAction(action);
                }
            }
        }
    }

    @Override
    public String toString() {
        return name == null ? getClass().getSimpleName() : name;
    }
}
