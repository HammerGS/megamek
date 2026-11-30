/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package megamek.client.ui.dialogs.BotCommands;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import jakarta.annotation.Nullable;
import megamek.common.OffBoardDirection;
import megamek.common.board.Coords;
import megamek.common.game.Game;
import megamek.common.orders.ContactRule;
import megamek.common.orders.FormationOrder;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.LanceRole;
import megamek.common.orders.LanceRoles;
import megamek.common.orders.OrderPriority;
import megamek.common.orders.RouteStyle;
import megamek.common.orders.UnitOrderAction;
import megamek.common.orders.UnitOrderRequest;
import megamek.common.orders.UnitOrders;
import megamek.common.orders.WaypointFormation;
import megamek.common.orders.WaypointOrder;
import megamek.common.units.Entity;
import megamek.server.commands.UnitOrderCommand;

/**
 * Turns a move order set up in the Move Order editor into the {@code /unitOrder} commands that carry it to each unit:
 * its leader and slot in the formation, then its route with each waypoint's formation, facing and hold, and the
 * route's priority.
 */
public final class MoveOrderCommands {

    /** The pace a convoy travels at: it runs. */
    static final FormationPace CONVOY_PACE = FormationPace.RUN;

    /** What a convoy does under fire: it pushes through rather than turning to fight. */
    static final ContactRule CONVOY_CONTACT = ContactRule.HOLD;

    private MoveOrderCommands() {
    }

    /**
     * @param unitIds        the units ordered, in the order they take formation slots after the leader
     * @param leaderId       the unit the others form on
     * @param wasInFormation {@code true} if any of the units is in a formation now, so leaving formation is sent
     * @param hexes          the route, or empty to keep each unit's route and only set the priority
     * @param waypointOrders what to do at each hex of the route, each with the formation for the leg ending there
     * @param priority       how hard to push for the route
     *
     * @return the commands to send, in order
     */
    static List<String> commands(List<Integer> unitIds, int leaderId, boolean wasInFormation, List<Coords> hexes,
          List<WaypointOrder> waypointOrders, OrderPriority priority) {
        // the formation order carries the leader and slots; the first shape on the route, on a leg or re-formed into at
        // a waypoint, sets its starting shape
        WaypointFormation firstFormation = null;
        for (WaypointOrder order : waypointOrders) {
            if ((order.getFormation() != null) && !order.getFormation().isNone()) {
                firstFormation = order.getFormation();
                break;
            }
            if ((order.getArrivalFormation() != null) && !order.getArrivalFormation().isNone()) {
                firstFormation = order.getArrivalFormation();
                break;
            }
        }
        boolean isInFormation = (firstFormation != null) && (unitIds.size() >= 2);
        List<String> commands = new ArrayList<>();
        int nextSlot = 1;
        for (int unitId : unitIds) {
            if (isInFormation) {
                int slot = (unitId == leaderId) ? 0 : nextSlot++;
                commands.add(formationCommand(unitId, leaderId, slot, firstFormation.getShape().name(),
                      firstFormation.getSpacing(), firstFormation.getPace().name(),
                      firstFormation.getContactRule().name(), firstFormation.isKeepTogether()));
            } else if (wasInFormation) {
                commands.add(UnitOrderCommand.commandText(unitId, UnitOrderAction.FORMATION_OFF));
            }
            if (hexes.isEmpty()) {
                commands.add(UnitOrderCommand.commandText(unitId, UnitOrderAction.PRIORITY,
                      UnitOrderCommand.PRIORITY + '=' + priority.name()));
            } else {
                commands.add(UnitOrderCommand.commandText(unitId, UnitOrderAction.ROUTE,
                      UnitOrderCommand.hexesArgument(hexes, isInFormation ? waypointOrders
                            : withoutFormations(waypointOrders)),
                      UnitOrderCommand.PRIORITY + '=' + priority.name()));
            }
        }
        return commands;
    }

