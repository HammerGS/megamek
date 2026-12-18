/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.gdx.UiKit.onChange;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiMenuList;
import megamek.client.ui.gdx.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Color;
import megamek.client.ui.widgets.Interpolation;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Layout;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextButton;
import megamek.logging.MMLogger;

/**
 * The dock's More as a panel that slides out of the dock's right side, in the dock's own look: its frame, an upper-case
 * title with a close button, the setup choices the dock's option row has no room for as the same setup tiles, and the
 * usable commands as dock buttons in a grid. The HUD sizes the panel to the columns and rows they need, so it does not scroll unless the window has no room for them.
 * Unavailable commands are left out. Movement's commands come in titled sections (mock 8, panel 8). Choosing a command
 * runs it and closes the panel, as the More popover did; one that MegaMek asks about first (shutting down, ejecting)
 * turns amber and opens its question under its section, whose button runs it. A setup tile flips or opens its choices
 * and leaves the panel open, framed in amber once it differs from the start. The
 * HUD places it beside the dock, at least the dock's height and taller where its columns need more rows, or above
 * the dock where the window leaves no room for a column beside it; above the dock it slides up out of the dock's top.
 */
final class GpuMoreDrawer {
    private static final MMLogger LOGGER = MMLogger.create(GpuMoreDrawer.class);
    /** A grid button's width, the gap between buttons and their height (the dock's plain .b and GAP). */
    private static final float CELL = 150;
    /** The column width while setup tiles show: room for captions such as "ECM Suite (Guardian)". */
    private static final float SETUP_CELL = 196;
    /** The gap between the setup tiles and the commands below them. */
    private static final float SECTION = 12;
    private static final float GAP = 6;
    private static final float BUTTON = 36;
    /** The panel's padding inside its frame: 14 at each side, 11 above and 10 below (#dock padding 9 12 8). */
    private static final float PAD_X = 14;
    private static final float PAD_TOP = 11;
    private static final float PAD_BOTTOM = 10;
    /** The slide's length in seconds. */
    private static final float SLIDE = 0.18f;
    /** The maneuver picker's most columns. */
    private static final int PICKER_COLUMNS = 3;
    /** A section's title row, and the gap under it. */
    private static final float HEADING = 14;
    private static final float HEADING_GAP = 5;
    /** The question's padding inside its plate, and its buttons' height. */
    private static final float ASK_PAD = 10;
    private static final float ASK_BUTTON = 30;

    /** A titled section of More's commands: their ids, in its order. */
    record Section(String title, List<String> ids) {
        Section {
            ids = List.copyOf(ids);
        }
    }

    /** A section as the panel shows it: its title, null for More without sections, and its usable commands. */
    private record Shown(@Nullable String title, List<BoardScene.Command> commands) { }

    private final UiKit ui;
    private final BiConsumer<String, Actor> chooseSetup;
    private final IntConsumer chooseManeuver;
    private final Slide slide = new Slide();
    private final Table panel;
    private final Label title;
    private final Table head = new Table();
    /** The maneuver picker's rule line under the head, and its hint under the cards. */
    private final Label rule;
    private final Label hint;
    private final Cell<Label> ruleCell;
    private final Cell<Label> hintCell;
    private final UiMenuList grid;
    private final ScrollPane scroll;
    /** The commands the grid shows, by id, label and shortcut: a frame that changes none of them keeps the buttons. */
    private List<String> shownKeys = List.of();
    private List<BoardScene.Command> commands = List.of();
    private List<Shown> sections = List.of();
    /** The questions of the commands MegaMek asks about first, by id, and the command whose question is open. */
    private Map<String, GpuMovePlan.Ask> asks = Map.of();
    private @Nullable String asking;
    private final Table askBox = new Table();
    private final Label askLine;
    private final UiButton askYes;
    private final TextButton.TextButtonStyle askedStyle;
    private List<GpuDeploySetup.Tile> setup = List.of();
    private List<GpuFlightActions.Maneuver> maneuvers = List.of();
    private final Map<String, GpuSetupTile> setupTiles = new HashMap<>();
    private final Map<Integer, GpuManeuverCard> cards = new HashMap<>();
    private int columns;
    private boolean open;
    /** Whether the open panel is the maneuver picker rather than More. */
    private boolean picking;
    /** The form the open panel shows in place of its grid, null for More and the picker. */
    private @Nullable Form form;
    /** The form's foot under the scrolling body. */
    private final Cell<Actor> footCell;
    /** Whether the HUD placed the panel above the dock rather than beside it. */
    private boolean above;

