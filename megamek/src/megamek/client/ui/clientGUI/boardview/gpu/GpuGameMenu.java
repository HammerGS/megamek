/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

import megamek.client.ui.Messages;
import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiChoice;
import megamek.client.ui.toolkit.UiDialog;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Disableable;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Table;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector2;

/**
 * The game menu that Esc opens, in the lobby and on the battle board alike: a pause menu of full-width buttons in
 * groups, Resume first. A {@link Kind#PAGE} entry opens in the lobby menu's place or the battle menu's detail panel.
 * Back, Backspace or the host's Esc ({@link #back()}) return one page.
 * A {@link Kind#TOGGLE} entry is a switch, as it applies at once. The host fills its dialog's body with
 * {@link #actor()} and calls {@link #show} whenever its entries may have changed; the column is rebuilt only when what
 * it shows differs, and each entry runs the action of the newest entries.
 * <p>
 * Keys: Up and Down move the focus through the column, Enter and Space press the focused control, and Backspace or
 * Escape go back a page; on the first page Escape is left to the host, which closes the menu.
 */
final class GpuGameMenu {
    /** The name of a page's Back button. */
    static final String BACK = "game-menu-back";

    /** How an entry shows in its column. */
    enum Kind { PRIMARY, BUTTON, TOGGLE, PAGE, HEADING }

    /**
     * One entry of a page.
     *
     * @param id      the entry's name, unique in its page; a page's path is the ids of its entries
     * @param tip     the tooltip, such as the key that runs it, or ""
     * @param checked whether a toggle is on
     * @param action  what a button or toggle does; the menu closes first unless {@code keepsOpen}
     * @param page    the groups of a {@link Kind#PAGE} entry's page, else empty
     */
    record Entry(String id, Kind kind, String label, String tip, boolean enabled, boolean checked, boolean keepsOpen,
          Runnable action, List<List<Entry>> page) {
        Entry {
            List<List<Entry>> groups = new ArrayList<>(page.size());
            for (List<Entry> group : page) {
                groups.add(List.copyOf(group));
            }
            page = List.copyOf(groups);
        }

        /** A button that closes the menu, then runs {@code action}. */
        static Entry button(String id, String label, String tip, boolean enabled, Runnable action) {
            return new Entry(id, Kind.BUTTON, label, tip, enabled, false, false, action, List.of());
        }

        /** The main button, which closes the menu, then runs {@code action}. */
        static Entry primary(String id, String label, Runnable action) {
            return new Entry(id, Kind.PRIMARY, label, "", true, false, false, action, List.of());
        }

        /** A switch, which runs {@code action} and leaves the menu open, so several can be flipped in a row. */
        static Entry toggle(String id, String label, String tip, boolean enabled, boolean checked, Runnable action) {
            return new Entry(id, Kind.TOGGLE, label, tip, enabled, checked, true, action, List.of());
        }

        /** A button that opens {@code groups} as a page. */
        static Entry page(String id, String label, String tip, List<List<Entry>> groups) {
            return new Entry(id, Kind.PAGE, label, tip, true, false, true, () -> { }, groups);
        }

        static Entry heading(String key) {
            return new Entry(key, Kind.HEADING, Messages.getString(key), "", false, false, true, () -> { }, List.of());
        }

        /** What the column shows of the entry, which is all that decides whether it is rebuilt. */
        private Face face() {
            return new Face(id, kind, label, tip, enabled, checked);
        }
    }

    private record Face(String id, Kind kind, String label, String tip, boolean enabled, boolean checked) { }

    private final UiKit kit;
    private final Runnable close;
    /** The battle menu keeps its first column and replaces just this page. The lobby has no second column. */
    private final Table detail;
    private List<List<Face>> navigation;
    /** In the lobby the column keeps the height of its tallest page. */
    private final Table column = new Table() {
        @Override
        public float getPrefHeight() {
            return Math.max(super.getPrefHeight(), tallest);
        }
    };
    /** The height of the tallest page of the menu as it opened. */
    private float tallest;
    /** The ids of the page entries from the root to the shown page; empty on the root page. */
    private final Deque<String> path = new ArrayDeque<>();
    private List<List<Entry>> root = List.of();
    private List<String> shownPath;
    private List<List<Face>> shown;
    /** The page entry Back just left, which takes the focus on its page; null otherwise. */
    private String returnTo;

