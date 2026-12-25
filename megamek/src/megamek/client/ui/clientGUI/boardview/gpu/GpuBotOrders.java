/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import megamek.client.bot.AIType;
import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.client.bot.princess.BehaviorChange;
import megamek.client.bot.princess.BehaviorChange.Trait;
import megamek.client.bot.princess.BehaviorSettings;
import megamek.client.bot.princess.BotOrder;
import megamek.client.bot.princess.CardinalEdge;
import megamek.client.bot.princess.CombatPosture;
import megamek.client.bot.princess.PrincessException;
import megamek.client.bot.princess.Tactic;
import megamek.client.lobby.BotSetupForm.Personality;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBots.Control;
import megamek.client.ui.dialogs.BotCommands.HexTargetPicker;
import megamek.client.ui.dialogs.BotCommands.MoveOrderCommands;
import megamek.common.OffBoardDirection;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.equipment.GunEmplacement;
import megamek.common.game.BotStatus;
import megamek.common.game.Game;
import megamek.common.orders.FormationOrder;
import megamek.common.orders.LanceRole;
import megamek.common.orders.LanceRoles;
import megamek.common.orders.OrderPriority;
import megamek.common.orders.RouteStyle;
import megamek.common.orders.UnitOrderAction;
import megamek.common.orders.UnitOrderRequest;
import megamek.common.orders.UnitOrders;
import megamek.common.orders.WaypointOrder;
import megamek.common.orders.WaypointOrder.RoutePlan;
import megamek.common.units.BuildingEntity;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;

/**
 * The bot sheet's commands. Each is called on the render thread, runs on the EDT through {@link GpuBoardSource#command}
 * and goes to the bot as a typed message, never as chat; it carries only the value the player changed. The control
 * then shows as sending ({@link GpuBots#sending}) until the bot reports.
 */
final class GpuBotOrders {
    private static final MMLogger LOGGER = MMLogger.create(GpuBotOrders.class);

    /** Where the messages go: the client, or a test's recorder. */
    interface Sender {
        void behavior(int botId, List<BehaviorChange> changes);

        void order(int botId, BotOrder order);

        /** Orders for CASPAR units, applied by the server in this order. */
        void units(List<UnitOrderRequest> orders);
    }

    /**
     * How a CASPAR unit finds its way to each waypoint: turn by turn as it sees best, or planned once for the leg in a
     * style. The dock's Path choice; a route's first waypoint the player set carries it.
     */
    enum Path {
        TURN_BY_TURN(RoutePlan.NONE, RouteStyle.FASTEST),
        FASTEST(RoutePlan.PLAN_LEG, RouteStyle.FASTEST),
        BALANCED(RoutePlan.PLAN_LEG, RouteStyle.BALANCED),
        COVERED(RoutePlan.PLAN_LEG, RouteStyle.COVERED);

        private final RoutePlan plan;
        private final RouteStyle style;

        Path(RoutePlan plan, RouteStyle style) {
            this.plan = plan;
            this.style = style;
        }

        /** The path of a waypoint the player set; a planned turning point carries none. */
        static Path of(WaypointOrder order) {
            if (order.getRoutePlan() != RoutePlan.PLAN_LEG) {
                return TURN_BY_TURN;
            }
            return switch (order.getRouteStyle()) {
                case FASTEST -> FASTEST;
                case BALANCED -> BALANCED;
                case COVERED -> COVERED;
            };
        }

        /** The path of the first waypoint of {@code orders}' route the player set, or null without one. */
        static Path of(UnitOrders orders) {
            return orders.getWaypointOrders().stream().filter(order -> !order.isPlannedTurn()).findFirst()
                  .map(Path::of).orElse(null);
        }

        /** The route's orders with this path to each waypoint; turning points stay turning points. */
        List<WaypointOrder> applied(List<WaypointOrder> orders) {
            return MoveOrderCommands.withRoutePlan(orders, plan == RoutePlan.PLAN_LEG, style);
        }

        WaypointOrder applied(WaypointOrder order) {
            return applied(List.of(order)).get(0);
        }
    }

    private final GpuBoardSource source;
    private final GpuBots bots;
    private final Sender sender;

    GpuBotOrders(GpuBoardSource source, GpuBots bots, Sender sender) {
        this.source = source;
        this.bots = bots;
        this.sender = sender;
    }

