/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

import com.badlogic.gdx.scenes.scene2d.Actor;
import megamek.client.bot.AIType;
import megamek.client.lobby.LanceRoleForm;
import megamek.client.ui.Messages;
import megamek.common.OffBoardDirection;
import megamek.common.orders.ContactRule;
import megamek.common.orders.FormationOrder;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.LanceRole;
import megamek.common.orders.LanceRoles;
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
    /** A convoy's tile in place of Path, and an escort's tiles in place of the travel row. */
    static final String END = "end";
    static final String ESCORTING = "escorting";
    static final String PLACES = "places";
    static final String DISTANCE = "distance";
    static final String ON_CONTACT = "onContact";
    static final String GONE = "gone";

    private static final OffBoardDirection[] EDGES = { OffBoardDirection.NORTH, OffBoardDirection.EAST,
          OffBoardDirection.SOUTH, OffBoardDirection.WEST };
    private static final String SEPARATOR = " · ";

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

    /** A segment of the head's role switch: its caption, whether it is the role, and why it can't be chosen. */
    record RoleOption(String label, boolean pressed, String locked) {
        boolean enabled() {
            return locked.isEmpty();
        }
    }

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
     * The travel tiles in their rows (CASPAR): a lance's formation, its spacing, pace and what it does under fire, which
     * wait on a formation; then the path to each waypoint, which a unit alone has too. A convoy shows what it does at
     * the end instead of the path; an escort shows whom it guards and how instead of all of them. A unit in a lance with
     * a role shows the role's tiles locked. Princess has none.
     */
    static List<List<GpuDeploySetup.Tile>> travelRows(Target target, GpuHudState state) {
        if (!target.caspar()) {
            return List.of();
        }
        LanceRole role = target.lance() == null ? null : target.lance().current();
        if (role != null && role.isEscort()) {
            return escortRows(target);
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
        boolean convoy = role != null && role.isConvoy();
        String lanceSets = convoy ? roleLocked(target) : "";
        GpuBots.Order order = target.wholeLance() ? null : target.bot().orders().get(target.unitId());
        GpuBotOrders.Path path = travel != null ? travel.path() : order == null ? null : order.path();
        // A convoy always takes the fastest way, so its lance has no path to choose
        if (path != null && !(convoy && target.wholeLance())) {
            List<String> paths = new ArrayList<>();
            for (GpuBotOrders.Path each : GpuBotOrders.Path.values()) {
                paths.add(text("path." + each.name()));
            }
            tiles.add(tile(PATH, paths, path.ordinal(), lanceSets));
        }
        if (convoy) {
            List<String> ends = new ArrayList<>();
            for (OffBoardDirection edge : LanceRoleForm.EDGES) {
                ends.add(text("end." + edge.name()));
            }
            ends.add(text("end.wait"));
            int edge = Math.max(0, LanceRoleForm.EDGES.indexOf(role.getExitEdge()));
            tiles.add(tile(END, ends, role.isWaitingAtRouteEnd() ? LanceRoleForm.EDGES.size() : edge, lanceSets));
        }
        return tiles.isEmpty() ? List.of() : List.of(tiles);
    }

    /**
     * An escort's tiles: whom it guards and where it keeps round them, then how far out, what it does on contact and
     * when the convoy is gone. A unit shows the first row, locked. Without its convoy only a new one can be picked.
     */
    private static List<List<GpuDeploySetup.Tile>> escortRows(Target target) {
        LanceRoleForm form = form(target);
        boolean guarded = guardedIndex(target) >= 0;
        String locked = roleLocked(target);
        String lost = locked.isEmpty() && !guarded ? text("convoyGone") : locked;
        List<String> convoys = new ArrayList<>(form.convoys().stream().map(LanceRoles.ConvoyChoice::name).toList());
        if (!guarded) {
            convoys.add(text("convoyGone"));
        }
        List<String> places = new ArrayList<>();
        for (LanceRole.Position position : LanceRole.Position.values()) {
            if (form.holds(position)) {
                places.add(LanceRoleForm.positionName(position));
            }
        }
        List<GpuDeploySetup.Tile> first = List.of(
              tile(ESCORTING, convoys, guarded ? form.convoy() : convoys.size() - 1, locked),
              tile(PLACES, List.of(String.join(SEPARATOR, places)), 0, lost));
        if (!target.wholeLance()) {
            return List.of(first);
        }
        return List.of(first, List.of(
              tile(DISTANCE, names(LanceRole.Distance.values(), LanceRoleForm::distanceName),
                    form.distance().ordinal(), lost),
              tile(ON_CONTACT, names(LanceRoleForm.OnContact.values(), LanceRoleForm::onContactName),
                    form.onContact().ordinal(), lost),
              tile(GONE, names(LanceRole.WhenConvoyGone.values(), LanceRoleForm::goneName), form.gone().ordinal(),
                    lost)));
    }

    /** The travel tiles of every row, in order. */
    static List<GpuDeploySetup.Tile> travel(Target target, GpuHudState state) {
        return travelRows(target, state).stream().flatMap(List::stream).toList();
    }

    /**
     * A travel tile's click: the formation's shapes and leader, the places round the convoy, or the tile's choices,
     * above it. Each choice goes out at once.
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
            case END -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> editRole(target, orders, form -> {
                      form.waits(index >= LanceRoleForm.EDGES.size());
                      if (!form.waits()) {
                          form.exitEdge(LanceRoleForm.EDGES.get(index));
                      }
                  }));
            case ESCORTING -> chooseConvoy(target, face, menu, orders, tile.values(), tile.selected());
            case PLACES -> {
                LanceRoleForm form = form(target);
                menu.panel(face, tile.caption(),
                      kit -> LobbyBotOrderViews.formation(kit, form, () -> sendRole(target, form, orders), true));
            }
            case DISTANCE -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> editRole(target, orders, form -> form.distance(LanceRole.Distance.values()[index])));
            case ON_CONTACT -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> editRole(target, orders,
                        form -> form.onContact(LanceRoleForm.OnContact.values()[index])));
            case GONE -> menu.choices(face, tile.caption(), null, tile.values(), tile.selected(),
                  index -> editRole(target, orders, form -> form.gone(LanceRole.WhenConvoyGone.values()[index])));
            default -> { }
        }
    }

    /** The Escorting list's group captions: the convoys first, then the lances that become one when picked. */
    private static String escortHeading(List<LanceRoles.ConvoyChoice> convoys, int index) {
        if (index >= convoys.size()) {
            return null;
        }
        boolean convoy = convoys.get(index).isConvoy();
        if (index == 0) {
            return text(convoy ? "convoys" : "becomesConvoy");
        }
        return !convoy && convoys.get(index - 1).isConvoy() ? text("becomesConvoy") : null;
    }

    /**
     * The head's role switch for a CASPAR lance and its units: None, Convoy and Escort, the role pressed. A unit's
     * switch shows its lance's role, locked; Escort needs another lance to guard. Empty for anything else.
     */
    static List<RoleOption> roles(Target target) {
        GpuBots.Role role = roleOf(target);
        if (role == null) {
            return List.of();
        }
        LanceRoleForm.Choice current = form(target).choice();
        String locked = roleLocked(target);
        List<RoleOption> options = new ArrayList<>();
        for (LanceRoleForm.Choice choice : LanceRoleForm.Choice.values()) {
            boolean noConvoy = choice == LanceRoleForm.Choice.ESCORT && role.convoys().isEmpty() && choice != current;
            options.add(new RoleOption(LanceRoleForm.choiceName(choice), choice == current,
                  noConvoy && locked.isEmpty() ? Messages.getString("BotCommandPanel.Role.escort.noConvoy") : locked));
        }
        return options;
    }

    /**
     * A click on the role switch's segment {@code index}: the lance takes that role, a convoy leaving by the edge
     * opposite where it deployed unless it had one set before. Escort first asks which lance to guard, above
     * {@code face}, since guarding a lance that is not a convoy makes it one; nothing changes until one is picked.
     */
    static void chooseRole(Target target, int index, GpuBotOrders orders, Actor face, GpuContextMenu menu) {
        List<RoleOption> options = roles(target);
        if (index < 0 || index >= options.size() || !options.get(index).enabled() || options.get(index).pressed()) {
            return;
        }
        LanceRoleForm.Choice choice = LanceRoleForm.Choice.values()[index];
        if (choice == LanceRoleForm.Choice.ESCORT) {
            List<String> convoys = roleOf(target).convoys().stream().map(LanceRoles.ConvoyChoice::name).toList();
            chooseConvoy(target, face, menu, orders, convoys, -1);
            return;
        }
        editRole(target, orders, form -> form.choice(choice));
    }

    /** The lances an escort can guard, above {@code face}: the one picked is guarded at once. */
    private static void chooseConvoy(Target target, Actor face, GpuContextMenu menu, GpuBotOrders orders,
          List<String> names, int selected) {
        List<LanceRoles.ConvoyChoice> convoys = roleOf(target).convoys();
        menu.choices(face, text("travel." + ESCORTING), null, names, index -> escortHeading(convoys, index), selected,
              index -> {
                  if (index < convoys.size()) {
                      editRole(target, orders, form -> {
                          form.choice(LanceRoleForm.Choice.ESCORT);
                          form.convoy(index);
                      });
                  }
              });
    }

    /** Sends the target lance's role as {@code edit} changes it. */
    private static void editRole(Target target, GpuBotOrders orders, Consumer<LanceRoleForm> edit) {
        LanceRoleForm form = form(target);
        edit.accept(form);
        sendRole(target, form, orders);
    }

    private static void sendRole(Target target, LanceRoleForm form, GpuBotOrders orders) {
        if (form.complete()) {
            orders.role(target.bot().id(), target.lance().units(), form.role(), form.lanceToMakeConvoy());
        }
    }

    /** The target lance's role as the lobby's role card holds it. */
    private static LanceRoleForm form(Target target) {
        GpuBots.Role role = roleOf(target);
        return new LanceRoleForm(target.lance().name(), role.convoys(), role.exitEdge(), role.current());
    }

    /** The target's lance role choices, or null for Princess and a unit outside a lance. */
    private static GpuBots.Role roleOf(Target target) {
        return target.caspar() && target.lance() != null ? target.lance().role() : null;
    }

    /** The index of the lance an escort guards among the lances it can guard; -1 when it is gone or none. */
    private static int guardedIndex(Target target) {
        GpuBots.Role role = roleOf(target);
        LanceRole current = role == null ? null : role.current();
        if (current == null || !current.isEscort()) {
            return -1;
        }
        for (int index = 0; index < role.convoys().size(); index++) {
            if (role.convoys().get(index).forceId() == current.getConvoyForceId()) {
                return index;
            }
        }
        return -1;
    }

    /** Why a unit can't change what its lance's role sets; empty for the whole lance. */
    private static String roleLocked(Target target) {
        return target.wholeLance() ? "" : text("roleLocked", target.lance().name());
    }

    /**
     * Why Move to and Add waypoint are off: an escort keeps its place round the convoy, so the bot ignores its route.
     * Empty when they work; an escort lance's dock doesn't show them.
     */
    static String routeLocked(Target target) {
        LanceRole role = target.lance() == null || !target.caspar() ? null : target.lance().current();
        return role != null && role.isEscort() ? text("escortKeepsPlace") : "";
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

    private static <E> List<String> names(E[] values, Function<E, String> name) {
        return Arrays.stream(values).map(name).toList();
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
