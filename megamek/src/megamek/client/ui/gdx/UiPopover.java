/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.math.MathUtils;
import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Touchable;
import megamek.client.ui.widgets.Value;
import megamek.client.ui.widgets.Vector2;

/**
 * A popover (.panel.pop with its .hd): the opaque frame, at least 240 units wide, with an optional header of an
 * upper-case title over a muted subtitle, and its content. It opens at a point or above an anchor and stays 10
 * units inside its parent; a content taller than that scrolls. While open it gives its content the
 * stage's keyboard focus, and any press outside it closes it, as {@link #cancel} does; a press on the control it was
 * {@link #openedFrom opened from} does nothing else. Its view adds it to a layer
 * once; it starts closed. As in a desktop menu, it can open another popover as a submenu beside one of its items
 * ({@link #cascade}): the chain stays open while presses land in it.
 */
public final class UiPopover extends Table {
    private static final float MIN_WIDTH = 240;
    /** The prototype keeps a popover this far inside the window. */
    private static final float MARGIN = 10;
    /** A popover opened above its anchor ends this far above the anchor's top. */
    private static final float ABOVE = 8;
    /** A submenu's frame lies over its menu's 2-unit side border, as a desktop submenu touches its menu. */
    private static final float OVERLAP = 2;
    /** A submenu without a header opens this far above its item's top, so its first row is level with the item. */
    private static final float FIRST_ROW = 8;
    /** The title's line: 13 units at the face's normal line height, Roboto's 2400/2048 em (.pop .hd b). */
    private static final float TITLE_LINE = 13 * 2400 / 2048f;
    /** The subtitle's line: the 13-unit body text at its 1.35 line height (.pop .hd span sits on that line). */
    private static final float BODY_LINE = 13 * 1.35f;
    private final Table head = new Table();
    private final Label title;
    private final Label subtitle;
    private final Image headRule;
    private final ScrollPane scroll;
    private final Cell<Table> headCell;
    private final Cell<Image> headRuleCell;
    private final Runnable dismissed;
    private final boolean token;
    private Actor anchor;
    private float anchoredWidth;
    /** The control that opened it, such as a drop-down's face, or null. */
    private Actor face;
    /**
     * Closes the popover on a press outside it and its submenus; on the stage's root while the popover is open. A press
     * on its {@link #openedFrom face} goes no further, so its release does not open the popover again.
     */
    private final InputListener outside = new InputListener() {
        @Override
        public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
            Actor target = event.getTarget();
            if (holds(target) || anchor != null && target.isDescendantOf(anchor)) {
                return false;
            }
            boolean onFace = face != null && target.isDescendantOf(face);
            cancel();
            if (onFace) {
                event.stop();
            }
            // Handled, neither that press nor its release reaches the board below.
            return onFace;
        }
    };
    /** The submenu last opened beside one of its items; open or closed. */
    private UiPopover submenu;
    /** The item whose submenu shows, pressed meanwhile, as a desktop menu keeps it lit. */
    private UiButton opener;
    /** The popover this one last opened beside as a submenu. */
    private UiPopover owner;
    /** Where it opened in its parent: its left edge, and its top, or its bottom when it opened above an anchor. */
    private float left;
    private float edge;
    private boolean above;

    /** A closed popover in the kit's style, without header or content. */
    public UiPopover(UiKit kit) {
        this(kit, () -> { });
    }

    /** Runs {@code dismissed} after closing and releasing its input listeners and focus. */
    public UiPopover(UiKit kit, Runnable dismissed) {
        this(kit, dismissed, null);
    }

    /**
     * A popover in hud-v3's {@code panel-pop} look, or with {@code style} {@link UiTheme#TOKEN} in the Token v0 look:
     * the {@code token-popup} frame, and a header with a body.strong title over text.secondary detail and a
     * border.subtle divider.
     */
    public UiPopover(UiKit kit, Runnable dismissed, String style) {
        this.dismissed = dismissed;
        token = UiTheme.TOKEN.equals(style);
        if (token) {
            setBackground(kit.skin.getDrawable("token-popup"));
        } else {
            setBackground(kit.skin.getDrawable("panel-pop"));
            // The 2-unit rails and the popover's own 6 above and below; the side borders are 2 transparent units.
            pad(8, 2, 8, 2);
        }
        top();
        // Fractional line heights add up as in the prototype's CSS; the frame snaps its own edges to pixels.
        setRound(false);
        head.setRound(false);
        setTouchable(Touchable.enabled);
        setVisible(false);
        // .pop .hd: the title (700 13 condensed, .08em) over the subtitle, padding 6 14 8, a rule and 4 below it.
        title = token ? kit.typeLabel("", "body.strong", "text.primary") : kit.label("", "hud-title", 13, UiTheme.TEXT);
        subtitle = token ? kit.typeLabel("", "small", "text.secondary")
              : kit.label("", "hud-small", 11.5f, UiTheme.MUTED);
        float side = token ? DesignTokens.shipped().space().get("md") : 14;
        head.pad(6, side, 8, side);
        head.left().defaults().left();
        Cell<Label> titleCell = head.add(title);
        if (!token) {
            titleCell.height(TITLE_LINE);
        }
        head.row();
        head.add(subtitle);
        headRule = new Image(kit.skin.getDrawable(token ? "token-divider" : "rule"));
        scroll = kit.scrollList(null);
        // The scroll pane holding the content stays in its cell, so the content keeps the keyboard focus.
        headCell = add(head).growX();
        row();
        headRuleCell = add(headRule).growX();
        row();
        add(scroll).growX();
        header(null, null);
    }

    /**
     * The header's title, upper-cased, over the subtitle, which may have several lines; a null or blank title removes
     * the header and a null subtitle its lines. An open popover keeps the corner it opened at.
     */
    public UiPopover header(String text, String detail) {
        boolean shown = text != null && !text.isBlank();
        title.setText(!shown ? "" : token ? text : UiTheme.upper(text));
        subtitle.setText(detail == null ? "" : detail);
        Cell<Label> detailCell = head.getCell(subtitle);
        if (detail == null) {
            detailCell.height(0);
        } else if (token) {
            detailCell.height(Value.PREF_HEIGHT).padTop(DesignTokens.shipped().space().get("xxs"));
        } else {
            detailCell.height(Math.max(BODY_LINE, subtitle.getPrefHeight()));
        }
        head.invalidate();
        headCell.setActor(shown ? head : null);
        headRuleCell.setActor(shown ? headRule : null).height(shown ? 1 : 0).padBottom(shown ? 4 : 0);
        return relayout();
    }

    /** The popover's content, such as a {@link UiMenuList}; it gets the keyboard focus while the popover is open. */
    public UiPopover content(Actor actor) {
        scroll.setActor(actor);
        scroll.setScrollY(0);
        if (isVisible() && getStage() != null) {
            getStage().setKeyboardFocus(actor);
        }
        return relayout();
    }

    /**
     * The control that opens it, such as a drop-down's face: while the popover is open, a press on the control only
     * closes it, as a desktop drop-down's face does. Closing forgets it.
     */
    public UiPopover openedFrom(Actor control) {
        face = control;
        return this;
    }

    private UiPopover relayout() {
        invalidate();
        if (isVisible()) {
            place();
        }
        return this;
    }

    @Override
    public float getPrefWidth() {
        return Math.max(MIN_WIDTH, super.getPrefWidth());
    }

    /**
     * Opens the popover with its top-left corner at stage point ({@code x}, {@code y}), such as the pointer, moved as
     * little as needed to stay 10 units inside its parent.
     */
    public void showAt(float x, float y) {
        anchor = null;
        Vector2 corner = getParent().stageToLocalCoordinates(new Vector2(x, y));
        show(corner.x, corner.y, false);
    }

    /**
     * Opens the popover above {@code anchor}: its bottom 8 units above the anchor's top and its left edge {@code dx}
     * units right of the anchor's (the prototype's More opens 150 to the left), kept 10 units inside its parent.
     */
    public void showAbove(Actor anchor, float dx) {
        this.anchor = null;
        Vector2 corner = anchor.localToActorCoordinates(getParent(), new Vector2(0, anchor.getHeight()));
        show(corner.x + dx, corner.y + ABOVE, true);
    }

    /**
     * Opens above the trigger, right-aligned, or below it when there is more room there. Content scrolls if needed.
     * Outside presses close without consuming the click; the trigger itself is left to the caller's toggle handler.
     */
    public void showAnchored(Actor trigger, float width) {
        anchor = trigger;
        anchoredWidth = width;
        show(0, 0, true);
    }

    /** The trigger retained by {@link #showAnchored}, or null for a point-positioned or closed popover. */
    public Actor anchor() {
        return anchor;
    }

    /** Repositions open content after its text, trigger or parent bounds change. */
    public void reposition() {
        if (isVisible()) {
            place();
        }
    }

    /**
     * Opens {@code menu} as this open popover's submenu beside {@code item}, one of its rows, as a desktop menu does:
     * right of this popover, or left of it where the parent has no room, its first row level with the item. This
     * popover stays open, and a submenu it opened before closes first, with its own.
     */
    public void cascade(UiPopover menu, Actor item) {
        if (submenu != null) {
            submenu.cancel();
        }
        submenu = menu;
        menu.owner = this;
        opener = item instanceof UiButton button ? button.pressed(true) : null;
        Vector2 top = item.localToActorCoordinates(menu.getParent(), new Vector2(0, item.getHeight()));
        float width = menu.getPrefWidth();
        float x = getX() + getWidth() - OVERLAP;
        if (x + width > menu.parentWidth() - MARGIN) {
            x = getX() - width + OVERLAP;
        }
        menu.show(x, top.y + FIRST_ROW, false);
    }

    /** Whether {@code actor} lies in this popover or in its open submenus. */
    private boolean holds(Actor actor) {
        return actor.isDescendantOf(this) || submenu != null && submenu.isVisible() && submenu.holds(actor);
    }

    private void show(float x, float y, boolean fromBelow) {
        left = x;
        edge = y;
        above = fromBelow;
        setVisible(true);
        toFront();
        place();
        Stage stage = getStage();
        stage.removeCaptureListener(outside);
        stage.addCaptureListener(outside);
        stage.setKeyboardFocus(scroll.getActor());
    }

    /**
     * Sizes the popover to its content, at most the parent's height less the margins, and moves it inside them. As in
     * the prototype, one wider than the parent keeps its left edge in.
     */
    private void place() {
        if (anchor != null) {
            Vector2 point = anchor.localToActorCoordinates(getParent(), new Vector2());
            float roomAbove = Math.max(0, parentHeight() - MARGIN - point.y - anchor.getHeight() - ABOVE);
            float roomBelow = Math.max(0, point.y - ABOVE - MARGIN);
            float room = Math.max(roomAbove, roomBelow);
            setSize(Math.min(anchoredWidth, Math.max(0, parentWidth() - 2 * MARGIN)), room);
            validate();
            setHeight(Math.min(getPrefHeight(), room));
            validate();
            float x = point.x + anchor.getWidth() - getWidth();
            float y = getHeight() <= roomAbove ? point.y + anchor.getHeight() + ABOVE
                  : point.y - ABOVE - getHeight();
            setPosition(MathUtils.clamp(x, MARGIN, Math.max(MARGIN, parentWidth() - getWidth() - MARGIN)), y);
            return;
        }
        setSize(getPrefWidth(), Math.min(getPrefHeight(), Math.max(0, parentHeight() - 2 * MARGIN)));
        validate();
        float bottom = above ? edge : edge - getHeight();
        setPosition(Math.max(MARGIN, Math.min(parentWidth() - getWidth() - MARGIN, left)),
              MathUtils.clamp(bottom, MARGIN, Math.max(MARGIN, parentHeight() - getHeight() - MARGIN)));
    }

    // Stage's root group has no layout size; overlays added directly to it use the stage viewport.
    private float parentWidth() { return getParent() == getStage().getRoot() ? getStage().getWidth() : getParent().getWidth(); }
    private float parentHeight() { return getParent() == getStage().getRoot() ? getStage().getHeight() : getParent().getHeight(); }

    @Override
    protected void setStage(Stage stage) {
        if (getStage() != null) {
            getStage().removeCaptureListener(outside);
        }
        super.setStage(stage);
        if (stage != null && isVisible()) {
            stage.addCaptureListener(outside);
        }
    }

    /**
     * One Esc step: closes the deepest open submenu, whose menu takes the keyboard back, or this popover without one;
     * true when one closed.
     */
    public boolean back() {
        if (submenu == null || !submenu.isVisible()) {
            return cancel();
        }
        submenu.back();
        if (!submenu.isVisible() && getStage() != null) {
            getStage().setKeyboardFocus(scroll.getActor());
        }
        return true;
    }

    /**
     * Closes the popover and its submenus; true when it was open. The stage's keyboard and scroll focus leave it, and
     * an outside press no longer reaches it.
     */
    public boolean cancel() {
        if (submenu != null) {
            submenu.cancel();
        }
        if (!isVisible()) {
            return false;
        }
        if (owner != null && owner.submenu == this && owner.opener != null) {
            owner.opener.pressed(false);
            owner.opener = null;
        }
        setVisible(false);
        anchor = null;
        face = null;
        Stage stage = getStage();
        if (stage != null) {
            stage.removeCaptureListener(outside);
            if (stage.getKeyboardFocus() != null && stage.getKeyboardFocus().isDescendantOf(this)) {
                stage.setKeyboardFocus(null);
            }
            if (stage.getScrollFocus() != null && stage.getScrollFocus().isDescendantOf(this)) {
                stage.setScrollFocus(null);
            }
        }
        dismissed.run();
        return true;
    }
}