    /** The client of {@code source}'s game, or a sender that drops the messages when there is none. */
    static Sender clientOf(GpuBoardSource source) {
        return new Sender() {
            @Override
            public void behavior(int botId, List<BehaviorChange> changes) {
                var gui = source.currentView().getClientgui();
                if (gui != null) {
                    gui.getClient().sendBotBehaviorChange(botId, changes);
                }
            }

            @Override
            public void order(int botId, BotOrder order) {
                var gui = source.currentView().getClientgui();
                if (gui != null) {
                    gui.getClient().sendBotOrder(botId, order);
                }
            }

            @Override
            public void units(List<UnitOrderRequest> orders) {
                var gui = source.currentView().getClientgui();
                if (gui != null) {
                    gui.getClient().sendUnitOrders(orders);
                }
            }
        };
    }

    /** Takes {@code personality}'s behavior values; the posture, targets and retreat stay. */
    void personality(int botId, Personality personality) {
        source.command(() -> {
            BehaviorSettings preset = bots.presets().get(personality.preset());
            if (preset == null) {
                LOGGER.warn("No stored preset {} for the personality {}", personality.preset(), personality);
                return;
            }
            BehaviorSettings copy;
            try {
                copy = preset.getCopy();
            } catch (PrincessException failure) {
                LOGGER.error(failure, "Could not copy the preset {}", personality.preset());
                return;
            }
            Map<Trait, Integer> traits = new EnumMap<>(Trait.class);
            for (Trait trait : Trait.values()) {
                traits.put(trait, trait.of(copy));
            }
            bots.sending(botId, Control.PERSONALITY, asked -> asked.personality(personality, traits));
            send(botId, Control.PERSONALITY, new BehaviorChange.Style(copy));
        });
    }

    void posture(int botId, CombatPosture posture) {
        source.command(() -> {
            bots.sending(botId, Control.POSTURE, asked -> asked.posture(posture));
            send(botId, Control.POSTURE, new BehaviorChange.Posture(posture));
        });
    }

    /** Sets one behavior index, 0 to 10. */
    void trait(int botId, Trait trait, int value) {
        source.command(() -> {
            bots.sending(botId, Control.TRAITS, asked -> asked.trait(trait, value));
            send(botId, Control.TRAITS, new BehaviorChange.Index(trait, value));
        });
    }

    /**
     * Sets the indices of {@code tactic}. No Prisoners has none: it forgives no one, so the bot stops ignoring units
     * and holds a blood feud against every enemy player.
     */
    void tactic(int botId, Tactic tactic) {
        source.command(() -> {
            List<BehaviorChange> changes = new ArrayList<>(tactic.indices());
            if (tactic.dropsMercy()) {
                changes.add(new BehaviorChange.ClearIgnored());
            }
            bots.sending(botId, Control.TACTIC, asked -> tactic.indices()
                  .forEach(index -> asked.trait(index.trait(), index.value())));
            send(botId, Control.TACTIC, changes);
            if (tactic.dropsMercy()) {
                for (Player enemy : enemyPlayers(botId)) {
                    sender.order(botId, new BotOrder.BloodFeud(enemy.getId()));
                }
            }
        });
    }

    void hold(int botId, boolean hold) {
        source.command(() -> {
            bots.sending(botId, Control.HOLD, asked -> asked.hold(hold));
            sender.order(botId, new BotOrder.Hold(hold));
        });
    }

    /** Sends every unit off the board by {@code edge}, or calls the retreat off with {@link CardinalEdge#NONE}. */
    void retreat(int botId, CardinalEdge edge) {
        source.command(() -> {
            bots.sending(botId, Control.RETREAT, asked -> asked.retreat(edge));
            send(botId, Control.RETREAT, new BehaviorChange.Retreat(edge));
        });
    }

    /** Sets a unit's target priority, 1 (first) to 5, or takes it off the list with 0. */
    void priority(int botId, int unitId, int priority) {
        source.command(() -> {
            bots.sending(botId, Control.PRIORITY, asked -> asked.priority(unitId, priority));
            send(botId, Control.PRIORITY, new BehaviorChange.PriorityTarget(unitId, priority));
        });
    }

    /** Adds or removes a strategic hex. */
    void hex(int botId, Coords hex, boolean add) {
        source.command(() -> {
            bots.sending(botId, Control.HEX, asked -> { });
            send(botId, Control.HEX, new BehaviorChange.StrategicHex(hex, add));
        });
    }

