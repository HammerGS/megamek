/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.Predicate;

import jakarta.annotation.Nullable;
import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.bot.princess.BotArtillery;
import megamek.client.bot.princess.LanceRolePreview;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.TacticalMark;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.OffBoardDirection;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.game.BotStatus;
import megamek.common.orders.LanceRole;
import megamek.common.orders.LanceRoles;
import megamek.common.orders.RouteGroups;
import megamek.common.units.Entity;

/**
 * EDT: the allied bots' routes on one board, for the bot orders overlay: the CASPAR routes {@link BotRouteSpriteHandler}
 * works out, then the orders allied Princess bots report ({@link BotStatus}). Units sent along the same Princess
 * waypoints share a flag per waypoint and a route line, in the banner colours after the CASPAR routes; a bot's
 * strategic hexes carry a flag in its own colour, and its fire mission and fallback hex lie on the ground in it.
 * Princess reports arrive without a game event, so the marks are read with each capture rather than kept as sprites.
 */
final class GpuBotOrderMarks {
    /**
     * The marks of one board: every allied bot's route line, the Princess flags (CASPAR's are client marks) and the
     * orders drawn on the ground.
     */
    record Marks(List<BotRouteSpriteHandler.RouteLine> routes, List<TacticalMark.Flag> flags, Ground ground) {
        static final Marks EMPTY = new Marks(List.of(), List.of(), Ground.EMPTY);

        Marks {
            routes = List.copyOf(routes);
            flags = List.copyOf(flags);
        }
    }

    /**
     * The allied bots' orders drawn on a board's ground: each convoy's way off it, each escort's place, each fire
     * mission's hexes and each fallback hex for guns that shoot and scoot.
     */
    record Ground(List<Leave> leaves, List<Place> places, List<Aim> aims, List<Scoot> scoots) {
        static final Ground EMPTY = new Ground(List.of(), List.of(), List.of(), List.of());

        Ground {
            leaves = List.copyOf(leaves);
            places = List.copyOf(places);
            aims = List.copyOf(aims);
            scoots = List.copyOf(scoots);
        }

        boolean isEmpty() {
            return leaves.isEmpty() && places.isEmpty() && aims.isEmpty() && scoots.isEmpty();
        }
    }

    /**
     * A convoy's way off the board once its route is done, in its route's colour: from the last waypoint to the hex of
     * the {@code edge} it drives to, then off.
     */
    record Leave(int colorIndex, List<Integer> unitIds, Coords from, Coords exit, OffBoardDirection edge) {
        Leave {
            unitIds = List.copyOf(unitIds);
        }
    }

    /** An escort unit's place round its convoy, in its bot's colour. */
    record Place(int rgb, LanceRolePreview.Place place) { }

    /**
     * A bot's fire mission on this board, in its colour: the hexes its guns ({@code unitIds}) are told to hit, and each
     * hex's number in the whole mission ({@code numbers}), as the Artillery page numbers its rows. A {@code planned}
     * mission is the one the Artillery page has not fired yet.
     */
    record Aim(int rgb, List<Integer> unitIds, ArtilleryOrder order, List<Coords> hexes, List<Integer> numbers,
          boolean planned) {
        Aim {
            unitIds = List.copyOf(unitIds);
            hexes = List.copyOf(hexes);
            numbers = List.copyOf(numbers);
        }
    }

    /**
     * The hex a bot's guns on the board fall back to when an enemy gets close, in its colour, with where each gun
     * ({@code unitIds}, here {@code from}) stands.
     */
    record Scoot(int rgb, Coords hex, List<Integer> unitIds, List<Coords> from) {
        Scoot {
            unitIds = List.copyOf(unitIds);
            from = List.copyOf(from);
        }
    }

    private GpuBotOrderMarks() { }