    /** A menu of {@code kit}'s controls; {@code close} closes the host's dialog. */
    GpuGameMenu(UiKit kit, Runnable close) {
        this(kit, close, null);
    }

    GpuGameMenu(UiKit kit, Runnable close, Table detail) {
        this.kit = kit;
        this.close = close;
        this.detail = detail;
        column.top();
        column.setName("game-menu");
        listen(column);
        if (detail != null) {
            listen(detail);
        }
    }

    private void listen(Table target) {
        target.addListener(new InputListener() {
            @Override
            public boolean keyDown(InputEvent event, int keycode) {
                // A switch flips itself on Space and Enter
                return !event.isHandled() && key(target, keycode);
            }
        });
    }

    /** The column, for the host's dialog body. */
    Table actor() {
        return column;
    }

    /** Shows the root page of {@code groups}, as the menu opens. */
    void open(List<List<Entry>> groups) {
        path.clear();
        shownPath = null;
        tallest = 0;
        if (detail == null) {
            tallest = tallest(groups, null);
        }
        show(groups);
    }

    /**
     * Shows the newest entries: the page the player is on, or the deepest page of its path that is still there.
     *
     * @param groups the root page's groups of entries, in order
     */
    void show(List<List<Entry>> groups) {
        root = groups;
        List<List<Entry>> page = page();
        List<String> nextPath = List.copyOf(path);
        boolean moved = !nextPath.equals(shownPath);
        List<List<Face>> next = faces(page);
        List<List<Face>> main = detail == null || !inPage() ? next : faces(root);
        boolean changed = !main.equals(navigation);
        if (moved || changed || !next.equals(shown)) {
            navigation = main;
            shownPath = nextPath;
            shown = next;
            build(page, moved, changed);
        }
    }

    private static List<List<Face>> faces(List<List<Entry>> page) {
        return page.stream().map(group -> group.stream().map(Entry::face).toList()).toList();
    }

    /** Goes back a page; false on the root page, where the host's Esc closes the menu instead. */
    boolean back() {
        if (path.isEmpty()) {
            return false;
        }
        returnTo = path.removeLast();
        show(root);
        return true;
    }

    /** Whether a page other than the root shows. */
    boolean inPage() {
        return !path.isEmpty();
    }

    /** The shown page's groups; a page that went away takes the player back to its deepest parent still there. */
    private List<List<Entry>> page() {
        List<List<Entry>> page = root;
        int depth = 0;
        for (String id : path) {
            Entry entry = find(page, id);
            if (entry == null || entry.kind() != Kind.PAGE) {
                break;
            }
            page = entry.page();
            depth++;
        }
        while (path.size() > depth) {
            path.removeLast();
        }
        return page;
    }

    private static Entry find(List<List<Entry>> page, String id) {
        for (List<Entry> group : page) {
            for (Entry entry : group) {
                if (entry.id().equals(id)) {
                    return entry;
                }
            }
        }
        return null;
    }

    private void build(List<List<Entry>> page, boolean moved, boolean navigationChanged) {
        Stage stage = column.getStage();
        Actor focused = stage == null ? null : stage.getKeyboardFocus();
        Table active = detail != null && inPage() ? detail : column;
        String focusedName = focused != null && focused.isDescendantOf(active) ? focused.getName() : null;
        if (detail != null) {
            if (navigationChanged) {
                column.clearChildren();
                fill(column, root, null);
            }
            for (Actor child : column.getChildren()) {
                if (child instanceof UiButton button) {
                    button.pressed(button.getName().equals(path.peekFirst()));
                }
            }
            detail.clearChildren();
        } else {
            column.clearChildren();
        }
        String title = null;
        if (!path.isEmpty()) {
            Entry opened = find(parentPage(), path.getLast());
            title = opened == null ? "" : opened.label();
        }
        if (detail == null || inPage()) {
            fill(active, page, title);
        }
        active.invalidateHierarchy();
        if (moved) {
            scrollTo(active, returnTo != null ? named(active, returnTo) : null);
        }
        if (stage != null) {
            // A new page focuses its first control; back on the parent, the entry that opened the page
            Actor target = named(active, moved ? returnTo : focusedName);
            stage.setKeyboardFocus(target != null ? target : active);
        }
        returnTo = null;
    }

