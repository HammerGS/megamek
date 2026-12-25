/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import megamek.client.bot.AIType;
import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.client.bot.princess.BehaviorChange.Trait;
import megamek.client.bot.princess.BehaviorSettings;
import megamek.client.bot.princess.BotArtillery;
import megamek.client.bot.princess.CardinalEdge;
import megamek.client.bot.princess.CombatPosture;
import megamek.client.bot.princess.PrincessException;
import megamek.client.lobby.BotSetupForm;
import megamek.client.lobby.BotSetupForm.Personality;
import megamek.client.lobby.BotSetupForm.Presets;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBotOrders.Path;
import megamek.client.ui.dialogs.BotCommands.MoveOrderCommands;
import megamek.common.OffBoardDirection;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.equipment.GunEmplacement;
import megamek.common.force.Force;
import megamek.common.game.BotStatus;
import megamek.common.game.Game;
import megamek.common.options.OptionsConstants;
import megamek.common.orders.ContactRule;
import megamek.common.orders.FormationOrder;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.LanceRole;
import megamek.common.orders.LanceRoles;
import megamek.common.orders.NavPoint;
import megamek.common.orders.PhaseLine;
import megamek.common.orders.RouteGroups;
import megamek.common.orders.UnitOrders;
import megamek.common.orders.WaypointOrder;
import megamek.common.units.BuildingEntity;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;

/**
 * EDT service for the bot sheet: the bots the local player may command ({@link Player#mayCommandBot}), allied bots
 * first, with the behavior and standing orders each last reported. While a command waits for the bot's report, the
 * row shows what was asked for and which controls are still sending; a bot that does not report within
 * {@link #NO_REPLY_NANOS} shows its reported values again, marked as not replying.
 */
final class GpuBots {
    private static final MMLogger LOGGER = MMLogger.create(GpuBots.class);
    /** How long a command waits for the bot's report before the sheet says the bot did not reply. */
    static final long NO_REPLY_NANOS = 10_000_000_000L;

    /** A part of the sheet a command changes, which shows "Sending…" until the bot reports. */
    enum Control { PERSONALITY, POSTURE, TACTIC, TRAITS, HOLD, RETREAT, PRIORITY, HEX, IGNORE, BLOOD_FEUD, TAG,
        ARTILLERY, SCOOT }

    /** An enemy unit the bot may target, prioritize or ignore. {@code turret}: a gun emplacement or building. */
    record Enemy(int id, String name, int ownerId, boolean turret) { }

    /** An enemy player of the bot; {@code dishonored} when the bot already holds a grudge against it. */
    record EnemyPlayer(int id, String name, int rgb, boolean dishonored) { }

    /**
     * The bot's behavior: the personality its settings match (null for a custom mix), its posture, the five indices a
     * player sets, the edge every unit leaves by ({@link CardinalEdge#NONE} while it fights on), the priority targets
     * by unit id (1 shoots first) and the ignored units.
     */
    record Behavior(Personality personality, CombatPosture posture, Map<Trait, Integer> traits,
          CardinalEdge retreat, Map<Integer, Integer> priorities, Set<Integer> ignored) {
        Behavior {
            traits = Map.copyOf(traits);
            priorities = Map.copyOf(priorities);
            ignored = Set.copyOf(ignored);
        }
    }

    /**
     * A lance of an allied bot: its force ({@link Force#NO_FORCE} for the units in none), name, units in id order, the
     * formation leader among them (-1 for none), the line its orders show: the leader's, the one every unit shares,
     * else {@link GpuOrderText#mixed()}; how a CASPAR lance travels and its role (both null for Princess).
     */
    record Lance(int forceId, String name, List<Integer> units, int leaderId, String orders, Travel travel,
          Role role) {
        Lance {
            units = List.copyOf(units);
        }

        Lance(int forceId, String name, List<Integer> units, int leaderId, String orders, Travel travel) {
            this(forceId, name, units, leaderId, orders, travel, null);
        }

        Lance(int forceId, String name, List<Integer> units, int leaderId, String orders) {
            this(forceId, name, units, leaderId, orders, null, null);
        }

        /** The lance's role, or null for none and for a lance that takes none. */
        LanceRole current() {
            return role == null ? null : role.current();
        }
    }