    /**
     * @param units   every unit in the game
     * @param players every player in the game
     * @param viewer  the player at this client, or null for none
     * @param board   the board shown
     * @param status  each bot's last report, by player id
     *
     * @return the allied bots' routes on {@code board}, and the Princess bots' waypoints and strategic hexes there
     */
    static Marks capture(List<Entity> units, List<Player> players, @Nullable Player viewer, Board board,
          IntFunction<BotStatus> status) {
        if (viewer == null) {
            return Marks.EMPTY;
        }
        List<Entity> sorted = new ArrayList<>(units);
        sorted.sort(Comparator.comparingInt(Entity::getId));
        Map<Integer, Entity> byId = new LinkedHashMap<>();
        sorted.forEach(unit -> byId.put(unit.getId(), unit));
        List<BotRouteSpriteHandler.RouteLine> caspar = BotRouteSpriteHandler.routeLines(sorted, viewer);
        Ground roles = roles(sorted, viewer, board);
        int colorIndex = caspar.size();
        List<BotRouteSpriteHandler.RouteLine> lines = new ArrayList<>();
        caspar.stream().filter(line -> line.boardId() == board.getBoardId()).forEach(lines::add);
        List<TacticalMark.Flag> flags = new ArrayList<>();
        List<Aim> aims = new ArrayList<>();
        List<Scoot> scoots = new ArrayList<>();
        List<Player> bots = players.stream()
              .filter(player -> player.isBot() && player.getId() != viewer.getId() && !viewer.isEnemyOf(player))
              .sorted(Comparator.comparingInt(Player::getId)).toList();
        for (Player bot : bots) {
            BotStatus report = status.apply(bot.getId());
            Map<List<Coords>, List<Entity>> routes = princessRoutes(sorted, report, bot.getId(),
                  unit -> unit.getBoardId() == board.getBoardId());
            for (Map.Entry<List<Coords>, List<Entity>> route : routes.entrySet()) {
                route(route.getKey(), route.getValue(), colorIndex++, board, lines, flags);
            }
            String strategic = Messages.getString("GpuBoard.hud.botOrders.strategic");
            report.strategicHexes().stream().filter(board::contains)
                  .sorted(Comparator.comparingInt(Coords::getX).thenComparingInt(Coords::getY))
                  .forEach(hex -> flags.add(new TacticalMark.Flag(hex, bot.getColour().getColour(), strategic, null,
                        TacticalMark.Flag.NO_FACING)));
            artillery(sorted, bot, report.artillery(), board, aims, scoots);
        }
        Ground ground = aims.isEmpty() && scoots.isEmpty() ? roles
              : new Ground(roles.leaves(), roles.places(), aims, scoots);
        return lines.isEmpty() && flags.isEmpty() && ground.isEmpty() ? Marks.EMPTY : new Marks(lines, flags, ground);
    }

    /** {@code ground} with the {@code planned} fire mission among its aims; {@code ground} itself without one. */
    static Ground withPlanned(Ground ground, @Nullable Aim planned) {
        if (planned == null) {
            return ground;
        }
        List<Aim> aims = new ArrayList<>(ground.aims());
        aims.add(planned);
        return new Ground(ground.leaves(), ground.places(), aims, ground.scoots());
    }

    /**
     * The bot's fire mission hexes on {@code board}, and its fallback hex there while its guns shoot and scoot, with
     * where its guns on the board stand.
     */
    private static void artillery(List<Entity> sorted, Player bot, BotStatus.Artillery report, Board board,
          List<Aim> aims, List<Scoot> scoots) {
        List<Coords> hexes = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        List<Coords> targets = report.order().isAimed() ? report.targets() : List.of();
        for (int index = 0; index < targets.size(); index++) {
            if (board.contains(targets.get(index))) {
                hexes.add(targets.get(index));
                numbers.add(index + 1);
            }
        }
        Coords fallback = report.scoot() ? report.scootHex() : null;
        if (hexes.isEmpty() && (fallback == null || !board.contains(fallback))) {
            return;
        }
        List<Entity> guns = sorted.stream()
              .filter(unit -> unit.getOwnerId() == bot.getId() && BotArtillery.readyGuns(unit) > 0).toList();
        int rgb = bot.getColour().getColour().getRGB();
        if (!hexes.isEmpty()) {
            aims.add(new Aim(rgb, guns.stream().map(Entity::getId).toList(), report.order(), hexes, numbers, false));
        }
        if (fallback != null && board.contains(fallback)) {
            List<Entity> placed = guns.stream().filter(unit -> !unit.isOffBoard() && unit.getPosition() != null
                  && unit.getBoardId() == board.getBoardId()).toList();
            scoots.add(new Scoot(rgb, fallback, placed.stream().map(Entity::getId).toList(),
                  placed.stream().map(Entity::getPosition).toList()));
        }
    }