    /**
     * A page change in a scrolling host: a new page shows from its top, with its Back button; back on the parent, the
     * entry that opened the page is scrolled into view.
     */
    private static void scrollTo(Table column, Actor target) {
        for (Actor parent = column.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollPane scroll) {
                scroll.layout();
                if (target == null) {
                    scroll.setScrollY(0);
                } else {
                    Vector2 position = target.localToAscendantCoordinates(scroll.getActor(), new Vector2());
                    float top = column.getHeight() - position.y - target.getHeight();
                    float viewport = scroll.getScrollHeight();
                    float bottom = top + target.getHeight();
                    scroll.setScrollY(Math.max(bottom - viewport, Math.min(top, scroll.getScrollY())));
                }
                scroll.updateVisualScroll();
                return;
            }
        }
    }

    /** Fills {@code table} with {@code page}'s controls in groups, under a Back header titled {@code title} if any. */
    private void fill(Table table, List<List<Entry>> page, String title) {
        float gap = space(detail == null ? "sm" : "xxs");
        float group = space("lg");
        if (title != null) {
            Table header = new Table();
            UiButton backButton = kit.button("button-quiet" + UiTheme.COMPACT, "chevron-left",
                  Messages.getString("Lobby.back"), null);
            backButton.setName(BACK);
            UiKit.onChange(backButton, this::back);
            if (detail == null) {
                header.add(backButton).left();
                header.add(kit.roleTypeLabel("title", title, "text.secondary")).expandX().right();
            } else {
                header.add(kit.roleTypeLabel("headline", title, "text.primary")).expandX().left().padLeft(space("md"));
                header.add(backButton).right();
            }
            table.add(header).growX().row();
        }
        boolean first = title == null;
        for (List<Entry> entriesOfGroup : page) {
            boolean firstOfGroup = true;
            float indent = 0;
            for (Entry entry : entriesOfGroup) {
                float above = first ? 0 : firstOfGroup ? group : gap;
                if (entry.kind() == Kind.HEADING) {
                    table.add(kit.roleTypeLabel("overline", entry.label(), "accent.primary"))
                          .left().padLeft(space("md")).padTop(above).padBottom(space("xs")).row();
                    indent = space("lg");
                } else {
                    table.add(control(entry, table == column)).growX().minWidth(0).padLeft(indent).padTop(above).row();
                }
                first = false;
                firstOfGroup = false;
            }
        }
    }

    /** The height of the tallest of {@code page} (titled {@code title}, null for the root) and the pages below it. */
    private float tallest(List<List<Entry>> page, String title) {
        Table measure = new Table();
        fill(measure, page, title);
        float height = measure.getPrefHeight();
        for (List<Entry> group : page) {
            for (Entry entry : group) {
                if (entry.kind() == Kind.PAGE) {
                    height = Math.max(height, tallest(entry.page(), entry.label()));
                }
            }
        }
        return height;
    }

    private List<List<Entry>> parentPage() {
        List<List<Entry>> page = root;
        int index = 0;
        for (String id : path) {
            if (++index == path.size()) {
                break;
            }
            Entry entry = find(page, id);
            if (entry == null) {
                return List.of();
            }
            page = entry.page();
        }
        return page;
    }

    private Actor control(Entry entry, boolean main) {
        String id = entry.id();
        if (entry.kind() == Kind.TOGGLE) {
            UiChoice toggle = kit.toggleSwitch(entry.label(), entry.checked());
            // Switches line up in a column at the buttons' text inset, not each centred on its own width
            toggle.left().padLeft(space("md"));
            toggle.setName(id);
            toggle.setDisabled(!entry.enabled());
            UiKit.onChange(toggle, () -> run(id, main));
            tip(toggle, entry.tip());
            return toggle;
        }
        String style = entry.kind() == Kind.PRIMARY ? "button-primary"
              : detail == null ? "button-secondary" : "button-quiet" + UiTheme.COMPACT;
        UiButton button = kit.button(style, null, entry.label(), null);
        button.setName(id);
        button.setDisabled(!entry.enabled());
        if (detail != null && entry.kind() != Kind.PRIMARY) {
            button.getLabelCell().expandX().left().minWidth(0);
            button.getLabel().setEllipsis(true);
        }
        if (entry.kind() == Kind.PAGE) {
            button.setUserObject(Kind.PAGE);
            // The lobby keeps the label centred despite the trailing chevron.
            float size = DesignTokens.shipped().size().get("icon.sm");
            float gap = space("sm");
            UiKit.Icon chevron = kit.icon("chevron-right", size, Color.WHITE);
            button.icons.add(chevron);
            if (detail == null) {
                button.getLabelCell().expandX().padLeft(size + gap);
            } else if (main && button.getStyle() instanceof UiTheme.TokenButtonStyle token) {
                UiTheme.TokenButtonStyle category = new UiTheme.TokenButtonStyle(token);
                category.checkedFontColor = UiTheme.tokenColor("accent.primary");
                category.checkedOverFontColor = category.checkedFontColor;
                category.checkedDownFontColor = category.checkedFontColor;
                category.checked = token.up;
                category.checkedOver = token.up;
                category.checkedDown = token.up;
                button.setStyle(category);
            }
            if (detail != null) {
                // The chevron's square icon already includes space to the right of its tip.
                button.padRight(space("xxs"));
            }
            button.add(chevron).padLeft(gap);
        }
        UiKit.onChange(button, () -> run(id, main));
        tip(button, entry.tip());
        return button;
    }

    private void tip(Actor actor, String tip) {
        if (!tip.isEmpty()) {
            kit.tip(actor, true).setText(tip);
        }
    }

    private void run(String id, boolean main) {
        Entry entry = find(main && detail != null ? root : page(), id);
        if (entry == null || !entry.enabled()) {
            return;
        }
        if (entry.kind() == Kind.PAGE) {
            if (main && detail != null) {
                boolean current = id.equals(path.peekFirst());
                path.clear();
                if (current) {
                    returnTo = id;
                    show(root);
                    return;
                }
            }
            path.addLast(id);
            show(root);
            return;
        }
        if (!entry.keepsOpen()) {
            close.run();
        }
        entry.action().run();
    }

    private boolean key(Table target, int keycode) {
        Stage stage = column.getStage();
        if (stage == null) {
            return false;
        }
        Actor focused = stage.getKeyboardFocus();
        switch (keycode) {
            case Keys.UP, Keys.DOWN -> {
                List<Actor> controls = controls(target);
                if (!controls.isEmpty()) {
                    int at = controls.indexOf(focused);
                    int step = keycode == Keys.DOWN ? 1 : -1;
                    int next = at < 0 ? (step > 0 ? 0 : controls.size() - 1)
                          : Math.floorMod(at + step, controls.size());
                    stage.setKeyboardFocus(controls.get(next));
                    scrollTo(target, controls.get(next));
                }
                return true;
            }
            case Keys.BACKSPACE, Keys.ESCAPE -> {
                // On a page, Escape goes back; on the first page it is left to the host, which closes the menu
                return back();
            }
            case Keys.LEFT -> {
                return detail != null && back();
            }
            case Keys.RIGHT -> {
                return detail != null && focused instanceof Button button && button.getUserObject() == Kind.PAGE
                      && UiDialog.press(button);
            }
            case Keys.ENTER, Keys.NUMPAD_ENTER, Keys.SPACE -> {
                return focused instanceof Button button && focused.isDescendantOf(target) && UiDialog.press(button);
            }
            default -> {
                return false;
            }
        }
    }

    /** The column's enabled controls, top to bottom. */
    private static List<Actor> controls(Table column) {
        List<Actor> controls = new ArrayList<>();
        collect(column, controls);
        return controls;
    }

    private static void collect(Actor actor, List<Actor> found) {
        if (actor instanceof Button button) {
            if (!(button instanceof Disableable disableable && disableable.isDisabled())) {
                found.add(button);
            }
            return;
        }
        if (actor instanceof Table table) {
            for (Actor child : table.getChildren()) {
                collect(child, found);
            }
        }
    }

    /** The page's first control past its Back button, which Esc stands for. */
    private static Actor named(Table column, String name) {
        List<Actor> controls = controls(column);
        for (Actor control : controls) {
            if (Objects.equals(control.getName(), name)) {
                return control;
            }
        }
        for (Actor control : controls) {
            if (!BACK.equals(control.getName())) {
                return control;
            }
        }
        return controls.isEmpty() ? null : controls.getFirst();
    }

    private static float space(String name) {
        return DesignTokens.shipped().space().get(name);
    }
}