    /**
     * A CASPAR lance's role as the dock sets it: the role it has ({@code current}, null for none), the lances it can
     * escort and the edge it would leave by as a new convoy.
     */
    record Role(LanceRole current, List<LanceRoles.ConvoyChoice> convoys, OffBoardDirection exitEdge) {
        Role {
            convoys = List.copyOf(convoys);
        }
    }

    /**
     * How a CASPAR lance travels, as the dock's travel row sets it: its formation's {@code shape} (null for none), the
     * {@code leader}, the {@code spacing} in hexes, the {@code pace} and what it does {@code underFire}, then the path
     * its units take to each waypoint. Without a formation, the rest are what a new one starts with.
     */
    record Travel(FormationShape shape, int leader, int spacing, FormationPace pace, ContactRule underFire,
          GpuBotOrders.Path path) {
        Travel withShape(FormationShape newShape) {
            return new Travel(newShape, leader, spacing, pace, underFire, path);
        }

        Travel withLeader(int newLeader) {
            return new Travel(shape, newLeader, spacing, pace, underFire, path);
        }

        Travel withSpacing(int newSpacing) {
            return new Travel(shape, leader, newSpacing, pace, underFire, path);
        }

        Travel withPace(FormationPace newPace) {
            return new Travel(shape, leader, spacing, newPace, underFire, path);
        }

        Travel withUnderFire(ContactRule newUnderFire) {
            return new Travel(shape, leader, spacing, pace, newUnderFire, path);
        }

    }

    /**
     * An allied bot unit's orders: its lance's force, the line they show, whether it {@code follows} its lance's leader
     * in formation and whether it is that {@code leader}, how many {@code waypoints} its route or waypoints have, whether
     * it holds its position ({@code held}, CASPAR), whether it has any orders at all and the {@code path} it takes to
     * its waypoints (CASPAR, else null).
     */
    record Order(int forceId, String text, boolean follows, boolean leader, int waypoints, boolean held,
          boolean any, GpuBotOrders.Path path) {
        Order(int forceId, String text, boolean follows, boolean leader, int waypoints, boolean held, boolean any) {
            this(forceId, text, follows, leader, waypoints, held, any, null);
        }
    }

    /**
     * A waypoint the player set on an allied bot's route, as its flag on the board shows it: the bot, the units on the
     * route and the one whose route they follow ({@code guideId}), the route's {@code label}, the waypoint's place on
     * it ({@code index}) and its flag's {@code name}, its hex and board, what the units do there ({@code order};
     * CASPAR, else null), whether it ends the route and the units' {@code role} (CASPAR, null for none), which ends a
     * convoy's route.
     */
    record Waypoint(int botId, List<Integer> units, int guideId, String label, int index, String name, Coords hex,
          int boardId, WaypointOrder order, boolean last, LanceRole role) {
        Waypoint {
            units = List.copyOf(units);
        }

        Waypoint(int botId, List<Integer> units, int guideId, String label, int index, String name, Coords hex,
              int boardId, WaypointOrder order, boolean last) {
            this(botId, units, guideId, label, index, name, hex, boardId, order, last, null);
        }

        /** Whether the route ends here for a convoy, whose role sets what it does at the end. */
        boolean convoyEnd() {
            return last && role != null && role.isConvoy();
        }

        /** Whether a drag carries this waypoint's flag on the board: an objective on its hex, named for its units. */
        boolean flaggedBy(BoardMarker marker) {
            String named = label + " ";
            return marker.kind() == BoardMarker.Kind.OBJECTIVE && hex.equals(marker.coords())
                  && marker.label().startsWith(named) && marker.label().substring(named.length()).contains(name);
        }

        /** Whether the bot takes more than plain waypoints: holds, facings, phase lines and leaving the board. */
        boolean caspar() {
            return order != null;
        }
    }

