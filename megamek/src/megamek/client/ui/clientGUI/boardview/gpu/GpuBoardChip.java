/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.function.IntConsumer;

import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.toolkit.UiTip;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.Touchable;
import org.megamek.render.math.Color;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The board chip that deployment ({@link GpuDeployConfirm}) and movement ({@link GpuMoveConfirm}) stand on the unit
 * they act on, so both read and act the same way. The chip ({@link Chip}) is one row: its main button says what it
 * sends (Deploy, Move · Run 4/5, Hold) and, on a second line, what the unit ends with (its height, TMM, heat); a unit
 * with a choice of heights gets lower and higher as the chip's ends, and a unit that can be taken back a ✕. Above the
 * chip stands the unit's setup tag ({@link GpuSetupTag}); the column keeps inside the window as one piece. A unit
 * whose facing matters gets quiet turn arrows at its sides ({@link TurnArrows}), below the chip.
 */
final class GpuBoardChip {
    /** The column's distance above the unit, and from the window's edges. */
    static final float LIFT = 4;
    static final float MARGIN = 8;
    /** The buttons' least height (and the square buttons' width), and the gap between buttons and rows. */
    static final float BUTTON = 28;
    static final float GAP = 4;

    private GpuBoardChip() {
    }

    /**
     * The chip: lower, the main button (its text, a second line, and a colour line along its bottom), higher, an
     * optional slot for the caller's own button, then ✕ a step apart: the height pair brackets what it changes, and
     * the button that undoes stands last. Lower, higher, ✕ and the slot close their cells while hidden.
     * It is named {@code name}-chip, its parts {@code name}-done, -stats, -gait, -height-down, -height-up and -clear.
     */
    static final class Chip extends Table {
        /** The main button's least width. */
        static final float CONFIRM = 96;
        /** ✕ stands a double gap from the rest, apart from the controls it would undo. */
        private static final float CLEAR_GAP = 2 * GAP;
        /** The colour line along the main button's bottom: 2 units high, inset from its rounded corners. */
        private static final float LINE_HEIGHT = 2;
        private static final float LINE_INSET = 4;

        private final UiButton confirm;
        private final UiTip confirmTip;
        private final Label stats;
        private final Cell<Label> statsCell;
        private final Image line;
        private final UiButton lower;
        private final UiButton higher;
        private final UiButton clear;
        private final UiTip lowerTip;
        private final UiTip higherTip;
        private final UiTip clearTip;
        private final Cell<UiButton> lowerCell;
        private final Cell<UiButton> higherCell;
        private final Cell<UiButton> clearCell;
        private final Cell<Actor> slotCell;
        private Actor slot;
        private float slotWidth;

        /**
         * A chip named {@code name}: its main button runs {@code confirm}, its ends {@code step} (-1 lower, 1 higher)
         * and its ✕ {@code clear}.
         */
        Chip(UiKit ui, String name, Runnable confirm, IntConsumer step, Runnable clear) {
            setName(name + "-chip");
            this.confirm = ui.button("hud-confirm", "check", "", null);
            this.confirm.setName(name + "-done");
            confirmTip = ui.tip(this.confirm);
            stats = ui.label("", "hud-sub", 10, Color.WHITE);
            stats.setName(name + "-stats");
            this.confirm.details.add(stats);
            this.confirm.row();
            statsCell = this.confirm.add(stats).colspan(2);
            UiKit.onChange(this.confirm, confirm);
            line = new Image(ui.skin.get("white", Texture.class));
            line.setName(name + "-gait");
            line.setTouchable(Touchable.disabled);
            line.setVisible(false);
            lower = ui.button("hud-confirm-step", "chevron-down", null, null);
            lower.setName(name + "-height-down");
            lowerTip = ui.tip(lower);
            UiKit.onChange(lower, () -> step.accept(-1));
            higher = ui.button("hud-confirm-step", "chevron-up", null, null);
            higher.setName(name + "-height-up");
            higherTip = ui.tip(higher);
            UiKit.onChange(higher, () -> step.accept(1));
            this.clear = ui.button("hud-confirm-clear", "close", null, null);
            this.clear.setName(name + "-clear");
            clearTip = ui.tip(this.clear);
            UiKit.onChange(this.clear, clear);
            lowerCell = add(lower).width(BUTTON).minHeight(BUTTON).fillY().padRight(GAP);
            add(this.confirm).minWidth(CONFIRM).minHeight(BUTTON).fillY();
            higherCell = add(higher).width(BUTTON).minHeight(BUTTON).fillY().padLeft(GAP);
            slotCell = add((Actor) null).minHeight(BUTTON).fillY();
            clearCell = add(this.clear).width(BUTTON).minHeight(BUTTON).fillY().padLeft(CLEAR_GAP);
            addActor(line);
            setVisible(false);
        }

