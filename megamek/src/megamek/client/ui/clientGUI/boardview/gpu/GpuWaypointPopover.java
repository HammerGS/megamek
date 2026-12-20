/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBotControls.space;
import static megamek.client.ui.toolkit.UiKit.text;

import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

import megamek.client.ui.Messages;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiHexSides;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiMenuList;
import megamek.client.ui.toolkit.UiPopover;
import megamek.client.ui.toolkit.UiSegmented;
import megamek.client.ui.toolkit.UiStepper;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.common.orders.PhaseLine;
import megamek.common.orders.UnitOrders;
import megamek.common.orders.WaypointOrder;
import megamek.common.orders.WaypointOrder.HoldMode;

/**
 * The popover a click on an allied bot's waypoint flag opens while the Bot orders overlay is on: what the units do
 * there, and Remove. A CASPAR waypoint passes or holds until turns pass, the lance forms up or every lance reaches a
 * phase line; the route's last one stays or leaves the board. A hold, and a last waypoint the units stay at, take a
 * facing. A Princess waypoint is only a hex, so it has Remove alone. Every change goes to the bot at once.
 */
final class GpuWaypointPopover implements GpuHud.Component {
    /** MM1's defaults when a waypoint starts to hold, and the most turns its table takes. */
    static final int DEFAULT_HOLD_TURNS = 2;
    static final int DEFAULT_ASSEMBLE_TURNS = 8;
    static final int MAXIMUM_TURNS = 20;
    private static final float FACING_WIDTH = 150;
    private static final float FACING_HEIGHT = 120;

    private final UiKit ui;
    private final GpuBoardSource source;
    private final Table root = new Table();
    private final UiPopover popover;
    private final UiPopover untilMenu;
    private final Table content = new Table();
    private final UiSegmented mode;
    private final UiSegmented end;
    private final UiButton until;
    private final UiStepper turns;
    private final UiHexSides facing;
    private final Label facingName;
    private final Label untilLabel;
    private final UiButton remove;
    private final Table untilRow = new Table();
    private final Table facingRow = new Table();
    private final Table footer = new Table();
    /** The waypoint shown, as the last snapshot had it; null while closed. */
    private GpuBots.Waypoint shown;
    /** What the controls show: the snapshot's order, with the changes sent since. */
    private WaypointOrder order;
    /** Phase lines on the bot's side, for the Until list. */
    private List<String> phaseLines = List.of();
    /** Set while the controls take the order, so they send nothing. */
    private boolean syncing;

    GpuWaypointPopover(GpuHudKit kit, GpuBoardSource source) {
        ui = kit.ui;
        this.source = source;
        root.setName("waypoint");
        popover = new UiPopover(ui, this::closed, UiTheme.TOKEN);
        popover.setName("waypoint-popover");
        untilMenu = new UiPopover(ui, () -> { }, UiTheme.TOKEN);
        untilMenu.setName("waypoint-until-menu");
        root.addActor(popover);
        root.addActor(untilMenu);

        mode = ui.tokenSegmented(true, Messages.getString("BotCommandPanel.MoveOrder.then.PASS"),
              Messages.getString("BotCommandPanel.MoveOrder.then.HOLD"));
        mode.stretch().setName("waypoint-mode");
        UiKit.onChange(mode, () -> edit(mode.getSelectedIndex() == 0
              ? o -> o.withHold(HoldMode.PASS, 0).withPhaseLine(null)
              : o -> o.withHold(HoldMode.HOLD, DEFAULT_HOLD_TURNS).withPhaseLine(null)));
        end = ui.tokenSegmented(true, Messages.getString("BotCommandPanel.MoveOrder.then.STAY"),
              Messages.getString("BotCommandPanel.MoveOrder.then.EXIT"));
        end.stretch().setName("waypoint-end");
        UiKit.onChange(end, () -> edit(o -> o.withExitBoard(end.getSelectedIndex() == 1)));

        until = ui.select("", false, true);
        until.setName("waypoint-until");
        UiKit.onChange(until, this::openUntil);
        turns = ui.stepper(DEFAULT_HOLD_TURNS, 1, MAXIMUM_TURNS);
        turns.setName("waypoint-turns");
        UiKit.onChange(turns, () -> edit(o -> o.withHold(o.getHoldMode(), turns.value())));
        untilLabel = ui.typeLabel(text("GpuBoard.hud.waypoint.until"), "small", "text.secondary");

        String autoName = Messages.getString("BotCommandPanel.Orders.facing.autoShort");
        facing = new UiHexSides(ui, 0, side -> edit(o -> o.withFacing(
              o.getFacing() == side ? UnitOrders.FACING_AUTO : side))).style(UiTheme.TOKEN)
              .centre(autoName, () -> edit(o -> o.withFacing(UnitOrders.FACING_AUTO)));
        facing.setName("waypoint-facing");
        facingName = ui.typeLabel(autoName, "body", "text.primary");
        facingName.setName("waypoint-facing-name");
        // As wide as the widest name, so choosing a side never resizes the popover
        float nameWidth = facingName.getPrefWidth();
        for (int side = 0; side < 6; side++) {
            facingName.setText(Messages.getString("BotCommandPanel.Orders.facing." + side));
            nameWidth = Math.max(nameWidth, facingName.getPrefWidth());
        }
        Table facingText = new Table();
        facingText.left().defaults().left();
        facingText.add(ui.caption(Messages.getString("BotCommandPanel.Orders.facing"), true)).row();
        facingText.add(facingName).width(nameWidth).padTop(space("xxs"));
        facingRow.left();
        facingRow.add(facing).size(FACING_WIDTH, FACING_HEIGHT);
        facingRow.add(facingText).growX().padLeft(space("sm"));

        remove = ui.button("button-quiet-compact", "delete", text("GpuBoard.hud.waypoint.remove"), null);
        remove.setName("waypoint-remove");
        UiKit.onChange(remove, () -> {
            GpuBots.Waypoint removed = shown;
            popover.cancel();
            source.botOrders().removeWaypoint(removed.botId(), removed.units(), removed.guideId(), removed.index(),
                  removed.hex());
        });
        footer.add(ui.typeLabel(text("GpuBoard.hud.waypoint.drag"), "small", "text.secondary")).expandX().left();
        footer.add(remove);

        // One width for every state, so a change never resizes the popover under the pointer
        float width = Math.max(facingRow.getPrefWidth(), footer.getPrefWidth());
        content.pad(space("md")).top().left().defaults().left().width(width).fillX();
        popover.content(content);
    }