    /**
     * The bot's artillery, as its sheet's Artillery tab shows it: the {@code names} of its guns, the shots left of
     * each {@code ammo} they have loaded, the loaded ammo fit for {@code counterBattery} fire, how many hexes a volley
     * reaches ({@code maxVolley}), whether a gun on the board can {@code scoot} and whether an enemy battery off the
     * board has been spotted.
     */
    record Guns(List<String> names, Map<SpecialAmmo, Integer> ammo, Set<SpecialAmmo> counterBattery, int maxVolley,
          boolean scoot, boolean enemyBattery) {
        Guns {
            names = List.copyOf(names);
            ammo = ammo.isEmpty() ? Map.of() : Collections.unmodifiableMap(new EnumMap<>(ammo));
            counterBattery = counterBattery.isEmpty() ? Set.of()
                  : Collections.unmodifiableSet(EnumSet.copyOf(counterBattery));
        }
    }

    /**
     * One bot. {@code allied}: not an enemy of the local player (else a game master commands it). {@code behavior} is
     * null until the bot reports its settings. {@code units}, {@code tag} and {@code enemies} are captured only while
     * the sheet is open (0, false and empty otherwise), {@code enemyPlayers} also for an allied bot, whose blood feuds
     * the Bot orders overlay tags. {@code sending} lists the controls whose
     * command waits for the bot's report; {@code noReply} says the last one timed out. {@code lances} and
     * {@code orders} (by unit id) are captured for allied bots only, for the forces panel and the lower-left card, as
     * are the {@code waypoints} of the bot's routes and the {@code phaseLines} on its side's routes (CASPAR).
     * {@code guns} is captured while the sheet is open, and null for a bot without artillery.
     */
    record BotRow(int id, String name, AIType type, int rgb, boolean allied, int units, boolean tag,
          Behavior behavior, BotStatus status, List<Enemy> enemies, List<EnemyPlayer> enemyPlayers,
          Set<Control> sending, boolean noReply, List<Lance> lances, Map<Integer, Order> orders,
          List<Waypoint> waypoints, List<String> phaseLines, Guns guns) {
        BotRow {
            enemies = List.copyOf(enemies);
            enemyPlayers = List.copyOf(enemyPlayers);
            sending = sending.isEmpty() ? Set.of() : Set.copyOf(sending);
            lances = List.copyOf(lances);
            orders = Map.copyOf(orders);
            waypoints = List.copyOf(waypoints);
            phaseLines = List.copyOf(phaseLines);
        }

        BotRow(int id, String name, AIType type, int rgb, boolean allied, int units, boolean tag,
              Behavior behavior, BotStatus status, List<Enemy> enemies, List<EnemyPlayer> enemyPlayers,
              Set<Control> sending, boolean noReply, List<Lance> lances, Map<Integer, Order> orders,
              List<Waypoint> waypoints, List<String> phaseLines) {
            this(id, name, type, rgb, allied, units, tag, behavior, status, enemies, enemyPlayers, sending, noReply,
                  lances, orders, waypoints, phaseLines, null);
        }

        BotRow(int id, String name, AIType type, int rgb, boolean allied, int units, boolean tag,
              Behavior behavior, BotStatus status, List<Enemy> enemies, List<EnemyPlayer> enemyPlayers,
              Set<Control> sending, boolean noReply, List<Lance> lances, Map<Integer, Order> orders) {
            this(id, name, type, rgb, allied, units, tag, behavior, status, enemies, enemyPlayers, sending, noReply,
                  lances, orders, List.of(), List.of());
        }

        BotRow(int id, String name, AIType type, int rgb, boolean allied, int units, boolean tag,
              Behavior behavior, BotStatus status, List<Enemy> enemies, List<EnemyPlayer> enemyPlayers,
              Set<Control> sending, boolean noReply) {
            this(id, name, type, rgb, allied, units, tag, behavior, status, enemies, enemyPlayers, sending, noReply,
                  List.of(), Map.of());
        }

        /** Whether the player selects this bot's lances: CASPAR takes lance orders; Princess only single units. */
        boolean lancesSelectable() {
            return type == AIType.CASPAR;
        }

        /** The lance holding the unit, or null. */
        Lance lanceOf(int unitId) {
            return lances.stream().filter(lance -> lance.units().contains(unitId)).findFirst().orElse(null);
        }

        /** Whether any command waits for the bot's report. */
        boolean isSending() {
            return !sending.isEmpty();
        }
    }

