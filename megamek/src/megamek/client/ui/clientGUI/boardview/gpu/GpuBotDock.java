/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.badlogic.gdx.scenes.scene2d.Actor;
import megamek.client.bot.AIType;
import megamek.client.ui.Messages;
import megamek.common.OffBoardDirection;
import megamek.common.orders.ContactRule;
import megamek.common.orders.FormationOrder;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.OrderPriority;
import megamek.common.units.Entity;

/**
 * The dock's orders for an allied bot's selected lance or unit (BOT_ORDERS): what they apply to, the option row's
 * actions and More's commands. Orders go out at once; CASPAR takes them for a lance or a unit, Princess takes
 * waypoints for a unit.
 */
final class GpuBotDock {
    static final String HOLD = "hold";
    static final String RESUME = "resume";
    static final String RETREAT = "retreat";
    static final String REJOIN = "rejoin";
    static final String REMOVE_LAST = "removeLast";
    static final String CLEAR = "clear";
    /** The travel row's tiles. */
    static final String FORMATION = "formation";
    static final String SPACING = "spacing";
    static final String PACE = "pace";
    static final String UNDER_FIRE = "underFire";
    static final String PATH = "path";

    private static final OffBoardDirection[] EDGES = { OffBoardDirection.NORTH, OffBoardDirection.EAST,
          OffBoardDirection.SOUTH, OffBoardDirection.WEST };

    private GpuBotDock() { }

    /**
     * What the orders apply to: the bot, the lance (the unit's own lance for a unit, which may be null), the units and
     * the single unit, or {@code Entity.NONE} for the whole lance.
     */
    record Target(GpuBots.BotRow bot, GpuBots.Lance lance, List<Integer> units, int unitId) {
        Target {
            units = List.copyOf(units);
        }

        boolean caspar() {
            return bot.type() == AIType.CASPAR;
        }

        boolean wholeLance() {
            return unitId == Entity.NONE;
        }

        List<GpuBots.Order> orders() {
            return units.stream().map(bot.orders()::get).filter(Objects::nonNull).toList();
        }
    }

    /** An option row action: its id, caption and whether it can be used now. */
    record Action(String id, String label, boolean enabled, Runnable run) { }

    /** The selected allied bot lance or the inspected allied bot unit, or null. */
    static Target target(GpuHudState state) {
        if (state.overview) {
            return null;
        }
        GpuBots.Lance lance = state.selectedLance();
        if (lance != null) {
            GpuBots.BotRow bot = state.bots().bot(state.selectedLanceBot());
            return bot == null ? null : new Target(bot, lance, lance.units(), Entity.NONE);
        }
        int unitId = state.inspected;
        GpuBots.BotRow bot = unitId == Entity.NONE ? null : state.bots().alliedOwnerOf(unitId);
        return bot == null ? null : new Target(bot, bot.lanceOf(unitId), List.of(unitId), unitId);
    }

    /**
     * The option row: CASPAR's Hold (Resume once every unit holds), Retreat and, for a unit outside its lance's
     * formation, Rejoin lance; Princess's Remove last and Clear waypoints.
     */
    static List<Action> row(Target target, GpuBotOrders orders) {
        int botId = target.bot().id();
        List<Integer> units = target.units();
        List<GpuBots.Order> current = target.orders();
        List<Action> row = new ArrayList<>();
        if (!target.caspar()) {
            row.add(new Action(REMOVE_LAST, text("removeLast"), current.stream().anyMatch(o -> o.waypoints() > 0),
                  () -> orders.removeLastWaypoint(botId, units)));
            row.add(new Action(CLEAR, text("clearWaypoints"), current.stream().anyMatch(GpuBots.Order::any),
                  () -> orders.clearOrders(botId, units)));
            return row;
        }
        if (allHeld(current)) {
            row.add(new Action(RESUME, text("resume"), true, () -> orders.resume(botId, units)));
        } else {
            row.add(new Action(HOLD, text("hold"), true, () -> orders.holdUnits(botId, units)));
        }
        row.add(new Action(RETREAT, text("retreat"), true, () -> orders.retreatUnits(botId, units)));
        if (!target.wholeLance()) {
            GpuBots.Lance lance = target.lance();
            GpuBots.Order order = target.bot().orders().get(target.unitId());
            boolean rejoins = lance != null && lance.units().size() > 1 && lance.leaderId() >= 0
                  && lance.leaderId() != target.unitId() && order != null && !order.follows();
            row.add(new Action(REJOIN, text("rejoin"), rejoins,
                  () -> orders.rejoin(botId, target.unitId(), lance.leaderId())));
        }
        return row;
    }