    /**
     * Starts a pick of strategic hexes on the board, which the hint line's chip shows as {@code description} with
     * Done and Cancel: Done adds the clicked hexes, Cancel adds none. Without a client there is no board to pick on.
     */
    void pickHexes(int botId, String description) {
        source.command(() -> {
            BoardClientState view = source.currentView();
            ClientGUI gui = view.getClientgui();
            if (gui == null) {
                return;
            }
            new HexTargetPicker(gui, view, description, false, 0, picked -> {
                List<BehaviorChange> changes = new ArrayList<>();
                for (String number : picked.split("-")) {
                    changes.add(new BehaviorChange.StrategicHex(Coords.parseHexNumber(number), true));
                }
                bots.sending(botId, Control.HEX, asked -> { });
                send(botId, Control.HEX, changes);
            }).start();
        });
    }

    /** Adds units to the ignored units, or takes them off. */
    void ignore(int botId, Set<Integer> unitIds, boolean add) {
        source.command(() -> {
            bots.sending(botId, Control.IGNORE, asked -> { });
            send(botId, Control.IGNORE, new BehaviorChange.Ignore(unitIds, add));
        });
    }

    /** Ignores every enemy gun emplacement and building, as the Ignore Turrets command does. */
    void ignoreTurrets(int botId) {
        source.command(() -> {
            Game game = source.currentView().game;
            Player bot = game.getPlayer(botId);
            Set<Integer> turrets = new HashSet<>();
            for (Entity entity : game.getEntitiesVector()) {
                if ((entity instanceof GunEmplacement || entity instanceof BuildingEntity)
                      && (bot == null || bot.isEnemyOf(entity.getOwner()))) {
                    turrets.add(entity.getId());
                }
            }
            if (!turrets.isEmpty()) {
                bots.sending(botId, Control.IGNORE, asked -> { });
                send(botId, Control.IGNORE, new BehaviorChange.Ignore(turrets, true));
            }
        });
    }

    void clearIgnored(int botId) {
        source.command(() -> {
            bots.sending(botId, Control.IGNORE, asked -> { });
            send(botId, Control.IGNORE, new BehaviorChange.ClearIgnored());
        });
    }

    /** The bot holds a grudge against {@code playerId}, as if that player had broken the rules of honor. */
    void bloodFeud(int botId, int playerId) {
        source.command(() -> {
            bots.sending(botId, Control.BLOOD_FEUD, asked -> { });
            sender.order(botId, new BotOrder.BloodFeud(playerId));
        });
    }

    /** Has the bot's TAG-carrying units designate {@code unitId}. */
    void tag(int botId, int unitId) {
        source.command(() -> {
            bots.sending(botId, Control.TAG, asked -> { });
            sender.order(botId, new BotOrder.TagTarget(unitId));
        });
    }

    void clearTags(int botId) {
        source.command(() -> {
            bots.sending(botId, Control.TAG, asked -> { });
            sender.order(botId, new BotOrder.ClearTagTargets());
        });
    }

    /** Gives every gun of the bot {@code order}: fire at will, hold fire, counter-battery or a fire mission. */
    void artillery(int botId, ArtilleryOrder order, SpecialAmmo ammo, List<Coords> hexes) {
        List<Coords> targets = List.copyOf(hexes);
        source.command(() -> {
            bots.sending(botId, Control.ARTILLERY, asked -> asked.artillery(now -> now.withOrder(order, ammo,
                  targets)));
            sender.order(botId, new BotOrder.Artillery(order, ammo, targets));
        });
    }

    /**
     * Starts a pick of any number of hexes on the board for a barrage, shown as {@code description}; Done hands them to
     * {@code picked} on the EDT, Cancel picks none.
     */
    void pickFireHexes(String description, Consumer<List<Coords>> picked) {
        pick(description, false, picked);
    }

    /**
     * Starts an aim of a fire mission on the board, shown as {@code description}: each clicked hex goes to
     * {@code aimed} at once on the EDT, Cancel runs {@code cancelled}. Done ends it.
     */
    void aimFire(String description, Consumer<Coords> aimed, Runnable cancelled) {
        source.command(() -> {
            BoardClientState view = source.currentView();
            ClientGUI gui = view.getClientgui();
            if (gui != null) {
                new HexTargetPicker(gui, view, description, aimed, cancelled).start();
            }
        });
    }

    /** Turns shoot-and-scoot on or off; off also drops the hex the guns pull back to. */
    void shootAndScoot(int botId, boolean scoot) {
        source.command(() -> {
            bots.sending(botId, Control.SCOOT, asked -> asked.artillery(now -> now.withScoot(scoot)
                  .withScootHex(scoot ? now.scootHex() : null)));
            sender.order(botId, new BotOrder.ShootAndScoot(scoot));
        });
    }