    @Override
    public Actor actor() {
        return root;
    }

    /** Opens on {@code waypoint} with its top-left corner at stage point ({@code x}, {@code y}). */
    void open(GpuBots.Waypoint waypoint, List<String> phaseLines, float x, float y) {
        popover.cancel();
        take(waypoint, phaseLines);
        popover.showAt(x, y);
    }

    boolean isOpen() {
        return popover.isVisible();
    }

    /** A press outside it: closes it; true when it was open. */
    boolean cancel() {
        return popover.cancel();
    }

    /** One Esc step: closes the Until list, else the popover; true when one closed. */
    boolean back() {
        return popover.back();
    }

    /**
     * Follows the waypoint in the frame's snapshot: closes when it is gone or the Bot orders overlay is off, and takes
     * a change the bot reported.
     */
    @Override
    public void update(GpuHud.Inputs inputs) {
        if (shown == null || !popover.isVisible()) {
            return;
        }
        GpuBots.Snapshot bots = inputs.frame().panels().bots();
        GpuBots.Waypoint now = bots == null || !inputs.preferences().overlays().botOrders() ? null : find(bots);
        if (now == null) {
            popover.cancel();
        } else if (!now.equals(shown)) {
            GpuBots.BotRow bot = bots.bots().stream().filter(row -> row.id() == now.botId()).findFirst()
                  .orElse(null);
            take(now, bot == null ? phaseLines : bot.phaseLines());
        }
    }

    /** The shown waypoint in {@code bots}: the same bot's, on the same route and hex. */
    private GpuBots.Waypoint find(GpuBots.Snapshot bots) {
        return bots.bots().stream().flatMap(row -> row.waypoints().stream())
              .filter(waypoint -> waypoint.botId() == shown.botId() && waypoint.guideId() == shown.guideId()
                    && waypoint.boardId() == shown.boardId() && waypoint.hex().equals(shown.hex()))
              .findFirst().orElse(null);
    }

    private void take(GpuBots.Waypoint waypoint, List<String> lines) {
        boolean orderChanged = shown == null || !Objects.equals(shown.order(), waypoint.order());
        shown = waypoint;
        phaseLines = lines;
        if (orderChanged) {
            order = waypoint.order();
        }
        refresh();
    }

    private void closed() {
        untilMenu.cancel();
        shown = null;
        order = null;
    }

    /** Sends {@code edit} of the waypoint, and shows it at once. */
    private void edit(UnaryOperator<WaypointOrder> edit) {
        if (syncing || shown == null || order == null) {
            return;
        }
        order = edit.apply(order);
        source.botOrders().editWaypoint(shown.units(), shown.guideId(), shown.index(), shown.hex(), edit);
        refresh();
    }

