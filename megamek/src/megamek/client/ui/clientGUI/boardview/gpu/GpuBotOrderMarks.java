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
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.TacticalMark;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.game.BotStatus;
import megamek.common.units.Entity;

/**
 * EDT: the allied bots' routes on one board, for the bot orders overlay: the CASPAR routes {@link BotRouteSpriteHandler}
 * works out, then the orders allied Princess bots report ({@link BotStatus}). Units sent along the same Princess
 * waypoints share a flag per waypoint and a route line, in the banner colours after the CASPAR routes; a bot's
 * strategic hexes carry a flag in its own colour. Princess reports arrive without a game event, so the marks are read
 * with each capture rather than kept as sprites.
 */
final class GpuBotOrderMarks {
    /** The marks of one board: every allied bot's route line, and the Princess flags (CASPAR's are client marks). */
    record Marks(List<BotRouteSpriteHandler.RouteLine> routes, List<TacticalMark.Flag> flags) {
        static final Marks EMPTY = new Marks(List.of(), List.of());

        Marks {
            routes = List.copyOf(routes);
            flags = List.copyOf(flags);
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
        int colorIndex = caspar.size();
        List<BotRouteSpriteHandler.RouteLine> lines = new ArrayList<>();
        caspar.stream().filter(line -> line.boardId() == board.getBoardId()).forEach(lines::add);
        List<TacticalMark.Flag> flags = new ArrayList<>();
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
        }
        return lines.isEmpty() && flags.isEmpty() ? Marks.EMPTY : new Marks(lines, flags);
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