    /** Drops the hex the guns pull back to, so they pull back on their own. */
    void clearScootHex(int botId) {
        source.command(() -> scootHex(botId, null));
    }

    /** Starts a pick of the hex the guns pull back to, shown as {@code description}; it turns shoot-and-scoot on. */
    void pickScootHex(int botId, String description) {
        pick(description, true, 1, hexes -> scootHex(botId, hexes.get(0)));
    }

    /** EDT. */
    private void scootHex(int botId, Coords hex) {
        bots.sending(botId, Control.SCOOT, asked -> asked.artillery(now -> now.withScootHex(hex)
              .withScoot(hex != null || now.scoot())));
        sender.order(botId, new BotOrder.ScootHex(hex));
    }

    // ------------------------------------------------------------------ unit orders (the dock)

    /**
     * Starts a pick of one hex on the board, shown as {@code description}, and sends the units there: a CASPAR unit
     * on a new route, a Princess unit with that hex as its only waypoint.
     */
    void moveTo(int botId, List<Integer> unitIds, String description) {
        pick(description, true, hexes -> routeOrders(botId, unitIds, hexes, false));
    }

    /** Starts a pick of hexes on the board, shown as {@code description}, and adds them to the units' routes. */
    void addWaypoints(int botId, List<Integer> unitIds, String description) {
        pick(description, false, hexes -> routeOrders(botId, unitIds, hexes, true));
    }

    /** CASPAR units drop their route and hold where they are, keeping their formation, until Resume or a new route. */
    void holdUnits(int botId, List<Integer> unitIds) {
        units(botId, unitIds, UnitOrderAction.HOLD_POSITION);
    }

    void resume(int botId, List<Integer> unitIds) {
        units(botId, unitIds, UnitOrderAction.RESUME);
    }

    /** Clears a CASPAR unit's orders, or a Princess unit's waypoints. */
    void clearOrders(int botId, List<Integer> unitIds) {
        source.command(() -> {
            if (caspar(botId)) {
                sender.units(each(unitIds, UnitOrderAction.CLEAR));
            } else {
                unitIds.forEach(unitId -> sender.order(botId, new BotOrder.ClearWaypoints(unitId)));
            }
        });
    }

    void removeLastWaypoint(int botId, List<Integer> unitIds) {
        source.command(() -> {
            if (caspar(botId)) {
                sender.units(each(unitIds, UnitOrderAction.REMOVE_LAST));
            } else {
                unitIds.forEach(unitId -> sender.order(botId, new BotOrder.RemoveLastWaypoint(unitId)));
            }
        });
    }

    /**
     * CASPAR units leave the board by the bot's retreat edge, or by the edge nearest the first unit when the bot has
     * none of the four.
     */
    void retreatUnits(int botId, List<Integer> unitIds) {
        source.command(() -> {
            Game game = source.currentView().game;
            BehaviorSettings settings = settings(game, botId);
            OffBoardDirection edge = retreatEdge(game, settings == null ? CardinalEdge.NONE
                  : settings.getRetreatEdge(), unitIds);
            if (edge != OffBoardDirection.NONE) {
                sender.units(unitIds.stream()
                      .map(unitId -> UnitOrderRequest.edge(unitId, UnitOrderAction.EXIT_BY_EDGE, edge)).toList());
            }
        });
    }

    void exitBy(int botId, List<Integer> unitIds, OffBoardDirection edge) {
        source.command(() -> sender.units(unitIds.stream()
              .map(unitId -> UnitOrderRequest.edge(unitId, UnitOrderAction.EXIT_BY_EDGE, edge)).toList()));
    }

    /** Puts a CASPAR lance in the formation {@code travel} sets, or takes it out of formation without a shape. */
    void travel(int botId, List<Integer> unitIds, GpuBots.Travel travel) {
        source.command(() -> send(travelOrders(source.currentView().game, unitIds, travel)));
    }

    /** The path CASPAR units take to each waypoint of their route, and of the next one they get. */
    void path(int botId, List<Integer> unitIds, Path path) {
        source.command(() -> {
            bots.choosePath(unitIds, path);
            send(pathOrders(source.currentView().game, unitIds, path));
        });
    }