    /**
     * The commandable bots, allied first then by id, the personalities whose presets are stored, and copies of those
     * presets for the personality cards' meters.
     */
    record Snapshot(List<BotRow> bots, List<Personality> personalities, Map<Personality, BehaviorSettings> presets) {
        static final Snapshot EMPTY = new Snapshot(List.of(), List.of(), Map.of());

        Snapshot {
            bots = List.copyOf(bots);
            personalities = List.copyOf(personalities);
            presets = Map.copyOf(presets);
        }

        /** The bot with {@code id}, or null when the local player may not command it (any more). */
        BotRow bot(int id) {
            return bots.stream().filter(row -> row.id() == id).findFirst().orElse(null);
        }

        /** The allied bot owning the unit, or null. */
        BotRow alliedOwnerOf(int unitId) {
            return bots.stream().filter(row -> row.allied() && row.orders().containsKey(unitId)).findFirst()
                  .orElse(null);
        }

        /** The first allied bot's waypoint on the hex of that board, or null. */
        Waypoint waypointAt(Coords hex, int boardId) {
            return bots.stream().flatMap(row -> row.waypoints().stream())
                  .filter(waypoint -> waypoint.boardId() == boardId && waypoint.hex().equals(hex)).findFirst()
                  .orElse(null);
        }
    }

    /**
     * What a bot was asked for and not yet reported, shown over its reported values. {@code status} is the report the
     * command went out after: a different instance in the game is the bot's answer, as every command ends with one.
     */
    private static final class Pending {
        final BotStatus status;
        final long sentAt;
        final EnumSet<Control> controls = EnumSet.noneOf(Control.class);
        Personality personality;
        CombatPosture posture;
        final EnumMap<Trait, Integer> traits = new EnumMap<>(Trait.class);
        Boolean hold;
        CardinalEdge retreat;
        final Map<Integer, Integer> priorities = new HashMap<>();
        BotStatus.Artillery artillery;

        Pending(BotStatus status, long sentAt) {
            this.status = status;
            this.sentAt = sentAt;
        }
    }

    private final GpuBoardSource source;
    // Resolved at the first commandable bot, so a board without bots never reads the preset file.
    private final Supplier<Presets> presetSource;
    private Presets presets;
    private List<Personality> personalities;
    private Map<Personality, BehaviorSettings> presetCopies = Map.of();
    private final LongSupplier clock;
    // Render thread writes, EDT reads at the next capture, as GpuPlayers' panel flag.
    private volatile boolean sheetOpen;
    private final Map<Integer, Pending> pending = new HashMap<>();
    // The report each bot that timed out had then; the bot's next report clears the mark.
    private final Map<Integer, BotStatus> unanswered = new HashMap<>();
    // The personality each reported settings instance matches; reports replace the instances, so this stays small.
    private final Map<BehaviorSettings, Optional<Personality>> matched = new IdentityHashMap<>();
    private Snapshot snapshot = Snapshot.EMPTY;
    // EDT: the path chosen for each unit while it had no route, for the route it gets next.
    private final Map<Integer, Path> paths = new HashMap<>();

    GpuBots(GpuBoardSource source) {
        this(source, Presets::factory, System::nanoTime);
    }

    GpuBots(GpuBoardSource source, Supplier<Presets> presets, LongSupplier clock) {
        this.source = source;
        this.presetSource = presets;
        this.clock = clock;
    }

    /** Render thread: whether the bot sheet is open. Only then does the capture read units and enemies. */
    void setSheetOpen(boolean open) {
        sheetOpen = open;
    }

    /** EDT: the stored presets the sheet's personality cards load. */
    Presets presets() {
        if (presets == null) {
            presets = presetSource.get();
        }
        return presets;
    }

    /** EDT: the personalities with a stored preset, and copies of their presets, read once. */
    private List<Personality> personalities() {
        if (personalities == null) {
            personalities = BotSetupForm.personalities(presets());
            Map<Personality, BehaviorSettings> copies = new EnumMap<>(Personality.class);
            for (Personality personality : personalities) {
                BehaviorSettings preset = presets().get(personality.preset());
                if (preset != null) {
                    try {
                        copies.put(personality, preset.getCopy());
                    } catch (PrincessException failure) {
                        LOGGER.error(failure, "Could not copy the preset {}", personality.preset());
                    }
                }
            }
            presetCopies = Map.copyOf(copies);
        }
        return personalities;
    }