    /**
     * {@code chooseSetup} takes a setup tile's click: its tile id and the tile, to open its choices above.
     * {@code chooseManeuver} takes a maneuver card's click: its {@link megamek.common.ManeuverType}.
     */
    GpuMoreDrawer(UiKit ui, BiConsumer<String, Actor> chooseSetup, IntConsumer chooseManeuver) {
        this.ui = ui;
        this.chooseSetup = chooseSetup;
        this.chooseManeuver = chooseManeuver;
        grid = new UiMenuList(ui);
        grid.setName("dock-more-commands");
        slide.setName("dock-more-drawer");
        // The dock's frame and padding (#dock padding 9 12 8, inside the rails and side borders).
        panel = ui.panel();
        panel.pad(PAD_TOP, PAD_X, PAD_BOTTOM, PAD_X);
        title = ui.label("", "hud-title", 13, Color.WHITE);
        title.setEllipsis(true);
        UiButton close = ui.closeButton(this::close);
        close.setName("dock-more-close");
        head.pad(0, 2, 0, 2);
        head.add(title).left().minWidth(0);
        head.add().expandX();
        head.add(close).padLeft(8);
        panel.add(head).growX().minHeight(26).padBottom(GAP).row();
        rule = ui.label("", "hud-sub", 11, UiTheme.MUTED);
        rule.setWrap(true);
        ruleCell = panel.add(rule).growX().minWidth(0).padLeft(2).padRight(2);
        panel.row();
        grid.top().left();
        scroll = ui.scrollList(grid);
        scroll.setName("dock-more-scroll");
        panel.add(scroll).grow().minHeight(0).row();
        hint = ui.label(Messages.getString("GpuBoard.hud.flight.picker.hint"), "hud-sub", 10.5f, UiTheme.MUTED);
        hint.setEllipsis(true);
        hintCell = panel.add(hint).growX().minWidth(0).padLeft(2).padRight(2);
        panel.row();
        footCell = panel.add((Actor) null).growX().minWidth(0);
        // The open question: a faint amber plate with what the command does, Cancel and the command's own button,
        // which takes the amber frame its command shows while asked.
        askBox.setName("dock-more-ask");
        askBox.setBackground(ui.skin.newDrawable("white", UiTheme.alpha(UiTheme.AMBER, .07f)));
        askBox.pad(ASK_PAD);
        askLine = ui.label("", "hud-body", 12, UiTheme.TEXT);
        askLine.setWrap(true);
        askLine.setName("dock-more-ask-text");
        UiButton askCancel = ui.button("hud", null, Messages.getString("Cancel"), null);
        askCancel.setName("dock-more-ask-cancel");
        onChange(askCancel, this::cancelAsk);
        askYes = ui.button("hud", null, "", null);
        askYes.setName("dock-more-ask-yes");
        askedStyle = new TextButton.TextButtonStyle(askYes.getStyle());
        askedStyle.up = ui.skin.newDrawable("button-auto", UiTheme.AMBER);
        askedStyle.fontColor = UiTheme.AMBER;
        askYes.setStyle(askedStyle);
        askYes.getLabel().setEllipsis(true);
        askYes.getCell(askYes.getLabel()).minWidth(0);
        onChange(askYes, this::confirmAsk);
        askBox.add(askLine).colspan(2).growX().minWidth(0).left().row();
        askBox.add(askCancel).growX().uniformX().minWidth(0).height(ASK_BUTTON).padTop(GAP);
        askBox.add(askYes).growX().uniformX().minWidth(0).height(ASK_BUTTON).padTop(GAP).padLeft(GAP);
        showPicker(false);
        slide.addActor(panel);
        slide.setVisible(false);
    }

