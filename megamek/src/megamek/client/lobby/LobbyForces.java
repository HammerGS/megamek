/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.lobby;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.annotation.Nullable;
import megamek.common.Player;
import megamek.common.battlefieldSupport.BattlefieldSupportAsset;
import megamek.common.board.Board;
import megamek.common.force.Force;
import megamek.common.force.Forces;
import megamek.common.game.Game;
import megamek.common.interfaces.ForceAssignable;
import megamek.common.loaders.MapSettings;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;
import megamek.server.ServerBoardHelper;

/**
 * The lobby's forces as the local player may see them: every unit's card, the units by owner, and the formations
 * (MegaMek's forces) as a tree. A real blind drop leaves out the enemies' units and formations altogether, as the Swing
 * lobby does; a blind drop keeps them, but their cards show only a rough description ({@link LobbyUnit#hidden()}).
 *
 * @param units      the units' cards, in the chosen sort order
 * @param owners     the units by owner: the local player first, then allies, then local bots, then the others
 * @param formations the formations in tree order
 * @param tree       the formation tree as rows in tree order: top-level formations and the units in none, each
 *                   formation followed by its units and then its sub-formations
 * @param sorts      the unit orders the local player may choose from, as the Swing lobby's unit table names them
 * @param sort       the index of the chosen order in {@code sorts}, or -1
 * @param grouping   whether the units of each formation are kept together
 */
