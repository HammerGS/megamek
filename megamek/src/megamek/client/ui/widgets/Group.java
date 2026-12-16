/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;

/** Ordered children. The last child is drawn last and tested first for input. */
public class Group extends Actor {
    private final List<Actor> children = new ArrayList<>();
    private final List<Actor> view = Collections.unmodifiableList(children);
    private final Vector2 point = new Vector2();
    private List<Actor> snapshot;
    private Rectangle cullingArea;
    private boolean transform = true;
    private Matrix4 previous;
    private Matrix4 local;

    public List<Actor> getChildren() { return view; }
    public boolean hasChildren() { return !children.isEmpty(); }
    public Actor getChild(int index) { return children.get(index); }
    public Rectangle getCullingArea() { return cullingArea; }
    public void setCullingArea(Rectangle area) { cullingArea = area; }
    public boolean isTransform() { return transform; }
    public void setTransform(boolean value) { transform = value; }

    // Stage, update and paint callbacks may change the tree. Share a single stable
    // traversal order until membership or z-order actually changes.
    private List<Actor> order() {
        if (snapshot == null) {
            snapshot = List.copyOf(children);
        }
        return snapshot;
    }

    @Override
    protected void setStage(Stage stage) {
        super.setStage(stage);
        for (Actor child : order()) {
            if (child.getParent() == this) {
                child.setStage(stage);
            }
        }
    }

    public void addActor(Actor actor) {
        addActorAt(children.size(), actor);
    }

    public void addActorAt(int index, Actor actor) {
        if (actor.getParent() == this) {
            return;
        }
        if (isDescendantOf(actor)) {
            throw new IllegalArgumentException("An actor cannot contain itself");
        }
        if (actor.hasParent()) {
            actor.getParent().removeActor(actor, getStage() != actor.getStage());
        }
        children.add(Math.min(index, children.size()), actor);
        snapshot = null;
        actor.setParent(this);
        actor.setStage(getStage());
        childrenChanged();
    }

    public boolean removeActor(Actor actor) {
        return removeActor(actor, true);
    }

    protected boolean removeActor(Actor actor, boolean unfocus) {
        if (actor == null || !children.remove(actor)) {
            return false;
        }
        snapshot = null;
        if (unfocus && getStage() != null) {
            getStage().unfocus(actor);
        }
        actor.setParent(null);
        actor.setStage(null);
        childrenChanged();
        return true;
    }

    public void clearChildren() {
        if (children.isEmpty()) {
            return;
        }
        var removed = order();
        children.clear();
        snapshot = null;
        for (Actor actor : removed) {
            if (getStage() != null) {
                getStage().unfocus(actor);
            }
            actor.setParent(null);
            actor.setStage(null);
        }
        childrenChanged();
    }

    protected void childrenChanged() {
    }

    boolean reorder(Actor actor, int index) {
        int at = children.indexOf(actor);
        int next = Math.clamp(index, 0, children.size() - 1);
        if (at == next) {
            return false;
        }
        children.remove(at);
        children.add(next, actor);
        snapshot = null;
        return true;
    }

    @SuppressWarnings("unchecked")
    public <T extends Actor> T findActor(String name) {
        for (Actor child : children) {
            if (name.equals(child.getName())) {
                return (T) child;
            }
        }
        for (Actor child : children) {
            if (child instanceof Group group) {
                T match = group.findActor(name);
                if (match != null) {
                    return match;
                }
            }
        }
        return null;
    }

    @Override
    public Actor hit(float x, float y, boolean touchableOnly) {
        if (!isVisible() || (touchableOnly && getTouchable() == Touchable.disabled)) {
            return null;
        }
        var nodes = order();
        for (int i = nodes.size() - 1; i >= 0; i--) {
            Actor node = nodes.get(i);
            if (node.isVisible()) {
                node.parentToLocal(point.set(x, y));
                Actor target = node.hit(point.x, point.y, touchableOnly);
                if (target != null) {
                    return target;
                }
            }
        }
        return super.hit(x, y, touchableOnly);
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        for (Actor actor : order()) {
            if (actor.getParent() == this) {
                actor.act(delta);
            }
        }
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        if (transform) {
            pushTransform(batch);
            try {
                drawChildren(batch, parentAlpha);
            } finally {
                popTransform(batch);
            }
        } else {
            drawChildren(batch, parentAlpha);
        }
    }

    protected final void pushTransform(Batch batch) {
        if (previous == null) {
            previous = new Matrix4();
            local = new Matrix4();
        }
        previous.set(batch.getTransformMatrix());
        local.set(previous).translate(getX() + getOriginX(), getY() + getOriginY(), 0);
        if (getRotation() != 0) {
            local.rotate(0, 0, 1, getRotation());
        }
        local.scale(getScaleX(), getScaleY(), 1).translate(-getOriginX(), -getOriginY(), 0);
        batch.setTransformMatrix(local);
    }

    protected final void popTransform(Batch batch) {
        batch.setTransformMatrix(previous);
    }

    protected void drawChildren(Batch batch, float parentAlpha) {
        float alpha = getColor().a * parentAlpha;
        // Flat groups keep the batch open across siblings by translating the drawing
        // coordinates. A transformed group has already set the batch matrix.
        float dx = transform ? 0 : getX();
        float dy = transform ? 0 : getY();
        boolean translate = dx != 0 || dy != 0;
        if (translate) {
            setPosition(0, 0);
        }
        try {
            for (Actor child : order()) {
                if (!child.isVisible() || child.getParent() != this || outside(child)) {
                    continue;
                }
                if (translate) {
                    float x = child.getX();
                    float y = child.getY();
                    child.setPosition(x + dx, y + dy);
                    try {
                        child.draw(batch, alpha);
                    } finally {
                        child.setPosition(x, y);
                    }
                } else {
                    child.draw(batch, alpha);
                }
            }
        } finally {
            if (translate) {
                setPosition(dx, dy);
            }
        }
    }

    private boolean outside(Actor child) {
        return cullingArea != null && (child.getRight() < cullingArea.x || child.getTop() < cullingArea.y
              || child.getX() > cullingArea.x + cullingArea.width || child.getY() > cullingArea.y + cullingArea.height);
    }
}