    /**
     * A form the panel shows in place of its grid, such as the flight's Launch: a muted lead line under the head, a body
     * that scrolls when the window is short, and a foot with its buttons that stays under it. The panel is the form's
     * width.
     */
    interface Form {
        /** The panel's width while it shows a form. */
        float WIDTH = 520;

        String lead();

        Actor body();

        Actor foot();
    }

    Actor actor() {
        return slide;
    }

    boolean isOpen() {
        return open;
    }

    /** Whether the open panel is the maneuver picker. */
    boolean isPicking() {
        return open && picking;
    }

    /** The form the open panel shows, null while it is closed or shows More or the picker. */
    @Nullable Form form() {
        return open ? form : null;
    }

    /** The picker's rule line and hint, or neither in More; a form's lead line without the hint. */
    private void showPicker(boolean on) {
        boolean lead = on || (form != null);
        ruleCell.setActor(lead ? rule : null).padBottom(lead ? GAP + 2 : 0);
        hintCell.setActor(on ? hint : null).padTop(on ? GAP + 2 : 0);
        footCell.setActor(form == null ? null : form.foot()).padTop(form == null ? 0 : GAP + 4);
    }

    /**
     * The columns the setup tiles and usable commands need at {@code height}: the fewest whose rows it holds. The
     * maneuver picker wants three. One while it is hidden; the closing slide keeps the open panel's shape.
     */
    int columnsAt(float height) {
        if (!slide.isVisible()) {
            return 1;
        }
        if (form != null) {
            return 1;
        }
        if (!maneuvers.isEmpty()) {
            return Math.min(PICKER_COLUMNS, maneuvers.size());
        }
        int most = Math.max(1, Math.max(setup.size(), commands.size()));
        for (int columns = 1; columns < most; columns++) {
            if (height(columns) <= height + 0.5f) {
                return columns;
            }
        }
        return most;
    }

    /** The columns {@code width} holds with plain command cells, zero when it is too narrow for one. */
    static int columnsIn(float width) {
        return columnsIn(width, CELL);
    }

    /** The panel's width with {@code columns} columns of plain command cells. */
    static float width(int columns) {
        return width(columns, CELL);
    }

    /** The columns {@code width} holds with the cells the panel shows now, wider with setup tiles. */
    int columnsFor(float width) {
        return columnsIn(width, cell());
    }

    /** The panel's width with {@code columns} of the cells it shows now. */
    float widthFor(int columns) {
        return width(columns, cell());
    }

    private static int columnsIn(float width, float cell) {
        return Math.max(0, (int) Math.floor((width - 2 * PAD_X + GAP + 0.5f) / (cell + GAP)));
    }

    private static float width(int columns, float cell) {
        return columns * cell + (columns - 1) * GAP + 2 * PAD_X;
    }

    private float cell() {
        if (form != null) {
            return Form.WIDTH - 2 * PAD_X;
        }
        return !maneuvers.isEmpty() ? GpuManeuverCard.WIDTH : setup.isEmpty() ? CELL : SETUP_CELL;
    }

