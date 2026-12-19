/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.ChangeListener.ChangeEvent;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Vector2;

/**
 * A menu's items and separators (.pop .it, .pop .sep), in a popover or a panel. Up and Down (wrapping), Home and End
 * move a keyboard highlight over the enabled items, and Enter chooses the highlighted item as a click does; the
 * highlight is the item's pressed state. The list takes these keys while it holds the stage's keyboard focus.
 */
public final class UiMenuList extends Table {
    /** A one-line item's height: the padding of 8 units around one line of the 13-unit body at its 1.35 line height. */
    private static final float ITEM_HEIGHT = 8 + 13 * 1.35f + 8;
    private final UiKit kit;
    private final String style;
    private final float itemHeight;
    private final List<UiButton> items = new ArrayList<>();
    private UiButton highlighted;

    /** An empty list of the kit's menu rows. */
    public UiMenuList(UiKit kit) {
        this(kit, "hud-menu-row");
    }

    /**
     * An empty list of menu rows in {@code style}: hud-menu-row, or {@link UiTheme#TOKEN_MENU_ROW} for the Token v0
     * look, whose rows are control.sm high and whose separators are border.subtle hairlines.
     */
    public UiMenuList(UiKit kit, String style) {
        this.kit = kit;
        this.style = style;
        itemHeight = style.equals(UiTheme.TOKEN_MENU_ROW) ? DesignTokens.shipped().size().get("control.sm")
              : ITEM_HEIGHT;
        top();
        // Items keep their fractional height, so a long list stays on the prototype's 33.55-unit rhythm.
        setRound(false);
        addListener(new InputListener() {
            @Override
            public boolean keyDown(InputEvent event, int keycode) {
                return UiMenuList.this.keyDown(keycode);
            }
        });
    }

    /**
     * Adds an item ({@link UiKit#menuRow}: an optional check mark, null for no toggle; the text; a detail such as a
     * shortcut; a chevron when it opens a group) that runs {@code action} when it is clicked or chosen with Enter. A
     * disabled item is dim and skipped by the keyboard. An item is one line high; a text of several lines makes it
     * taller. Returns the item's row; its view may change its enabled state.
     */
    public UiButton item(String text, String detail, Boolean checked, boolean group, boolean enabled, Runnable action) {
        UiButton row = kit.menuRow(style, text, detail, checked, group);
        row.setDisabled(!enabled);
        UiKit.onChange(row, action);
        item(row).growX().minHeight(itemHeight).row();
        return row;
    }

    /** Adds an existing button to the keyboard order; the caller lays out its cell, for example in a grid. */
    public Cell<UiButton> item(UiButton button) {
        return item(this, button);
    }

    /** A nested column shares this list's keyboard order and scroll viewport. */
    public Cell<UiButton> item(Table column, UiButton button) {
        items.add(button);
        return column.add(button);
    }

    @Override
    public void clearChildren() {
        highlight(null);
        items.clear();
        super.clearChildren();
    }

    /** The keyboard's highlighted item, or null before a navigation key is pressed. */
    public UiButton highlighted() {
        return highlighted;
    }

    /** A hairline between two groups of items. */
    public void separator() {
        String rule = style.equals(UiTheme.TOKEN_MENU_ROW) ? "token-divider" : "rule";
        add(new Image(kit.skin.getDrawable(rule))).growX().height(1).pad(4, 0, 4, 0).row();
    }

    /** A group's caption above its items; a group after the first starts with a hairline. */
    public void heading(String text) {
        if (hasChildren()) {
            separator();
        }
        add(kit.caption(text, style.equals(UiTheme.TOKEN_MENU_ROW))).growX().pad(4, 10, 2, 10).row();
    }

    /**
     * The menu keys: Up and Down move the highlight to the previous or next enabled item, wrapping around (from none,
     * Down starts at the first and Up at the last), Home and End to the first and last, and Enter chooses the
     * highlighted item. Returns false for other keys, for Enter without a highlight and when no item is enabled, so
     * those keys stay with the view's other handlers.
     */
    public boolean keyDown(int key) {
        List<UiButton> enabled = items.stream().filter(row -> !row.isDisabled()).toList();
        if (enabled.isEmpty()) {
            return false;
        }
        int size = enabled.size();
        int index = enabled.indexOf(highlighted);
        switch (key) {
            case Keys.DOWN -> index = (index + 1) % size;
            case Keys.UP -> index = index < 0 ? size - 1 : (index + size - 1) % size;
            case Keys.HOME -> index = 0;
            case Keys.END -> index = size - 1;
            case Keys.ENTER, Keys.NUMPAD_ENTER -> {
                if (index < 0) {
                    return false;
                }
                enabled.get(index).fire(new ChangeEvent());
                return true;
            }
            default -> {
                return false;
            }
        }
        highlight(enabled.get(index));
        return true;
    }

    /**
     * Highlights {@code row}, an enabled item of this list, as the keys do, and keeps it in view when the list scrolls.
     * A view that rebuilds its list keeps the keyboard's place this way; null clears the highlight, and any other
     * actor is ignored.
     */
    public void highlight(UiButton row) {
        if (row != null && (!items.contains(row) || row.isDisabled())) {
            return;
        }
        if (highlighted != null) {
            highlighted.pressed(false);
        }
        highlighted = row;
        if (row == null) {
            return;
        }
        row.pressed(true);
        if (getParent() instanceof ScrollPane scroll) {
            validate();
            // ScrollPane.scrollTo measures the rectangle's y at its top edge (libGDX 1.14.2).
            Vector2 top = row.localToAscendantCoordinates(this, new Vector2(0, row.getHeight()));
            scroll.scrollTo(top.x, top.y, row.getWidth(), row.getHeight());
        }
    }
}