    /** EDT: the commandable bots; the previous instance while nothing changed. */
    Snapshot capture() {
        GpuBoardSource.requireSwingThread();
        Game game = source.currentView().game;
        Player local = source.currentView().getLocalPlayer();
        long now = clock.getAsLong();
        List<BotRow> rows = new ArrayList<>();
        if (local != null) {
            Map<BehaviorSettings, Optional<Personality>> reported = new IdentityHashMap<>();
            for (Player bot : game.getPlayersList()) {
                if (local.mayCommandBot(bot)) {
                    rows.add(row(game, local, bot, now, reported));
                }
            }
            matched.clear();
            matched.putAll(reported);
        }
        pending.keySet().removeIf(id -> rows.stream().noneMatch(row -> row.id() == id));
        unanswered.keySet().removeIf(id -> rows.stream().noneMatch(row -> row.id() == id));
        rows.sort(Comparator.comparing((BotRow row) -> !row.allied()).thenComparingInt(BotRow::id));
        Snapshot next = rows.isEmpty() ? new Snapshot(rows, List.of(), Map.of())
              : new Snapshot(rows, personalities(), presetCopies);
        if (!next.equals(snapshot)) {
            snapshot = next;
        }
        return snapshot;
    }

    /** EDT: the bot's current report, which a command sent now waits to see replaced. */
    BotStatus reported(int botId) {
        return source.currentView().game.getBotStatus(botId);
    }

    /** EDT: marks {@code control} of the bot as sending; the returned record takes what the command asked for. */
    void sending(int botId, Control control, Consumer<Asked> asked) {
        Pending entry = pending.computeIfAbsent(botId, id -> new Pending(reported(id), clock.getAsLong()));
        entry.controls.add(control);
        unanswered.remove(botId);
        asked.accept(new Asked(entry));
    }

    /** What a command asked for, shown until the bot reports. */
    static final class Asked {
        private final Pending entry;

        private Asked(Pending entry) {
            this.entry = entry;
        }

        void personality(Personality personality, Map<Trait, Integer> traits) {
            entry.personality = personality;
            entry.traits.putAll(traits);
        }

        void posture(CombatPosture posture) {
            entry.posture = posture;
        }

        void trait(Trait trait, int value) {
            entry.personality = null;
            entry.traits.put(trait, Math.max(0, Math.min(10, value)));
        }

        void hold(boolean hold) {
            entry.hold = hold;
        }

        void retreat(CardinalEdge edge) {
            entry.retreat = edge;
        }

        void priority(int unitId, int priority) {
            entry.priorities.put(unitId, priority);
        }

        /** The artillery orders asked for, from those asked before or else the ones reported. */
        void artillery(UnaryOperator<BotStatus.Artillery> change) {
            entry.artillery = change.apply(entry.artillery == null ? entry.status.artillery() : entry.artillery);
        }
    }