    /**
     * Puts a convoy into a Column when nothing else gives it a shape: a convoy that deploys or drives scattered is
     * never what the player wants (HammerGS, 2026-10-02). It runs, and pushes through fire rather than turning to
     * fight. A lance already in a formation keeps the shape the player set, and only takes up the convoy's Run pace
     * and Push through: putting it back in a Column, or leaving it at the Bot formation menu's Walk and Turn and fire,
     * made the result depend on whether the formation or the role was set first (QA playtest, #9524). Left out when
     * the role is not a convoy, or when there is only one unit.
     *
     * @param units the units ordered, the first leading
     * @param role  the role being given
     *
     * @return the formation commands, or empty
     */
    public static List<String> convoyColumnCommands(List<Entity> units, @Nullable LanceRole role) {
        return texts(convoyColumnOrders(units, role));
    }

    /**
     * The orders {@link #convoyColumnCommands} sends, for a sender of typed orders.
     *
     * @param units the units ordered, the first leading
     * @param role  the role being given
     *
     * @return the formation orders, or empty
     */
    public static List<UnitOrderRequest> convoyColumnOrders(List<Entity> units, @Nullable LanceRole role) {
        List<UnitOrderRequest> orders = new ArrayList<>();
        if ((role == null) || !role.isConvoy() || (units.size() < 2)) {
            return orders;
        }
        List<Integer> unitIds = new ArrayList<>();
        boolean isAnyInFormation = false;
        for (Entity unit : units) {
            isAnyInFormation |= unit.getUnitOrders().getFormation().isPresent();
            unitIds.add(unit.getId());
        }
        if (!isAnyInFormation) {
            return columnOrders(unitIds);
        }
        for (Entity unit : units) {
            Optional<FormationOrder> formation = unit.getUnitOrders().getFormation();
            boolean isConvoyPaced = formation.isPresent() && (formation.get().getPace() == CONVOY_PACE)
                  && (formation.get().getContactRule() == CONVOY_CONTACT);
            if (formation.isPresent() && !isConvoyPaced) {
                FormationOrder order = formation.get();
                orders.add(UnitOrderRequest.formation(unit.getId(), new FormationOrder(order.getShape(),
                      order.getLeaderId(), order.getSpacing(), order.getSlot(), CONVOY_PACE, CONVOY_CONTACT,
                      order.isKeepTogether())));
            }
        }
        return orders;
    }

    /**
     * The commands the lobby's Bot formation menu sends to put one lance in a shape: spacing
     * {@link FormationOrder#DEFAULT_SPACING}, the lance's first unit leading, keeping together. A convoy lance keeps
     * the convoy's Run pace and Push through, as setting its role after the shape gives it (QA playtest, #9524); any
     * other lance takes the default pace and contact rule.
     *
     * @param units the lance's units, in lance order, the first leading
     * @param shape the shape chosen
     *
     * @return the commands to send, in order
     */
    static List<String> lobbyFormationCommands(List<Entity> units, FormationShape shape) {
        boolean isConvoy = isConvoy(units);
        List<FormationOrder> formations = lobbyFormation(units, shape);
        List<String> commands = new ArrayList<>();
        for (int slot = 0; slot < units.size(); slot++) {
            int unitId = units.get(slot).getId();
            FormationOrder formation = formations.get(slot);
            if (isConvoy) {
                commands.add(formationCommand(unitId, formation));
            } else {
                commands.add(UnitOrderCommand.commandText(unitId, UnitOrderAction.FORMATION,
                      UnitOrderCommand.SHAPE + '=' + shape.name(),
                      UnitOrderCommand.LEADER + '=' + formation.getLeaderId(),
                      UnitOrderCommand.SPACING + '=' + formation.getSpacing(),
                      UnitOrderCommand.SLOT + '=' + formation.getSlot(),
                      UnitOrderCommand.TOGETHER + "=true"));
            }
        }
        return commands;
    }

    /**
     * The place of each unit of one lance in a shape, as {@link #lobbyFormationCommands(List, FormationShape)} gives
     * it: the first unit leading, slots in lance order, spacing {@link FormationOrder#DEFAULT_SPACING}, keeping
     * together; a convoy keeps its Run pace and Push through, any other lance walks and turns to fire.
     *
     * @param units the lance's units, in lance order, the first leading
     * @param shape the shape chosen
     *
     * @return each unit's formation, in the order of {@code units}
     */
    public static List<FormationOrder> lobbyFormation(List<Entity> units, FormationShape shape) {
        boolean isConvoy = isConvoy(units);
        List<FormationOrder> formations = new ArrayList<>();
        for (int slot = 0; slot < units.size(); slot++) {
            formations.add(new FormationOrder(shape, units.get(0).getId(), FormationOrder.DEFAULT_SPACING, slot,
                  isConvoy ? CONVOY_PACE : FormationPace.WALK, isConvoy ? CONVOY_CONTACT : ContactRule.TURN_AND_FIRE,
                  true));
        }
        return formations;
    }