    /**
     * Gives a CASPAR lance {@code role}, null for none, as the lobby's Role card does: the lance an escort guards
     * becomes a convoy first when it is not one ({@code makeConvoy}), and a convoy goes into a Column unless it has a
     * shape.
     */
    void role(int botId, List<Integer> unitIds, LanceRole role, Optional<LanceRoles.ConvoyChoice> makeConvoy) {
        source.command(() -> {
            Game game = source.currentView().game;
            List<UnitOrderRequest> orders = new ArrayList<>();
            makeConvoy.ifPresent(guarded -> {
                orders.addAll(MoveOrderCommands.makeConvoyOrders(LanceRoles.unitsOf(game, guarded.forceId()),
                      guarded.newExitEdge()));
                LOGGER.info("[BotOrders] {} made a convoy, leaving by the {} edge", guarded.name(),
                      guarded.newExitEdge());
            });
            List<Entity> units = unitIds.stream().map(game::getEntity).filter(Objects::nonNull).toList();
            orders.addAll(MoveOrderCommands.roleOrders(units, role));
            orders.addAll(MoveOrderCommands.convoyColumnOrders(units, role));
            LOGGER.info("[BotOrders] bot {} role {} for {} units", botId, role == null ? LanceRole.NONE_TEXT : role,
                  units.size());
            send(orders);
        });
    }

    private void send(List<UnitOrderRequest> orders) {
        if (!orders.isEmpty()) {
            sender.units(orders);
        }
    }

    /**
     * Changes the waypoint at {@code hex}, the {@code index}th of the route {@code guideId} leads, for every unit
     * following that route ({@code unitIds}); the route is read again first, and nothing goes when the waypoint is gone.
     */
    void editWaypoint(List<Integer> unitIds, int guideId, int index, Coords hex, UnaryOperator<WaypointOrder> edit) {
        source.command(() -> onRoute(guideId, index, hex, (orders, at) -> {
            WaypointOrder edited = edit.apply(orders.getWaypointOrder(at));
            return edited.equals(orders.getWaypointOrder(at)) ? List.of()
                  : waypointEdit(unitIds, orders, at, edited);
        }));
    }

    /** Moves that waypoint to {@code to}. A Princess unit gets its waypoints again with it moved. */
    void moveWaypoint(int botId, List<Integer> unitIds, int guideId, int index, Coords hex, Coords to) {
        source.command(() -> {
            if (caspar(botId)) {
                onRoute(guideId, index, hex, (orders, at) -> waypointMove(unitIds, orders, at, to));
            } else {
                princessWaypoints(botId, unitIds, index, hex, waypoints -> waypoints.set(index, to));
            }
        });
    }

    /** Takes that waypoint off the route, or off a Princess unit's waypoints. */
    void removeWaypoint(int botId, List<Integer> unitIds, int guideId, int index, Coords hex) {
        source.command(() -> {
            if (caspar(botId)) {
                onRoute(guideId, index, hex, (orders, at) -> waypointRemove(unitIds, orders, at));
            } else {
                princessWaypoints(botId, unitIds, index, hex, waypoints -> waypoints.remove(index));
            }
        });
    }

    /** EDT: sends what {@code edit} makes of the guide's route at the waypoint, when it is still at {@code hex}. */
    private void onRoute(int guideId, int index, Coords hex,
          BiFunction<UnitOrders, Integer, List<UnitOrderRequest>> edit) {
        Entity guide = source.currentView().game.getEntity(guideId);
        if (guide == null) {
            return;
        }
        UnitOrders orders = guide.getUnitOrders();
        int at = waypointAt(orders.getRoute(), index, hex);
        if (at >= 0) {
            send(edit.apply(orders, at));
        }
    }

    /** EDT: each Princess unit's waypoints, changed by {@code edit} while the waypoint is still at {@code hex}. */
    private void princessWaypoints(int botId, List<Integer> unitIds, int index, Coords hex,
          Consumer<List<Coords>> edit) {
        BotStatus status = source.currentView().game.getBotStatus(botId);
        for (int unitId : unitIds) {
            List<Coords> waypoints = new ArrayList<>(status.waypointsOf(unitId));
            if (index < waypoints.size() && waypoints.get(index).equals(hex)) {
                edit.accept(waypoints);
                sender.order(botId, waypoints.isEmpty() ? new BotOrder.ClearWaypoints(unitId)
                      : new BotOrder.SetWaypoints(unitId, waypoints));
            }
        }
    }