    /**
     * The panel's height with the setup tiles' rows over the usable commands' rows in {@code columns} columns, or the
     * maneuver cards' rows, or the form's body and foot.
     */
    float height(int columns) {
        if (form != null) {
            rule.setWidth(Form.WIDTH - 2 * PAD_X - 4);
            Actor foot = form.foot();
            float footHeight = foot instanceof Layout layout ? layout.getPrefHeight() : foot.getHeight();
            Actor body = form.body();
            float bodyHeight = body instanceof Layout layout ? layout.getPrefHeight() : body.getHeight();
            return chrome() + bodyHeight + footHeight + GAP + 4;
        }
        if (!maneuvers.isEmpty()) {
            int rows = (maneuvers.size() + columns - 1) / columns;
            // The rule wraps at the panel's inner width.
            rule.setWidth(width(columns, cell()) - 2 * PAD_X - 4);
            return chrome() + rows * (GpuManeuverCard.HEIGHT + GAP) - GAP;
        }
        int setupRows = (setup.size() + columns - 1) / columns;
        float tiles = setupRows > 0 ? setupRows * (GpuSetupTile.HEIGHT + GAP) - GAP : 0;
        float buttons = sectionsHeight(columns);
        float rows = tiles + buttons + (tiles > 0 && buttons > 0 ? SECTION : 0);
        return chrome() + Math.max(BUTTON, rows);
    }

    /** The height of the commands' sections in {@code columns} columns: titles, rows and the open question. */
    private float sectionsHeight(int columns) {
        float height = 0;
        for (int index = 0; index < sections.size(); index++) {
            Shown section = sections.get(index);
            int rows = (section.commands().size() + columns - 1) / columns;
            height += (index > 0 ? SECTION : 0) + (section.title() != null ? HEADING + HEADING_GAP : 0)
                  + rows * (BUTTON + GAP) - GAP + (asks(section) ? GAP + askHeight(columns) : 0);
        }
        return height;
    }

    /** The open question's height at the panel's width with {@code columns} columns. */
    private float askHeight(int columns) {
        askLine.setWidth(width(columns, cell()) - 2 * PAD_X - 2 * ASK_PAD);
        return 2 * ASK_PAD + askLine.getPrefHeight() + GAP + ASK_BUTTON;
    }

    /** Whether the open question is of a command in {@code section}. */
    private boolean asks(Shown section) {
        return (asking != null) && section.commands().stream().anyMatch(command -> command.id().equals(asking));
    }

    /** The height of the panel's padding, head and the gap below the head, and the picker's rule and hint. */
    private float chrome() {
        float picker = form != null ? rule.getPrefHeight() + GAP + 2
              : maneuvers.isEmpty() ? 0 : rule.getPrefHeight() + hint.getPrefHeight() + 2 * (GAP + 2);
        return PAD_TOP + PAD_BOTTOM + head.getPrefHeight() + GAP + picker;
    }

    /** Set by the HUD's layout: the panel lies above the dock and slides up, rather than beside it sliding right. */
    void above(boolean value) {
        if (above != value) {
            above = value;
            slide.invalidate();
        }
    }

    /**
     * Opens the panel with {@code more}, or closes it while it is open with the same kind: More, the maneuver picker
     * or the same form. Open with another kind, it shows {@code more} instead.
     */
    void toggle(GpuCommandDock.More more) {
        if (open && (picking == more.picksManeuver()) && (form == more.form())) {
            close();
            return;
        }
        boolean opening = !open;
        open = true;
        show(more);
        if (!opening) {
            return;
        }
        slide.reveal = 0;
        slide.setVisible(true);
        grid.highlight(null);
        scroll.setScrollY(0);
        if (slide.getStage() != null) {
            slide.getStage().setKeyboardFocus(grid);
        }
        LOGGER.info("More panel opened {} the dock: {}x{} units, {} usable commands in {} columns",
              above ? "above" : "beside", Math.round(slide.getWidth()), Math.round(slide.getHeight()),
              commands.size() + setup.size(), columns);
    }