    private static boolean isConvoy(List<Entity> units) {
        LanceRole role = LanceRoles.roleOf(units);
        return (role != null) && role.isConvoy();
    }

    /**
     * @param lances the units of each lance
     *
     * @return the lances of two units or more, the only ones a formation can be given
     */
    public static List<List<Integer>> formableLances(List<List<Integer>> lances) {
        List<List<Integer>> formable = new ArrayList<>();
        for (List<Integer> lance : lances) {
            if (lance.size() >= 2) {
                formable.add(lance);
            }
        }
        return formable;
    }

    /**
     * The commands the lobby's Bot formation menu sends to give each lance a shape, or to take every lance out of
     * formation. One lance is a bot lance's own menu; several are every lance under a parent force, each on its own
     * leader with its own slots (QA playtest, #9526). Each lance is formed by
     * {@link #lobbyFormationCommands(List, FormationShape)}; a lance of fewer than two units is not given a shape.
     *
     * @param game   the game the units are in
     * @param lances the units of each lance, in lance order, the first leading
     * @param shape  the shape, or {@code null} for Formation off
     *
     * @return the commands to send, in order
     */
    public static List<String> lobbyFormationCommands(Game game, List<List<Integer>> lances,
          @Nullable FormationShape shape) {
        List<String> commands = new ArrayList<>();
        for (List<Integer> unitIds : lances) {
            if (shape == null) {
                for (int unitId : unitIds) {
                    commands.add(UnitOrderCommand.commandText(unitId, UnitOrderAction.FORMATION_OFF));
                }
                continue;
            }
            List<Entity> units = new ArrayList<>();
            for (int unitId : unitIds) {
                Entity unit = game.getEntity(unitId);
                if (unit != null) {
                    units.add(unit);
                }
            }
            if (units.size() >= 2) {
                commands.addAll(lobbyFormationCommands(units, shape));
            }
        }
        return commands;
    }

    /**
     * @param unitIds the convoy's units, the first leading
     *
     * @return the commands that put them in a Column that runs and pushes through fire
     */
    static List<String> columnCommands(List<Integer> unitIds) {
        return texts(columnOrders(unitIds));
    }

    private static List<UnitOrderRequest> columnOrders(List<Integer> unitIds) {
        List<UnitOrderRequest> orders = new ArrayList<>();
        int slot = 0;
        for (int unitId : unitIds) {
            orders.add(UnitOrderRequest.formation(unitId, new FormationOrder(FormationShape.COLUMN, unitIds.get(0),
                  FormationOrder.DEFAULT_SPACING, slot++, CONVOY_PACE, CONVOY_CONTACT, true)));
        }
        return orders;
    }