    /** The row action with {@code id} as the target has it now, or null. */
    static Action action(Target target, GpuBotOrders orders, String id) {
        return row(target, orders).stream().filter(action -> action.id().equals(id)).findFirst().orElse(null);
    }

    /**
     * CASPAR's More: Resume while only some units hold, Clear orders, Remove last waypoint, an exit edge and the
     * route's priority. Princess has none.
     */
    static List<BoardScene.Command> more(Target target, GpuBotOrders orders) {
        if (!target.caspar()) {
            return List.of();
        }
        int botId = target.bot().id();
        List<Integer> units = target.units();
        List<GpuBots.Order> current = target.orders();
        List<BoardScene.Command> items = new ArrayList<>();
        boolean someHeld = current.stream().anyMatch(GpuBots.Order::held);
        items.add(item("resume", text("resume"), someHeld && !allHeld(current), () -> orders.resume(botId, units)));
        items.add(item("clear", text("clearOrders"), current.stream().anyMatch(GpuBots.Order::any),
              () -> orders.clearOrders(botId, units)));
        items.add(item("removeLast", text("removeLastWaypoint"), current.stream().anyMatch(o -> o.waypoints() > 0),
              () -> orders.removeLastWaypoint(botId, units)));
        for (OffBoardDirection edge : EDGES) {
            items.add(item("exit." + edge.name(), text("exit." + edge.name()), true,
                  () -> orders.exitBy(botId, units, edge)));
        }

        for (OrderPriority priority : OrderPriority.values()) {
            items.add(item("priority." + priority.name(), text("priority." + priority.name()), true,
                  () -> orders.routePriority(botId, units, priority)));
        }
        return items;
    }

    /**
     * The travel row (CASPAR): a lance's formation, its spacing, pace and what it does under fire, which wait on a
     * formation; then the path to each waypoint, which a unit alone has too. Princess has none.
     */
    static List<GpuDeploySetup.Tile> travel(Target target, GpuHudState state) {
        if (!target.caspar()) {
            return List.of();
        }
        List<GpuDeploySetup.Tile> tiles = new ArrayList<>();
        GpuBots.Travel travel = travelOf(target);
        if (travel != null && target.units().size() > 1) {
            tiles.add(tile(FORMATION, List.of(travel.shape() == null ? text("formationNone")
                  : text("formationLed", shapeName(travel.shape()), unitName(travel.leader(), state))), 0, ""));
            String locked = travel.shape() == null ? text("needsFormation") : "";
            List<String> spacings = new ArrayList<>();
            for (int hexes = FormationOrder.MINIMUM_SPACING; hexes <= FormationOrder.MAXIMUM_SPACING; hexes++) {
                spacings.add(text("hexes", hexes));
            }
            tiles.add(tile(SPACING, spacings, travel.spacing() - FormationOrder.MINIMUM_SPACING, locked));
            tiles.add(tile(PACE, names(FormationPace.values(), "BotCommandPanel.Formations.pace."),
                  travel.pace().ordinal(), locked));
            tiles.add(tile(UNDER_FIRE, names(ContactRule.values(), "BotCommandPanel.Formations.contact."),
                  travel.underFire().ordinal(), locked));
        }
        GpuBots.Order order = target.wholeLance() ? null : target.bot().orders().get(target.unitId());
        GpuBotOrders.Path path = travel != null ? travel.path() : order == null ? null : order.path();
        if (path != null) {
            List<String> paths = new ArrayList<>();
            for (GpuBotOrders.Path each : GpuBotOrders.Path.values()) {
                paths.add(text("path." + each.name()));
            }
            tiles.add(tile(PATH, paths, path.ordinal(), ""));
        }
        return tiles;
    }