    /** Closes the panel; true when it was open. */
    boolean close() {
        if (!open) {
            return false;
        }
        open = false;
        asking = null;
        Stage stage = slide.getStage();
        if (stage != null) {
            if (stage.getKeyboardFocus() != null && stage.getKeyboardFocus().isDescendantOf(slide)) {
                stage.setKeyboardFocus(null);
            }
            if (stage.getScrollFocus() != null && stage.getScrollFocus().isDescendantOf(slide)) {
                stage.setScrollFocus(null);
            }
        }
        return true;
    }

    /** Esc: closes the open question, else the panel; true when either was open. */
    boolean back() {
        if (open && (asking != null)) {
            cancelAsk();
            return true;
        }
        return close();
    }

    /** One frame's More while the panel is open: null closes it, changed commands rebuild the grid. */
    void update(GpuCommandDock.More more) {
        if (!open) {
            return;
        }
        if (more == null) {
            close();
        } else {
            show(more);
        }
    }

    /** The commands of {@code more} the panel shows: the enabled ones without children. */
    static List<BoardScene.Command> usable(GpuCommandDock.More more) {
        List<BoardScene.Command> usable = new ArrayList<>();
        for (List<BoardScene.Command> group : List.of(more.items(), more.commands())) {
            for (BoardScene.Command command : group) {
                if (command.enabled() && command.children().isEmpty()) {
                    usable.add(command);
                }
            }
        }
        return usable;
    }

    /**
     * The usable commands in {@code more}'s sections, in their order, and any command no section lists after them in an
     * untitled one; More without sections shows them all untitled.
     */
    private static List<Shown> sections(GpuCommandDock.More more, List<BoardScene.Command> usable) {
        if (usable.isEmpty()) {
            return List.of();
        }
        List<Shown> shown = new ArrayList<>();
        Set<String> placed = new LinkedHashSet<>();
        for (Section section : more.sections()) {
            List<BoardScene.Command> members = usable.stream().filter(command -> section.ids().contains(command.id()))
                  .toList();
            if (!members.isEmpty()) {
                shown.add(new Shown(section.title(), members));
                members.forEach(command -> placed.add(command.id()));
            }
        }
        List<BoardScene.Command> rest = usable.stream().filter(command -> !placed.contains(command.id())).toList();
        if (!rest.isEmpty()) {
            shown.add(new Shown(null, rest));
        }
        return shown;
    }

    private void show(GpuCommandDock.More more) {
        title.setText(UiTheme.upper(more.title()));
        picking = more.picksManeuver();
        form = more.form();
        rule.setText((picking || (form != null)) && more.subtitle() != null ? more.subtitle() : "");
        showPicker(picking);
        List<BoardScene.Command> usable = usable(more);
        List<String> keys = new ArrayList<>();
        if (form != null) {
            keys.add("form:" + System.identityHashCode(form));
        }
        for (GpuDeploySetup.Tile tile : more.setup()) {
            keys.add("setup:" + tile.id());
        }
        List<Shown> grouped = sections(more, usable);
        asks = more.asks();
        if ((asking != null) && (!asks.containsKey(asking) || usable.stream().noneMatch(command ->
              command.id().equals(asking)))) {
            asking = null;
        }
        for (Shown section : grouped) {
            keys.add("section:" + section.title());
            for (BoardScene.Command command : section.commands()) {
                keys.add(command.id() + '\n' + command.label() + '\n' + command.shortcut());
            }
        }
        if (asking != null) {
            GpuMovePlan.Ask ask = asks.get(asking);
            askLine.setText(ask.line());
            askYes.setText(UiTheme.upper(ask.verb()));
            keys.add("ask:" + asking + '\n' + ask.line() + '\n' + ask.verb());
        }
        for (GpuFlightActions.Maneuver maneuver : more.maneuvers()) {
            keys.add("maneuver:" + maneuver.type());
        }
        commands = usable;
        sections = grouped;
        setup = more.setup();
        maneuvers = more.maneuvers();
        if (!keys.equals(shownKeys)) {
            shownKeys = keys;
            rebuild();
        }
        // Each frame's setup: a flipped switch or a new count shows at once, the panel staying open.
        for (GpuDeploySetup.Tile tile : setup) {
            GpuSetupTile shown = setupTiles.get(tile.id());
            if (shown != null) {
                shown.show(tile);
            }
        }
        for (GpuFlightActions.Maneuver maneuver : maneuvers) {
            GpuManeuverCard card = cards.get(maneuver.type());
            if (card != null) {
                card.show(maneuver);
            }
        }
    }