        /** Puts {@code actor} after the main button and higher, at least {@code minWidth} wide while {@link #slot(boolean)}. */
        void slot(Actor actor, float minWidth) {
            slot = actor;
            slotWidth = minWidth;
            slot(false);
        }

        /** Shows the slot's actor or closes its cell. */
        void slot(boolean shown) {
            if (slot != null) {
                slot.setVisible(shown);
            }
            boolean open = shown && slot != null;
            slotCell.setActor(open ? slot : null).minWidth(open ? slotWidth : 0).padLeft(open ? GAP : 0);
        }

        /** The main button's text (upper-cased) and tip, disabled while it waits. */
        void main(String text, String tip, boolean disabled) {
            confirm.setText(UiTheme.upper(text));
            confirmTip.setText(tip);
            confirm.setDisabled(disabled);
        }

        /** Replaces the main button's tip. */
        void mainTip(String tip) {
            confirmTip.setText(tip);
        }

        /** The main button's second line, upper-cased; an empty line closes it. */
        void stats(String text) {
            String shown = UiTheme.upper(text);
            stats.setText(shown);
            statsCell.setActor(shown.isEmpty() ? null : stats);
        }

        /** Shows lower and higher as the chip's ends with their tips, enabled as given, or closes them. */
        void ends(boolean shown, String lowerText, String higherText, boolean canLower, boolean canRaise) {
            lower.setVisible(shown);
            higher.setVisible(shown);
            lowerCell.setActor(shown ? lower : null).width(shown ? BUTTON : 0).padRight(shown ? GAP : 0);
            higherCell.setActor(shown ? higher : null).width(shown ? BUTTON : 0).padLeft(shown ? GAP : 0);
            if (shown) {
                lowerTip.setText(lowerText);
                higherTip.setText(higherText);
                lower.setDisabled(!canLower);
                higher.setDisabled(!canRaise);
            }
        }

        /** Shows ✕ with its tip, or closes it. */
        void clear(boolean shown, String tip) {
            clear.setVisible(shown);
            clearCell.setActor(shown ? clear : null).width(shown ? BUTTON : 0).padLeft(shown ? CLEAR_GAP : 0);
            clearTip.setText(tip);
        }

        /** Lays the chip out at its size, the colour line along the main button in {@code rgb}, or none when null. */
        void pack(Integer rgb) {
            invalidate();
            pack();
            line.setVisible(rgb != null);
            if (rgb == null) {
                return;
            }
            line.setColor(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, 1);
            line.setBounds(confirm.getX() + LINE_INSET, confirm.getY() + 1, confirm.getWidth() - 2 * LINE_INSET,
                  LINE_HEIGHT);
            line.toFront();
        }
    }

    /**
     * Stacks the column centred on {@code x}, from {@code base} up (y up, in {@code parent}'s coordinates): the
     * {@code chip}, then the setup tag when shown (laid out by its collapsed height, so it opens over what is above it
     * and nothing moves). The column moves as one to keep inside the window.
     */
    static void stack(Actor parent, float x, float base, Actor chip, GpuSetupTag tag) {
        boolean tagged = tag != null && tag.isVisible();
        float total = chip.getHeight() + (tagged ? GAP + tag.collapsedHeight() : 0);
        float ceiling = parent == null ? Float.MAX_VALUE : parent.getHeight() - MARGIN;
        float y = Math.max(MARGIN, Math.min(base, Math.max(MARGIN, ceiling - total)));
        centre(parent, chip, x, y);
        y += chip.getHeight() + GAP;
        if (tagged) {
            centre(parent, tag, x, y);
        }
    }