    /**
     * A travel tile's click: the formation's shapes and leader, or the tile's choices, above it. Each choice goes out
     * at once.
     */
    static void chooseTravel(Target target, String id, Actor face, GpuContextMenu menu, GpuBotOrders orders,
          GpuHudState state) {
        GpuDeploySetup.Tile tile = travel(target, state).stream().filter(each -> each.id().equals(id)).findFirst()
              .orElse(null);
        if (tile == null || tile.isLocked()) {
            return;
        }
        int botId = target.bot().id();
        List<Integer> units = target.units();
        GpuBots.Travel travel = travelOf(target);
        switch (id) {
            case FORMATION -> menu.commands(face, tile.caption(), formationItems(target, travel, orders, state));
            case SPACING -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> orders.travel(botId, units, travel.withSpacing(FormationOrder.MINIMUM_SPACING + index)));
            case PACE -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> orders.travel(botId, units, travel.withPace(FormationPace.values()[index])));
            case UNDER_FIRE -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> orders.travel(botId, units, travel.withUnderFire(ContactRule.values()[index])));
            case PATH -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> orders.path(botId, units, GpuBotOrders.Path.values()[index]));
            default -> { }
        }
    }

    /** The formation's menu: none or a shape, then the leader among the lance's units while it has a shape. */
    private static List<BoardScene.Command> formationItems(Target target, GpuBots.Travel travel, GpuBotOrders orders,
          GpuHudState state) {
        int botId = target.bot().id();
        List<Integer> units = target.units();
        List<BoardScene.Command> items = new ArrayList<>();
        items.add(choice("formation.none", text("formationNone"), travel.shape() == null, List.of(),
              () -> orders.travel(botId, units, travel.withShape(null))));
        for (FormationShape shape : FormationShape.values()) {
            items.add(choice("formation." + shape.name(), shapeName(shape), travel.shape() == shape, List.of(),
                  () -> orders.travel(botId, units, travel.withShape(shape))));
        }
        if (travel.shape() != null) {
            List<BoardScene.Command> leaders = new ArrayList<>();
            for (int unitId : units) {
                leaders.add(choice("leader." + unitId, unitName(unitId, state), travel.leader() == unitId, List.of(),
                      () -> orders.travel(botId, units, travel.withLeader(unitId))));
            }
            items.add(choice("leader", text("leader"), null, leaders, () -> { }));
        }
        return items;
    }

    /** How the target's lance travels, for a whole lance; null for a unit alone or a Princess lance. */
    private static GpuBots.Travel travelOf(Target target) {
        return target.wholeLance() && target.lance() != null ? target.lance().travel() : null;
    }

    private static GpuDeploySetup.Tile tile(String id, List<String> values, int selected, String locked) {
        return new GpuDeploySetup.Tile(id, text("travel." + id), values, selected, selected,
              GpuDeploySetup.Kind.PICK, 0, "", locked);
    }

    private static List<String> names(Enum<?>[] values, String prefix) {
        List<String> names = new ArrayList<>();
        for (Enum<?> value : values) {
            names.add(Messages.getString(prefix + value.name()));
        }
        return names;
    }

    private static String shapeName(FormationShape shape) {
        return Messages.getString("BotCommandPanel.Formations.shape." + shape.name());
    }

    private static String unitName(int unitId, GpuHudState state) {
        GpuBattleStatus.UnitStatus unit = state.presented(unitId);
        return unit == null ? Messages.getString("GpuBoard.hud.bots.unit", unitId) : unit.chassis();
    }

    private static BoardScene.Command choice(String id, String label, Boolean selected,
          List<BoardScene.Command> children, Runnable action) {
        return new BoardScene.Command("dock.bot." + id, label, "", true, false, false, children, action, "",
              selected);
    }

    /** Move to…: a hex picked on the board becomes the units' new route (a Princess unit's only waypoint). */
    static void moveTo(Target target, GpuBotOrders orders, GpuHudState state) {
        orders.moveTo(target.bot().id(), target.units(), text("pickMove", name(target, state)));
    }

    /** Add waypoint…: hexes picked on the board are added to the end of the units' routes. */
    static void addWaypoints(Target target, GpuBotOrders orders, GpuHudState state) {
        orders.addWaypoints(target.bot().id(), target.units(), text("pickWaypoints", name(target, state)));
    }

    /** The head: "Orders for Fire lance" or "Orders for Archer". */
    static String head(Target target, GpuHudState state) {
        return text("head", name(target, state));
    }

    /** The foot: a follower leaves its formation on a new route; empty otherwise. */
    static String note(Target target) {
        if (target.wholeLance()) {
            return "";
        }
        GpuBots.Order order = target.bot().orders().get(target.unitId());
        return order != null && order.follows() && target.lance() != null
              ? text("noteFollower", target.lance().name()) : "";
    }

    /** The lance's name, or the unit's chassis. */
    static String name(Target target, GpuHudState state) {
        if (target.wholeLance()) {
            return target.lance().name();
        }
        return unitName(target.unitId(), state);
    }

    private static boolean allHeld(List<GpuBots.Order> orders) {
        return !orders.isEmpty() && orders.stream().allMatch(GpuBots.Order::held);
    }

    private static BoardScene.Command item(String id, String label, boolean enabled, Runnable action) {
        return new BoardScene.Command("dock.bot." + id, label, "", enabled, false, List.of(), action);
    }

    private static String text(String key, Object... args) {
        return Messages.getString("GpuBoard.hud.dock.bot." + key, args);
    }
}
