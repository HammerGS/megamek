/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.onChange;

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
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiMenuList;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Align;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Interpolation;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Layout;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextButton;
import megamek.client.ui.widgets.Texture;
import megamek.logging.MMLogger;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector2;

/**
 * Movement's More menu opens above the dock. Its sections stay together when the list needs a second column,
 * and commands that need confirmation open their question immediately below the row. Other phases, setup tiles,
 * maneuver cards and forms use the titled panel beside the dock, or above it in a narrow window.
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
    private static final float MENU_WIDTH = 232;
    private static final float ASK_WIDTH = 300;
    private static final float MENU_ROW = 28;
    private static final float HEADING = 19;
    private static final float MENU_TOP = 5;
    private static final float MENU_BOTTOM = 4;
    private static final float ASK_MARGIN = 8;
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
    private final Actor trigger;
    private final UiKit.Icon pointer;
    private final BiConsumer<String, Actor> chooseSetup;
    private final IntConsumer chooseManeuver;
    private final Slide slide = new Slide();
    private final Table panel;
    private final Label title;
    private final Table head = new Table();
    private final Cell<Table> headCell;
    /** The maneuver picker's rule line under the head, and its hint under the cards. */
    private final Label rule;
    private final Label hint;
    private final Cell<Label> ruleCell;
    private final Cell<Label> hintCell;
    private final UiMenuList grid;
    private final ScrollPane scroll;
    /** The commands the grid shows, by id, label and shortcut: a frame that changes none of them keeps the buttons. */
    private List<String> shownKeys = List.of();
    private GpuCommandDock.More content;
    private List<BoardScene.Command> commands = List.of();
    private List<Shown> sections = List.of();
    /** The questions of the commands MegaMek asks about first, by id, and the command whose question is open. */
    private Map<String, GpuMovePlan.Ask> asks = Map.of();
    private @Nullable String asking;
    private final Table askBox = new Table();
    private final Label askLine;
    private final UiButton askYes;
    private final UiButton askCancel;
    private boolean revealAsk;
    private boolean menu;
    private int split;
    private float listHeight;
    private float splitHeight;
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
    GpuMoreDrawer(UiKit ui, Actor trigger, BiConsumer<String, Actor> chooseSetup, IntConsumer chooseManeuver) {
        this.ui = ui;
        this.trigger = trigger;
        pointer = ui.icon("triangle-left", 24, UiTheme.CORNER);
        pointer.setSize(24, 24);
        pointer.setOrigin(12, 12);
        pointer.setRotation(90);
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
        headCell = panel.add(head).growX().minHeight(26).padBottom(GAP);
        panel.row();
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
        askBox.setName("dock-more-ask");
        askBox.pad(ASK_PAD);
        askLine = ui.label("", "hud-body", 12, UiTheme.TEXT);
        askLine.setWrap(true);
        askLine.setName("dock-more-ask-text");
        askCancel = ui.button("hud-mini", null, Messages.getString("Cancel"), null);
        askCancel.setName("dock-more-ask-cancel");
        onChange(askCancel, this::cancelAsk);
        askYes = ui.button("hud-mini", null, "", null);
        askYes.setName("dock-more-ask-yes");
        askYes.getLabel().setEllipsis(true);
        onChange(askYes, this::confirmAsk);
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

    boolean isMenu() {
        return menu;
    }

    void dismissMenuOutside(@Nullable Actor target) {
        if (menu && !trigger.isAscendantOf(target) && !slide.isAscendantOf(target)) {
            close();
        }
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
        if (menu) {
            return split > 0 && height(1) > height + .5f ? 2 : 1;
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
        if (menu) {
            return width >= widthFor(2) - .5f ? 2 : 1;
        }
        return columnsIn(width, cell());
    }

    /** The panel's width with {@code columns} of the cells it shows now. */
    float widthFor(int columns) {
        if (menu) {
            return columns * MENU_WIDTH + (asking == null ? 0 : ASK_WIDTH - MENU_WIDTH);
        }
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
        if (menu) {
            return MENU_TOP + (columns == 2 ? splitHeight : listHeight) + MENU_BOTTOM;
        }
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
        int buttonRows = (commands.size() + columns - 1) / columns;
        float buttons = buttonRows > 0 ? buttonRows * (BUTTON + GAP) - GAP : 0;
        float rows = tiles + buttons + (tiles > 0 && buttons > 0 ? SECTION : 0);
        return chrome() + Math.max(BUTTON, rows);
    }

    /** Choose the section boundary that minimizes the taller column, including the wrapped question. */
    private void measureMenu() {
        listHeight = 0;
        float[] ends = new float[sections.size()];
        for (int i = 0; i < sections.size(); i++) {
            Shown section = sections.get(i);
            listHeight += HEADING + MENU_ROW * section.commands().size();
            if (asks(section)) {
                askLine.setWidth(ASK_WIDTH - 2 * (ASK_MARGIN + ASK_PAD));
                listHeight += ASK_MARGIN + 2 * ASK_PAD + askLine.getPrefHeight() + GAP + ASK_BUTTON;
            }
            ends[i] = listHeight;
        }
        split = 0;
        splitHeight = listHeight;
        for (int i = 1; i < ends.length; i++) {
            float height = Math.max(ends[i - 1], listHeight - ends[i - 1]);
            if (height < splitHeight) {
                splitHeight = height;
                split = i;
            }
        }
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
        content = null;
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
        if (content == null) {
            asking = null;
        }
        content = more;
        boolean movement = !more.sections().isEmpty();
        if (menu != movement) {
            menu = movement;
            headCell.setActor(menu ? null : head).minHeight(menu ? 0 : 26).padBottom(menu ? 0 : GAP);
            panel.setBackground(ui.skin.getDrawable(menu ? "panel-pop" : "panel"));
            if (menu) {
                panel.pad(MENU_TOP, 0, MENU_BOTTOM, 0);
            } else {
                panel.pad(PAD_TOP, PAD_X, PAD_BOTTOM, PAD_X);
            }
        }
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
                keys.add(command.id() + '\n' + caption(command) + '\n' + command.shortcut());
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
            if (menu) {
                measureMenu();
            }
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
        if (menu) {
            if (columns == 2 && split > 0) {
                menuColumn(0, split);
                grid.add(new Image(ui.skin.getDrawable("rule"))).width(1).fillY();
                menuColumn(split, sections.size());
            } else {
                menuColumn(0, sections.size());
            }
        } else {
            for (int index = 0; index < commands.size(); index++) {
                place(commandButton(commands.get(index)), index, BUTTON, setup.isEmpty() ? 0 : SECTION);
            }
            fillRow(commands.size());
        }
        if (highlighted != null) {
            grid.highlight(grid.findActor(highlighted));
        }
    }

    private void menuColumn(int start, int end) {
        Table column = new Table();
        boolean question = false;
        for (int at = start; at < end; at++) {
            Shown section = sections.get(at);
            Table heading = new Table();
            if (section.title() != null) {
                Label label = ui.label(UiTheme.upper(section.title()), "hud-caption", 10, UiTheme.MUTED);
                label.setName("dock-more-section-" + at);
                heading.add(label).padRight(8);
            }
            heading.add(new Image(ui.skin.getDrawable("rule"))).growX().height(1);
            column.add(heading).growX().height(HEADING).pad(0, 12, 0, 12).row();
            for (BoardScene.Command command : section.commands()) {
                grid.item(column, commandButton(command)).growX().minWidth(0).height(MENU_ROW).row();
                if (command.id().equals(asking)) {
                    question = true;
                    questionBox();
                    column.add(askBox).growX().minWidth(0).pad(2, ASK_MARGIN, ASK_MARGIN - 2, ASK_MARGIN).row();
                }
            }
        }
        grid.add(column).top().growX().minWidth(0).prefWidth(question ? ASK_WIDTH : MENU_WIDTH);
    }

    private void questionBox() {
        Color accent = MoveCommand.MOVE_SELF_DESTRUCT.getCmd().equals(asking) ? UiTheme.CORAL : UiTheme.AMBER;
        askBox.clearChildren();
        askBox.setBackground(new UiTheme.EdgeBox(ui.skin.get("white", Texture.class), UiTheme.alpha(accent, .06f),
              UiTheme.alpha(accent, .5f), 1, 1, 1, 1));
        TextButton.TextButtonStyle style = new TextButton.TextButtonStyle();
        style.font = askCancel.getStyle().font;
        style.fontColor = UiTheme.FILL_INK;
        style.up = ui.skin.newDrawable("white", accent);
        style.over = style.checked = ui.skin.newDrawable("white", UiTheme.FILL);
        style.down = style.up;
        askYes.setStyle(style);
        askYes.pad(0, 10, 0, 10);
        askBox.add(askLine).colspan(2).growX().minWidth(0).left().row();
        grid.item(askBox, askCancel).expandX().right().height(ASK_BUTTON).padTop(GAP);
        grid.item(askBox, askYes).minWidth(0).height(ASK_BUTTON).padTop(GAP).padLeft(GAP);
        revealAsk = true;
    }

    private UiButton commandButton(BoardScene.Command command) {
        String id = command.id();
        UiButton button = menu ? menuRow(command) : ui.button("hud", null, command.label(), null);
        button.setName("dock-more-" + id);
        button.getLabel().setEllipsis(true);
        button.getCell(button.getLabel()).minWidth(0);
        if (command.shortcut() != null && !command.shortcut().isEmpty()) {
            ui.tip(button).setText(command.shortcut());
        }
        onChange(button, () -> choose(id));
        return button;
    }

    private UiButton menuRow(BoardScene.Command command) {
        String id = command.id();
        boolean danger = MoveCommand.MOVE_SELF_DESTRUCT.getCmd().equals(id);
        boolean active = id.equals(asking);
        Color accent = danger ? UiTheme.CORAL : active ? UiTheme.AMBER : UiTheme.MINT;
        Texture white = ui.skin.get("white", Texture.class);
        TextButton.TextButtonStyle style = new TextButton.TextButtonStyle();
        style.font = ui.skin.getFont("hud-button");
        style.fontColor = active || danger ? accent : UiTheme.TEXT;
        style.up = active ? new UiTheme.EdgeBox(white, UiTheme.alpha(accent, .1f), accent, 0, 0, 0, 2) : null;
        style.over = new UiTheme.EdgeBox(white, UiTheme.alpha(Color.WHITE, .08f), accent, 0, 0, 0, 2);
        style.down = style.checked = style.over;
        UiButton row = new UiButton(ui, "hud");
        row.setStyle(style);
        row.pad(0, 12, 0, 12);
        row.add(ui.icon(GpuMoveSections.icon(id), 16, active || danger ? accent : UiTheme.MUTED)).size(16);
        row.setText(UiTheme.upper(caption(command)));
        UiKit.size(row.getLabel(), "hud-button", 12);
        row.getLabel().setAlignment(Align.left);
        row.add(row.getLabel()).growX().padLeft(9);
        return row;
    }

    private String caption(BoardScene.Command command) {
        if (MoveCommand.MOVE_ACCELERATION.getCmd().equals(command.id())) {
            return Messages.getString("CommonMenuBar.moveAccN");
        }
        if (MoveCommand.MOVE_DECELERATION.getCmd().equals(command.id())) {
            return Messages.getString("CommonMenuBar.moveDecN");
        }
        GpuMovePlan.Ask ask = asks.get(command.id());
        return ask == null ? command.label() : ask.verb() + "\u2026";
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
        show(content);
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
        public void draw(Batch batch, float parentAlpha) {
            super.draw(batch, parentAlpha);
            if (menu) {
                // Outside the slide's clip, in the gap above the More button.
                pointer.setPosition(getRight() - PAD_X - trigger.getWidth() / 2 - 12, getY() - 15);
                pointer.draw(batch, parentAlpha * reveal);
            }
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
                if (revealAsk && asking != null) {
                    Vector2 top = askBox.localToAscendantCoordinates(grid, new Vector2(0, askBox.getHeight()));
                    scroll.scrollTo(top.x, top.y + MENU_ROW, askBox.getWidth(), askBox.getHeight() + MENU_ROW);
                    revealAsk = false;
                }
                scroll.updateVisualScroll();
            }
        }

    }
}