    void routePriority(int botId, List<Integer> unitIds, OrderPriority priority) {
        source.command(() -> sender.units(unitIds.stream()
              .map(unitId -> UnitOrderRequest.priority(unitId, priority)).toList()));
    }

    /** The CASPAR unit joins its lance's formation again, after the last unit, on the leader's route. */
    void rejoin(int botId, int unitId, int leaderId) {
        source.command(() -> sender.units(rejoinOrders(source.currentView().game, unitId, leaderId)));
    }

    private void units(int botId, List<Integer> unitIds, UnitOrderAction action) {
        source.command(() -> sender.units(each(unitIds, action)));
    }

    /** Runs a board pick on the EDT; without a client there is no board to pick on. */
    private void pick(String description, boolean single, Consumer<List<Coords>> picked) {
        pick(description, single, 0, picked);
    }

    /** Runs a board pick of up to {@code max} hexes (0: any number) on the EDT. */
    private void pick(String description, boolean single, int max, Consumer<List<Coords>> picked) {
        source.command(() -> {
            BoardClientState view = source.currentView();
            ClientGUI gui = view.getClientgui();
            if (gui == null) {
                return;
            }
            new HexTargetPicker(gui, view, description, single, max, numbers -> picked.accept(hexes(numbers)))
                  .start();
        });
    }

    /** EDT: the picked hexes as a new route ({@code add} false) or added to it. */
    void routeOrders(int botId, List<Integer> unitIds, List<Coords> hexes, boolean add) {
        if (hexes.isEmpty()) {
            return;
        }
        if (caspar(botId)) {
            sender.units(routeOrders(source.currentView().game, unitIds, hexes, add, bots::path));
        } else {
            for (int unitId : unitIds) {
                sender.order(botId, add ? new BotOrder.AddWaypoints(unitId, hexes)
                      : new BotOrder.SetWaypoints(unitId, hexes));
            }
        }
    }

    /**
     * A new route, or hexes added to it, for each unit, each new waypoint passed through on the unit's path
     * ({@code paths}). A unit that follows a leader outside {@code unitIds} leaves that formation first, so it goes
     * where it was sent rather than back to its leader; a lance keeps its own. Added hexes take over leaving the board
     * from the route's old end.
     */
    static List<UnitOrderRequest> routeOrders(Game game, List<Integer> unitIds, List<Coords> hexes, boolean add,
          Function<Entity, Path> paths) {
        List<UnitOrderRequest> orders = new ArrayList<>();
        for (int unitId : unitIds) {
            Entity unit = game.getEntity(unitId);
            UnitOrders current = unit == null ? UnitOrders.NONE : unit.getUnitOrders();
            boolean followsOther = current.getFormation()
                  .map(formation -> !unitIds.contains(formation.getLeaderId())).orElse(false);
            if (followsOther && !add) {
                orders.add(UnitOrderRequest.of(unitId, UnitOrderAction.FORMATION_OFF));
            }
            Path path = unit == null ? Path.TURN_BY_TURN : paths.apply(unit);
            List<WaypointOrder> added = new ArrayList<>();
            hexes.forEach(hex -> added.add(path.applied(WaypointOrder.PASS_THROUGH)));
            List<WaypointOrder> kept = current.getWaypointOrders();
            if (!add) {
                orders.add(UnitOrderRequest.route(unitId, hexes, added, null));
            } else if (!kept.isEmpty() && kept.get(kept.size() - 1).isExitBoard()) {
                kept.set(kept.size() - 1, kept.get(kept.size() - 1).withExitBoard(false));
                added.set(added.size() - 1, added.get(added.size() - 1).withExitBoard(true));
                List<Coords> route = new ArrayList<>(current.getRoute());
                route.addAll(hexes);
                kept.addAll(added);
                orders.add(edit(unitId, route, kept));
            } else {
                orders.add(new UnitOrderRequest(unitId, UnitOrderAction.ADD, hexes, added, OffBoardDirection.NONE,
                      UnitOrders.FACING_AUTO, UnitOrders.FACING_AUTO, null, null, null));
            }
        }
        return orders;
    }