    /**
     * The setup tiles' rows, then the command buttons' rows, or the maneuver cards' rows, in as many columns as the
     * panel's width holds.
     */
    private void rebuild() {
        String highlighted = grid.highlighted() == null ? null : grid.highlighted().getName();
        grid.clearChildren();
        setupTiles.clear();
        cards.clear();
        columns = columns(slide.getWidth());
        if (form != null) {
            grid.add(form.body()).growX().minWidth(0).top();
        }
        for (int index = 0; index < maneuvers.size(); index++) {
            int type = maneuvers.get(index).type();
            GpuManeuverCard card = new GpuManeuverCard(ui, type, () -> chooseManeuver(type));
            cards.put(type, card);
            card.show(maneuvers.get(index));
            place(card.button(), index, GpuManeuverCard.HEIGHT, 0);
        }
        fillRow(maneuvers.size());
        for (int index = 0; index < setup.size(); index++) {
            String id = setup.get(index).id();
            GpuSetupTile tile = new GpuSetupTile(ui, "dock-more-setup-" + id, face -> chooseSetup(id, face));
            setupTiles.put(id, tile);
            tile.show(setup.get(index));
            place(tile.button(), index, GpuSetupTile.HEIGHT, 0);
        }
        fillRow(setup.size());
        for (int at = 0; at < sections.size(); at++) {
            Shown section = sections.get(at);
            float top = (at == 0) && setup.isEmpty() ? 0 : SECTION;
            if (section.title() != null) {
                if (!grid.getCells().isEmpty()) {
                    grid.row();
                }
                Label title = ui.label(UiTheme.upper(section.title()), "hud-caption", 10, UiTheme.MUTED);
                title.setName("dock-more-section-" + at);
                grid.add(title).colspan(columns).left().height(HEADING).padLeft(2).padTop(top);
                top = HEADING_GAP;
            }
            for (int index = 0; index < section.commands().size(); index++) {
                place(commandButton(section.commands().get(index)), index, BUTTON, top);
            }
            fillRow(section.commands().size());
            if (asks(section)) {
                grid.row();
                grid.add(askBox).colspan(columns).growX().minWidth(0).padTop(GAP);
            }
        }
        if (highlighted != null) {
            grid.highlight(grid.findActor(highlighted));
        }
    }

    /** A command's button, in the amber frame while its question is open. */
    private UiButton commandButton(BoardScene.Command command) {
        String id = command.id();
        UiButton button = ui.button("hud", null, command.label(), null);
        button.setName("dock-more-" + id);
        button.getLabel().setEllipsis(true);
        button.getCell(button.getLabel()).minWidth(0);
        if (id.equals(asking)) {
            button.setStyle(askedStyle);
        }
        if (command.shortcut() != null && !command.shortcut().isEmpty()) {
            ui.tip(button).setText(command.shortcut());
        }
        onChange(button, () -> choose(id));
        return button;
    }

    /** A section's {@code index}th button, a new row at each column count; {@code top} above the section's first row. */
    private void place(UiButton button, int index, float height, float top) {
        boolean first = index % columns == 0;
        if (first && !grid.getCells().isEmpty()) {
            grid.row();
        }
        grid.item(button).growX().uniformX().minWidth(0).height(height).padLeft(first ? 0 : GAP)
              .padTop(index < columns ? top : GAP);
    }

