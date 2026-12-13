/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.common.Hex;
import megamek.common.LandingDirection;
import megamek.common.ManeuverType;
import megamek.common.ToHitData;
import megamek.common.actions.RamAttackAction;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.MoveStepType;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.rolls.PilotingRollData;
import megamek.common.rolls.TargetRoll;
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
 * target for or has armed.
 */
record GpuFlightActions(List<Maneuver> maneuvers, int planned, Evade evade, Landing landing, boolean carrier,
      int carried, int facing, Ramming ramming) {

    static final GpuFlightActions NONE = new GpuFlightActions(List.of(), ManeuverType.MAN_NONE, Evade.NONE,
          Landing.NONE, false, 0);

    GpuFlightActions {
        maneuvers = List.copyOf(maneuvers);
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

    /** These actions while the unit picks its ram's target among {@code targets} (MegaMek's ram gear). */
    GpuFlightActions picking(List<Ram> targets) {
        return new GpuFlightActions(maneuvers, planned, evade, landing, carrier, carried, facing,
              new Ramming(true, targets, ramming.armed()));
    }

    /**
     * A ram (TW p. 91): {@code picking} while the board's click picks the target among {@code targets}, the airborne
     * enemies on its map; {@code armed} the ram the path ends with, null without one.
     */
    record Ramming(boolean picking, List<Ram> targets, @Nullable Ram armed) {
        static final Ramming NONE = new Ramming(false, List.of(), null);

        Ramming {
            targets = List.copyOf(targets);
        }

        /** The targets it can ram from where it flies. */
        int able() {
            return (int) targets.stream().filter(Ram::able).count();
        }
    }

    /**
     * A ram on unit {@code id} ({@code name}) at {@code coords}: its to-hit {@code target} (RamAttackAction), the damage
     * it {@code deals} and the damage it {@code takes} back at the path's velocity, and why it can't ram it (null when
     * it can).
     */
    record Ram(int id, String name, Coords coords, int boardId, int target, int deals, int takes,
          @Nullable String why) {
        boolean able() {
            return why == null;
        }

        /** Its to-hit roll, "8+". */
        String label() {
            return new GpuFlight.Roll(GpuFlight.Risk.RAM, target).label();
        }

        /** The odds of hitting, in whole percent. */
        int odds() {
            return new GpuFlight.Roll(GpuFlight.Risk.RAM, target).odds();
        }
    }

    /**
     * The ram of {@code attacker} on {@code target} at the end of {@code path}, which ends with its RAM step on the
     * target's hex, or flies there without it: RamAttackAction's roll and damage as the server rolls them, from the
     * path's final velocity and the hex it rams from.
     */
    static Ram ram(Entity attacker, MovePath path, Entity target, ToHitData roll) {
        int value = roll.getValue();
        boolean fails = (value == TargetRoll.IMPOSSIBLE) || (value == TargetRoll.AUTOMATIC_FAIL);
        IAero aero = (IAero) attacker;
        Coords from = path.getSecondFinalPosition(attacker.getPosition());
        int velocity = path.getFinalVelocity();
        int theirs = (target instanceof IAero other) ? other.getCurrentVelocity() : 0;
        return new Ram(target.getId(), target.getChassis(), target.getPosition(), target.getBoardId(), value,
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
          Approach strip, Approach pad, @Nullable MoveStepType armed) {
        static final Landing NONE = new Landing(0, false, false, false, false);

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
              new Ramming(false, List.of(), armed(entity, path)));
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