    private BotRow row(Game game, Player local, Player bot, long now,
          Map<BehaviorSettings, Optional<Personality>> reported) {
        int id = bot.getId();
        BotStatus status = game.getBotStatus(id);
        Pending asked = pending.get(id);
        if (asked != null && asked.status != status) {
            pending.remove(id);
            asked = null;
        } else if (asked != null && now - asked.sentAt > NO_REPLY_NANOS) {
            pending.remove(id);
            unanswered.put(id, status);
            asked = null;
        }
        if (unanswered.containsKey(id) && unanswered.get(id) != status) {
            unanswered.remove(id);
        }
        BehaviorSettings settings = game.getBotSettings() == null ? null : game.getBotSettings().get(bot.getName());
        Behavior behavior = settings == null ? null : behavior(settings, asked, reported);
        if (asked != null && asked.hold != null) {
            status = status.withHold(asked.hold);
        }
        if (asked != null && asked.artillery != null) {
            status = status.withArtillery(asked.artillery);
        }
        int units = 0;
        boolean tag = false;
        Guns guns = null;
        List<Enemy> enemies = List.of();
        List<EnemyPlayer> enemyPlayers = List.of();
        boolean allied = !local.isEnemyOf(bot);
        if (sheetOpen) {
            enemies = new ArrayList<>();
            for (Entity entity : game.getEntitiesVector()) {
                Player owner = entity.getOwner();
                if (owner != null && owner.getId() == id) {
                    units++;
                    tag |= entity.hasTAG();
                } else if (owner != null && owner.isEnemyOf(bot)) {
                    enemies.add(new Enemy(entity.getId(), entity.getShortName(), owner.getId(),
                          entity instanceof GunEmplacement || entity instanceof BuildingEntity));
                }
            }
            enemies.sort(Comparator.comparingInt(Enemy::ownerId).thenComparing(Enemy::name)
                  .thenComparingInt(Enemy::id));
            guns = guns(game, bot);
        }
        if (sheetOpen || allied) {
            enemyPlayers = game.getPlayersList().stream()
                  .filter(player -> player.isEnemyOf(bot) && !player.isObserver())
                  .sorted(Comparator.comparingInt(Player::getId))
                  .map(player -> new EnemyPlayer(player.getId(), player.getName(),
                        player.getColour().getColour().getRGB(), game.isPlayerDishonoredBy(id, player.getId())))
                  .toList();
        }
        AIType type = game.getBotTypes().getOrDefault(bot.getName(), AIType.PRINCESS);
        List<Lance> lances = new ArrayList<>();
        Map<Integer, Order> orders = new HashMap<>();
        List<Waypoint> waypoints = new ArrayList<>();
        List<String> phaseLines = List.of();
        if (allied) {
            forces(game, id, type, status, lances, orders);
            waypoints(game, local, id, type, status, waypoints);
            if (type == AIType.CASPAR) {
                phaseLines = PhaseLine.namesInUse(game.getEntitiesVector(), bot);
            }
        }
        return new BotRow(id, bot.getName(), type, bot.getColour().getColour().getRGB(), allied,
              units, tag, behavior, status, enemies, enemyPlayers,
              asked == null ? Set.of() : asked.controls, asked == null && unanswered.containsKey(id), lances, orders,
              waypoints, phaseLines, guns);
    }

    /** The bot's artillery, or null when none of its units carries any. */
    private static Guns guns(Game game, Player bot) {
        List<Entity> all = game.getEntitiesVector();
        List<Entity> own = all.stream().filter(entity -> entity.getOwnerId() == bot.getId()).toList();
        if (!BotArtillery.hasArtillery(own)) {
            return null;
        }
        Map<SpecialAmmo, Integer> ammo = BotArtillery.loadedAmmo(own,
              game.getOptions().booleanOption(OptionsConstants.ALLOWED_ALLOW_NUKES));
        return new Guns(BotArtillery.gunNames(own), ammo, BotArtillery.counterBatteryAmmo(ammo.keySet()),
              BotArtillery.maxVolleyHexes(own), BotArtillery.canScoot(own),
              BotArtillery.hasObservedEnemyBattery(all, bot));
    }

