/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.common.ManeuverType;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.MoveStepType;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.PilotingRollData;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.ConvFighter;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.IAero;
import megamek.common.weapons.TeleMissile;

/**
 * An airborne aerospace unit's flight in the plan (TW aerospace movement). {@code start} is its velocity before the
 * move and {@code velocity} the path's final one, of which {@code left} velocity points are still to be flown; on a
 * ground map a velocity point is {@code scale} (16) hexes. {@code thrust} is the thrust the path spends of {@code safe}
 * (the safe thrust) and {@code max} (overthrust beyond the safe). {@code flown} is the hexes flown and {@code togo}
 * the hexes the velocity still carries it, as MegaMek's flight path indicator counts them.
 * <p>
 * {@code left} and {@code right} are the turns at the path's end; {@code owed} the hexes straight ahead the velocity
 * still owes, each marked with the turn it allows there; {@code exit} where those leave the map, null while they end on
 * it. {@code rolls} are the control rolls the move would make the server ask for (MovePathHandler), {@code stalls}
 * whether one of them is a stall. {@code fuel} is the fuel left and {@code fuelUsed} what the move burns, both -1
 * without fuel consumption. {@code actions} are its maneuvers, evading, landing and launching. {@code spheroid} is set
 * while it moves as a spheroid in atmosphere. Neither it nor a vector flight owes forward hexes. {@code space}
 * separates the projected end hex from the craft's facing.
 */
