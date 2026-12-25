/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Vector;
import java.util.stream.Stream;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.common.Hex;
import megamek.common.LandingDirection;
import megamek.common.ManeuverType;
import megamek.common.ToHitData;
import megamek.common.actions.RamAttackAction;
import megamek.common.bays.ASFBay;
import megamek.common.bays.SmallCraftBay;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.DockingCollar;
import megamek.common.equipment.Transporter;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.rolls.PilotingRollData;
import megamek.common.units.ConvFighter;
import megamek.common.units.Dropship;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.IAero;
import megamek.common.units.Jumpship;

/**
 * What a flying aerospace unit may do besides its velocity, turns and altitude (the flight dock's actions row): the
 * maneuvers (TW p. 84), evading, landing and launching. {@code maneuvers} has one entry per maneuver, empty where the
 * unit has none (a spheroid, a space map); {@code planned} is the maneuver the path makes ({@link ManeuverType}
 * constants). {@code landing} says how it may land and hover, and {@code carried} the units it could launch now,
 * {@code carrier} whether it has bays or collars at all. {@code facing} is the Immelmann or Split-S whose facing is
 * still open at the path's end, any facing for free (MAN_NONE otherwise). {@code ramming} is the ram it picks a
 * target for or has armed, {@code launching} its bays and collars with the craft it could launch.
 */