    /**
     * @param waypointOrders a route's orders
     *
     * @return {@code true} if any leg of the route, or any waypoint, sets a formation
     */
    static boolean setsFormation(List<WaypointOrder> waypointOrders) {
        for (WaypointOrder order : waypointOrders) {
            if (((order.getFormation() != null) && !order.getFormation().isNone())
                  || ((order.getArrivalFormation() != null) && !order.getArrivalFormation().isNone())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Makes a lance a convoy because an escort was given it: the convoy role on each of its bot units, and a Column
     * unless it has a shape already.
     *
     * @param units the lance's units
     * @param edge  the edge it leaves by
     *
     * @return the commands to send, in order
     */
    public static List<String> makeConvoyCommands(List<Entity> units, OffBoardDirection edge) {
        return texts(makeConvoyOrders(units, edge));
    }

    /** The orders {@link #makeConvoyCommands} sends, for a sender of typed orders. */
    public static List<UnitOrderRequest> makeConvoyOrders(List<Entity> units, OffBoardDirection edge) {
        List<Entity> botUnits = new ArrayList<>();
        for (Entity unit : units) {
            if ((unit.getOwner() != null) && unit.getOwner().isBot()) {
                botUnits.add(unit);
            }
        }
        LanceRole convoy = LanceRole.convoy(edge);
        List<UnitOrderRequest> orders = new ArrayList<>(roleOrders(botUnits, convoy));
        orders.addAll(convoyColumnOrders(botUnits, convoy));
        return orders;
    }

    /**
     * @param waypointOrders the orders at each waypoint, as the editor holds them
     * @param isPlanning     {@code true} to have the bot plan the way to each waypoint
     * @param style          how it plans it
     *
     * @return the same orders, each set to have the way to it planned in that style, or not
     */
    public static List<WaypointOrder> withRoutePlan(List<WaypointOrder> waypointOrders, boolean isPlanning,
          RouteStyle style) {
        List<WaypointOrder> marked = new ArrayList<>();
        for (WaypointOrder order : waypointOrders) {
            if (order.isPlannedTurn()) {
                // a turning point the bot planned stays one: passed straight through
                marked.add(order.withRouteStyle(style));
                continue;
            }
            marked.add(order.withRoutePlan(isPlanning ? WaypointOrder.RoutePlan.PLAN_LEG
                  : WaypointOrder.RoutePlan.NONE).withRouteStyle(style));
        }
        return marked;
    }

    /**
     * Sets the lance role on each unit that does not have it already, so resending an unchanged order adds nothing. A
     * convoy held for orders after Clear is released as it stops being a convoy.
     *
     * @param units the units ordered
     * @param role  the role, or {@code null} for none
     *
     * @return the commands to send, in order
     */
    public static List<String> roleCommands(List<Entity> units, @Nullable LanceRole role) {
        return texts(roleOrders(units, role));
    }

    /** The orders {@link #roleCommands} sends, for a sender of typed orders. */
    public static List<UnitOrderRequest> roleOrders(List<Entity> units, @Nullable LanceRole role) {
        List<UnitOrderRequest> orders = new ArrayList<>();
        for (Entity unit : units) {
            LanceRole current = LanceRoles.effectiveRole(unit);
            if (!Objects.equals(current, role)) {
                orders.add(UnitOrderRequest.role(unit.getId(), role));
                boolean isLeavingConvoy = (current != null) && current.isConvoy()
                      && ((role == null) || !role.isConvoy());
                UnitOrders unitOrders = unit.getUnitOrders();
                if (isLeavingConvoy && unitOrders.isPaused() && !unitOrders.hasRoute()) {
                    // a convoy cleared holds paused for new orders; no longer a convoy, it is released
                    orders.add(UnitOrderRequest.of(unit.getId(), UnitOrderAction.RESUME));
                }
            }
        }
        return orders;
    }

    /** The chat commands of typed role, resume and formation orders. */
    private static List<String> texts(List<UnitOrderRequest> orders) {
        List<String> commands = new ArrayList<>();
        for (UnitOrderRequest order : orders) {
            commands.add(switch (order.action()) {
                case SET_ROLE -> UnitOrderCommand.commandText(order.unitId(), UnitOrderAction.SET_ROLE,
                      UnitOrderCommand.roleArgument(order.role()));
                case FORMATION -> formationCommand(order.unitId(), order.formation());
                default -> UnitOrderCommand.commandText(order.unitId(), order.action());
            });
        }
        return commands;
    }

    /**
     * Puts a unit into an existing formation: it takes the place after the last unit and the same route as the
     * leader, with the leader's formation, facing and hold at every waypoint and its priority.
     *
     * @param unitId        the unit joining
     * @param leaderOrders  the orders of the formation's leader
     * @param leaderId      the formation's leader
     * @param highestSlot   the highest slot taken in the formation now
     *
     * @return the commands to send, in order; empty when the leader is not in a formation
     */
    static List<String> joinCommands(int unitId, UnitOrders leaderOrders, int leaderId, int highestSlot) {
        List<String> commands = new ArrayList<>();
        for (UnitOrderRequest order : joinOrders(unitId, leaderOrders, leaderId, highestSlot)) {
            if (order.action() == UnitOrderAction.FORMATION) {
                commands.add(formationCommand(unitId, order.formation()));
            } else {
                commands.add(UnitOrderCommand.commandText(unitId, UnitOrderAction.ROUTE,
                      UnitOrderCommand.hexesArgument(order.hexes(), order.waypointOrders()),
                      UnitOrderCommand.PRIORITY + '=' + order.priority().name()));
            }
        }
        return commands;
    }

    /**
     * The orders that put a unit into an existing formation, as {@link #joinCommands} sends them: its place after the
     * last unit, then the leader's route with its waypoint orders and priority.
     *
     * @param unitId       the unit joining
     * @param leaderOrders the orders of the formation's leader
     * @param leaderId     the formation's leader
     * @param highestSlot  the highest slot taken in the formation now
     *
     * @return the orders, in order; empty when the leader is not in a formation
     */
    public static List<UnitOrderRequest> joinOrders(int unitId, UnitOrders leaderOrders, int leaderId,
          int highestSlot) {
        List<UnitOrderRequest> orders = new ArrayList<>();
        if (leaderOrders.getFormation().isEmpty()) {
            return orders;
        }
        FormationOrder formation = leaderOrders.getFormation().get();
        orders.add(UnitOrderRequest.formation(unitId, new FormationOrder(formation.getShape(), leaderId,
              formation.getSpacing(), highestSlot + 1, formation.getPace(), formation.getContactRule(),
              formation.isKeepTogether())));
        if (leaderOrders.hasRoute()) {
            orders.add(UnitOrderRequest.route(unitId, leaderOrders.getRoute(), leaderOrders.getWaypointOrders(),
                  leaderOrders.getPriority()));
        }
        return orders;
    }

    /**
     * Sets units to follow a player's unit: their own orders are cleared and they form up on it in the default
     * formation, a Wedge that breaks to fight when the enemy comes near and forms up again after.
     *
     * @param unitIds  the units that follow, in slot order
     * @param leaderId the player's unit they follow
     *
     * @return the commands to send, in order
     */
    static List<String> followCommands(List<Integer> unitIds, int leaderId) {
        WaypointFormation formation = WaypointTableModel.DEFAULT_FORMATION;
        List<String> commands = new ArrayList<>();
        int slot = 1;
        for (int unitId : unitIds) {
            commands.add(UnitOrderCommand.commandText(unitId, UnitOrderAction.CLEAR));
            commands.add(formationCommand(unitId, leaderId, slot++, formation.getShape().name(),
                  formation.getSpacing(), formation.getPace().name(), formation.getContactRule().name(),
                  formation.isKeepTogether()));
        }
        return commands;
    }

    private static String formationCommand(int unitId, FormationOrder formation) {
        return formationCommand(unitId, formation.getLeaderId(), formation.getSlot(), formation.getShape().name(),
              formation.getSpacing(), formation.getPace().name(), formation.getContactRule().name(),
              formation.isKeepTogether());
    }

    private static String formationCommand(int unitId, int leaderId, int slot, String shape, int spacing,
          String pace, String contact, boolean keepTogether) {
        return UnitOrderCommand.commandText(unitId, UnitOrderAction.FORMATION,
              UnitOrderCommand.SHAPE + '=' + shape,
              UnitOrderCommand.LEADER + '=' + leaderId,
              UnitOrderCommand.SPACING + '=' + spacing,
              UnitOrderCommand.SLOT + '=' + slot,
              UnitOrderCommand.PACE + '=' + pace,
              UnitOrderCommand.CONTACT + '=' + contact,
              UnitOrderCommand.TOGETHER + '=' + keepTogether);
    }

    /**
     * @return the orders with no formation on any leg, for units that travel out of formation throughout
     */
    private static List<WaypointOrder> withoutFormations(List<WaypointOrder> waypointOrders) {
        List<WaypointOrder> plain = new ArrayList<>();
        for (WaypointOrder order : waypointOrders) {
            // only the formation goes: a lone unit still exits at the end or waits there as ordered
            plain.add(new WaypointOrder(order.getFacing(), order.getHoldMode(), order.getHoldTurns(), null,
                  order.isExitBoard()).withNavNumber(order.getNavNumber()));
        }
        return plain;
    }
}