    /** Lays out the rows the waypoint takes and sets every control to {@link #order}. */
    private void refresh() {
        syncing = true;
        try {
            popover.header(text("GpuBoard.hud.waypoint.title", shown.name(), shown.hex().getBoardNum()),
                  shown.label());
            content.clearChildren();
            if (order != null) {
                boolean hold = held(order);
                boolean stays = shown.convoyEnd() ? shown.role().isWaitingAtRouteEnd() : !order.isExitBoard();
                if (shown.last()) {
                    // a convoy's role says whether it leaves or waits
                    if (!shown.convoyEnd()) {
                        end.select(order.isExitBoard() ? 1 : 0);
                        content.add(end).row();
                    }
                } else {
                    mode.select(hold ? 1 : 0);
                    content.add(mode).row();
                    if (hold) {
                        untilRow();
                        content.add(untilRow).padTop(space("sm")).row();
                    }
                }
                if (hold || shown.last() && stays) {
                    int side = order.getFacing();
                    facing.selected(side == UnitOrders.FACING_AUTO ? 0 : 1 << side);
                    facingName.setText(Messages.getString(side == UnitOrders.FACING_AUTO
                          ? "BotCommandPanel.Orders.facing.autoShort" : "BotCommandPanel.Orders.facing." + side));
                    content.add(facingRow).padTop(space("sm")).row();
                }
            }
            content.add(footer).padTop(space("sm")).row();
            popover.reposition();
        } finally {
            syncing = false;
        }
    }

    /** Whether the units stop at the waypoint: for some turns, until they form up, or on a phase line. */
    static boolean held(WaypointOrder order) {
        return order.getPhaseLine() != null || order.getHoldMode() != HoldMode.PASS && order.getHoldTurns() > 0;
    }

    private void untilRow() {
        String line = order.getPhaseLine();
        boolean assemble = line == null && order.getHoldMode() == HoldMode.ASSEMBLE;
        until.setText(line != null ? PhaseLine.display(line)
              : text(assemble ? "GpuBoard.hud.waypoint.formsUp" : "GpuBoard.hud.waypoint.turns"));
        // Rebuilt whole: removing an actor leaves its cell behind, and each refresh would add another
        untilRow.clearChildren();
        untilRow.left();
        untilRow.add(untilLabel).padRight(space("sm"));
        untilRow.add(until).growX().minWidth(0);
        if (line == null) {
            turns.value(order.getHoldTurns());
            untilRow.add(turns).padLeft(space("sm"));
        }
    }

    /** Opens the Until list beside its face: turns pass, the lance forms up, a phase line or a new one. */
    private void openUntil() {
        if (syncing || order == null) {
            return;
        }
        UiMenuList items = new UiMenuList(ui, UiTheme.TOKEN_MENU_ROW);
        items.setName("waypoint-until-list");
        String line = order.getPhaseLine();
        HoldMode hold = order.getHoldMode();
        items.item(text("GpuBoard.hud.waypoint.turns"), null, line == null && hold == HoldMode.HOLD, false, true,
              () -> chooseUntil(o -> o.withHold(HoldMode.HOLD,
                    o.getHoldMode() == HoldMode.HOLD ? o.getHoldTurns() : DEFAULT_HOLD_TURNS).withPhaseLine(null)));
        if (shown.units().size() > 1) {
            items.item(text("GpuBoard.hud.waypoint.formsUp"), null, line == null && hold == HoldMode.ASSEMBLE, false,
                  true, () -> chooseUntil(o -> o.withHold(HoldMode.ASSEMBLE,
                        o.getHoldMode() == HoldMode.ASSEMBLE ? o.getHoldTurns() : DEFAULT_ASSEMBLE_TURNS)
                        .withPhaseLine(null)));
        }
        items.separator();
        for (String name : phaseLines) {
            items.item(PhaseLine.display(name), null, PhaseLine.isSame(name, line), false, true,
                  () -> chooseUntil(o -> o.withHold(HoldMode.PASS, 0).withPhaseLine(name)));
        }
        String next = PhaseLine.nextName(phaseLines);
        items.item(Messages.getString("BotCommandPanel.MoveOrder.phaseLine.newNamed", PhaseLine.display(next)), null,
                      false, false, true, () -> chooseUntil(o -> o.withHold(HoldMode.PASS, 0).withPhaseLine(next)));
        untilMenu.content(items);
        popover.cascade(untilMenu, until);
    }

    private void chooseUntil(UnaryOperator<WaypointOrder> choice) {
        untilMenu.cancel();
        edit(choice);
    }
}