public record LobbyForces(List<LobbyUnit> units, List<Owner> owners, List<Formation> formations, List<Row> tree,
      List<String> sorts, int sort, Grouping grouping) {

    private static final MMLogger LOGGER = MMLogger.create(LobbyForces.class);

    /** No units and no formations. */
    public static final LobbyForces EMPTY = new LobbyForces(List.of(), List.of(), List.of(), List.of(), List.of(), -1);

    public LobbyForces {
        units = List.copyOf(units);
        owners = List.copyOf(owners);
        formations = List.copyOf(formations);
        tree = List.copyOf(tree);
        sorts = List.copyOf(sorts);
        Objects.requireNonNull(grouping);
    }

    /** Forces whose units are not kept together by formation. */
    public LobbyForces(List<LobbyUnit> units, List<Owner> owners, List<Formation> formations, List<Row> tree,
          List<String> sorts, int sort) {
        this(units, owners, formations, tree, sorts, sort, Grouping.OFF);
    }

    /**
     * Whether the units of each formation are kept together in the unit list.
     *
     * @param on     whether they are
     * @param forced whether the chosen order orders formations, which always keeps them together
     */
    public record Grouping(boolean on, boolean forced) {
        /** Units sorted as one list. */
        public static final Grouping OFF = new Grouping(false, false);
    }

    /**
     * The order the Swing lobby's unit table has the units in, which the snapshot keeps.
     *
     * @param unitIds       the unit ids in order; units not in it follow in id order
     * @param sorts         the orders to choose from
     * @param sort          the index of the chosen order, or -1
     * @param grouping      whether the units of each formation are kept together
     * @param splitC3NetIds the C3 networks whose members sit in different formations, so no longer next to each other
     */
    public record Order(List<Integer> unitIds, List<String> sorts, int sort, Grouping grouping,
          Set<String> splitC3NetIds) {
        /** The units in id order, with nothing to choose from. */
        public static final Order NONE = new Order(List.of(), List.of(), -1);

        public Order {
            unitIds = List.copyOf(unitIds);
            sorts = List.copyOf(sorts);
            Objects.requireNonNull(grouping);
            splitC3NetIds = Set.copyOf(splitC3NetIds);
        }

        /** An order whose units are not kept together by formation. */
        public Order(List<Integer> unitIds, List<String> sorts, int sort) {
            this(unitIds, sorts, sort, Grouping.OFF, Set.of());
        }
    }

    /**
     * One owner's units.
     *
     * @param self    whether this is the local player
     * @param local   whether the owner runs on this machine (the local player or a local bot)
     * @param enemy   whether the owner is the local player's enemy
     * @param hidden  whether a blind drop hides the owner's units; their BV and tonnage are then 0
     * @param bv      the units' total Battle Value
     * @param tons    the units' total weight, rounded
     * @param unitIds the owner's units, in the chosen sort order
     */
    public record Owner(int id, String name, boolean self, boolean local, boolean enemy, boolean hidden, int bv,
          int tons, List<Integer> unitIds) {
        public Owner {
            Objects.requireNonNull(name);
            unitIds = List.copyOf(unitIds);
        }
    }

    /**
     * One formation.
     *
     * @param parentId the formation it is part of, or {@link Force#NO_FORCE} for a top-level formation
     * @param depth    how deep in the tree it sits, 0 at the top
     * @param editable whether the local player may change it
     * @param hidden   whether a blind drop hides its owner's units; its BV and tonnage are then 0
     * @param units    how many units it holds, its sub-formations' included
     * @param bv       the Battle Value of its units, its sub-formations' included
     * @param tons     the weight of its units, its sub-formations' included, rounded
     * @param children how many units and sub-formations it holds directly
     */
    public record Formation(int id, String name, int ownerId, String ownerName, int parentId, int depth,
          boolean editable, boolean enemy, boolean hidden, int units, int bv, int tons, int children) {
        public Formation {
            Objects.requireNonNull(name);
            Objects.requireNonNull(ownerName);
        }

        /** @return the name without the bracketed type the force generator appends, as {@link #shorten} cuts it */
        public String shortName() {
            return shorten(name);
        }

        /**
         * Returns a formation name without the bracketed type the force generator appends: "A-1 Assault Lance (Heavy
         * Mek Lance (Assault))" becomes "A-1 Assault Lance". A name that starts with a bracket, or has none, is kept
         * whole. The Swing lobby's Formation column cuts names the same way.
         */
        public static String shorten(String name) {
            int bracket = name.indexOf(" (");
            return (bracket > 0) ? name.substring(0, bracket) : name;
        }
    }

    /**
     * One row of the formation tree: a formation or a unit.
     *
     * @param depth       how deep in the tree it sits, 0 at the top
     * @param formationId the formation the row shows, or {@link Force#NO_FORCE} for a unit
     * @param unitId      the unit the row shows, or -1 for a formation
     * @param parentId    the formation that holds the row, or {@link Force#NO_FORCE} at the top
     */
    public record Row(int depth, int formationId, int unitId, int parentId) {
        /** @return whether the row shows a formation */
        public boolean formation() {
            return formationId != Force.NO_FORCE;
        }
    }

    /** @return the card of unit {@code id}, or null */
    public @Nullable LobbyUnit unit(int id) {
        return units.stream().filter(unit -> unit.id() == id).findFirst().orElse(null);
    }

    /** @return formation {@code id}, or null */
    public @Nullable Formation formation(int id) {
        return formations.stream().filter(formation -> formation.id() == id).findFirst().orElse(null);
    }

    /**
     * @return formation {@code id} and the formations above it, the top-level one first and {@code id} last; empty for
     *       {@link Force#NO_FORCE} or a formation the local player does not see
     */
    public List<Formation> chain(int id) {
        List<Formation> chain = new ArrayList<>();
        Formation formation = formation(id);
        while (formation != null && chain.size() <= formations.size()) {
            chain.addFirst(formation);
            formation = (formation.parentId() == Force.NO_FORCE) ? null : formation(formation.parentId());
        }
        return chain;
    }

    /** @return whether any unit the local player sees has a C3 system */
    public boolean anyC3() {
        return units.stream().anyMatch(LobbyUnit::c3);
    }

    /** The map settings the probed board was made of, and that board ({@link #boards}). */
    private static MapSettings probedSettings;
    private static List<Board> probed = List.of();

    /**
     * The boards the units will deploy on, as far as the lobby knows them: the server's map once it made one, else the
     * one the map settings make while all of its boards are fixed ones (a generated or surprise board is unknown until
     * the game starts). Made again only when the map settings change, as making it reads the boards.
     */
    private static synchronized Collection<Board> boards(LobbySession session) {
        Game game = session.game();
        if (game.getBoards().values().stream().anyMatch(board -> board.getWidth() > 0 && board.getHeight() > 0)) {
            return game.getBoards().values();
        }
        MapSettings settings = session.client().getMapSettings();
        if (settings != probedSettings) {
            probedSettings = settings;
            probed = List.of();
            boolean fixed = settings != null && settings.getMedium() != MapSettings.MEDIUM_SPACE
                  && settings.getBoardsSelectedVector().stream().allMatch(name -> name != null && !name.isEmpty()
                  && !name.startsWith(MapSettings.BOARD_GENERATED) && !name.startsWith(MapSettings.BOARD_SURPRISE));
            if (fixed) {
                try {
                    probed = List.of(ServerBoardHelper.getPossibleGameBoard(MapSettings.getInstance(settings), true));
                } catch (RuntimeException failure) {
                    LOGGER.warn(failure, "The lobby could not read the board to check deployment against");
                }
            }
        }
        return probed;
    }

    /**
     * Reads the forces from {@code session}'s game. Call it on the thread that changes the game (the Swing thread).
     *
     * @param order the order the units are listed in, and the orders to choose from
     */
    public static LobbyForces of(LobbySession session, Order order) {
        Game game = session.game();
        Player local = session.localPlayer();
        List<Entity> all = game.getEntitiesVector() == null ? List.of() : game.getEntitiesVector();
        LobbyCommands commands = new LobbyCommands(session, null);
        Set<String> bots = session.localBots() == null ? Set.of() : session.localBots().keySet();
        Map<Integer, Integer> rank = new HashMap<>();
        for (int index = 0; index < order.unitIds().size(); index++) {
            rank.putIfAbsent(order.unitIds().get(index), index);
        }
        List<Entity> visible = new ArrayList<>();
        for (Entity entity : all) {
            if (visible(game, local, entity.getOwner())) {
                visible.add(entity);
            }
        }
        visible.sort(Comparator.comparingInt((Entity entity) -> rank.getOrDefault(entity.getId(), Integer.MAX_VALUE))
              .thenComparingInt(Entity::getId));
        int medium = session.client().getMapSettings() == null ? MapSettings.MEDIUM_GROUND
              : session.client().getMapSettings().getMedium();
        Collection<Board> boards = boards(session);
        List<LobbyUnit> units = new ArrayList<>();
        Map<Integer, List<Entity>> byOwner = new LinkedHashMap<>();
        for (Entity entity : visible) {
            boolean editable = local != null && commands.isEditable(entity);
            LobbyUnit unit = LobbyUnit.of(entity, game, local, medium, editable, editable
                  && (!(entity instanceof BattlefieldSupportAsset)
                  || LobbyCommands.canEditDamage(session.client(), entity)), boards);
            // A C3 network the formations split apart has no master in the rows above to hang from
            boolean split = unit.link() == LobbyUnit.Link.C3 && order.splitC3NetIds().contains(entity.getC3NetId());
            units.add(split ? unit.unindented() : unit);
            byOwner.computeIfAbsent(entity.getOwnerId(), key -> new ArrayList<>()).add(entity);
        }
        Comparator<Player> ownerOrder = ownerOrder(local, bots);
        List<Owner> owners = new ArrayList<>();
        byOwner.entrySet().stream()
              .sorted((a, b) -> ownerOrder.compare(game.getPlayer(a.getKey()), game.getPlayer(b.getKey())))
              .forEach(entry -> owners.add(owner(game, local, bots, entry.getKey(), entry.getValue())));

        List<Formation> formations = new ArrayList<>();
        List<Row> tree = new ArrayList<>();
        Forces forces = game.getForces();
        if (forces != null) {
            tree(game, forces, local, commands, bots, formations, tree);
        }
        return new LobbyForces(units, owners, formations, tree, order.sorts(), order.sort(), order.grouping());
    }

    /** Whether {@code local} sees units of {@code owner} at all: not when a real blind drop hides an enemy's. */
    static boolean visible(Game game, @Nullable Player local, @Nullable Player owner) {
        if (local == null || owner == null || local.isGameMaster() || !local.isEnemyOf(owner)) {
            return true;
        }
        return !game.getOptions().booleanOption(OptionsConstants.BASE_REAL_BLIND_DROP);
    }

    private static Owner owner(Game game, @Nullable Player local, Set<String> bots, int id, List<Entity> units) {
        Player player = game.getPlayer(id);
        boolean hidden = LobbyUnit.hides(game, local, player);
        int bv = 0;
        double tons = 0;
        if (!hidden) {
            for (Entity entity : units) {
                bv += entity.calculateBattleValue();
                tons += entity.getWeight();
            }
        }
        boolean self = local != null && id == local.getId();
        boolean localBot = player != null && bots.contains(player.getName());
        boolean enemy = local != null && player != null && local.isEnemyOf(player);
        return new Owner(id, player == null ? "" : player.getName(), self, self || localBot, enemy, hidden, bv,
              (int) Math.round(tons), units.stream().map(Entity::getId).toList());
    }

    /** Owners as the Swing force tree orders its top level: the local player, allies, local bots, the rest. */
    private static Comparator<Player> ownerOrder(@Nullable Player local, Set<String> bots) {
        return Comparator.comparingInt((Player player) -> ownerRank(player, local, bots))
              .thenComparingInt(player -> player == null ? Integer.MAX_VALUE : player.getId());
    }

    private static int ownerRank(@Nullable Player player, @Nullable Player local, Set<String> bots) {
        if (player == null) {
            return 4;
        } else if (local != null && player.getId() == local.getId()) {
            return 0;
        } else if (local != null && !player.isEnemyOf(local)) {
            return 1;
        }
        return bots.contains(player.getName()) ? 2 : 3;
    }

    /** Fills in the formation tree as the Swing lobby's force tree shows it. */
    private static void tree(Game game, Forces forces, @Nullable Player local, LobbyCommands commands,
          Set<String> bots, List<Formation> formations, List<Row> rows) {
        List<Object> top = new ArrayList<>();
        for (Force force : forces.getTopLevelForces()) {
            if (visible(game, local, forces.getOwner(force))) {
                top.add(force);
            }
        }
        for (Entity entity : ForceAssignable.filterToEntityList(forces.forcelessEntities())) {
            if (visible(game, local, entity.getOwner())) {
                top.add(entity);
            }
        }
        Comparator<Player> ownerOrder = ownerOrder(local, bots);
        top.sort(Comparator.comparing((Object item) -> item instanceof Force force ? forces.getOwner(force)
                    : ((Entity) item).getOwner(), Comparator.nullsLast(ownerOrder))
              .thenComparing(item -> item instanceof Force ? 0 : 1)
              .thenComparingInt(item -> item instanceof Force force ? force.getPosition() : 0)
              .thenComparingInt(item -> item instanceof Force force ? force.getId() : ((Entity) item).getId()));
        for (Object item : top) {
            if (item instanceof Force force) {
                formation(game, forces, force, 0, local, commands, formations, rows);
            } else {
                rows.add(new Row(0, Force.NO_FORCE, ((Entity) item).getId(), Force.NO_FORCE));
            }
        }
    }

    private static void formation(Game game, Forces forces, Force force, int depth, @Nullable Player local,
          LobbyCommands commands, List<Formation> formations, List<Row> rows) {
        Player owner = forces.getOwner(force);
        boolean hidden = LobbyUnit.hides(game, local, owner);
        List<Entity> all = ForceAssignable.filterToEntityList(forces.getFullEntities(force));
        int bv = 0;
        double tons = 0;
        if (!hidden) {
            for (Entity entity : all) {
                bv += entity.calculateBattleValue();
                tons += entity.getWeight();
            }
        }
        boolean enemy = local != null && owner != null && local.isEnemyOf(owner);
        formations.add(new Formation(force.getId(), force.getName(), owner == null ? Player.PLAYER_NONE
              : owner.getId(), owner == null ? "" : owner.getName(), force.getParentId(), depth,
              local != null && commands.isEditable(force), enemy, hidden, all.size(), bv, (int) Math.round(tons),
              force.getChildCount()));
        rows.add(new Row(depth, force.getId(), -1, force.getParentId()));
        for (int unitId : force.getEntities()) {
            if (game.getEntity(unitId) instanceof Entity entity && visible(game, local, entity.getOwner())) {
                rows.add(new Row(depth + 1, Force.NO_FORCE, unitId, force.getId()));
            }
        }
        for (int subId : force.getSubForces()) {
            Force sub = forces.getForce(subId);
            if (sub != null) {
                formation(game, forces, sub, depth + 1, local, commands, formations, rows);
            }
        }
    }
}