record GpuFlightActions(List<Maneuver> maneuvers, int planned, Evade evade, Landing landing, boolean carrier,
      int carried, int facing, Ramming ramming, Launching launching, boolean ground, @Nullable GpuGroundRun.View run) {

    static final GpuFlightActions NONE = new GpuFlightActions(List.of(), ManeuverType.MAN_NONE, Evade.NONE,
          Landing.NONE, false, 0);

    GpuFlightActions {
        maneuvers = List.copyOf(maneuvers);
    }

    GpuFlightActions(List<Maneuver> maneuvers, int planned, Evade evade, Landing landing, boolean carrier,
          int carried, int facing, Ramming ramming, Launching launching) {
        this(maneuvers, planned, evade, landing, carrier, carried, facing, ramming, launching, false, null);
    }

    GpuFlightActions withGround(@Nullable GpuGroundRun.View view) {
        return new GpuFlightActions(maneuvers, planned, evade, landing, carrier, carried, facing, ramming, launching,
              true, view);
    }

    /** Actions without bays to launch from. */
    GpuFlightActions(List<Maneuver> maneuvers, int planned, Evade evade, Landing landing, boolean carrier,
          int carried, int facing, Ramming ramming) {
        this(maneuvers, planned, evade, landing, carrier, carried, facing, ramming, Launching.NONE);
    }

    /** Actions without a ram. */
    GpuFlightActions(List<Maneuver> maneuvers, int planned, Evade evade, Landing landing, boolean carrier,
          int carried, int facing) {
        this(maneuvers, planned, evade, landing, carrier, carried, facing, Ramming.NONE);
    }

    /** Actions without an open maneuver facing nor a ram. */
    GpuFlightActions(List<Maneuver> maneuvers, int planned, Evade evade, Landing landing, boolean carrier,
          int carried) {
        this(maneuvers, planned, evade, landing, carrier, carried, ManeuverType.MAN_NONE);
    }

    GpuFlightActions withRams(Ramming rams) {
        return new GpuFlightActions(maneuvers, planned, evade, landing, carrier, carried, facing, rams, launching,
              ground, run);
    }

    GpuFlightActions previewLanding(MoveStepType type) {
        Landing shown = new Landing(landing.altitude(), landing.horizontal(), landing.vertical(), landing.hovers(),
              landing.hovering(), landing.strip(), landing.pad(), null, type);
        return new GpuFlightActions(maneuvers, planned, evade, shown, carrier, carried, facing, ramming, launching,
              ground, run);
    }

    /**
     * What a carrier could launch (TW p. 86): its fighter and small craft bays ({@code bays}) and its docking collars
     * ({@code collars}), each with the craft it holds; the {@code velocity} and {@code altitude} the craft leave at, and
     * whether each craft takes 2d6 x 10 damage as it leaves ({@code damages}: the carrier is out of control or flies
     * faster than 2 in an atmosphere). {@code why} says why it can't launch yet, null when it can.
     */
    record Launching(List<Bay> bays, List<Bay> collars, int velocity, int altitude, boolean damages,
          @Nullable String why) {
        static final Launching NONE = new Launching(List.of(), List.of(), 0, 0, false, null);

        Launching {
            bays = List.copyOf(bays);
            collars = List.copyOf(collars);
        }

        /** The craft the path launches now. */
        int planned() {
            return (int) Stream.concat(bays.stream(), collars.stream())
                  .flatMap(bay -> bay.craft().stream()).filter(Craft::planned).count();
        }

        /** The control rolls the planned launch makes: a craft's through a door that takes more than two. */
        int rolls() {
            return rolling().size();
        }

        /** The planned craft that make a control roll, in launch order, each with its roll. */
        List<Rolling> rolling() {
            List<Rolling> rolling = new ArrayList<>();
            for (Bay bay : bays) {
                List<Craft> planned = bay.craft().stream().filter(Craft::planned).toList();
                int[] modifiers = bay.modifiers(planned.size());
                for (int i = 0; i < planned.size(); i++) {
                    if (modifiers[i] > 0) {
                        rolling.add(new Rolling(planned.get(i), planned.get(i).roll(modifiers[i])));
                    }
                }
            }
            return rolling;
        }

        /** The craft that could launch now. */
        int able() {
            return (int) Stream.concat(bays.stream(), collars.stream()).filter(Bay::able)
                  .mapToLong(bay -> bay.craft().size()).sum();
        }
    }

    /**
     * A fighter or small craft bay, or a docking collar: its {@code index} as the server finds it (in
     * Entity.getFighterBays or getDockingCollars; -1 for a bay whose doors are all gone), its {@code number}, whether it
     * holds {@code smallCraft}, its working {@code doors} (the server spreads the craft over them) and the craft it
     * launches safely in a turn ({@code safe}, 2 per door); the {@code craft} it could launch.
     */
    record Bay(int index, int number, boolean smallCraft, int doors, int safe, List<Craft> craft) {
        Bay {
            craft = List.copyOf(craft);
        }

        boolean able() {
            return index >= 0;
        }

        /** The same per-craft control modifiers as the server, in launch order. */
        int[] modifiers(int count) {
            return doors <= 0 ? new int[count] : megamek.common.bays.Bay.launchSlots(count, doors).stream()
                  .mapToInt(slot -> slot.modifier()).toArray();
        }
    }

    /**
     * A craft a bay could launch: its unit {@code id}, {@code name}, base piloting roll target ({@code piloting}), and
     * whether the path launches it ({@code planned}).
     */
    record Craft(int id, String name, int piloting, boolean planned) {
        /** Its control roll as it leaves with {@code modifier}, "Roll 6+ · 72%". */
        GpuFlight.Roll roll(int modifier) {
            return new GpuFlight.Roll(GpuFlight.Risk.LAUNCH, piloting + modifier);
        }
    }

    /** A planned craft that leaves through a crowded door and the control roll it makes. */
    record Rolling(Craft craft, GpuFlight.Roll roll) { }

    /**
     * What {@code entity} could launch at the end of {@code path}: its bays and collars with the craft each holds, those
     * the path's LAUNCH and UNDOCK steps launch planned. MegaMek lets nothing follow a launch and refuses a flight that
     * leaves velocity unflown, so it launches only once the velocity is flown.
     */
    static Launching launching(IAero aero, Entity entity, MovePath path) {
        Game game = entity.getGame();
        if ((game == null) || (entity.getFighterBays().isEmpty() && entity.getDockingCollars().isEmpty()
              && entity.getTransports().stream().noneMatch(GpuFlightActions::fighterBay))) {
            return Launching.NONE;
        }
        Set<Integer> launched = new HashSet<>();
        Set<Integer> undocked = new HashSet<>();
        for (MoveStep step : path.getStepVector()) {
            if (((step.getType() == MoveStepType.LAUNCH) || (step.getType() == MoveStepType.UNDOCK))
                  && (step.getLaunched() != null)) {
                Set<Integer> into = step.getType() == MoveStepType.LAUNCH ? launched : undocked;
                step.getLaunched().values().forEach(into::addAll);
            }
        }
        List<Bay> bays = new ArrayList<>();
        Vector<megamek.common.bays.Bay> usable = entity.getFighterBays();
        for (Transporter transporter : entity.getTransports()) {
            if (!fighterBay(transporter)) {
                continue;
            }
            megamek.common.bays.Bay bay = (megamek.common.bays.Bay) transporter;
            List<Craft> craft = crafts(bay.getLaunchableUnits(), launched);
            int index = usable.indexOf(bay);
            if (!craft.isEmpty()) {
                bays.add(new Bay(index, bay.getBayNumber(), bay instanceof SmallCraftBay,
                      index < 0 ? 0 : bay.getCurrentDoors(), index < 0 ? 0 : bay.getSafeLaunchRate(), craft));
            }
        }
        List<Bay> collars = new ArrayList<>();
        List<DockingCollar> docking = entity.getDockingCollars();
        for (int index = 0; index < docking.size(); index++) {
            List<Craft> craft = crafts(docking.get(index).getLaunchableUnits(), undocked);
            if (!craft.isEmpty()) {
                collars.add(new Bay(index, docking.get(index).getCollarNumber(), false, 1, 1, craft));
            }
        }
        int velocity = GpuFlight.velocity(path);
        boolean damages = aero.isOutControlTotal()
              || ((aero.getCurrentVelocity() > 2) && !game.getBoard(entity).isSpace());
        String why = !game.useVectorMove() && path.getFinalVelocityLeft() > 0
              ? Messages.getString("GpuBoard.hud.flight.launch.flyFirst") : null;
        MoveStep last = path.getLastStep();
        int altitude = last == null ? entity.getAltitude() : last.getAltitude();
        return new Launching(bays, collars, velocity, altitude, damages, why);
    }

    private static boolean fighterBay(Transporter transporter) {
        return (transporter instanceof ASFBay)
              || (transporter instanceof SmallCraftBay);
    }

    private static List<Craft> crafts(List<Entity> units, Set<Integer> planned) {
        List<Craft> craft = new ArrayList<>();
        for (Entity unit : units) {
            craft.add(new Craft(unit.getId(), unit.getShortName(), unit.getBasePilotingRoll().getValue(),
                  planned.contains(unit.getId())));
        }
        return craft;
    }

    /**
     * A ram (TW p. 91): {@code picking} while the board's click picks the target among {@code targets}, the airborne
     * units on its map; {@code armed} the ram the path ends with, {@code preview} the one under the pointer.
     */
    record Ramming(boolean picking, List<Ram> targets, @Nullable Ram armed, @Nullable Ram preview, boolean searching) {
        static final Ramming NONE = new Ramming(false, List.of(), null);

        Ramming(boolean picking, List<Ram> targets, @Nullable Ram armed) {
            this(picking, targets, armed, null, false);
        }

        Ramming {
            targets = List.copyOf(targets);
        }

        /** The targets it can ram from where it flies. */
        int able() {
            return (int) targets.stream().filter(Ram::able).count();
        }

        GpuMoveAttack.Options nameplates(int actor) {
            if (picking || targets.isEmpty()) {
                return GpuMoveAttack.Options.NONE;
            }
            List<GpuMoveAttack> choices = targets.stream().filter(Ram::able).map(r -> r.attack(actor)).toList();
            return new GpuMoveAttack.Options(choices, preview == null ? null : preview.attack(actor), false);
        }
    }

    /**
     * A ram on unit {@code id} ({@code name}) at {@code coords}: its to-hit {@code target} (RamAttackAction), the damage
     * it {@code deals} and the damage it {@code takes} back at the path's velocity, and why it can't ram it (null when
     * it can).
     */
    record Ram(int id, String name, Coords coords, int boardId, int target, int deals, int takes,
          @Nullable String why) {
        private static final double RESOLVE = probability(RamAttackAction.PILOT_RESOLVE_TARGET);

        boolean able() {
            return why == null;
        }

        /** Recover the exact count out of 36 before combining rolls: oddsAbove gives rounded percentages. */
        private static double probability(int target) {
            return Math.round(Compute.oddsAbove(target) * 36 / 100) / 36.0;
        }

        /** Chance of passing both rolls, in percent to one decimal place. */
        double odds() {
            return able() ? Math.round(RESOLVE * probability(target) * 1000) / 10.0 : 0;
        }

        private String label() {
            return new GpuFlight.Roll(GpuFlight.Risk.RAM, target).label();
        }

        String rolls() {
            return Messages.getString("GpuBoard.hud.flight.ramRolls", RamAttackAction.PILOT_RESOLVE_TARGET,
                  RESOLVE * 100, label(), probability(target) * 100);
        }

        GpuMoveAttack attack(int actor) {
            return new GpuMoveAttack(actor, id, coords, boardId, name, MoveStepType.RAM, label(), odds(),
                  deals, takes, "", 0);
        }
    }

    /**
     * The ram of {@code attacker} on {@code target} at the end of {@code path}, which ends with its RAM step on the
     * target's hex, or flies there without it: RamAttackAction's roll and damage as the server rolls them, from the
     * path's final velocity and the hex it rams from.
     */
    static Ram ram(Entity attacker, MovePath path, Entity target, ToHitData roll) {
        int value = roll.getValue();
        boolean fails = roll.cannotSucceed();
        IAero aero = (IAero) attacker;
        Coords from = path.getSecondFinalPosition(attacker.getPosition());
        int velocity = GpuFlight.velocity(path);
        int theirs = (target instanceof IAero other) ? other.getCurrentVelocity() : 0;
        String name = target.isEnemyOf(attacker) ? target.getChassis()
              : Messages.getString("GpuBoard.hud.flight.ramFriendly", target.getChassis());
        return new Ram(target.getId(), name, target.getPosition(), target.getBoardId(), value,
              RamAttackAction.getDamageFor(aero, target, from, velocity, theirs),
              RamAttackAction.getDamageTakenBy(aero, target, from, velocity, theirs),
              fails ? capitalised(roll.getDesc()) : null);
    }

    /** The ram {@code path} ends with: its RAM step and the target set on it, null without one. */
    static @Nullable Ram armed(Entity attacker, MovePath path) {
        MoveStep last = path.getLastStep();
        Game game = attacker.getGame();
        if ((game == null) || (last == null) || (last.getType() != MoveStepType.RAM)
              || !(last.getTarget(game) instanceof Entity target)) {
            return null;
        }
        ToHitData roll = new RamAttackAction(attacker.getId(), target.getTargetType(), target.getId(),
              target.getPosition()).toHit(game, path.clone());
        return ram(attacker, path, target, roll);
    }

    private static String capitalised(@Nullable String text) {
        return (text == null) || text.isBlank() ? "" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * A maneuver: its {@link ManeuverType}, its thrust and control roll target at the path's end, what it does and,
     * when it can't be made, why.
     */
    record Maneuver(int type, int thrust, int target, String effect, @Nullable String why) {
        /** A maneuver as it reads on a ground map. */
        Maneuver(int type, int thrust, int target, @Nullable String why) {
            this(type, thrust, target, GpuFlightActions.effect(type, true), why);
        }

        boolean able() {
            return why == null;
        }

        String label() {
            return name(type);
        }
    }

    /**
     * Evading: whether the path evades, the thrust it costs, the to-hit modifier attackers take, whether the unit may
     * still fire this round and, when it can't evade, why.
     */
    record Evade(boolean planned, int cost, int bonus, boolean fires, @Nullable String why) {
        static final Evade NONE = new Evade(false, 0, 0, false, null);
    }

    /**
     * How it may come down: {@code altitude} above the terrain, which a landing needs to be 1; whether it lands
     * {@code horizontal}ly (not a spheroid) or {@code vertical}ly (VSTOL or spheroid), whether it {@code hovers} (VSTOL)
     * and whether the path is {@code hovering}. {@code strip} and {@code pad} are its horizontal and vertical landing
     * from where it is, and {@code armed} the landing step the path makes (null while it flies on).
     */
    record Landing(int altitude, boolean horizontal, boolean vertical, boolean hovers, boolean hovering,
          Approach strip, Approach pad, @Nullable MoveStepType armed, @Nullable MoveStepType preview) {
        static final Landing NONE = new Landing(0, false, false, false, false);

        @Nullable MoveStepType shown() {
            return armed != null ? armed : preview;
        }

        Landing(int altitude, boolean horizontal, boolean vertical, boolean hovers, boolean hovering,
              Approach strip, Approach pad, @Nullable MoveStepType armed) {
            this(altitude, horizontal, vertical, hovers, hovering, strip, pad, armed, null);
        }

        /** A landing with neither approach worked out. */
        Landing(int altitude, boolean horizontal, boolean vertical, boolean hovers, boolean hovering) {
            this(altitude, horizontal, vertical, hovers, hovering, Approach.NONE, Approach.NONE, null);
        }

        /** The approach of a vertical landing or of a horizontal one. */
        Approach approach(boolean down) {
            return down ? pad : strip;
        }
    }

    /**
     * A landing from the unit's hex and facing (TW p. 86): the control roll's {@code target}, the hexes it needs (a
     * strip straight ahead, {@code length} hexes long, 8 or 5 for STOL and VSTOL, three wide for a DropShip; its own hex
     * for a vertical landing, length 0), the {@code blocked} one nearest it that keeps it from landing, {@code distance}
     * hexes from the unit (-1 for none), and MegaMek's reason it can't land ({@code why}, null when it can).
     */
    record Approach(int target, List<Coords> hexes, int length, @Nullable Coords blocked, int distance,
          @Nullable String why) {
        static final Approach NONE = new Approach(0, List.of(), 0, null, -1, null);

        Approach {
            hexes = List.copyOf(hexes);
        }

        boolean able() {
            return !hexes.isEmpty() && (why == null);
        }

        /** Its control roll, "7+". */
        String label() {
            return new GpuFlight.Roll(GpuFlight.Risk.LANDING, target).label();
        }

        /** The odds of making its control roll, in whole percent. */
        int odds() {
            return new GpuFlight.Roll(GpuFlight.Risk.LANDING, target).odds();
        }
    }

    /** The maneuvers it could make now. */
    int open() {
        return (int) maneuvers.stream().filter(Maneuver::able).count();
    }

    /** A maneuver's name, "Immelmann". */
    static String name(int type) {
        return Messages.getString("GpuBoard.hud.flight.man." + type);
    }

    /**
     * What a maneuver does, as MovementDisplay.addManeuver plots it: a side-slip on a ground map slides 8 hexes and
     * flies 8 straight (TW p. 85), elsewhere one hex.
     */
    static String effect(int type, boolean ground) {
        boolean slip = (type == ManeuverType.MAN_SIDE_SLIP_LEFT) || (type == ManeuverType.MAN_SIDE_SLIP_RIGHT);
        return Messages.getString("GpuBoard.hud.flight.man." + type + (slip && ground ? ".effectGround" : ".effect"));
    }

    /** The actions of {@code aero} at the end of {@code path}. */
    static GpuFlightActions of(IAero aero, Entity entity, MovePath path, @Nullable Board board) {
        Game game = entity.getGame();
        if (game == null) {
            return NONE;
        }
        int planned = ManeuverType.MAN_NONE;
        for (MoveStep step : path.getStepVector()) {
            if (step.getType() == MoveStepType.MANEUVER) {
                planned = step.getManeuverType();
                break;
            }
        }
        List<Maneuver> maneuvers = (board == null) || board.isSpace() || aero.isSpheroid() ? List.of()
              : maneuvers(aero, entity, path, board, planned);
        int carried = entity.getLaunchableFighters().size() + entity.getLaunchableSmallCraft().size()
              + entity.getLaunchableDropships().size();
        boolean carrier = !entity.getFighterBays().isEmpty() || !entity.getDockingCollars().isEmpty();
        int altitude = altitude(entity, game);
        MoveStepType armed = path.contains(MoveStepType.LAND) ? MoveStepType.LAND
              : path.contains(MoveStepType.VERTICAL_LAND) ? MoveStepType.VERTICAL_LAND : null;
        // MegaMek lands from the unit's own hex, before it flies: an armed landing is the path's only step.
        boolean lands = (board != null) && board.isGround() && (altitude == 1)
              && (path.length() == ((armed == null) ? 0 : 1));
        Landing landing = new Landing(altitude, aero.canLandHorizontally(), aero.canLandVertically(),
              aero.isVSTOL() && (board != null) && !board.isSpace(), path.contains(MoveStepType.HOVER),
              lands && aero.canLandHorizontally() ? approach(aero, entity, board, false) : Approach.NONE,
              lands && aero.canLandVertically() ? approach(aero, entity, board, true) : Approach.NONE, armed);
        return new GpuFlightActions(maneuvers, planned, evade(entity, path), landing, carrier, carried, facing(path),
              new Ramming(false, List.of(), armed(entity, path)), launching(aero, entity, path));
    }

    /**
     * Its landing from where it is: MegaMek's control roll and reason it can't land (IAero.getLandingControlRoll,
     * hasRoomForLanding), and the hexes MegaMek checks, the nearest that blocks it found as MegaMek checks them.
     */
    private static Approach approach(IAero aero, Entity entity, Board board, boolean down) {
        Coords position = entity.getPosition();
        Hex here = (position == null) ? null : board.getHex(position);
        if (here == null) {
            return Approach.NONE;
        }
        int facing = entity.getFacing();
        List<Coords> hexes = new ArrayList<>();
        if (down) {
            hexes.add(position);
        } else {
            List<Coords> starts = new ArrayList<>(List.of(position));
            if (entity instanceof Dropship) {
                starts.add(position.translated((facing + 5) % 6));
                starts.add(position.translated((facing + 1) % 6));
            }
            for (int ahead = 1; ahead <= aero.getLandingLength(); ahead++) {
                for (Coords start : starts) {
                    hexes.add(start.translated(facing, ahead));
                }
            }
        }
        Coords blocked = null;
        for (Coords hex : hexes) {
            if (blocks(entity, board, hex, down ? -1 : here.getLevel())) {
                blocked = hex;
                break;
            }
        }
        LandingDirection direction = down ? LandingDirection.VERTICAL : LandingDirection.HORIZONTAL;
        PilotingRollData roll = aero.getLandingControlRoll(aero.getCurrentVelocity(), position, facing, down);
        return new Approach(roll.getValue(), hexes, down ? 0 : aero.getLandingLength(), blocked,
              (blocked == null) ? -1 : position.distance(blocked), aero.hasRoomForLanding(direction));
    }

    /** Whether {@code coords} keeps it from landing, as IAero.hasRoomForLanding checks; a level of -1 isn't checked. */
    private static boolean blocks(Entity entity, Board board, Coords coords, int level) {
        Hex hex = board.getHex(coords);
        return (hex == null) || (board.getBuildingAt(coords) != null) || !hex.isClearForLanding()
              || ((level >= 0) && (hex.getLevel() != level))
              || entity.getGame().getEntitiesVector(coords, board.getBoardId()).stream()
              .anyMatch(other -> !other.isAirborne());
    }

    /**
     * The Immelmann or Split-S whose facing is still open: its steps end the path, followed only by its own turns
     * (MovementDisplay turns them with rotatePathfinder as maneuver steps, free). MAN_NONE once it flew on.
     */
    static int facing(MovePath path) {
        List<MoveStep> steps = path.getStepVector();
        for (int i = steps.size() - 1; i >= 0; i--) {
            MoveStep step = steps.get(i);
            boolean turn = (step.getType() == MoveStepType.TURN_LEFT) || (step.getType() == MoveStepType.TURN_RIGHT);
            if (turn && step.isManeuver()) {
                continue;
            }
            int type = step.isManeuver() ? step.getManeuverType() : ManeuverType.MAN_NONE;
            return (type == ManeuverType.MAN_IMMELMAN) || (type == ManeuverType.MAN_SPLIT_S) ? type
                  : ManeuverType.MAN_NONE;
        }
        return ManeuverType.MAN_NONE;
    }

    /**
     * Every maneuver, as MegaMek's maneuver dialog offers it (MovementDisplay, ManeuverType.canPerform), with why the
     * ones it greys out can't be made; and one the path can't pay the thrust for.
     */
    private static List<Maneuver> maneuvers(IAero aero, Entity entity, MovePath path, Board board, int planned) {
        MoveStep last = path.getLastStep();
        int velocity = (last == null) ? aero.getCurrentVelocity() : last.getVelocityLeft();
        int altitude = (last == null) ? entity.getAltitude() : last.getAltitude();
        int distance = (last == null) ? 0 : last.getDistance();
        Coords position = entity.getPosition();
        Hex hex = (position == null) ? null : board.getHex(position);
        int ceiling = board.isGround() || (hex == null) ? 0 : hex.ceiling(board.isLowAltitude());
        int thrustLeft = Math.max(0, entity.getRunMP() - path.getMpUsed());
        boolean sideSlipMod = (entity instanceof ConvFighter) && aero.isVSTOL();
        EntityMovementType moveType = path.getLastStepMovementType();
        List<Maneuver> maneuvers = new ArrayList<>();
        for (int type = ManeuverType.MAN_LOOP; type < ManeuverType.MAN_SIZE; type++) {
            int thrust = ManeuverType.getCost(type, velocity);
            PilotingRollData roll = entity.getBasePilotingRoll(moveType);
            roll.append(new PilotingRollData(entity.getId(), ManeuverType.getMod(type, sideSlipMod),
                  ManeuverType.getTypeName(type) + " maneuver"));
            String why;
            if (aero.didFailManeuver()) {
                why = text("failed");
            } else if (planned != ManeuverType.MAN_NONE) {
                why = text(planned == type ? "planned" : "one", name(planned));
            } else if (!ManeuverType.canPerform(type, velocity, altitude, ceiling, aero.isVSTOL(), distance, board,
                  path)) {
                why = why(type, velocity, altitude, distance);
            } else if (thrust > thrustLeft) {
                why = text("thrust", thrust, thrustLeft);
            } else {
                why = null;
            }
            maneuvers.add(new Maneuver(type, thrust, roll.getValue(), effect(type, board.isGround()), why));
        }
        return maneuvers;
    }

    /** Why ManeuverType.canPerform turned a maneuver down, in its own order. */
    private static String why(int type, int velocity, int altitude, int distance) {
        boolean slip = (type == ManeuverType.MAN_SIDE_SLIP_LEFT) || (type == ManeuverType.MAN_SIDE_SLIP_RIGHT);
        if ((distance > 0) && !slip) {
            return text("first");
        }
        return switch (type) {
            case ManeuverType.MAN_LOOP -> text("velocity", 4, velocity);
            case ManeuverType.MAN_IMMELMAN -> velocity < 3 ? text("velocity", 3, velocity) : text("ceiling", altitude);
            case ManeuverType.MAN_SPLIT_S -> text("floor", altitude);
            case ManeuverType.MAN_BARREL_ROLL -> text("velocity", 2, velocity);
            case ManeuverType.MAN_SIDE_SLIP_LEFT, ManeuverType.MAN_SIDE_SLIP_RIGHT ->
                  velocity <= 0 ? text("velocity", 1, velocity) : text("room");
            case ManeuverType.MAN_VIFF -> text("vstol");
            default -> text("other");
        };
    }

    /**
     * Evading (TW p. 77): an airborne unit's EVADE step costs 2 thrust; attackers take its evasion bonus, and only
     * DropShips and JumpShips may still fire.
     */
    private static Evade evade(Entity entity, MovePath path) {
        boolean planned = path.contains(MoveStepType.EVADE);
        int cost = 2;
        String why = null;
        if (!planned) {
            MovePath evading = path.clone();
            evading.addStep(MoveStepType.EVADE);
            cost = Math.max(0, evading.getMpUsed() - path.getMpUsed());
            if (evading.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
                why = text("evadeThrust", cost, Math.max(0, entity.getRunMP() - path.getMpUsed()));
            }
        }
        return new Evade(planned, cost, entity.getEvasionBonus(),
              (entity instanceof Dropship) || (entity instanceof Jumpship), why);
    }

    /** The altitude above the terrain (MovementDisplay.altitudeAboveTerrain), which a landing needs to be 1. */
    private static int altitude(Entity entity, Game game) {
        Hex hex = game.getHexOf(entity);
        return entity.getAltitude() - ((hex == null) ? 0 : hex.ceilingAltitude(game.isOnAtmosphericMap(entity)));
    }

    private static String text(String key, Object... args) {
        return Messages.getString("GpuBoard.hud.flight.why." + key, args);
    }
}