    /**
     * A lance's formation as the dock's travel row sets it, every unit keeping together: the leader in slot 0, the
     * rest after it in lance order. Without a shape, the lance leaves formation; one unit makes none.
     */
    static List<UnitOrderRequest> travelOrders(Game game, List<Integer> unitIds, GpuBots.Travel travel) {
        if (travel.shape() == null) {
            return each(unitIds, UnitOrderAction.FORMATION_OFF);
        }
        List<Integer> units = unitIds.stream().filter(unitId -> game.getEntity(unitId) != null).toList();
        if (units.size() < 2) {
            return List.of();
        }
        int leader = units.contains(travel.leader()) ? travel.leader() : units.get(0);
        int spacing = Math.max(FormationOrder.MINIMUM_SPACING,
              Math.min(FormationOrder.MAXIMUM_SPACING, travel.spacing()));
        List<UnitOrderRequest> orders = new ArrayList<>();
        orders.add(UnitOrderRequest.formation(leader, new FormationOrder(travel.shape(), leader, spacing, 0,
              travel.pace(), travel.underFire(), true)));
        int slot = 1;
        for (int unitId : units) {
            if (unitId != leader) {
                orders.add(UnitOrderRequest.formation(unitId, new FormationOrder(travel.shape(), leader, spacing,
                      slot++, travel.pace(), travel.underFire(), true)));
            }
        }
        return orders;
    }

    /** Each unit's route with {@code path} to every waypoint; units without a route take it with their next. */
    static List<UnitOrderRequest> pathOrders(Game game, List<Integer> unitIds, Path path) {
        List<UnitOrderRequest> orders = new ArrayList<>();
        for (int unitId : unitIds) {
            Entity unit = game.getEntity(unitId);
            if (unit != null && unit.getUnitOrders().hasRoute()) {
                UnitOrders current = unit.getUnitOrders();
                orders.add(edit(unitId, current.getRoute(), path.applied(current.getWaypointOrders())));
            }
        }
        return orders;
    }

    /** The route {@code orders} with the waypoint at {@code index} changed to {@code edited}, for each unit. */
    static List<UnitOrderRequest> waypointEdit(List<Integer> unitIds, UnitOrders orders, int index,
          WaypointOrder edited) {
        List<WaypointOrder> waypoints = orders.getWaypointOrders();
        waypoints.set(index, edited);
        return edits(unitIds, orders.getRoute(), waypoints);
    }

    /**
     * The route with the waypoint at {@code index} moved to {@code to}, for each unit. The turning points the bot
     * planned on the way to it and on from it go, so it plans those legs again.
     */
    static List<UnitOrderRequest> waypointMove(List<Integer> unitIds, UnitOrders orders, int index, Coords to) {
        List<Coords> route = new ArrayList<>(orders.getRoute());
        List<WaypointOrder> waypoints = orders.getWaypointOrders();
        route.set(index, to);
        dropTurnsAround(route, waypoints, index);
        return edits(unitIds, route, waypoints);
    }

    /**
     * The route without the waypoint at {@code index}, nor the turning points planned to it and on from it, for each
     * unit. Leaving the board passes to the new last waypoint.
     */
    static List<UnitOrderRequest> waypointRemove(List<Integer> unitIds, UnitOrders orders, int index) {
        List<Coords> route = new ArrayList<>(orders.getRoute());
        List<WaypointOrder> waypoints = orders.getWaypointOrders();
        boolean exits = index == route.size() - 1 && waypoints.get(index).isExitBoard();
        int at = dropTurnsAround(route, waypoints, index);
        route.remove(at);
        waypoints.remove(at);
        if (exits && !waypoints.isEmpty()) {
            waypoints.set(waypoints.size() - 1, waypoints.get(waypoints.size() - 1).withExitBoard(true));
        }
        return edits(unitIds, route, waypoints);
    }

    /**
     * The index of the waypoint the player opened at {@code index} on {@code hex}: there while it still is, else that
     * hex's first place on the route, or -1 once it is gone.
     */
    static int waypointAt(List<Coords> route, int index, Coords hex) {
        return index >= 0 && index < route.size() && route.get(index).equals(hex) ? index : route.indexOf(hex);
    }

    /** Takes the planned turning points just before and after {@code index} off; the waypoint's index after. */
    private static int dropTurnsAround(List<Coords> route, List<WaypointOrder> waypoints, int index) {
        int after = index + 1;
        while (after < waypoints.size() && waypoints.get(after).isPlannedTurn()) {
            route.remove(after);
            waypoints.remove(after);
        }
        int at = index;
        while (at > 0 && waypoints.get(at - 1).isPlannedTurn()) {
            route.remove(at - 1);
            waypoints.remove(at - 1);
            at--;
        }
        return at;
    }