record GpuFlight(int start, int velocity, int left, int thrust, int safe, int max, int togo, int scale, int flown,
      Turn turnLeft, Turn turnRight, List<Owed> owed, @Nullable Exit exit, List<Roll> rolls, int fuel,
      int fuelUsed, GpuFlightActions actions, @Nullable Spheroid spheroid, @Nullable Space space) {

    /** On a ground map, the hexes a fighter flies before its first thrust turn and between turns (TW p. 241). */
    static final int GROUND_TURN_HEXES = 8;

    GpuFlight {
        owed = List.copyOf(owed);
        rolls = List.copyOf(rolls);
    }

    GpuFlight(int start, int velocity, int left, int thrust, int safe, int max, int togo, int scale, int flown,
          Turn turnLeft, Turn turnRight, List<Owed> owed, @Nullable Exit exit, List<Roll> rolls, int fuel,
          int fuelUsed, GpuFlightActions actions, @Nullable Spheroid spheroid) {
        this(start, velocity, left, thrust, safe, max, togo, scale, flown, turnLeft, turnRight, owed, exit, rolls, fuel,
              fuelUsed, actions, spheroid, null);
    }

    /** A flight that isn't a spheroid in atmosphere. */
    GpuFlight(int start, int velocity, int left, int thrust, int safe, int max, int togo, int scale, int flown,
          Turn turnLeft, Turn turnRight, List<Owed> owed, @Nullable Exit exit, List<Roll> rolls, int fuel,
          int fuelUsed, GpuFlightActions actions) {
        this(start, velocity, left, thrust, safe, max, togo, scale, flown, turnLeft, turnRight, owed, exit, rolls, fuel,
              fuelUsed, actions, null);
    }

    /**
     * A spheroid in atmosphere (TW; MoveStep): it turns free and moves up to {@code reach} hexes (8 on a ground map)
     * for 1 thrust, whatever its velocity. {@code sinks}: the plan spends no thrust and doesn't descend, so it drops 1
     * altitude at the end of the move (MovePathHandler).
     */
    record Spheroid(int reach, boolean sinks) { }

    /** The cost of turning one hexside after a velocity change, including directional thruster damage. */
    record Speed(int velocity, int remaining, int leftCost, int rightCost) { }

    /** A single thrust keeps its own facing even after another rotation. Several thrusts show their net effect. */
    record VectorPlan(Coords origin, Coords unpowered, boolean offBoard, boolean placing, int thrustFacing) {
        String thrustLabel() {
            return thrustFacing < 0 ? Messages.getString("SpaceFlight.thrustLabel")
                  : Messages.getString("SpaceFlight.direction", GpuHudKit.facing(thrustFacing));
        }
    }

    /** A straight continuation for standard flight, or the actual endpoint of the consolidated vectors (SO p. 52). */
    record Space(Coords end, boolean offBoard, @Nullable String drift, @Nullable VectorPlan plan,
          @Nullable Coords next, boolean nextOffBoard, @Nullable Speed decelerate, @Nullable Speed accelerate) {
        boolean vector() {
            return drift != null;
        }

        boolean changed() {
            return plan != null && !end.equals(plan.unpowered());
        }
    }

    boolean vector() {
        return space != null && space.vector();
    }

    int remaining() {
        return Math.max(0, max - thrust);
    }

    private static @Nullable Speed speed(MovePath path, MoveStepType type) {
        Entity entity = path.getEntity();
        if (path.getHexesMoved() > 0 || path.getMpUsed() >= entity.getRunMPWithoutMASC()
              || (type == MoveStepType.DEC && path.getFinalVelocity() == 0)) {
            return null;
        }
        MovePath changed = path.clone().addStep(type);
        if (changed.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
            return null;
        }
        MoveStep step = changed.getLastStep();
        return new Speed(step.getVelocity(), entity.getRunMPWithoutMASC() - changed.getMpUsed(),
              step.asfTurnCost(path.getGame(), MoveStepType.TURN_LEFT, entity),
              step.asfTurnCost(path.getGame(), MoveStepType.TURN_RIGHT, entity));
    }

    private static Space space(MovePath path, Board board, List<Owed> owed, @Nullable Exit exit, boolean placing,
          @Nullable int[] initial) {
        if (initial == null) {
            Coords end = owed.isEmpty() ? path.getFinalCoords() : owed.getLast().coords();
            return new Space(end, exit != null, null, null, owed.isEmpty() ? null : owed.getFirst().coords(), false,
                  speed(path, MoveStepType.DEC), speed(path, MoveStepType.ACC));
        }
        int[] vectors = path.getFinalVectors();
        StringJoiner drift = new StringJoiner(" + ");
        for (int i = 0; i < vectors.length; i++) {
            if (vectors[i] > 0) {
                drift.add(vectors[i] + " " + GpuHudKit.facing(i));
            }
        }
        Coords origin = path.getEntity().getPosition();
        int count = 0;
        int facing = -1;
        for (MoveStep step : path.getStepVector()) {
            if (step.getType() == MoveStepType.THRUST) {
                count++;
                facing = step.getFacing();
            }
        }
        Coords unpowered = Compute.getFinalPosition(origin, initial);
        var plan = new VectorPlan(origin, unpowered, !board.contains(unpowered), placing, count == 1 ? facing : -1);
        Coords end = path.getFinalCoords();
        MovePath burn = thrust(path);
        Coords next = burn == null ? null : burn.getFinalCoords();
        return new Space(end, !board.contains(end), drift.length() == 0
              ? Messages.getString("SpaceFlight.stationary") : drift.toString(), plan, next,
              next != null && !board.contains(next), null, null);
    }

    /** Compile the real thrust step on a copy: the step owns its vectors and applies Compute.changeVectors. */
    static @Nullable MovePath thrust(MovePath path) {
        if (!path.getGame().useVectorMove() || path.getFinalCoords() == null) {
            return null;
        }
        MovePath burn = path.clone().addStep(MoveStepType.THRUST);
        return burn.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL ? null : burn;
    }

    /** A flight without actions (tests and previews). */
    GpuFlight(int start, int velocity, int left, int thrust, int safe, int max, int togo, int scale, int flown,
          Turn turnLeft, Turn turnRight, List<Owed> owed, @Nullable Exit exit, List<Roll> rolls, int fuel,
          int fuelUsed) {
        this(start, velocity, left, thrust, safe, max, togo, scale, flown, turnLeft, turnRight, owed, exit, rolls, fuel,
              fuelUsed, GpuFlightActions.NONE);
    }

    /** A flight with only its numbers: no turns, nothing owed, no rolls and no fuel (tests and previews). */
    GpuFlight(int start, int velocity, int left, int thrust, int safe, int max, int togo) {
        this(start, velocity, left, thrust, safe, max, togo, 16, 0, Turn.NONE, Turn.NONE, List.of(), null, List.of(),
              -1, -1);
    }

    /** What a turn on the board can be at a hex of the owed path: free, for thrust, or none. */
    enum Mark { FREE, THRUST, NONE }

    /** This flight with other actions. */
    GpuFlight withActions(GpuFlightActions changed) {
        return new GpuFlight(start, velocity, left, thrust, safe, max, togo, scale, flown, turnLeft, turnRight, owed,
              exit, rolls, fuel, fuelUsed, changed, spheroid, space);
    }

    /** A map edge the flight leaves by. */
    enum Edge {
        NORTH, EAST, SOUTH, WEST;

        String label() {
            return Messages.getString("GpuBoard.hud.flight.edge." + name().toLowerCase(Locale.ROOT));
        }
    }

    /**
     * A turn at the path's end, left or right: {@code able} whether the path may take it now, its thrust
     * {@code cost} (0 for a free turn) and, when it can't, {@code why} and its {@code brief} form for the button.
     */
    record Turn(boolean able, int cost, @Nullable String why, @Nullable String brief) {
        static final Turn NONE = new Turn(false, 0, null, null);

        boolean free() {
            return able && cost == 0;
        }
    }

    /** A hex the velocity still owes, the facing it is flown with and the turn possible there. */
    record Owed(Coords coords, int boardId, int facing, Mark mark) { }

    /** Where the owed hexes leave the map: the edge, from which hex, and the hexes of velocity left unused. */
    record Exit(Edge edge, Coords from, int unused) { }

    /**
     * Why the server would ask the pilot for a control roll after the move; LANDING is the Land slot's own, RAM the
     * ramming attack's to-hit roll.
     */
    enum Risk { STALL, OVER_SI, DOUBLE_VELOCITY, DIVE, HOVER, LANDING, RAM, LAUNCH }

    /** A control roll the move brings: its cause and target ({@link TargetRoll} values for none or impossible). */
    record Roll(Risk risk, int target) {
        /** The odds of making it, in whole percent. */
        int odds() {
            return target == TargetRoll.AUTOMATIC_SUCCESS ? 100
                  : target == TargetRoll.IMPOSSIBLE || target == TargetRoll.AUTOMATIC_FAIL ? 0
                  : (int) Math.round(Compute.oddsAbove(target));
        }

        /** "7+", or a word for no roll or none possible. */
        String label() {
            if (target == TargetRoll.IMPOSSIBLE || target == TargetRoll.AUTOMATIC_FAIL) {
                return Messages.getString("GpuBoard.hud.flight.rollFails");
            }
            return target == TargetRoll.AUTOMATIC_SUCCESS ? Messages.getString("GpuBoard.hud.stand.noRoll")
                  : target + "+";
        }
    }

    /** Spending more than safe thrust is legal up to maximum thrust. */
    boolean overThrust() {
        return thrust > safe;
    }

    /** Whether it stalls: an airborne aerodyne that ends at velocity 0 without hovering, landing or leaving. */
    boolean stalls() {
        return rolls.stream().anyMatch(roll -> roll.risk() == Risk.STALL);
    }

    /** The hexes the velocity carries the unit this round. */
    int total() {
        return flown + togo;
    }

    /** The straight hexes to its next free turn along the owed path, -1 without one; 0 when it turns free now. */
    int nextFree() {
        if (turnLeft.free() || turnRight.free()) {
            return 0;
        }
        for (int i = 0; i < owed.size(); i++) {
            if (owed.get(i).mark() == Mark.FREE) {
                return i + 1;
            }
        }
        return -1;
    }

    /** Where Fly on stops: at the first hex it may turn, at a free turn, or after every owed hex. */
    enum Stop { TURN, FREE_TURN, STRAIGHT }

    /** What Fly on flies: the owed hexes it flies straight ahead and why it stops there. */
    record FlyOn(int hexes, Stop stop) { }

    /**
     * Fly on: while the flight may not turn yet, up to the first owed hex where it may; while its turn costs thrust,
     * up to a free turn ahead; otherwise every owed hex.
     */
    FlyOn flyOn() {
        if (!turnLeft.able() && !turnRight.able()) {
            for (int i = 0; i < owed.size(); i++) {
                if (owed.get(i).mark() != Mark.NONE) {
                    return new FlyOn(i + 1, Stop.TURN);
                }
            }
        } else if (nextFree() > 0) {
            return new FlyOn(nextFree(), Stop.FREE_TURN);
        }
        return new FlyOn(owed.size(), Stop.STRAIGHT);
    }

    /** Vector thrust edits the six components, not the step's ordinary velocity field. */
    static int velocity(MovePath path) {
        return path.getGame() != null && path.getGame().useVectorMove()
              ? Arrays.stream(path.getFinalVectors()).sum() : path.getFinalVelocity();
    }

    /** The flight of {@code aero} as {@code path} plans it. */
    static GpuFlight of(IAero aero, Entity entity, MovePath path, @Nullable Board board) {
        return of(aero, entity, path, board, false);
    }

    static GpuFlight of(IAero aero, Entity entity, MovePath path, @Nullable Board board, boolean placing) {
        Game game = entity.getGame();
        boolean ground = (board == null) || board.isGround();
        int scale = ground ? 16 : 1;
        boolean vector = game != null && game.useVectorMove();
        int velocity = velocity(path);
        int flown = path.getHexesMoved();
        Spheroid spheroid = null;
        if ((game != null) && Compute.useSpheroidAtmosphere(game, entity)) {
            spheroid = new Spheroid(ground ? GROUND_TURN_HEXES : 1, aero.isSpheroid() && entity.isAirborne()
                  && (path.getMpUsed() == 0) && (path.getFinalNDown() == 0));
        }
        int togo = (spheroid != null || vector) ? 0 : Math.max(0, velocity * scale - flown);
        boolean legal = path.getLastStepMovementType() != EntityMovementType.MOVE_ILLEGAL;
        Turn turnLeft = turn(entity, path, MoveStepType.TURN_LEFT, ground);
        Turn turnRight = turn(entity, path, MoveStepType.TURN_RIGHT, ground);
        List<Owed> owed = new ArrayList<>();
        Exit exit = null;
        if (legal && (spheroid == null) && (path.getFinalCoords() != null) && (game != null)
              && !game.useVectorMove()) {
            exit = owe(path, togo, board, owed);
        }
        List<Roll> rolls = (game == null) ? List.of() : rolls(aero, entity, path);
        int fuel = -1;
        int used = -1;
        if ((game != null) && ((entity instanceof TeleMissile) || game.getOptions()
              .booleanOption(OptionsConstants.ADVANCED_AERO_RULES_FUEL_CONSUMPTION))) {
            fuel = aero.getCurrentFuel();
            used = aero.getFuelUsed(path.getMpUsed());
            if ((path.getMpUsed() > entity.getWalkMP()) && entity.hasQuirk(OptionsConstants.QUIRK_NEG_GAS_HOG)) {
                used *= 2;
            }
        }
        int left = (spheroid != null || vector) ? 0 : path.getFinalVelocityLeft();
        int[] initial = vector ? entity.getVectors() : null;
        if (vector && path.contains(MoveStepType.DEPLOY)) {
            initial = path.getStepVector().stream().filter(step -> step.getType() == MoveStepType.DEPLOY)
                  .findFirst().orElseThrow().getVectors();
        }
        Space space = board != null && board.isSpace() && path.getFinalCoords() != null
              ? space(path, board, owed, exit, placing, initial) : null;
        int start = initial == null ? aero.getCurrentVelocity() : Arrays.stream(initial).sum();
        return new GpuFlight(start, velocity, left, path.getMpUsed(), entity.getWalkMP(),
              entity.getRunMPWithoutMASC(), togo, scale, flown, turnLeft, turnRight, owed, exit, rolls, fuel, used,
              GpuFlightActions.of(aero, entity, path, board), spheroid, space);
    }

    /**
     * The path with up to {@code hexes} of the hexes it still owes flown straight ahead, as Fly on plots it: forward
     * steps while velocity is left, up to the map's edge. Null without anything owed or when the path is already off
     * the map.
     */
    static @Nullable MovePath flownOn(MovePath path, int hexes) {
        if ((hexes <= 0) || path.getGame().useVectorMove() || (path.getFinalCoords() == null) || (path.getFinalVelocityLeft() <= 0)
              || (path.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) || path.nextForwardStepOffBoard()) {
            return null;
        }
        MovePath on = path.clone();
        while ((on.length() - path.length() < hexes) && (on.getFinalVelocityLeft() > 0)
              && !on.nextForwardStepOffBoard()) {
            on.addStep(MoveStepType.FORWARDS);
            if (on.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
                on.removeLastStep();
                break;
            }
        }
        return on.length() > path.length() ? on : null;
    }

    /**
     * Fills {@code owed} with the hexes straight ahead (MegaMek's flight path indicator, BoardClientState) and returns
     * where they leave the map, if they do.
     */
    private static @Nullable Exit owe(MovePath path, int togo, @Nullable Board board, List<Owed> owed) {
        MovePath ahead = path.clone();
        while ((ahead.getFinalVelocityLeft() > 0) && !ahead.nextForwardStepOffBoard()) {
            ahead.addStep(MoveStepType.FORWARDS);
            MoveStep step = ahead.getLastStep();
            if (ahead.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
                break;
            }
            owed.add(new Owed(step.getPosition(), step.getBoardId(), step.getFacing(), mark(ahead, step)));
        }
        if ((ahead.getFinalVelocityLeft() <= 0) || !ahead.nextForwardStepOffBoard() || (board == null)) {
            return null;
        }
        Coords from = ahead.getFinalCoords();
        Coords beyond = from.translated(ahead.getFinalFacing());
        Edge edge = (beyond.getY() < 0) ? Edge.NORTH : (beyond.getY() >= board.getHeight()) ? Edge.SOUTH
              : (beyond.getX() < 0) ? Edge.WEST : Edge.EAST;
        return new Exit(edge, from, Math.max(0, togo - owed.size()));
    }

    /** The turn a hex of the owed path allows, as the old indicator's colours: free, for thrust, or none. */
    private static Mark mark(MovePath path, MoveStep step) {
        if (step.dueFreeTurn()) {
            return Mark.FREE;
        }
        Entity entity = path.getEntity();
        if (!step.canAeroTurn(path.getGame())) {
            return Mark.NONE;
        }
        int cost = Math.min(step.asfTurnCost(path.getGame(), MoveStepType.TURN_LEFT, entity),
              step.asfTurnCost(path.getGame(), MoveStepType.TURN_RIGHT, entity));
        if (step.getMpUsed() + cost <= entity.getRunMPWithoutMASC()) {
            return Mark.THRUST;
        }
        return Mark.NONE;
    }

    /**
     * A turn at the path's end: tried on a copy, as MegaMek's Turn plots it. When it can't, says why: the hexes to fly
     * first, a conventional fighter's free turns only, or the thrust.
     */
    private static Turn turn(Entity entity, MovePath path, MoveStepType type, boolean ground) {
        if ((path.getFinalCoords() == null) || (path.getGame() == null)) {
            return Turn.NONE;
        }
        MovePath turned = path.clone();
        int facing = GpuFlightActions.facing(path);
        if (facing != ManeuverType.MAN_NONE) {
            // An Immelmann or Split-S comes out facing any way: its turns are maneuver steps, free.
            turned.addStep(type, true, true, facing);
        } else {
            turned.addStep(type);
        }
        int cost = turned.getMpUsed() - path.getMpUsed();
        if (turned.getLastStepMovementType() != EntityMovementType.MOVE_ILLEGAL) {
            return new Turn(true, cost, null, null);
        }
        MoveStep end = path.getLastStep();
        Game game = path.getGame();
        String why;
        String brief;
        if ((end != null) && end.getMovementType(false) == EntityMovementType.MOVE_ILLEGAL) {
            why = Messages.getString("GpuBoard.hud.flight.turn.illegal");
            brief = Messages.getString("GpuBoard.hud.flight.turn.briefNo");
        } else if (entity.isSpaceborne()) {
            boolean first = !game.useVectorMove() && path.getFinalVelocity() > 0 && path.getHexesMoved() == 0;
            int remaining = Math.max(0, entity.getRunMPWithoutMASC() - path.getMpUsed());
            if (cost > remaining) {
                why = Messages.getString("GpuBoard.hud.flight.turn.thrust", cost, remaining);
                brief = Messages.getString("SpaceFlight.needs", cost);
            } else {
                why = Messages.getString(first ? "SpaceFlight.first" : "GpuBoard.hud.flight.turn.other");
                brief = Messages.getString(first ? "SpaceFlight.firstBrief" : "GpuBoard.hud.flight.turn.briefNo");
            }
        } else if ((end == null) || !end.canAeroTurn(game)) {
            int distance = (end == null) ? entity.delta_distance : end.getDistance();
            int straight = (end == null) ? ((IAero) entity).getStraightMoves() : end.getNStraight();
            if (entity instanceof ConvFighter) {
                why = Messages.getString("GpuBoard.hud.flight.turn.freeOnly");
                brief = Messages.getString("GpuBoard.hud.flight.turn.briefFreeOnly");
            } else if (ground && (distance < GROUND_TURN_HEXES)) {
                why = Messages.getString("GpuBoard.hud.flight.turn.first", GROUND_TURN_HEXES - distance);
                brief = Messages.getString("GpuBoard.hud.flight.turn.briefIn", GROUND_TURN_HEXES - distance);
            } else if (ground) {
                why = Messages.getString("GpuBoard.hud.flight.turn.again",
                      Math.max(1, GROUND_TURN_HEXES - straight));
                brief = Messages.getString("GpuBoard.hud.flight.turn.briefIn", Math.max(1, GROUND_TURN_HEXES - straight));
            } else {
                why = Messages.getString("GpuBoard.hud.flight.turn.hex");
                brief = Messages.getString("GpuBoard.hud.flight.turn.briefNo");
            }
        } else {
            int price = end.asfTurnCost(game, type, entity);
            boolean thrust = end.getMpUsed() + price > entity.getRunMP();
            why = thrust ? Messages.getString("GpuBoard.hud.flight.turn.thrust", price,
                  Math.max(0, entity.getRunMP() - end.getMpUsed()))
                  : Messages.getString("GpuBoard.hud.flight.turn.other");
            brief = Messages.getString(thrust ? "GpuBoard.hud.flight.turn.briefThrust" : "GpuBoard.hud.flight.turn.briefNo");
        }
        return new Turn(false, Math.max(0, cost), why, brief);
    }

    /** The control rolls the server would add after this move (MovePathHandler), with their targets. */
    private static List<Roll> rolls(IAero aero, Entity entity, MovePath path) {
        List<Roll> rolls = new ArrayList<>();
        EntityMovementType type = path.getLastStepMovementType();
        add(rolls, Risk.OVER_SI, aero.checkThrustSITotal(path.getMpUsed(), type));
        Board board = entity.getGame().getBoard(entity);
        if ((board != null) && !board.isSpace()) {
            add(rolls, Risk.DOUBLE_VELOCITY, aero.checkVelocityDouble(path.getFinalVelocity(), type));
            add(rolls, Risk.DIVE, aero.checkDown(path.getFinalNDown(), type));
            add(rolls, Risk.HOVER, aero.checkHover(path));
            add(rolls, Risk.STALL, aero.checkStall(path));
        }
        return rolls;
    }

    private static void add(List<Roll> rolls, Risk risk, PilotingRollData roll) {
        if (roll.getValue() != TargetRoll.CHECK_FALSE) {
            rolls.add(new Roll(risk, roll.getValue()));
        }
    }
}