    /**
     * The allied CASPAR lances' roles on {@code board}: a convoy set to leave goes on from its last waypoint to its
     * edge until the bot routes it there itself, and each escort shows the place it keeps round its convoy.
     */
    static Ground roles(List<Entity> sorted, Player viewer, Board board) {
        List<Leave> leaves = new ArrayList<>();
        // the route groups in the order, and so the colours, BotRouteSpriteHandler gives them
        List<RouteGroups.RouteGroup> groups = RouteGroups.visibleTo(sorted, viewer);
        for (int colorIndex = 0; colorIndex < groups.size(); colorIndex++) {
            RouteGroups.RouteGroup group = groups.get(colorIndex);
            Entity guide = group.guide();
            LanceRole role = LanceRoles.effectiveRole(guide);
            List<Coords> route = guide.getUnitOrders().getRoute();
            if (guide.getBoardId() != board.getBoardId() || role == null || !role.isConvoy()
                  || role.isWaitingAtRouteEnd() || route.isEmpty()
                  || guide.getUnitOrders().getWaypointOrder(route.size() - 1).isExitBoard()) {
                continue;
            }
            Coords end = route.getLast();
            int index = colorIndex;
            LanceRolePreview.exitHex(end, role.getExitEdge(), board).ifPresent(exit -> leaves.add(
                  new Leave(index, group.unitIds(), end, exit, role.getExitEdge())));
        }
        Map<Integer, List<Entity>> escorts = new LinkedHashMap<>();
        for (Entity unit : sorted) {
            Player owner = unit.getOwner();
            LanceRole role = LanceRoles.effectiveRole(unit);
            if (owner != null && owner.isBot() && !viewer.isEnemyOf(owner) && role != null && role.isEscort()
                  && !unit.isDestroyed() && !unit.isDoomed()) {
                escorts.computeIfAbsent(unit.getForceId(), key -> new ArrayList<>()).add(unit);
            }
        }
        List<Place> places = new ArrayList<>();
        for (List<Entity> lance : escorts.values()) {
            Entity first = lance.getFirst();
            int rgb = first.getOwner().getColour().getColour().getRGB();
            for (LanceRolePreview.Place place
                  : LanceRolePreview.escortPlaces(LanceRoles.effectiveRole(first), lance, sorted, board)) {
                places.add(new Place(rgb, place));
            }
        }
        return leaves.isEmpty() && places.isEmpty() ? Ground.EMPTY
              : new Ground(leaves, places, List.of(), List.of());
    }

    /**
     * The Princess bot's units sent along the same waypoints, by those waypoints, in unit order.
     *
     * @param sorted every unit in the game, in id order
     * @param report the bot's last report
     * @param botId  the bot
     * @param taken  which of the bot's units count
     */
    static Map<List<Coords>, List<Entity>> princessRoutes(List<Entity> sorted, BotStatus report, int botId,
          Predicate<Entity> taken) {
        Map<List<Coords>, List<Entity>> routes = new LinkedHashMap<>();
        for (Entity unit : sorted) {
            List<Coords> route = report.waypointsOf(unit.getId());
            if (!route.isEmpty() && unit.getOwnerId() == botId && taken.test(unit)) {
                routes.computeIfAbsent(route, key -> new ArrayList<>()).add(unit);
            }
        }
        return routes;
    }

    /** Who follows a Princess route: the unit's name, else the first unit's model and how many others follow it. */
    static String label(List<Entity> units) {
        Entity guide = units.get(0);
        return units.size() == 1 ? guide.getShortName() : model(guide) + " +" + (units.size() - 1);
    }

    /** One shared route: a flag on each waypoint, and a line from the lead unit through the waypoints. */
    private static void route(List<Coords> route, List<Entity> units, int colorIndex, Board board,
          List<BotRouteSpriteHandler.RouteLine> lines, List<TacticalMark.Flag> flags) {
        Entity guide = units.get(0);
        String label = label(units);
        Color color = BotRouteSpriteHandler.routeColor(colorIndex);
        boolean fromUnit = guide.getPosition() != null && guide.isDeployed();
        List<Coords> points = new ArrayList<>();
        if (fromUnit) {
            points.add(guide.getPosition());
        }
        points.addAll(route);
        lines.add(new BotRouteSpriteHandler.RouteLine(board.getBoardId(), colorIndex,
              units.stream().map(Entity::getId).toList(), points, fromUnit, List.of()));
        for (int step = 0; step < route.size(); step++) {
            if (board.contains(route.get(step))) {
                flags.add(new TacticalMark.Flag(route.get(step), color, label, String.valueOf(step + 1),
                      TacticalMark.Flag.NO_FACING));
            }
        }
    }

    private static String model(Entity unit) {
        String model = unit.getModel();
        return model == null || model.isBlank() ? unit.getChassis() : model;
    }
}