    /**
     * The turn arrows at the unit's sides: left and right, one hexside each, quiet discs on the board that light on
     * hover. They stand at the unit's middle, a least reach from it so a small unit (zoomed out) doesn't crowd them,
     * and never rise into the chip above, at any zoom. Their tips name the key and teach the drag that faces any hex.
     */
    static final class TurnArrows {
        /** The arrows' distance from the unit's sides, their least reach from its middle and their gap to the column. */
        private static final float SIDE = 6;
        private static final float MIN_REACH = 14;
        private static final float CLEARANCE = 6;
        /** The arrows' quiet discs: the board, not the chip, is what they sit on. */
        static final float SIZE = 22;
        /** A unit's middle, .55 up its screen rectangle, as the board labels'. */
        static final float MIDDLE = .55f;

        private final UiButton left;
        private final UiButton right;
        private final UiTip leftTip;
        private final UiTip rightTip;

        /** Arrows named {@code name}-left and {@code name}-right in {@code parent}; {@code turn} takes -1 or 1. */
        TurnArrows(UiKit ui, Group parent, String name, IntConsumer turn) {
            left = arrow(ui, parent, "twist-left", name + "-left", () -> turn.accept(-1));
            right = arrow(ui, parent, "twist-right", name + "-right", () -> turn.accept(1));
            leftTip = ui.tip(left);
            rightTip = ui.tip(right);
        }

        private static UiButton arrow(UiKit ui, Group parent, String icon, String name, Runnable action) {
            UiButton button = ui.button("hud-turn-rim", icon, null, null);
            button.setName(name);
            UiKit.onChange(button, action);
            button.setSize(SIZE, SIZE);
            button.setVisible(false);
            parent.addActor(button);
            return button;
        }

        void addBounds(List<Rectangle> occupied) {
            for (Actor arrow : List.of(left, right)) {
                if (arrow.isVisible()) {
                    occupied.add(new Rectangle(arrow.getX(), arrow.getY(), arrow.getWidth(), arrow.getHeight()));
                }
            }
        }

        void hide() {
            left.setVisible(false);
            right.setVisible(false);
        }

        /**
         * Shows the arrows with their tips, enabled as given, at the unit's {@code middle} beside its screen
         * {@code width}, below the column's {@code lowest} row, kept inside {@code parent}.
         */
        void show(String leftText, String rightText, boolean enabled, Actor parent, Vector2 middle, float width,
              Actor lowest) {
            leftTip.setText(leftText);
            rightTip.setText(rightText);
            left.setDisabled(!enabled);
            right.setDisabled(!enabled);
            float reach = Math.max(width / 2, MIN_REACH) + SIDE;
            float y = Math.min(middle.y - SIZE / 2, lowest.getY() - CLEARANCE - SIZE);
            place(parent, left, middle.x - reach - SIZE, y);
            place(parent, right, middle.x + reach, y);
            left.setVisible(true);
            right.setVisible(true);
        }

        private static void place(Actor parent, Actor actor, float x, float y) {
            float right = parent == null ? Float.MAX_VALUE : parent.getWidth() - MARGIN - actor.getWidth();
            float top = parent == null ? Float.MAX_VALUE : parent.getHeight() - MARGIN - actor.getHeight();
            actor.setPosition(Math.round(Math.max(MARGIN, Math.min(x, Math.max(MARGIN, right)))),
                  Math.round(Math.max(MARGIN, Math.min(y, Math.max(MARGIN, top)))));
        }
    }

    private static void centre(Actor parent, Actor actor, float x, float y) {
        float right = parent == null ? Float.MAX_VALUE : parent.getWidth() - MARGIN - actor.getWidth();
        actor.setPosition(Math.round(Math.max(MARGIN, Math.min(x - actor.getWidth() / 2, Math.max(MARGIN, right)))),
              Math.round(y));
    }
}