    private static List<UnitOrderRequest> edits(List<Integer> unitIds, List<Coords> route,
          List<WaypointOrder> waypoints) {
        return unitIds.stream().map(unitId -> edit(unitId, route, waypoints)).toList();
    }

    private static UnitOrderRequest edit(int unitId, List<Coords> route, List<WaypointOrder> waypoints) {
        return new UnitOrderRequest(unitId, UnitOrderAction.EDIT_ROUTE, route, waypoints, OffBoardDirection.NONE,
              UnitOrders.FACING_AUTO, UnitOrders.FACING_AUTO, null, null, null);
    }


    /** The orders that put the unit back in the formation of {@code leaderId}, as MegaMek's Join formation does. */
    static List<UnitOrderRequest> rejoinOrders(Game game, int unitId, int leaderId) {
        Entity leader = game.getEntity(leaderId);
        if (leader == null) {
            return List.of();
        }
        int highestSlot = 0;
        for (Entity member : game.getEntitiesVector()) {
            Optional<FormationOrder> formation = member.getUnitOrders().getFormation();
            if (member.getId() != unitId && formation.isPresent() && formation.get().sharesLeader(leaderId)) {
                highestSlot = Math.max(highestSlot, formation.get().getSlot());
            }
        }
        return MoveOrderCommands.joinOrders(unitId, leader.getUnitOrders(), leaderId, highestSlot);
    }

    /**
     * The edge to leave by: the bot's retreat edge when it is one of the four, else the one nearest the first of the
     * units on the board, or {@link OffBoardDirection#NONE} when none is.
     */
    static OffBoardDirection retreatEdge(Game game, CardinalEdge retreat, List<Integer> unitIds) {
        switch (retreat) {
            case NORTH -> {
                return OffBoardDirection.NORTH;
            }
            case SOUTH -> {
                return OffBoardDirection.SOUTH;
            }
            case EAST -> {
                return OffBoardDirection.EAST;
            }
            case WEST -> {
                return OffBoardDirection.WEST;
            }
            default -> { }
        }
        for (int unitId : unitIds) {
            Entity unit = game.getEntity(unitId);
            if (unit == null || unit.getPosition() == null) {
                continue;
            }
            Board board = game.getBoard(unit.getBoardId());
            Coords at = unit.getPosition();
            Map<OffBoardDirection, Integer> distances = new EnumMap<>(OffBoardDirection.class);
            distances.put(OffBoardDirection.NORTH, at.getY());
            distances.put(OffBoardDirection.SOUTH, board.getHeight() - 1 - at.getY());
            distances.put(OffBoardDirection.WEST, at.getX());
            distances.put(OffBoardDirection.EAST, board.getWidth() - 1 - at.getX());
            return distances.entrySet().stream().min(Map.Entry.comparingByValue()).orElseThrow().getKey();
        }
        return OffBoardDirection.NONE;
    }

    private static List<UnitOrderRequest> each(List<Integer> unitIds, UnitOrderAction action) {
        return unitIds.stream().map(unitId -> UnitOrderRequest.of(unitId, action)).toList();
    }

    private static List<Coords> hexes(String dashSeparated) {
        List<Coords> hexes = new ArrayList<>();
        for (String number : dashSeparated.split("-")) {
            if (!number.isBlank()) {
                hexes.add(Coords.parseHexNumber(number));
            }
        }
        return hexes;
    }

    /** EDT: whether the bot takes CASPAR's unit orders rather than Princess's waypoints. */
    private boolean caspar(int botId) {
        Game game = source.currentView().game;
        Player bot = game.getPlayer(botId);
        return bot != null && game.getBotTypes().getOrDefault(bot.getName(), AIType.PRINCESS) == AIType.CASPAR;
    }

    private static BehaviorSettings settings(Game game, int botId) {
        Player bot = game.getPlayer(botId);
        return bot == null || game.getBotSettings() == null ? null : game.getBotSettings().get(bot.getName());
    }

    private void send(int botId, Control control, BehaviorChange change) {
        send(botId, control, List.of(change));
    }

    private void send(int botId, Control control, List<BehaviorChange> changes) {
        LOGGER.debug("Bot {}: {} {}", botId, control, changes);
        sender.behavior(botId, new ArrayList<>(changes));
    }

    private List<Player> enemyPlayers(int botId) {
        Game game = source.currentView().game;
        Player bot = game.getPlayer(botId);
        return bot == null ? List.of() : game.getPlayersList().stream()
              .filter(player -> player.isEnemyOf(bot) && !player.isObserver()).toList();
    }
}
