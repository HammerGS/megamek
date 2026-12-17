/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static com.badlogic.gdx.graphics.GL20.GL_SCISSOR_TEST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.glutils.HdpiUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;
import megamek.client.ui.widgets.FocusListener.FocusEvent;
import megamek.client.ui.widgets.InputEvent.Type;

/**
 * A HUD tree, its input owners and the scale shared by drawing and picking. A stage covers its whole window:
 * screen positions count pixels from the top left, stage units from the bottom left.
 */
public class Stage extends InputAdapter implements Disposable {
    private record Capture(EventListener listener, Actor owner, Actor target, int pointer, int button) {
    }

    private static final class Pointer {
        int x;
        int y;
        Actor over;

        void move(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    private final Group root = new Group();
    private final Tooltips tooltips = new Tooltips(this);
    private final Batch batch;
    private final Host host;
    private final boolean ownsBatch;
    private final Matrix4 projection = new Matrix4();
    private int screenWidth;
    private int screenHeight;
    private float unitsPerPixel = 1;
    private final List<Capture> captures = new ArrayList<>();
    private final Pointer mouse = new Pointer();
    private final Map<Integer, Pointer> pointers = new HashMap<>();
    private final ArrayDeque<Rectangle> clips = new ArrayDeque<>();
    private Actor keyboardFocus;
    private Actor scrollFocus;

    public Stage(Host host) {
        this(new SpriteBatch(), host, true);
    }

    public Stage(Batch batch, Host host) {
        this(batch, host, false);
    }

    private Stage(Batch batch, Host host, boolean ownsBatch) {
        this.batch = batch;
        this.host = host;
        this.ownsBatch = ownsBatch;
        root.setStage(this);
        root.setTouchable(Touchable.childrenOnly);
        root.setTransform(false);
        resize(host.width(), host.height(), 1);
    }

    /** The window's size in the pixels of its pointer events, and the stage units one of them spans. */
    public void resize(int width, int height, float unitsPerPixel) {
        screenWidth = width;
        screenHeight = height;
        this.unitsPerPixel = unitsPerPixel;
        float w = getWidth();
        float h = getHeight();
        // A centred orthographic view moved to the lower left corner: the corner stays on a whole pixel.
        projection.setToOrtho(-w / 2, w / 2, -h / 2, h / 2, 0, 100).translate(-(w / 2), -(h / 2), 0);
    }

    public Batch getBatch() { return batch; }
    public Host host() { return host; }
    public int screenWidth() { return screenWidth; }
    public int screenHeight() { return screenHeight; }
    public float unitsPerPixel() { return unitsPerPixel; }
    public float getWidth() { return screenWidth * unitsPerPixel; }
    public float getHeight() { return screenHeight * unitsPerPixel; }
    public Group getRoot() { return root; }
    public Tooltips getTooltips() { return tooltips; }
    public List<Actor> getActors() { return root.getChildren(); }
    public void addActor(Actor actor) { root.addActor(actor); }
    public void addAction(Action action) { root.addAction(action); }
    public boolean addListener(EventListener listener) { return root.addListener(listener); }
    public boolean addCaptureListener(EventListener listener) { return root.addCaptureListener(listener); }
    public boolean removeListener(EventListener listener) { return root.removeListener(listener); }
    public boolean removeCaptureListener(EventListener listener) { return root.removeCaptureListener(listener); }

    public Vector2 stageToScreenCoordinates(Vector2 point) {
        return point.set(point.x / unitsPerPixel, screenHeight - point.y / unitsPerPixel);
    }

    public Vector2 screenToStageCoordinates(Vector2 point) {
        return point.set(point.x * unitsPerPixel, (screenHeight - point.y) * unitsPerPixel);
    }

    public void act(float delta) {
        // A popup can appear or disappear under a stationary pointer.
        hover(mouse, -1, true);
        if (!pointers.isEmpty()) {
            Map.copyOf(pointers).forEach((id, state) -> hover(state, id, true));
        }
        tooltips.act(delta);
        root.act(delta);
    }

    public void draw() {
        if (!root.isVisible()) {
            return;
        }
        batch.setProjectionMatrix(projection);
        batch.begin();
        try {
            root.draw(batch, 1);
        } finally {
            batch.end();
        }
    }

    public Actor hit(float x, float y, boolean touchable) {
        return root.hit(x, y, touchable);
    }

    private void hover(Pointer pointer, int id, boolean active) {
        var p = screenToStageCoordinates(new Vector2(pointer.x, pointer.y));
        Actor next = active ? hit(p.x, p.y, true) : null;
        Actor old = pointer.over;
        if (old == next) {
            return;
        }
        pointer.over = next;
        if (old != null) {
            var exit = new InputEvent(Type.exit, this).at(p.x, p.y, id, -1);
            exit.related = next;
            old.fire(exit);
        }
        if (next != null) {
            var enter = new InputEvent(Type.enter, this).at(p.x, p.y, id, -1);
            enter.related = old;
            next.fire(enter);
        }
    }

    private boolean dispatch(Actor target, InputEvent event) {
        (target == null ? root : target).fire(event);
        return event.isHandled();
    }

    @Override
    public boolean mouseMoved(int screenX, int screenY) {
        mouse.move(screenX, screenY);
        var p = screenToStageCoordinates(new Vector2(screenX, screenY));
        return dispatch(hit(p.x, p.y, true), new InputEvent(Type.mouseMoved, this).at(p.x, p.y, -1, -1));
    }

    @Override
    public boolean scrolled(float amountX, float amountY) {
        var p = screenToStageCoordinates(new Vector2(mouse.x, mouse.y));
        var event = new InputEvent(Type.scrolled, this).at(p.x, p.y, -1, -1);
        event.scrollX = amountX;
        event.scrollY = amountY;
        return dispatch(scrollFocus, event);
    }

    @Override
    public boolean touchDown(int screenX, int screenY, int pointer, int button) {
        pointers.computeIfAbsent(pointer, id -> new Pointer()).move(screenX, screenY);
        var p = screenToStageCoordinates(new Vector2(screenX, screenY));
        return dispatch(hit(p.x, p.y, true), new InputEvent(Type.touchDown, this).at(p.x, p.y, pointer, button));
    }

    void capture(InputEvent event, EventListener listener) {
        Actor owner = event.getListenerActor();
        if (owner.getStage() == this && event.getTarget().getStage() == this) {
            captures.add(new Capture(listener, owner, event.getTarget(), event.pointer, event.button));
        }
    }

    @Override
    public boolean touchDragged(int screenX, int screenY, int pointer) {
        mouse.move(screenX, screenY);
        Pointer state = pointers.get(pointer);
        if (state != null) {
            state.move(screenX, screenY);
        }
        return deliver(screenX, screenY, pointer, -1, false);
    }

    @Override
    public boolean touchUp(int screenX, int screenY, int pointer, int button) {
        Pointer state = pointers.remove(pointer);
        if (state != null) {
            state.move(screenX, screenY);
            hover(state, pointer, false);
        }
        return deliver(screenX, screenY, pointer, button, true);
    }

    private boolean deliver(int x, int y, int pointer, int button, boolean release) {
        if (captures.isEmpty()) {
            return false;
        }
        var p = screenToStageCoordinates(new Vector2(x, y));
        var event = new InputEvent(release ? Type.touchUp : Type.touchDragged, this).at(p.x, p.y, pointer, button);
        for (Capture capture : List.copyOf(captures)) {
            if (capture.pointer == pointer && (release ? capture.button == button && captures.remove(capture)
                  : captures.contains(capture))) {
                event.deliverCaptured(capture.target, capture.owner, capture.listener);
            }
        }
        return event.isHandled();
    }

    @Override
    public boolean touchCancelled(int screenX, int screenY, int pointer, int button) {
        Pointer state = pointers.remove(pointer);
        if (state != null) {
            hover(state, pointer, false);
        }
        return cancel(c -> c.pointer == pointer && c.button == button);
    }

    public void cancelTouchFocus() {
        cancel(c -> true);
    }

    public void cancelTouchFocus(Actor owner) {
        cancel(c -> c.owner == owner);
    }

    public void cancelTouchFocusExcept(EventListener listener, Actor owner) {
        cancel(c -> c.owner != owner || c.listener != listener);
    }

    private boolean cancel(Predicate<Capture> match) {
        boolean cancelled = false;
        for (Capture c : List.copyOf(captures)) {
            if (match.test(c) && captures.remove(c)) {
                var event = new InputEvent(Type.touchUp, this).at(Integer.MIN_VALUE, Integer.MIN_VALUE, c.pointer, c.button);
                event.cancelledPress = true;
                event.deliverCaptured(c.target, c.owner, c.listener);
                cancelled = true;
            }
        }
        return cancelled;
    }

    public Actor getKeyboardFocus() { return keyboardFocus; }
    public Actor getScrollFocus() { return scrollFocus; }
    public boolean setKeyboardFocus(Actor next) { return focus(true, next); }
    public boolean setScrollFocus(Actor next) { return focus(false, next); }

    private boolean focus(boolean keyboard, Actor next) {
        if (next != null && next.getStage() != this) {
            return false;
        }
        Actor old = keyboard ? keyboardFocus : scrollFocus;
        if (old == next) {
            return true;
        }
        if (old != null) {
            // A blur callback may remove the field or choose another focus owner.
            assignFocus(keyboard, null);
            boolean cancelled = old.fire(new FocusEvent(keyboard, false));
            Actor selected = keyboard ? keyboardFocus : scrollFocus;
            if (selected != null) {
                return selected == next;
            }
            if (cancelled && old.getStage() == this) {
                assignFocus(keyboard, old);
                return false;
            }
            if (next != null && next.getStage() != this) {
                return false;
            }
        }
        assignFocus(keyboard, next);
        if (next == null) {
            return true;
        }
        boolean cancelled = next.fire(new FocusEvent(keyboard, true));
        if ((keyboard ? keyboardFocus : scrollFocus) != next) {
            return false;
        }
        if (cancelled) {
            if (old != null && old.getStage() == this) {
                assignFocus(keyboard, old);
                old.fire(new FocusEvent(keyboard, true));
            } else {
                assignFocus(keyboard, null);
            }
            return false;
        }
        return true;
    }

    private void assignFocus(boolean keyboard, Actor next) {
        if (keyboard) {
            keyboardFocus = next;
        } else {
            scrollFocus = next;
        }
    }

    /** Detaching a parent must also retire its descendants' keyboard, wheel and pointer owners. */
    public void unfocus(Actor actor) {
        if (!captures.isEmpty()) {
            cancel(c -> actor.isAscendantOf(c.owner) || actor.isAscendantOf(c.target));
        }
        if (actor.isAscendantOf(keyboardFocus)) {
            setKeyboardFocus(null);
            // A blur handler can restore focus to a control outside the closing panel.
            if (actor.isAscendantOf(keyboardFocus)) {
                keyboardFocus = null;
            }
        }
        if (actor.isAscendantOf(scrollFocus)) {
            setScrollFocus(null);
            if (actor.isAscendantOf(scrollFocus)) {
                scrollFocus = null;
            }
        }
    }

    @Override
    public boolean keyDown(int keyCode) {
        var event = new InputEvent(Type.keyDown, this);
        event.keyCode = keyCode;
        return dispatch(keyboardFocus, event);
    }

    @Override
    public boolean keyUp(int keyCode) {
        var event = new InputEvent(Type.keyUp, this);
        event.keyCode = keyCode;
        return dispatch(keyboardFocus, event);
    }

    @Override
    public boolean keyTyped(char character) {
        var event = new InputEvent(Type.keyTyped, this);
        event.character = character;
        return dispatch(keyboardFocus, event);
    }

    public boolean isClipped() {
        return !clips.isEmpty();
    }

    boolean clip(float x, float y, float width, float height) {
        if (width <= 0 || height <= 0) {
            return false;
        }
        var matrix = batch.getTransformMatrix();
        var a = screen(new Vector3(x, y, 0).mul(matrix));
        var b = screen(new Vector3(x + width, y + height, 0).mul(matrix));
        var bounds = new Rectangle(Math.round(Math.min(a.x, b.x)), Math.round(Math.min(a.y, b.y)),
              Math.round(Math.abs(b.x - a.x)), Math.round(Math.abs(b.y - a.y)));
        if (!clips.isEmpty()) {
            var parent = clips.peek();
            float right = Math.min(bounds.x + bounds.width, parent.x + parent.width);
            float top = Math.min(bounds.y + bounds.height, parent.y + parent.height);
            bounds.x = Math.max(bounds.x, parent.x);
            bounds.y = Math.max(bounds.y, parent.y);
            bounds.width = right - bounds.x;
            bounds.height = top - bounds.y;
        }
        if (bounds.width < 1 || bounds.height < 1) {
            return false;
        }
        batch.flush();
        if (clips.isEmpty()) {
            Gdx.gl.glEnable(GL_SCISSOR_TEST);
        }
        clips.push(bounds);
        applyClip(bounds);
        return true;
    }

    void endClip() {
        batch.flush();
        clips.pop();
        if (clips.isEmpty()) {
            Gdx.gl.glDisable(GL_SCISSOR_TEST);
        } else {
            applyClip(clips.peek());
        }
    }

    /** Stage units to window pixels counted from the bottom left, as a scissor rectangle uses them. */
    private Vector3 screen(Vector3 point) {
        point.prj(projection);
        point.x = screenWidth * (point.x + 1) / 2;
        point.y = screenHeight * (point.y + 1) / 2;
        return point;
    }

    private void applyClip(Rectangle clip) {
        HdpiUtils.glScissor((int) clip.x, (int) clip.y, (int) clip.width, (int) clip.height);
    }

    @Override
    public void dispose() {
        tooltips.hide();
        cancelTouchFocus();
        root.clearActions();
        root.clearChildren();
        if (ownsBatch) {
            batch.dispose();
        }
    }
}