    /**
     * The waypoints the player set on the allied bot's routes, route by route as the board flags them; a waypoint the
     * CASPAR bot planned on its way is not the player's to edit.
     */
    private static void waypoints(Game game, Player local, int botId, AIType type, BotStatus status,
          List<Waypoint> waypoints) {
        List<Entity> sorted = new ArrayList<>(game.getEntitiesVector());
        sorted.sort(Comparator.comparingInt(Entity::getId));
        if (type == AIType.CASPAR) {
            for (RouteGroups.RouteGroup group : RouteGroups.visibleTo(sorted, local)) {
                Entity guide = group.guide();
                if (guide.getOwnerId() != botId) {
                    continue;
                }
                List<Coords> route = guide.getUnitOrders().getRoute();
                LanceRole role = LanceRoles.effectiveRole(guide);
                for (int step = 0; step < route.size(); step++) {
                    WaypointOrder order = guide.getUnitOrders().getWaypointOrder(step);
                    if (order.isPlannedTurn()) {
                        continue;
                    }
                    int nav = order.getNavNumber();
                    String name = nav == NavPoint.UNNAMED ? String.valueOf(step + 1) : NavPoint.name(nav);
                    waypoints.add(new Waypoint(botId, group.unitIds(), guide.getId(), group.label(), step, name,
                          route.get(step), guide.getBoardId(), order, step == route.size() - 1, role));
                }
            }
            return;
        }
        for (Map.Entry<List<Coords>, List<Entity>> route
              : GpuBotOrderMarks.princessRoutes(sorted, status, botId, unit -> true).entrySet()) {
            List<Coords> hexes = route.getKey();
            List<Entity> units = route.getValue();
            Entity guide = units.get(0);
            List<Integer> ids = units.stream().map(Entity::getId).toList();
            for (int step = 0; step < hexes.size(); step++) {
                waypoints.add(new Waypoint(botId, ids, guide.getId(), GpuBotOrderMarks.label(units), step,
                      String.valueOf(step + 1), hexes.get(step), guide.getBoardId(), null,
                      step == hexes.size() - 1));
            }
        }
    }

    /** The allied bot's units by lance, in order of first appearance, and each unit's orders. */
    private void forces(Game game, int botId, AIType type, BotStatus status, List<Lance> lances,
          Map<Integer, Order> orders) {
        Map<Integer, List<Entity>> byForce = new LinkedHashMap<>();
        for (Entity entity : game.getEntitiesVector()) {
            Player owner = entity.getOwner();
            if (owner != null && owner.getId() == botId) {
                byForce.computeIfAbsent(game.getForces().getForceId(entity), force -> new ArrayList<>()).add(entity);
            }
        }
        int round = game.getCurrentRound();
        for (Map.Entry<Integer, List<Entity>> entry : byForce.entrySet()) {
            int forceId = entry.getKey();
            List<Entity> members = entry.getValue();
            Set<Integer> ids = new HashSet<>();
            members.forEach(member -> ids.add(member.getId()));
            int leaderId = -1;
            if (type == AIType.CASPAR) {
                for (Entity member : members) {
                    Optional<FormationOrder> formation = member.getUnitOrders().getFormation();
                    if (formation.isPresent() && ids.contains(formation.get().getLeaderId())) {
                        leaderId = formation.get().getLeaderId();
                        break;
                    }
                }
            }
            int lead = leaderId;
            Set<String> texts = new LinkedHashSet<>();
            String leaderText = null;
            for (Entity member : members) {
                String text;
                boolean follows = false;
                int waypoints;
                boolean held = false;
                boolean any;
                Path path = null;
                if (type == AIType.CASPAR) {
                    UnitOrders unitOrders = member.getUnitOrders();
                    LanceRole memberRole = LanceRoles.effectiveRole(member);
                    text = GpuOrderText.caspar(status, unitOrders, memberRole, convoyName(member, memberRole), round);
                    follows = member.getId() != lead && unitOrders.getFormation()
                          .map(formation -> formation.getLeaderId() == lead).orElse(false);
                    waypoints = unitOrders.getRoute().size();
                    held = unitOrders.isPaused();
                    any = !unitOrders.isEmpty();
                    path = path(member);
                } else {
                    text = GpuOrderText.princess(status, member.getId());
                    waypoints = status.waypointsOf(member.getId()).size();
                    any = waypoints > 0;
                }
                if (member.getId() == leaderId) {
                    leaderText = text;
                }
                texts.add(text);
                orders.put(member.getId(), new Order(forceId, text, follows, member.getId() == leaderId, waypoints,
                      held, any, path));
            }
            String lanceText = leaderText != null ? leaderText
                  : texts.size() == 1 ? texts.iterator().next() : GpuOrderText.mixed();
            Force force = game.getForces().getForce(forceId);
            String name = force == null || force.getName() == null || force.getName().isBlank()
                  ? Messages.getString("GpuBoard.hud.forces.unassigned") : force.getName();
            lances.add(new Lance(forceId, name, members.stream().map(Entity::getId).toList(), leaderId, lanceText,
                  type == AIType.CASPAR ? travel(members, leaderId) : null,
                  type == AIType.CASPAR && forceId != Force.NO_FORCE ? role(game, members, forceId) : null));
        }
    }