    /** A section's short last row keeps its buttons at the grid's column width. */
    private void fillRow(int count) {
        for (int index = count % columns; index > 0 && index < columns; index++) {
            grid.add().growX().uniformX().padLeft(GAP);
        }
    }

    /** A setup tile's click, while the panel is open: the dock flips it or opens its choices above it. */
    private void chooseSetup(String id, Actor face) {
        if (open) {
            chooseSetup.accept(id, face);
        }
    }

    /** A maneuver card's click, while the picker is open: the panel closes and the dock adds the maneuver. */
    private void chooseManeuver(int type) {
        boolean able = maneuvers.stream().anyMatch(maneuver -> maneuver.type() == type && maneuver.able());
        if (open && picking && able) {
            close();
            chooseManeuver.accept(type);
        }
    }

    /** The grid's columns at {@code width}, at least one; half a unit spare absorbs the layout's rounding. */
    private int columns(float width) {
        return Math.max(1, columnsFor(width));
    }

    /** Buttons may outlive a unit or turn; resolve their action from the latest snapshot when invoked. */
    private void choose(String id) {
        if (!open) {
            return;
        }
        BoardScene.Command command = commands.stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        if (command == null || !command.enabled()) {
            return;
        }
        if (asks.containsKey(id)) {
            // A second click on the asked command takes its question back.
            asking = id.equals(asking) ? null : id;
            refresh();
            return;
        }
        close();
        command.action().run();
    }

    private void cancelAsk() {
        if (open && (asking != null)) {
            asking = null;
            refresh();
        }
    }

    /** The open question's button: the panel closes and its command runs, MegaMek asking nothing more. */
    private void confirmAsk() {
        String id = asking;
        BoardScene.Command command = (id == null) ? null
              : commands.stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        if (open && (command != null) && command.enabled()) {
            close();
            command.action().run();
        }
    }

    /** Shows a changed question at once; the HUD sizes the panel to it on its next layout. */
    private void refresh() {
        if (asking != null) {
            GpuMovePlan.Ask ask = asks.get(asking);
            askLine.setText(ask.line());
            askYes.setText(UiTheme.upper(ask.verb()));
        }
        List<String> keys = new ArrayList<>(shownKeys);
        keys.removeIf(key -> key.startsWith("ask:"));
        if (asking != null) {
            GpuMovePlan.Ask ask = asks.get(asking);
            keys.add(keys.size() - maneuvers.size(), "ask:" + asking + '\n' + ask.line() + '\n' + ask.verb());
        }
        shownKeys = keys;
        rebuild();
        slide.invalidateHierarchy();
    }

    /**
     * The panel's clip: the panel slides in from its left edge beside the dock, or from its bottom edge above it, and
     * out again before the panel hides. A new width with another column count rebuilds the grid.
     */
    private final class Slide extends Table {
        private float reveal;

        Slide() {
            setClip(true);
            // A Table clips only while it draws with its own transform.
            setTransform(true);
        }

        @Override
        public void act(float delta) {
            super.act(delta);
            float target = open ? 1 : 0;
            if (reveal != target) {
                float step = delta / SLIDE;
                reveal = open ? Math.min(1, reveal + step) : Math.max(0, reveal - step);
                invalidate();
            }
            if (!open && reveal == 0) {
                setVisible(false);
            }
        }

        @Override
        public void layout() {
            super.layout();
            if (open && columns(getWidth()) != columns) {
                rebuild();
            }
            float hidden = 1 - Interpolation.POW2_OUT.apply(reveal);
            if (above) {
                panel.setBounds(0, -hidden * getHeight(), getWidth(), getHeight());
            } else {
                panel.setBounds(-hidden * getWidth(), 0, getWidth(), getHeight());
            }
            if (open && panel.needsLayout()) {
                // Reflow changes the viewport and scroll limits. Restore the selection only after they settle.
                panel.validate();
                grid.highlight(grid.highlighted());
                scroll.updateVisualScroll();
            }
        }

    }
}