    /** EDT: a CASPAR lance's role, the lances it can escort and the edge it would leave by as a new convoy. */
    private static Role role(Game game, List<Entity> members, int forceId) {
        Player owner = members.get(0).getOwner();
        List<LanceRoles.ConvoyChoice> convoys = owner == null ? List.of()
              : LanceRoles.convoyChoices(game, owner, forceId);
        return new Role(LanceRoles.roleOf(members), convoys, LanceRoles.defaultExitEdge(members.get(0)));
    }

    /**
     * EDT: how a CASPAR lance travels: its leader's formation, else what the lobby's formation would start it with
     * (the first unit leading); and the path its leader's route takes, else the one last chosen for it.
     */
    private Travel travel(List<Entity> members, int leaderId) {
        Entity leader = members.stream().filter(member -> member.getId() == leaderId).findFirst()
              .orElse(members.get(0));
        Path path = path(leader);
        Optional<FormationOrder> formation = leader.getUnitOrders().getFormation();
        if (leaderId >= 0 && formation.isPresent()) {
            FormationOrder order = formation.get();
            return new Travel(order.getShape(), leaderId, order.getSpacing(), order.getPace(),
                  order.getContactRule(), path);
        }
        FormationOrder start = MoveOrderCommands.lobbyFormation(members, FormationShape.WEDGE).get(0);
        return new Travel(null, leader.getId(), start.getSpacing(), start.getPace(), start.getContactRule(), path);
    }

    /** The name of the lance {@code unit} escorts as {@code role}; null for none or one not in the game. */
    private static String convoyName(Entity unit, LanceRole role) {
        if (role == null || !role.isEscort() || unit.getGame() == null) {
            return null;
        }
        Force convoy = unit.getGame().getForces().getForce(role.getConvoyForceId());
        return convoy == null ? null : convoy.getName();
    }

    /**
     * EDT: the path {@code unit} takes to its waypoints: its route's, else the one last chosen for it while it had
     * none, else turn by turn.
     */
    Path path(Entity unit) {
        Path routed = Path.of(unit.getUnitOrders());
        return routed != null ? routed : paths.getOrDefault(unit.getId(), Path.TURN_BY_TURN);
    }

    /** EDT: the path chosen for units without a route, which their next route takes. */
    void choosePath(List<Integer> unitIds, Path path) {
        unitIds.forEach(unitId -> paths.put(unitId, path));
    }

    private Behavior behavior(BehaviorSettings settings, Pending asked,
          Map<BehaviorSettings, Optional<Personality>> reported) {
        Optional<Personality> match = matched.get(settings);
        if (match == null) {
            match = BotSetupForm.personalityOf(settings, presets());
        }
        reported.put(settings, match);
        Personality personality = match.orElse(null);
        CombatPosture posture = settings.getCombatPosture();
        EnumMap<Trait, Integer> traits = new EnumMap<>(Trait.class);
        for (Trait trait : Trait.values()) {
            traits.put(trait, trait.of(settings));
        }
        CardinalEdge retreat = settings.shouldAutoFlee() ? settings.getDestinationEdge() : CardinalEdge.NONE;
        Map<Integer, Integer> priorities = new HashMap<>();
        for (int unitId : settings.getPriorityUnitTargets()) {
            priorities.put(unitId, settings.getTargetPriority(unitId));
        }
        if (asked != null) {
            if (asked.controls.contains(Control.PERSONALITY) || asked.controls.contains(Control.TRAITS)
                  || asked.controls.contains(Control.TACTIC)) {
                personality = asked.personality;
            }
            posture = asked.posture == null ? posture : asked.posture;
            traits.putAll(asked.traits);
            retreat = asked.retreat == null ? retreat : asked.retreat;
            asked.priorities.forEach((unitId, priority) -> {
                if (priority <= 0) {
                    priorities.remove(unitId);
                } else {
                    priorities.put(unitId, priority);
                }
            });
        }
        return new Behavior(personality, posture, traits, retreat, priorities, settings.getIgnoredUnitTargets());
    }
}
