/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.event.ActionEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.Vector;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.SharedUtility;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.overlay.ToastLevel;
import megamek.client.ui.clientGUI.boardview.spriteHandler.MovementEnvelopeSpriteHandler;
import megamek.client.ui.panels.phaseDisplay.MovementDisplay;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.widget.MegaMekButton;
import megamek.common.Hex;
import megamek.common.LandingDirection;
import megamek.common.ManeuverType;
import megamek.common.TargetRollModifier;
import megamek.common.ToHitData;
import megamek.common.actions.AirGroundAttack;
import megamek.common.actions.RamAttackAction;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.GunEmplacement;
import megamek.common.equipment.MiscMounted;
import megamek.common.equipment.MiscType;
import megamek.common.game.Game;
import megamek.common.moves.MountPathHelper;
import megamek.common.moves.MovePath;
import megamek.common.moves.MovePathSummary;
import megamek.common.moves.MoveStep;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Aero;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityMovementType;
import megamek.common.units.IAero;
import megamek.common.units.Infantry;
import megamek.common.units.LandAirMek;
import megamek.common.units.Mek;
import megamek.common.units.QuadVee;
import megamek.common.units.Tank;
import megamek.common.units.Terrains;

/**
 * EDT service for the local movement plan: an immutable route snapshot and guarded movement commands, and the hold
 * mode that holds every own unit left on the next own turns of a movement phase.
 */
final class GpuMovePlan implements AutoCloseable {
    /** The undo steps the plan keeps, as many as the prototype's history. */
    static final int UNDO_LIMIT = 60;
    /** No turn held yet in this hold. */
    private static final int NO_TURN = Integer.MIN_VALUE;
    /** The step types a path may start with before its route (see {@link #base}). */
    private static final Set<MoveStepType> START_STEPS = EnumSet.of(MoveStepType.START_JUMP,
          MoveStepType.JUMP_MEK_MECHANICAL_BOOSTER, MoveStepType.DEPLOY, MoveStepType.CONVERT_MODE);
    private static final Set<MoveStepType> TURN_STEPS = EnumSet.of(MoveStepType.TURN_LEFT, MoveStepType.TURN_RIGHT);
    /** A carrier's load and unload steps, which end a path: nothing but more of the same may follow them. */
    private static final Set<MoveStepType> TRANSPORT_STEPS = EnumSet.of(MoveStepType.LOAD, MoveStepType.UNLOAD);

    /**
     * The gear the planner uses; AUTO lets the route choose walking, running or jumping. Outside the planner, TARGET is
     * a charge, DFA or ram gear, whose next board click MegaMek takes as the target, and OTHER any other gear.
     */
    enum Mode { AUTO, WALK, RUN, JUMP, BACK, TARGET, OTHER }

    /** The movement band of a step or envelope hex; BACK and BOOST are only used for route steps. */
    enum Band { WALK, BACK, RUN, BOOST, SPRINT, JUMP, ILLEGAL }

    /** One route step at its absolute level. */
    record Step(Coords coords, int boardId, float level, int facing, Band band, boolean airborne) { }

    /**
     * The rolls the planned path needs in one hex, as its board plate reads them: "PSR 7+", an aerospace unit's
     * "Control 9+, 10+" ({@link SharedUtility#getPathRolls}). Its {@code checks} break each roll down for the plate's
     * hover card, in path order. A plate of another {@code tone} marks a carrier's load or unload instead.
     */
    record Roll(Coords coords, int boardId, String text, String title, List<Check> checks, Tone tone) {
        Roll {
            checks = List.copyOf(checks);
        }

        /** A roll's plate. */
        Roll(Coords coords, int boardId, String text, String title, List<Check> checks) {
            this(coords, boardId, text, title, checks, Tone.ROLL);
        }
    }

    /** A board plate's ink: a roll, something the plan does (GO) and a hex it can't use (BLOCKED). */
    enum Tone { ROLL, GO, BLOCKED }

    /**
     * One roll's breakdown: why it is rolled, its modifiers as "description\tvalue" (the base skill first, unsigned)
     * and what it needs on 2d6.
     */
    record Check(String reason, List<String> modifiers, String needs, @Nullable String damageCheck) {
        Check {
            modifiers = List.copyOf(modifiers);
        }

        Check(String reason, List<String> modifiers, String needs) {
            this(reason, modifiers, needs, null);
        }
    }

    /** A command's question before it runs: what it does to the unit, and the button that does it. */
    record Ask(String line, String verb) { }

    /**
     * The questions MegaMek asks before the unit's commands that end its move or its part in the battle, by command
     * id, worded for the unit: More asks them in place, then runs the command without MegaMek's dialog
     * ({@link MovementDisplay#performConfirmed}).
     */
    static Map<String, Ask> asks(Entity entity) {
        String eject = entity.isLargeCraft() ? "ejectCraft" : (entity instanceof Tank) ? "ejectVehicle"
              : "ejectPilot";
        return Map.of(MoveCommand.MOVE_SHUTDOWN.getCmd(), ask("shutdown", "shutdown"),
              MoveCommand.MOVE_STARTUP.getCmd(), ask(entity.isPendingAbandon() ? "startupAbandon" : "startup",
                    "startup"),
              MoveCommand.MOVE_SELF_DESTRUCT.getCmd(), ask("selfDestruct", "selfDestruct"),
              MoveCommand.MOVE_EJECT.getCmd(), ask(eject, eject),
              MoveCommand.MOVE_ABANDON.getCmd(), ask("abandon", "abandon"),
              MoveCommand.MOVE_FLEE.getCmd(), ask("flee", "flee"));
    }

    private static Ask ask(String line, String verb) {
        return new Ask(Messages.getString("GpuBoard.hud.more.ask." + line),
              Messages.getString("GpuBoard.hud.more.ask." + verb + ".verb"));
    }

    /**
     * What the dock's movement controls depend on for the unit. {@code vehicle}: it moves as a vehicle (a tank or VTOL,
     * a QuadVee in vehicle mode), whose gaits TW calls cruising and flanking. {@code jumps}: it has jump MP at all, its
     * own or a mechanical booster's, even while destroyed jets take them away now. {@code elevates}: it flies or dives
     * (VTOL, WiGE, submarine movement), so it changes elevation as part of its move; {@code elevation} is the plan's
     * final elevation. {@code entering}: a walk-on unit not on the board yet, in a planner gear; MegaMek's click on an
     * entry hex places it, and the planner takes over from there. {@code flight}: an airborne aerospace unit's
     * velocity and thrust ({@link GpuFlight}), null for every other unit; it elevates, and {@code elevation} is the
     * plan's final altitude. Its {@code entering} needs no planner gear: MegaMek plots its whole move. {@code runs}:
     * it has a faster gait than its walk (infantry and battle armor move at one speed, unless TacOps fast infantry
     * movement gives them a run). {@code dives}: it moves under water (a submarine, SCUBA infantry or UMU battle
     * armor), so its elevation reads as a depth. {@code walk}: its walk MP where the plan ends, which under water is a
     * UMU or SCUBA unit's UMU MP and on the ground a glider ProtoMek's or WiGE vehicle's 1 MP, which also leaves it
     * no run; -1 when the unit's walk MP stands. {@code forms}: the modes a unit that converts
     * (a LAM, a QuadVee, a Mek with tracks) chooses between before it moves ({@link Form}), empty for every other unit.
     * {@code altitude}: its {@code elevation} is a flight's altitude. {@code stand}: a Mek down at the start of its
     * move and its stand in the plan ({@link GpuStandUp}), null for every other unit. {@code held}: why the gaits it
     * has are out this turn ({@link Held}). {@code transport}: a ground carrier's passengers and those that can board
     * ({@link GpuTransport}), null for a unit the plan doesn't load or unload for.
     */
    record Traits(boolean vehicle, boolean jumps, boolean elevates, int elevation, boolean entering,
          @Nullable GpuFlight flight, boolean runs, boolean dives, int walk, List<Form> forms, boolean altitude,
          @Nullable GpuStandUp stand, Held held, @Nullable GpuTransport transport, @Nullable GpuGroundActions ground) {
       /** A Mek with jump jets: the gaits Walk, Run and Jump. */
       static final Traits MEK = new Traits(false, true, false, 0, false);

       /** A unit standing at the start of its move, nothing holding its gaits. */
       Traits(boolean vehicle, boolean jumps, boolean elevates, int elevation, boolean entering,
             @Nullable GpuFlight flight, boolean runs, boolean dives, int walk, List<Form> forms, boolean altitude) {
           this(vehicle, jumps, elevates, elevation, entering, flight, runs, dives, walk, forms, altitude, null,
                 Held.NONE, null, null);
       }

       /** A ground unit's traits, without flight, that runs and doesn't dive. */
       Traits(boolean vehicle, boolean jumps, boolean elevates, int elevation, boolean entering) {
           this(vehicle, jumps, elevates, elevation, entering, null);
       }

       Traits(boolean vehicle, boolean jumps, boolean elevates, int elevation, boolean entering,
             @Nullable GpuFlight flight) {
           this(vehicle, jumps, elevates, elevation, entering, flight, true, false, -1);
       }

       /** A unit that doesn't convert. */
       Traits(boolean vehicle, boolean jumps, boolean elevates, int elevation, boolean entering,
             @Nullable GpuFlight flight, boolean runs, boolean dives, int walk) {
           this(vehicle, jumps, elevates, elevation, entering, flight, runs, dives, walk, List.of());
       }

       Traits {
           forms = List.copyOf(forms);
       }

       /** A unit whose elevation is an altitude only while it flies. */
       Traits(boolean vehicle, boolean jumps, boolean elevates, int elevation, boolean entering,
             @Nullable GpuFlight flight, boolean runs, boolean dives, int walk, List<Form> forms) {
           this(vehicle, jumps, elevates, elevation, entering, flight, runs, dives, walk, forms, flight != null);
       }

       /**
        * @param convertible whether MegaMek's Convert command is enabled now (the unit may still change its mode)
        */
       static Traits of(Entity entity, MovePath path, boolean entering, @Nullable GpuFlight flight) {
           return of(entity, path, entering, flight, false);
       }

       static Traits of(Entity entity, MovePath path, boolean entering, @Nullable GpuFlight flight,
             boolean convertible) {
           List<Form> forms = Form.of(entity, path, convertible && !entering);
           if (flight != null) {
               // A space map has no altitude, so a flight there neither climbs nor dives
               boolean space = entity.isSpaceborne();
               return new Traits(false, false, !space, space ? 0 : path.getFinalAltitude(), entering, flight, true,
                     false, -1, forms, !space);
           }
           // A QuadVee or tracked Mek moves in the mode it converts to; a LAM converts at the end of the phase and
           // moves in its starting mode, at half MP, so it doesn't rise the round it becomes an AirMek
           boolean startMode = forms.isEmpty() || entity instanceof LandAirMek;
           EntityMovementMode movement = startMode ? entity.getMovementMode() : path.getFinalConversionMode();
           boolean dives = movement.isSubmarine() || movement.isUMUInfantry();
           // A UMU or SCUBA unit's jump MP is its UMU MP, which it never jumps with
           boolean jumps = !(dives && entity instanceof Infantry) && (entity.getOriginalJumpMP() > 0
                 || entity.getJumpMP() > 0 || entity instanceof Mek mek && mek.getMechanicalJumpBoosterMP() > 0);
           boolean runs = !(entity instanceof Infantry) || entity.getRunMP() > entity.getWalkMP();
           Coords end = path.getFinalCoords() != null ? path.getFinalCoords() : entity.getPosition();
           // A diving unit only changes depth in water; before its entry hex its stepper waits, disabled
           boolean elevates = movement.isVTOLOrWiGE() || dives && ((end == null) || water(entity, end,
                 path.getFinalBoardId()));
           // A glider ProtoMek or WiGE vehicle on the ground has 1 MP there, and no faster gait, until it rises
           boolean grounded = movement == EntityMovementMode.WIGE && !(entity instanceof LandAirMek)
                 && path.getFinalElevation() <= 0;
           int walk = grounded ? 1 : dives ? GpuBoardSource.walkMP(entity, end, path.getFinalBoardId()) : -1;
           boolean vehicle = forms.isEmpty() ? vehicle(entity)
                 : entity instanceof QuadVee && movement.isTrackedOrWheeled();
           return new Traits(vehicle, jumps, elevates, path.getFinalElevation(), entering, null, runs && !grounded,
                 dives, walk, forms).withHeld(Held.of(entity));
       }

        static boolean vehicle(Entity entity) {
            return entity instanceof Tank
                  || entity instanceof QuadVee && entity.getConversionMode() == QuadVee.CONV_MODE_VEHICLE;
        }

        private static boolean water(Entity entity, Coords at, int boardId) {
            Hex hex = (entity.getGame() == null) ? null : entity.getGame().getHex(at, boardId);
            return (hex != null) && (hex.terrainLevel(Terrains.WATER) > 0);
        }

        /** The stepper's read-out: the elevation or altitude, or a diving unit's depth under the surface. */
        int shownLevel() {
            return dives ? Math.max(0, -elevation) : elevation;
        }

        /** Whether the plan converts the unit to another mode, which is a move to confirm even without a route. */
        boolean converting() {
            return forms.stream().anyMatch(form -> form.planned() && !form.start());
        }

        /** These traits with the unit's stand. */
        Traits withStand(@Nullable GpuStandUp stand) {
            return new Traits(vehicle, jumps, elevates, elevation, entering, flight, runs, dives, walk, forms,
                  altitude, stand, held, transport, ground);
        }

        /** These traits with what holds the unit's gaits. */
        Traits withHeld(Held held) {
            return new Traits(vehicle, jumps, elevates, elevation, entering, flight, runs, dives, walk, forms,
                  altitude, stand, held, transport, ground);
        }

        /** These traits with the ground unit's actions. */
        Traits withGround(@Nullable GpuGroundActions ground) {
            return new Traits(vehicle, jumps, elevates, elevation, entering, flight, runs, dives, walk, forms,
                  altitude, stand, held, transport, ground);
        }

        /** These traits with the carrier's passengers. */
        Traits withTransport(@Nullable GpuTransport transport) {
            return new Traits(vehicle, jumps, elevates, elevation, entering, flight, runs, dives, walk, forms,
                  altitude, stand, held, transport, ground);
        }
    }

    /**
     * Why a gait the unit has is out this turn, which the dock writes on it in place of its MP: {@code move} for every
     * gait (an immobile or stuck unit), {@code jump} for Jump alone (MegaMek's reasons a unit with jump MP can't
     * jump: down, damaged jets, a LAM out of Mek mode). Null while the gait is free.
     */
    record Held(@Nullable String move, @Nullable String jump) {
        static final Held NONE = new Held(null, null);

        static Held of(Entity entity) {
            String move = entity.isImmobile() ? "immobile" : entity.isStuck() ? "stuck" : null;
            String jump = entity.isProne() ? "down"
                  : entity instanceof LandAirMek lam && lam.getConversionMode() != LandAirMek.CONV_MODE_MEK
                  ? "mekOnly"
                  : entity.isStuck() && !entity.canUnstickByJumping() ? "stuck"
                  : entity.isImmobileForJump() ? "immobile"
                  : entity.getJumpMP() <= 0 && !(entity instanceof Mek mek && mek.getMechanicalJumpBoosterMP() > 0)
                  ? "jets" : null;
            return new Held(why(move), why(jump));
        }

        private static @Nullable String why(@Nullable String key) {
            return key == null ? null : Messages.getString("GpuBoard.hud.dock.held." + key);
        }
    }

    /**
     * One mode of a unit that converts (TW, TO:AUE): a LAM's Mek, AirMek and Fighter, a QuadVee's Mek and Vehicle, a
     * tracked Mek's legs and tracks. {@code command} is MegaMek's movement command that converts to it, {@code start}
     * marks the mode the unit starts its move in and {@code planned} the one the plan ends in. {@code enabled}: the
     * unit may convert to it now (MegaMek's Convert command is enabled, so the path holds no move yet, and a damaged
     * LAM may take that mode). {@code cost} is the MP the conversion costs from the starting mode, 0 for free.
     * {@code why}: why a LAM can't take the mode at all this round, null when it can or the unit isn't a LAM.
     */
    record Form(String command, String label, boolean start, boolean planned, boolean enabled, int cost,
          @Nullable String why) {
        Form(String command, String label, boolean start, boolean planned, boolean enabled, int cost) {
            this(command, label, start, planned, enabled, cost, null);
        }

        static List<Form> of(Entity entity, MovePath path, boolean convertible) {
            EntityMovementMode end = path.getFinalConversionMode();
            String leg = MoveCommand.MOVE_MODE_LEG.getCmd();
            String vee = MoveCommand.MOVE_MODE_VEE.getCmd();
            if (entity instanceof LandAirMek lam) {
                int from = lam.getConversionMode();
                int planned = lam.getConversionModeFor(end);
                List<Form> forms = new ArrayList<>();
                forms.add(lamForm(lam, leg, "MovementDisplay.moveModeMek", LandAirMek.CONV_MODE_MEK, from, planned,
                      convertible));
                if (lam.getLAMType() == LandAirMek.LAM_STANDARD) {
                    forms.add(lamForm(lam, vee, "MovementDisplay.moveModeAirMek", LandAirMek.CONV_MODE_AIR_MEK, from,
                          planned, convertible));
                }
                forms.add(lamForm(lam, MoveCommand.MOVE_MODE_AIR.getCmd(), "MovementDisplay.moveModeFighter",
                      LandAirMek.CONV_MODE_FIGHTER, from, planned, convertible));
                return forms;
            } else if (entity instanceof QuadVee quadVee) {
                boolean startsVehicle = quadVee.getConversionMode() == QuadVee.CONV_MODE_VEHICLE;
                boolean endsVehicle = end.isTrackedOrWheeled();
                int cost = quadVee.conversionCost();
                return List.of(new Form(leg, Messages.getString("MovementDisplay.moveModeMek"), !startsVehicle,
                            !endsVehicle, convertible, startsVehicle ? cost : 0),
                      new Form(vee, Messages.getString("MovementDisplay.moveModeVee"), startsVehicle, endsVehicle,
                            convertible, startsVehicle ? 0 : cost));
            } else if ((entity instanceof Mek mek) && mek.hasTracks()) {
                boolean startsTracked = entity.getMovementMode() == EntityMovementMode.TRACKED;
                boolean endsTracked = end == EntityMovementMode.TRACKED;
                // A tracked Mek's planned mode is the entity's own while it converts (MovementDisplay sets it)
                if (entity.isConvertingNow()) {
                    startsTracked = !startsTracked;
                }
                return List.of(new Form(leg, Messages.getString("GpuBoard.hud.dock.form.legs"), !startsTracked,
                            !endsTracked, convertible, 0),
                      new Form(vee, Messages.getString("GpuBoard.hud.dock.form.tracks"), startsTracked, endsTracked,
                            convertible, 0));
            }
            return List.of();
        }

        private static Form lamForm(LandAirMek lam, String command, String key, int mode, int from, int planned,
              boolean convertible) {
            boolean reachable = (mode == from) || lam.canConvertTo(from, mode);
            return new Form(command, Messages.getString(key), mode == from, mode == planned,
                  convertible && reachable, 0, reachable ? null : why(lam, from, mode));
        }

        /** Why a LAM can't convert from one mode to another this round (TW: one step a round on a ground map). */
        private static String why(LandAirMek lam, int from, int to) {
            boolean acrossAirMek = from != to && from != LandAirMek.CONV_MODE_AIR_MEK
                  && to != LandAirMek.CONV_MODE_AIR_MEK;
            if (acrossAirMek && lam.getLAMType() == LandAirMek.LAM_STANDARD && !lam.isSpaceborne()
                  && lam.canConvertTo(from, LandAirMek.CONV_MODE_AIR_MEK)
                  && lam.canConvertTo(LandAirMek.CONV_MODE_AIR_MEK, to)) {
                return Messages.getString("GpuBoard.hud.dock.form.throughAirMek");
            }
            return Messages.getString("GpuBoard.hud.dock.form.damaged");
        }
    }

    /** Whether the plan draws its route on the board: the planner's and a flight's, which MegaMek plots. */
    static boolean drawsRoute(Snapshot move) {
        return move.active() && (move.planner() || move.traits().flight() != null);
    }

    /**
     * The plan of the acting unit during the local movement turn; otherwise {@link #idle} (EMPTY unless a hold is on).
     * {@code route} is the planned path after the initial mode markers; {@code hover} has the same shape while
     * {@code route} is empty. A movement attack temporarily replaces those steps and their facts with its approach.
     * {@code pins} retain the complete pinned steps, including floors; {@code destination} is null without a route,
     * {@code facing} is the path's final facing. {@code cost}, {@code budget}, {@code type}, {@code heat}, {@code tmm}
     * and {@code warnings}
     * describe the whole path (walk, run and jump MP come from the battle status). {@code envelope} is banded for the
     * mode whether or not the board shows envelopes. {@code holdingRemaining} is, while "Hold all remaining units" is
     * on, the local player's units MegaMek has not moved yet in the held movement phase, on every turn of it (the
     * other players' turns included); 0 when no hold is on. {@code planner} is false for movement the HUD leaves to
     * MegaMek's board clicks (G20: aerospace units, the other gears, a hex the display picks); {@code envelope} is
     * then the display's last one, and none during a hex pick. {@code mounts} are the units a click boards: in the
     * planner's walk gear, the transports on its board the unit could mount ({@code Compute.canMount}) and may not
     * stand with, beside which MegaMek's click stops the path for its Mount command
     * ({@code MountPathHelper.trimToMountableTransport}). {@code facingMatters} is false for a unit that takes no turn
     * commands ({@link #facingMatters}). {@code cancellable}: outside the planner, MegaMek's CANCEL has something to
     * drop (a step of the path, a walk-on unit's placement and a jump's start included; a gear other than walking; a
     * hex pick); always false in the planner, whose route the HUD clears itself. {@code walkedOn}: the path places a
     * walk-on unit on its entry hex (MegaMek's DEPLOY step), which {@link #withdrawWalkOn} takes back.
     * {@code traits} are what the dock's controls depend on for the unit ({@link Traits}). {@code rolls} are the
     * piloting and control rolls the planned path needs, by hex, which the board shows beside the route.
     * {@code asks} are the questions MegaMek asks before the unit's commands that end its move or its part in the
     * battle, by command id ({@link #asks}).
     */
    record Snapshot(boolean active, boolean planner, boolean external, int entityId, Mode mode, boolean explicit,
          String gearLabel, List<Step> route, List<Step> hover, List<Step> pins, Coords destination, int facing,
          int cost, int budget, EntityMovementType type, String typeLabel, boolean auto, int heat, int tmm,
          boolean legal, List<String> warnings, boolean canUndo, boolean canPin, boolean facingMatters,
          Map<Coords, Band> envelope, Set<Integer> mounts, int holdingRemaining, boolean cancellable,
          boolean walkedOn, Traits traits, List<Roll> rolls, Map<String, Ask> asks, GpuMoveAttack.Options attacks,
          List<Integer> facingCosts) {
        static final Snapshot EMPTY = idle(0);

        /** A plan whose commands ask nothing first. */
        Snapshot(boolean active, boolean planner, boolean external, int entityId, Mode mode, boolean explicit,
              String gearLabel, List<Step> route, List<Step> hover, List<Step> pins, Coords destination, int facing,
              int cost, int budget, EntityMovementType type, String typeLabel, boolean auto, int heat, int tmm,
              boolean legal, List<String> warnings, boolean canUndo, boolean canPin, boolean facingMatters,
              Map<Coords, Band> envelope, Set<Integer> mounts, int holdingRemaining, boolean cancellable,
              boolean walkedOn, Traits traits, List<Roll> rolls) {
            this(active, planner, external, entityId, mode, explicit, gearLabel, route, hover, pins, destination,
                  facing, cost, budget, type, typeLabel, auto, heat, tmm, legal, warnings, canUndo, canPin,
                  facingMatters, envelope, mounts, holdingRemaining, cancellable, walkedOn, traits, rolls, Map.of(),
                  GpuMoveAttack.Options.NONE, List.of());
        }

        /** A plan whose path needs no roll. */
        Snapshot(boolean active, boolean planner, boolean external, int entityId, Mode mode, boolean explicit,
              String gearLabel, List<Step> route, List<Step> hover, List<Step> pins, Coords destination, int facing,
              int cost, int budget, EntityMovementType type, String typeLabel, boolean auto, int heat, int tmm,
              boolean legal, List<String> warnings, boolean canUndo, boolean canPin, boolean facingMatters,
              Map<Coords, Band> envelope, Set<Integer> mounts, int holdingRemaining, boolean cancellable,
              boolean walkedOn, Traits traits) {
            this(active, planner, external, entityId, mode, explicit, gearLabel, route, hover, pins, destination,
                  facing, cost, budget, type, typeLabel, auto, heat, tmm, legal, warnings, canUndo, canPin,
                  facingMatters, envelope, mounts, holdingRemaining, cancellable, walkedOn, traits, List.of());
        }

        /** A plan that places no walk-on unit. */
        Snapshot(boolean active, boolean planner, boolean external, int entityId, Mode mode, boolean explicit,
              String gearLabel, List<Step> route, List<Step> hover, List<Step> pins, Coords destination, int facing,
              int cost, int budget, EntityMovementType type, String typeLabel, boolean auto, int heat, int tmm,
              boolean legal, List<String> warnings, boolean canUndo, boolean canPin, boolean facingMatters,
              Map<Coords, Band> envelope, Set<Integer> mounts, int holdingRemaining, boolean cancellable) {
            this(active, planner, external, entityId, mode, explicit, gearLabel, route, hover, pins, destination,
                  facing, cost, budget, type, typeLabel, auto, heat, tmm, legal, warnings, canUndo, canPin,
                  facingMatters, envelope, mounts, holdingRemaining, cancellable, false);
        }

        /** A plan of a Mek with jump jets ({@link Traits#MEK}). */
        Snapshot(boolean active, boolean planner, boolean external, int entityId, Mode mode, boolean explicit,
              String gearLabel, List<Step> route, List<Step> hover, List<Step> pins, Coords destination, int facing,
              int cost, int budget, EntityMovementType type, String typeLabel, boolean auto, int heat, int tmm,
              boolean legal, List<String> warnings, boolean canUndo, boolean canPin, boolean facingMatters,
              Map<Coords, Band> envelope, Set<Integer> mounts, int holdingRemaining, boolean cancellable,
              boolean walkedOn) {
            this(active, planner, external, entityId, mode, explicit, gearLabel, route, hover, pins, destination,
                  facing, cost, budget, type, typeLabel, auto, heat, tmm, legal, warnings, canUndo, canPin,
                  facingMatters, envelope, mounts, holdingRemaining, cancellable, walkedOn, Traits.MEK);
        }

        /** No plan (not the local movement turn, or no unit selected), with the hold's count. */
        static Snapshot idle(int holdingRemaining) {
            return new Snapshot(false, false, false, Entity.NONE, Mode.AUTO, false, "", List.of(), List.of(),
                  List.of(), null, -1, 0, 0, EntityMovementType.MOVE_NONE, "", false, 0, 0, false, List.of(), false,
                  false, false, Map.of(), Set.of(), holdingRemaining, false);
        }

        Snapshot {
            route = List.copyOf(route);
            hover = List.copyOf(hover);
            pins = List.copyOf(pins);
            warnings = List.copyOf(warnings);
            envelope = Map.copyOf(envelope);
            mounts = Set.copyOf(mounts);
            rolls = List.copyOf(rolls);
            asks = Map.copyOf(asks);
            facingCosts = List.copyOf(facingCosts);
        }

        /** This plan with the questions its unit's commands ask first. */
        Snapshot withAsks(Map<String, Ask> asks) {
            return new Snapshot(active, planner, external, entityId, mode, explicit, gearLabel, route, hover, pins,
                  destination, facing, cost, budget, type, typeLabel, auto, heat, tmm, legal, warnings, canUndo,
                  canPin, facingMatters, envelope, mounts, holdingRemaining, cancellable, walkedOn, traits, rolls,
                  asks, attacks, facingCosts);
        }

        /**
         * Whether the unit is a walk-on unit placed on its entry hex and not entered yet, which turns there freely
         * (Core Rulebook p. 224): an aerospace unit as a ground unit, though MegaMek plots its later flight.
         */
        boolean setsUpEntry() {
            GpuFlight flight = traits.flight();
            return walkedOn && route.isEmpty() && (flight == null || flight.vector()
                  && flight.space().plan() != null && flight.space().plan().placing());
        }
    }

    /**
     * One path step as the plan compares paths; its movement mode tells a walk-on unit's entry in another starting mode
     * from the same entry, and its {@code target} and {@code targetPosition} one load or unload from another.
     */
    private record StepKey(MoveStepType type, Coords coords, int boardId, int facing, int elevation, int altitude,
          EntityMovementMode mode, @Nullable Map<Integer, List<Integer>> launched, int target,
          @Nullable Coords targetPosition) { }

    /** A path's gear and steps: what tells the plan's own changes from changes made elsewhere. */
    private record PathKey(int gear, List<StepKey> steps) { }

    /** What an envelope was searched from: the gear and the steps up to the last pin. */
    private record EnvelopeKey(int gear, List<StepKey> start) { }

    private record FacingKey(PathKey path, Mode mode, int facing, boolean enabled, boolean placing) { }

    /** A wanted hover route: the hovered hex and floor for one plan and mode. */
    private record HoverKey(Coords hex, Integer elevation, PathKey plan, Mode mode) { }

    /**
     * What a Mek's stand depends on: its path, whether it is down, its MP, careful flag and whether MegaMek offers Get
     * Up.
     */
    private record StandKey(int entityId, PathKey plan, boolean prone, boolean hullDown, int walk, int run,
          boolean careful, boolean available) { }

    /**
     * What a ground unit's actions depend on: its path, its searchlight, its mines' shots and settings
     * ({@code mines}, a fingerprint), its piloting (the evade bonus) and the game's light and options ({@code game},
     * a fingerprint).
     */
    private record GroundKey(int entityId, PathKey plan, boolean light, int mines, int piloting, int game) { }

    /** What a flight depends on: its path and the unit's velocity, thrust, fuel and structure. */
    private record FlightKey(int entityId, PathKey plan, int velocity, int walk, int run, int fuel, int si,
          @Nullable Coords driftEnd, boolean placing) { }

    private record FlightFacingKey(FlightKey flight, int facing, boolean left, boolean right) { }

    /**
     * What a carrier's passengers depend on: its path, the reach its rings may lie in, the hex pick open, and where
     * the game's units stand and ride ({@code units}, a fingerprint, as others move and board during the phase).
     */
    private record TransportKey(int entityId, PathKey plan, Map<Coords, Band> reach, int unloading, int units) { }

    /** One undo step: the plan before a command. EDT only; never published. */
    private record Entry(MovePath path, List<Integer> pins, Mode landMode, int gear, boolean external) { }

    /** One flight command. A drag-turn can change its facing without starting another command. */
    private record FlightEdit(MovePath before, PathKey after, boolean dragTurn) { }

    /** A ram target: the ram, the path that flies onto its hex (null when it can't), and the to-hit roll. */
    private record RamTarget(GpuFlightActions.Ram ram, @Nullable MovePath approach, ToHitData roll) { }

    private record RamContact(GpuBattleStatus.UnitStatus unit, int velocity, boolean evading) { }

    private record RamKey(List<StepKey> steps, Coords end, List<RamContact> aircraft) { }

    private record AttackKey(PathKey path, Mode mode, int round, int turn, int board, int charge, int jump,
          List<GpuBattleStatus.UnitStatus> units) { }

    /** The facts of one path of the plan's unit. */
    private record Facts(List<Step> route, Coords destination, int facing, int cost, int budget,
          EntityMovementType type, int heat, int tmm, boolean legal, List<String> warnings, List<Roll> rolls) { }

    private final GpuBoardSource source;
    // The plan of entityId, EDT only. Pins retain MovePath prefixes, including each step's direction;
    // landMode filters the walk/run gear (G10).
    private MovementDisplay display;
    private MovementDisplay nativeDisplay;
    private int entityId = Entity.NONE;
    private Mode landMode = Mode.AUTO;
    private List<Integer> pins = List.of();
    private boolean external;
    private final Deque<Entry> history = new ArrayDeque<>();
    private PathKey lastKey;
    private boolean commanding;
    // Derived values, each with its change key; the path searches run in one coalesced job (E rule 9).
    private PathKey factsKey;
    private Facts facts;
    private StandKey standKey;
    private GpuStandUp stand;
    private GroundKey groundKey;
    private GpuGroundActions ground = GpuGroundActions.NONE;
    private TransportKey transportKey;
    private GpuTransport transport;
    // The unit aboard whose hex beside the carrier the next board click picks (TW p. 223), else NONE.
    private int unloading = Entity.NONE;
    private FlightKey flightKey;
    private GpuFlight cachedFlight;
    private FlightFacingKey pricedFlight;
    private List<Integer> flightCosts = List.of();
    private final Deque<FlightEdit> flightHistory = new ArrayDeque<>();
    // The nameplates and the hex picker share one search from the actual flight, not the hovered approach.
    private MovePath ramFrom;
    private RamKey ramKey;
    private List<RamTarget> ramTargets;
    private RamTarget ramShown;
    private MoveStepType flightPreview;
    private GpuGroundRun groundRun;
    private AttackKey attackKey;
    private final Map<GpuMoveAttack, MovePath> approaches = new LinkedHashMap<>();
    private boolean attacksPending;
    private GpuMoveAttack preview;
    private GpuMoveAttack planned;
    private Facts attackFacts;
    private EnvelopeKey envelopeKey;
    private MovementDisplay.Envelope envelope = MovementDisplay.Envelope.NONE;
    private MovementDisplay.Envelope pricedEnvelope;
    private FacingKey facingKey;
    private List<Integer> facingCosts = List.of();
    private MovementDisplay.Envelope bandsSource;
    private Mode bandsMode;
    private Map<Coords, Band> bands = Map.of();
    private HoverKey hoverWanted;
    private HoverKey hoverKey;
    private List<Step> hoverRoute = List.of();
    private boolean searchPending;
    private boolean closed;
    private Snapshot published = Snapshot.EMPTY;
    // Hold all remaining units (G15), EDT only: on from holdAll until Stop, the end of its round's movement phase, the
    // last own unit or a unit that cannot hold. heldTurn is the index of the turn the hold last acted in: the client
    // keeps that turn until the server answers the skip, and the hold must not act in it again.
    private boolean holding;
    private int holdRound;
    private int heldTurn = NO_TURN;
    private boolean holdQueued;

    GpuMovePlan(GpuBoardSource source) {
        this.source = source;
    }

    /**
     * EDT: the plan of the movement display's selected unit while the local player moves it, with the would-be route
     * to {@code hover}, and the hold's count. Returns the previous instance while nothing changed. It reads the
     * display's path only; the envelope from the last pin and the hover route are searched in a job after this
     * capture (rule 9), and until then the unit's previous ones stay. A hold's skip also runs in its own event.
     */
    Snapshot capture(JComponent panel, @Nullable Coords hover, float pointedZ, GpuBattleStatus.Snapshot status) {
        GpuBoardSource.requireSwingThread();
        MovementDisplay md = (panel instanceof MovementDisplay movement) ? movement : null;
        int held = hold(md);
        Entity entity = acting(md);
        if (entity == null) {
            discard();
            Snapshot idle = (held == 0) ? Snapshot.EMPTY : Snapshot.idle(held);
            if (!idle.equals(published)) {
                published = idle;
            }
            return published;
        }
        if (entity.getId() != entityId) {
            discard();
            entityId = entity.getId();
        }
        display = md;
        if (md != nativeDisplay) {
            if (nativeDisplay != null) {
                nativeDisplay.setNativeMovePlanner(false);
            }
            md.setNativeMovePlanner(true);
            nativeDisplay = md;
        }
        PathKey key = key(md);
        follow(md, key);
        MovePath draft = md.getPlannedMovement();
        MovePath path = draft;
        boolean ground = flies(entity) && md.getGear() == MovementDisplay.GEAR_LAND && !md.isSelectingHex()
              && !md.isSettingUpEntry() && entity.isDeployed() && path.length() > 0
              && AirGroundAttack.available(entity, path);
        if (groundRun != null && (!ground || !groundRun.matches(path))) {
            groundRun = null;
        }
        boolean picking = md.getGear() == MovementDisplay.GEAR_RAM && flies(entity);
        boolean offerRams = picking || (groundRun == null && !holding && md.getGear() == MovementDisplay.GEAR_LAND && flies(entity)
              && entity.isDeployed() && path.getFinalCoords() != null
              && !md.isSelectingHex() && !md.isSettingUpEntry() && !ends(path) && available(md, MoveCommand.MOVE_RAM));
        RamKey wanted = offerRams ? new RamKey(key.steps(), path.getFinalCoords(), ramContacts(entity, path, status)) : null;
        if (!Objects.equals(wanted, ramKey)) {
            ramFrom = offerRams ? path.clone() : null;
            ramKey = wanted;
            ramTargets = null;
            ramShown = null;
        }
        if (ramShown != null && ramShown.ram().able()) {
            path = ramShown.approach();
            key = new PathKey(md.getGear(), steps(path));
        }
        boolean planner = planner(md, entity);
        Mode mode = planner ? mode(md) : targeting(md) ? Mode.TARGET : Mode.OTHER;
        Facts shown = facts(key, path, entity);
        // During a hex pick MegaMek's board shows the pick's hexes instead of an envelope, so the plan shows none.
        Map<Coords, Band> reach = planner ? plannedEnvelope(md, key, entity, mode)
              : md.isSelectingHex() ? Map.of() : bands(md.getLastEnvelope(), entity, mode);
        GpuTransport carried = planner ? transport(key, path, entity, reach) : null;
        if ((carried == null) || (carried.pick() == null)) {
            unloading = Entity.NONE;
        } else {
            // While a unit's hex is picked the board shows the hexes around the carrier, not where it may go.
            reach = Map.of();
        }
        GpuMoveAttack.Options attacks = attacks(md, entity, path, key, mode, status);
        Integer elevation = floorElevation(hover, source.currentView().getBoardId(), pointedZ);
        List<Step> hovered = planner && attacks.shown() == null && shown.route().isEmpty() && unloading == Entity.NONE
              ? hover(md, key, hover, elevation, reach) : List.of();
        boolean explicit = planner && (mode != Mode.AUTO);
        boolean aloft = md.isSettingUpEntry() && entity.isAero();
        boolean vectorEntry = aloft && entity.isDeployed() && path.getGame().useVectorMove();
        GpuFlight flight = aloft && !vectorEntry ? null : flight(entity, path, key, vectorEntry);
        List<Roll> rolls = shown.rolls();
        if (flight != null && flight.space() != null && !flight.owed().isEmpty() && flight.exit() == null
              && ramShown == null && !picking && flightPreview != MoveStepType.RAM) {
            Coords end = flight.space().end();
            rolls = Stream.concat(rolls.stream(), Stream.of(plate(end, path.getFinalBoardId(),
                  Messages.getString("SpaceFlight.ahead", end.getBoardNum()), Tone.ROLL))).toList();
        }
        if (flight != null && ground && ramShown == null) {
            var run = groundRun == null ? null : groundRun.capture(path, hover, status);
            flight = flight.withActions(flight.actions().withGround(run));
            if (run != null) {
                List<Roll> combined = new ArrayList<>(rolls);
                var cells = run.preview().hexes();
                for (int i = 0; i < cells.size(); i++) {
                    boolean drop = run.kind() == AirGroundAttack.Kind.ALTITUDE;
                    boolean last = i == cells.size() - 1;
                    if (!drop && !last) {
                        continue;
                    }
                    String label = drop ? "\u00d7" + run.preview().bombs().get(i).size() : "";
                    if (last) {
                        label += (drop ? "  " : "") + run.plate();
                    }
                    addActionPlate(combined, plate(cells.get(i), run.preview().boardId(), label,
                          run.exposed().contains(cells.get(i)) ? Tone.BLOCKED : Tone.ROLL));
                }
                rolls = List.copyOf(combined);
            }
        }
        if (flight != null && offerRams) {
            if (ramTargets == null) {
                requestSearch();
            }
            List<RamTarget> targets = (ramTargets == null) ? List.of() : ramTargets;
            var rams = new GpuFlightActions.Ramming(picking, targets.stream().map(RamTarget::ram).toList(), null,
                  ramShown == null ? null : ramShown.ram(), ramTargets == null);
            flight = flight.withActions(flight.actions().withRams(rams));
            if (picking || flightPreview == MoveStepType.RAM) {
                var groups = targets.stream().collect(Collectors.groupingBy(t -> t.ram().coords(),
                      LinkedHashMap::new, Collectors.toList()));
                rolls = Stream.concat(rolls.stream(), groups.values().stream().map(GpuMovePlan::ramGroup)).toList();
            }
        }
        if (flight != null && launches(path)) {
            Roll launch = launchPlate(path.getFinalCoords(), path.getFinalBoardId(), flight.actions().launching());
            if (launch != null) {
                List<Roll> combined = new ArrayList<>(rolls);
                addActionPlate(combined, launch);
                rolls = List.copyOf(combined);
            }
        } else if (flight != null && !picking && path.length() == 0
              && (flightPreview == MoveStepType.LAND || flightPreview == MoveStepType.VERTICAL_LAND)) {
            var approach = flight.actions().landing().approach(flightPreview == MoveStepType.VERTICAL_LAND);
            if (!approach.hexes().isEmpty()) {
                flight = flight.withActions(flight.actions().previewLanding(flightPreview));
            }
        }
        // An aerospace unit setting up its entry does so as a ground unit does; its altitude is the placement height
        // the HUD's height stepper chooses (MovementDisplay.entryHeights), as deployment's.
        Traits traits = Traits.of(entity, path, !planner && (flight != null || aloft
              ? !entity.isDeployed() && !md.isSelectingHex() : entering(md, entity)), flight, md.isConvertEnabled());
        if (flight == null && !aloft) {
            traits = traits.withStand(stand(md, key, entity));
            if (planner) {
                traits = traits.withGround(ground(key, path, entity));
                GpuGroundActions.Flee fleeing = (traits.ground() == null) || (path.length() == 0) ? null
                      : traits.ground().flee();
                if (fleeing != null) {
                    rolls = fleePlate(rolls, fleeing);
                }
                rolls = minePlate(rolls, path, traits.ground());
            }
        }
        Set<Integer> mounts = Set.of();
        if (carried != null) {
            traits = traits.withTransport(carried);
            rolls = Stream.concat(rolls.stream(), plates(carried, path).stream()).toList();
        }
        Roll stacked = planner && attacks.shown() == null && (flight == null) && !aloft && (unloading == Entity.NONE)
              ? stackingPlate(path, hover, source.currentView().getBoardId()) : null;
        if (stacked != null) {
            rolls = Stream.concat(rolls.stream(), Stream.of(stacked)).toList();
        }
        if (planner) {
            mounts = mounts(md, entity);
            if ((carried != null) && !carried.reachable().isEmpty() && (carried.pick() == null)) {
                mounts = Stream.concat(mounts.stream(), carried.reachable().stream().map(GpuTransport.Rider::id))
                      .collect(Collectors.toUnmodifiableSet());
            }
        }
        List<Step> route = shown.route();
        if (attacks.shown() != null) {
            shown = attackFacts;
            rolls = shown.rolls();
            route = attacks.planned() ? shown.route() : List.of();
            hovered = attacks.planned() ? List.of() : shown.route();
            if (attacks.shown().dfa()) {
                mode = Mode.JUMP;
                explicit = true;
            }
        }
        Snapshot next = new Snapshot(true, planner, planner && external, entityId, mode, explicit,
              label(mode, traits.vehicle()), route, hovered, planner ? pinned(path) : List.of(),
              shown.destination(), shown.facing(), shown.cost(), shown.budget(), shown.type(),
              typeLabel(shown.type(), mode, traits.vehicle()), planner && (mode == Mode.AUTO),
              shown.heat(), shown.tmm(), shown.legal(), shown.warnings(),
              planner ? attacks.planned() || canUndo(md, path)
                    : flight != null && draft.length() > base(draft),
              planner && attacks.shown() == null && pinnable(md, path),
              attacks.shown() == null && facingMatters(entity), reach, mounts,
              held, !planner && (draft.length() > 0 || md.getGear() != MovementDisplay.GEAR_LAND
              || md.isSelectingHex()), placesWalkOn(path), traits, rolls, asks(entity), attacks,
              flight != null ? flightFacingCosts(md, path, flight)
                    : planner && facingMatters(entity) && attacks.shown() == null && unloading == Entity.NONE
                    && !(entity instanceof megamek.common.units.MobileStructure) && !entity.getGame().isOnSpaceMap(entity)
                    ? facingCosts(md, path, key, mode) : List.of());
        if (!next.equals(published)) {
            published = next;
        }
        return published;
    }

    private GpuMoveAttack.Options attacks(MovementDisplay md, Entity entity, MovePath path, PathKey key,
          Mode mode, GpuBattleStatus.Snapshot status) {
        if (mode == Mode.OTHER || mode == Mode.TARGET || mode == Mode.BACK || md.isSettingUpEntry()
              || unloading != Entity.NONE || holding || !(entity instanceof Mek || entity instanceof Tank)
              || entity.isAirborneVTOLorWIGE() || entity.isAirborne() || entity.isImmobile()
              || !source.currentView().getBoard().isGround()) {
            resetAttacks();
            return GpuMoveAttack.Options.NONE;
        }
        int charge = !path.isJumping() && available(md, MoveCommand.MOVE_CHARGE)
              ? (mode == Mode.WALK ? entity.getWalkMP() : entity.getRunMP()) - path.getMpUsed() : 0;
        int jump = (path.isJumping() || path.length() == base(path) && mode == Mode.AUTO)
              && available(md, MoveCommand.MOVE_DFA) ? entity.getJumpMP() - path.getMpUsed() : 0;
        AttackKey wanted = charge <= 0 && jump <= 0 ? null : new AttackKey(key, mode, path.getGame().getRoundCount(),
              status.turnIndex(), source.currentView().getBoardId(), charge, jump, status.units());
        if (!Objects.equals(attackKey, wanted)) {
            resetAttacks();
            attackKey = wanted;
            attacksPending = wanted != null;
        }
        if (attacksPending) {
            requestSearch();
        }
        if (approaches.isEmpty()) {
            return GpuMoveAttack.Options.NONE;
        }
        List<GpuMoveAttack> choices = approaches.keySet().stream()
              .filter(option -> planned == null || option.target() == planned.target()).toList();
        return new GpuMoveAttack.Options(choices, planned == null ? preview : planned, planned != null);
    }

    private void resetAttacks() {
        attackKey = null;
        attacksPending = false;
        approaches.clear();
        preview = planned = null;
        attackFacts = null;
    }

    /** Search alongside the envelope, never in capture or on the render thread. Only disclosed opponents qualify. */
    private boolean searchAttacks(MovementDisplay md, Entity actor) {
        if (!attacksPending || !currentAttack(md)) {
            return false;
        }
        attacksPending = false;
        MovePath start = md.getPlannedMovement();
        for (var unit : attackKey.units()) {
            if (unit.side() != GpuBattleStatus.Side.ENEMY || unit.sensorContact() || unit.destroyed()
                  || unit.boardId() != attackKey.board() || unit.position() == null) {
                continue;
            }
            Entity target = opponent(actor, unit.id());
            if (target == null) {
                continue;
            }
            int distance = start.getFinalCoords().distance(target.getPosition());
            if (distance <= attackKey.charge()) {
                searchAttack(start, target, MoveStepType.CHARGE);
            }
            if (distance <= attackKey.jump()) {
                searchAttack(start, target, MoveStepType.DFA);
            }
        }
        return !approaches.isEmpty();
    }

    private @Nullable Entity opponent(Entity actor, int id) {
        Entity target = source.currentView().game.getEntity(id);
        return target != null && target.isDeployed() && !target.isDestroyed() && !target.isHidden()
              && target.isEnemyOf(actor) && target.getBoardId() == actor.getBoardId() && source.identified(target)
              && (target.isDone() || target.isImmobile()) && target.getTransportId() == Entity.NONE ? target : null;
    }

    private void searchAttack(MovePath start, Entity target, MoveStepType type) {
        MovePath candidate = GpuMoveAttack.approach(start, target, type);
        if (candidate != null) {
            GpuMoveAttack attack = GpuMoveAttack.evaluate(candidate, target);
            if (attack != null && allowed(attackKey.mode(), candidate.getLastStepMovementType())) {
                approaches.put(attack, candidate);
            }
        }
    }

    /** Hover only previews. A click arms the selected attack for the dock's confirmation. */
    void showAttack(GpuMoveAttack attack, boolean click) {
        if (attack.type() == MoveStepType.RAM) {
            flight(md -> {
                if (attack.actor() != entityId || md.getGear() != MovementDisplay.GEAR_LAND) {
                    return;
                }
                RamTarget aimed = ramTargets == null || !available(md, MoveCommand.MOVE_RAM) ? null
                      : ramTargets.stream().filter(t -> t.ram().id() == attack.target() && t.ram().able()
                            && attack.equals(t.ram().attack(entityId))).findFirst().orElse(null);
                if (aimed == null) {
                    if (click) {
                        toast(md, "GpuBoard.hud.attack.changed");
                    }
                } else if (click) {
                    armRam(md, aimed);
                } else {
                    ramShown = aimed;
                }
            });
            return;
        }
        attackCommand(md -> {
            MovePath candidate = approaches.get(attack);
            if (candidate == null || attack.actor() != entityId || !currentAttack(md)
                  || opponent(md.currentEntity(), attack.target()) == null
                  || (planned != null && (!click || planned.target() != attack.target()))) {
                return;
            }
            if (click) {
                planned = attack;
            }
            preview = click ? null : attack;
            attackFacts = measure(candidate.clone(), md.currentEntity());
        });
    }

    void leaveAttack(GpuMoveAttack attack) {
        if (attack.type() == MoveStepType.RAM) {
            flight(true, md -> {
                if (ramShown != null && attack.equals(ramShown.ram().attack(entityId))) {
                    ramShown = null;
                }
            });
            return;
        }
        command(md -> {
            if (attack.equals(preview)) {
                preview = null;
            }
        });
    }

    private boolean currentAttack(MovementDisplay md) {
        Game game = source.currentView().game;
        return attackKey != null && attackKey.round() == game.getRoundCount() && attackKey.turn() == game.getTurnIndex()
              && attackKey.mode() == mode(md) && attackKey.path().equals(key(md));
    }

    void confirmAttack(GpuMoveAttack attack) {
        attackCommand(md -> {
            if (!attack.equals(planned) || attack.actor() != entityId) {
                return;
            }
            Entity target = opponent(md.currentEntity(), attack.target());
            MovePath path = approaches.get(attack).clone();
            if (target == null || !currentAttack(md)
                  || !available(md, attack.dfa() ? MoveCommand.MOVE_DFA : MoveCommand.MOVE_CHARGE)
                  || !attack.equals(GpuMoveAttack.evaluate(path, target))
                  || !attackFacts.equals(measure(path, md.currentEntity()))) {
                resetAttacks();
                toast(md, "GpuBoard.hud.attack.changed");
                return;
            }
            md.confirmMovementAttack(path, target);
        });
    }

    private boolean cancelAttack() {
        if (planned == null) {
            return false;
        }
        planned = null;
        return true;
    }

    // Commands from the render thread. Each is posted through the source's input guard and runs only while the plan's unit
    // still moves in a planner gear in the local movement turn.

    /** G6, G7: plots from the last pin to the hex; with {@code pin} the destination becomes a waypoint. */
    void planTo(Coords hex, int boardId, boolean pin) {
        planTo(hex, boardId, pin, Float.NaN);
    }

    /** Plots to the picked building floor, when the pointer supplied a walkable surface height. */
    void planTo(Coords hex, int boardId, boolean pin, float pointedZ) {
        command(md -> plot(md, hex, boardId, pin, floorElevation(hex, boardId, pointedZ)));
    }

    /**
     * A double click's second half, after its {@link #planTo}: confirms the move as Confirm move does (MegaMek's Done)
     * while the route ends legally on {@code hex}. A click that stopped short of it (beyond the MP, an occupied hex, a
     * transport to mount) confirms nothing.
     */
    void confirmAt(Coords hex, int boardId) {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            if ((path.length() > base(path)) && hex.equals(path.getFinalCoords()) && (path.getFinalBoardId() == boardId)
                  && path.isMoveLegal() && md.getButDone().isEnabled()) {
                md.getButDone().doClick(0);
            }
        });
    }

    /** G7: pins the destination ("+ Waypoint"). */
    void pinDestination() {
        command(md -> keeping(md, () -> pin(md)));
    }

    /**
     * G9: turns the final facing one hexside, left for a negative {@code direction}; outside the planner (a flight, a
     * landed aerospace unit, another gear), as MegaMek turns.
     */
    void turn(int direction) {
        command(md -> face(md, (md.getPlannedMovement().getFinalFacing() + (direction < 0 ? 5 : 1)) % 6));
        steer(md -> {
            MovePath path = md.getPlannedMovement();
            if (path.getFinalCoords() == null) {
                return;
            }
            // A second key press can reach the EDT before the dock shows the first turn.
            GpuFlight flight = flight(path.getEntity(), path, key(md), false);
            if (flight != null && !(direction < 0 ? flight.turnLeft() : flight.turnRight()).able()) {
                return;
            }
            int wanted = (path.getFinalFacing() + (direction < 0 ? 5 : 1)) % 6;
            if (!faceManeuver(md, wanted)) {
                turnEnd(md, wanted);
            }
        });
    }

    /** A ring press belongs to the displayed unit and destination, even if another input reaches Swing first. */
    void faceAt(int actor, Coords at, int board, int wanted) {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            if (entityId == actor && at.equals(path.getFinalCoords()) && board == path.getFinalBoardId()
                  && unloading == Entity.NONE && wanted != path.getFinalFacing()) {
                face(md, wanted);
            }
        });
    }

    /** A ring choice rotates at the projected endpoint. Undo takes back all its turns together. */
    void faceFlightAt(int actor, Coords at, int board, int wanted) {
        flight(md -> {
            MovePath path = md.getPlannedMovement();
            if (actor != entityId || board != path.getFinalBoardId() || !at.equals(path.getFinalCoords())
                  || wanted == path.getFinalFacing() || wanted < 0 || wanted >= 6) {
                return;
            }
            GpuFlight current = flight(path.getEntity(), path, key(md), false);
            List<Integer> costs = flightFacingCosts(md, path, current);
            if (costs.isEmpty() || costs.get(wanted) < 0) {
                return;
            }
            if (!faceManeuver(md, wanted)) {
                MovePath turned = rotatedFlight(path, wanted);
                if (turned != null) {
                    md.plotPath(turned);
                    recordFlight(md, path, false);
                }
            }
        });
    }

    /** Price whole headings, not multiples of one turn: a turn can consume a free turn or the last turn in a hex. */
    private List<Integer> flightFacingCosts(MovementDisplay md, MovePath path, @Nullable GpuFlight flight) {
        if (flight == null || !path.getEntity().isDeployed() || md.isSettingUpEntry() || md.isSelectingHex()
              || path.getFinalCoords() == null || ramShown != null || held(md) != null) {
            return List.of();
        }
        boolean standard = !flight.vector() && (available(md, MoveCommand.MOVE_TURN) || flight.spheroid() != null
              || flight.actions().facing() != ManeuverType.MAN_NONE);
        boolean left = flight.turnLeft().able()
              && (flight.vector() ? available(md, MoveCommand.MOVE_TURN_LEFT) : standard);
        boolean right = flight.turnRight().able()
              && (flight.vector() ? available(md, MoveCommand.MOVE_TURN_RIGHT) : standard);
        if (!left && !right) {
            return List.of();
        }
        int facing = path.getFinalFacing();
        FlightFacingKey key = new FlightFacingKey(flightKey, facing, left, right);
        if (key.equals(pricedFlight)) {
            return flightCosts;
        }
        List<Integer> costs = new ArrayList<>(6);
        for (int side = 0; side < 6; side++) {
            if (side == facing) {
                costs.add(path.getMpUsed());
                continue;
            }
            boolean allowed = MovePath.getDirection(facing, side) == MoveStepType.TURN_LEFT ? left : right;
            MovePath turned = allowed ? rotatedFlight(path, side) : null;
            costs.add(turned == null ? -1 : turned.getMpUsed());
        }
        flightCosts = List.copyOf(costs);
        pricedFlight = key;
        return flightCosts;
    }

    private @Nullable MovePath rotatedFlight(MovePath path, int wanted) {
        MovePath turned = path.clone();
        int maneuver = GpuFlightActions.facing(path);
        if (maneuver != ManeuverType.MAN_NONE) {
            // MegaMek removes a maneuver whole. Replay it before choosing its free exit facing.
            turned.removeLastStep();
            Board board = source.currentView().game.getBoard(path.getEntity());
            turned = maneuvered(turned, maneuver, board != null && board.isGround());
            if (turned == null) {
                return null;
            }
        }
        turned.rotatePathfinder(wanted, maneuver != ManeuverType.MAN_NONE, maneuver);
        // Standard flight can still owe hexes after a legal turn, so the whole move need not be ready to submit.
        return turned.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL ? null : turned;
    }

    /**
     * EDT: turns the path's end to {@code wanted} as MegaMek's Turn does. A spheroid in atmosphere turns free in place
     * (MoveStep charges it nothing), but MegaMek's display disables its Turn command
     * (MovementDisplay.updateAeroButtons) and so its Turn and Shift+click, so its turn steps are added here. A turn
     * MegaMek refuses keeps the path.
     */
    private void turnEnd(MovementDisplay md, int wanted) {
        MovePath path = md.getPlannedMovement();
        boolean vector = path.getGame().useVectorMove();
        if (!vector && !Compute.useSpheroidAtmosphere(source.currentView().game, path.getEntity())) {
            md.faceToward(path.getFinalCoords().translated(wanted), path.getFinalBoardId());
            return;
        }
        if (vector) {
            boolean left = MovePath.getDirection(path.getFinalFacing(), wanted) == MoveStepType.TURN_LEFT;
            if (!available(md, left ? MoveCommand.MOVE_TURN_LEFT : MoveCommand.MOVE_TURN_RIGHT)) {
                return;
            }
        }
        MovePath turned = rotatedFlight(path, wanted);
        if (turned != null && turned.length() > path.length()) {
            md.plotPath(turned);
        }
    }

    /**
     * EDT: an Immelmann or Split-S whose facing is open comes out facing {@code wanted}: its own turns at the path's
     * end are replaced by maneuver turns (free, as MovementDisplay's rotatePathfinder plots them), and Undo still takes
     * the whole maneuver back. False when no such maneuver ends the path.
     */
    private boolean faceManeuver(MovementDisplay md, int wanted) {
        MovePath path = md.getPlannedMovement();
        int type = GpuFlightActions.facing(path);
        if (type == ManeuverType.MAN_NONE) {
            return false;
        }
        FlightEdit maneuver = lastFlightEdit(md);
        MovePath facing = rotatedFlight(path, wanted);
        if (facing == null) {
            return true;
        }
        md.plotPath(facing);
        if (maneuver != null) {
            recordFlight(md, maneuver.before(), false);
        }
        return true;
    }

    /**
     * Orient the route's endpoint toward the clicked hex, preserving its destination and pinned waypoints. Outside the
     * planner MegaMek turns the path's end, as its Shift+click does: the turns already at the end are replaced, so a
     * drag that swings back spends nothing on the swing, and a facing it cannot reach keeps the path as it was.
     */
    void faceToward(Coords hex, int boardId) {
        faceToward(null, hex, boardId);
    }

    /**
     * {@link #faceToward(Coords, int)} from the hex {@code from}: a flight's hex its velocity still owes straight ahead
     * flies the route on to it first, then turns there (TW: a turn where the flight allows one), and one Undo takes the
     * run and its turn back as Fly on's. A turn MegaMek refuses (an illegal path) keeps the path as it was.
     */
    void faceToward(@Nullable Coords from, Coords hex, int boardId) {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            Coords pivot = md.isSettingUpEntry() ? path.getEntity().getPosition() : path.getFinalCoords();
            if (hex != null && pivot != null && boardId == path.getFinalBoardId() && !hex.equals(pivot)) {
                face(md, pivot.direction(hex));
            }
        });
        steer(md -> {
            MovePath path = md.getPlannedMovement().clone();
            Coords end = path.getFinalCoords();
            if ((hex == null) || (end == null) || (boardId != path.getFinalBoardId())) {
                return;
            }
            FlightEdit previous = lastFlightEdit(md);
            boolean vector = path.getGame().useVectorMove();
            if (vector && from != null && from.equals(path.getEntity().getPosition())) {
                end = from;
            }
            boolean flew = false;
            if (((from == null) || from.equals(end)) && !hex.equals(end) && faceManeuver(md, end.direction(hex))) {
                return;
            }
            if ((from != null) && !from.equals(end)) {
                MovePath ahead = !vector && flies(path.getEntity()) ? flownTo(path, from) : null;
                if (ahead == null) {
                    return;
                }
                md.plotPath(ahead);
                end = from;
                flew = true;
            }
            if (hex.equals(end)) {
                if (flew) {
                    md.plotPath(path);
                }
                return;
            }
            int wanted = end.direction(hex);
            MovePath turning = md.getPlannedMovement();
            if (flew && (wanted == turning.getFinalFacing())) {
                // Dragged straight on: no turn, so nothing to fly there for.
                md.plotPath(path);
                return;
            }
            if (wanted != turning.getFinalFacing()) {
                MovePath bare = turning.clone();
                int keep = vector ? previous != null && previous.dragTurn() ? previous.before().length() : path.length()
                      : base(bare);
                while ((bare.length() > keep) && TURN_STEPS.contains(bare.getLastStep().getType())) {
                    bare.removeLastStep();
                }
                if (bare.length() != turning.length()) {
                    md.plotPath(bare);
                }
                if (md.getPlannedMovement().getFinalFacing() != wanted) {
                    turnEnd(md, wanted);
                }
            }
            MovePath turned = md.getPlannedMovement();
            if ((turned.getFinalFacing() != wanted)
                  || ((turned.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL)
                  && (path.getLastStepMovementType() != EntityMovementType.MOVE_ILLEGAL))) {
                md.plotPath(path);
                return;
            }
            if (flew) {
                recordFlight(md, path, true);
            } else if (previous != null && previous.dragTurn()) {
                recordFlight(md, previous.before(), true);
            } else if (vector && path.getFinalFacing() != wanted) {
                recordFlight(md, path, true);
            }
        });
    }

    /** The flight's path flown straight on to {@code hex} on the hexes its velocity owes; null if it never gets there. */
    private static @Nullable MovePath flownTo(MovePath path, Coords hex) {
        if (path.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
            return null;
        }
        MovePath ahead = path.clone();
        while (!hex.equals(ahead.getFinalCoords()) && (ahead.getFinalVelocityLeft() > 0)
              && !ahead.nextForwardStepOffBoard()) {
            ahead.addStep(MoveStepType.FORWARDS);
            if (ahead.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
                return null;
            }
        }
        return hex.equals(ahead.getFinalCoords()) ? ahead : null;
    }

    /** G10: an explicit mode, or automatic movement when it is the mode already. */
    void setMode(Mode mode) {
        command(md -> switchMode(md, mode));
    }

    /**
     * G11: undoes the last plan command, including all the hexes and turns of a flight's click. While it picks
     * a ram's target, it leaves the ram instead.
     */
    void undo() {
        attackCommand(md -> {
            if (!cancelAttack()) {
                undoStep(md);
            }
        });
        flight(true, md -> {
            if (groundRun != null) {
                groundRun = null;
            } else if (md.getGear() == MovementDisplay.GEAR_RAM) {
                leaveRam(md);
            } else {
                undoFlight(md);
            }
        });
    }

    private @Nullable FlightEdit lastFlightEdit(MovementDisplay md) {
        FlightEdit edit = flightHistory.peek();
        return edit != null && edit.after().equals(key(md)) ? edit : null;
    }

    private void undoFlight(MovementDisplay md) {
        MovePath path = md.getPlannedMovement();
        if (lastFlightEdit(md) != null) {
            md.plotPath(flightHistory.pop().before());
        } else if (path.length() > base(path)) {
            md.undoStep();
        }
    }

    private void recordFlight(MovementDisplay md, MovePath before, boolean dragTurn) {
        trimFlightHistory(steps(before));
        flightHistory.push(new FlightEdit(before, key(md), dragTurn));
        if (flightHistory.size() > UNDO_LIMIT) {
            flightHistory.removeLast();
        }
    }

    /** A single-step undo or a replacement path invalidates only the runs no longer in the draft. */
    private void trimFlightHistory(List<StepKey> draft) {
        while (!flightHistory.isEmpty()) {
            List<StepKey> end = flightHistory.peek().after().steps();
            if (end.size() <= draft.size() && end.equals(draft.subList(0, end.size()))) {
                break;
            }
            flightHistory.pop();
        }
    }

    void groundRun() {
        flight(false, md -> {
            MovePath path = md.getPlannedMovement();
            if (md.getGear() == MovementDisplay.GEAR_LAND && path.length() > 0
                  && AirGroundAttack.available(md.currentEntity(), path)) {
                flightPreview = null;
                ramShown = null;
                groundRun = new GpuGroundRun(path);
            }
        });
    }

    void leaveGroundRun() {
        flight(true, md -> groundRun = null);
    }

    void groundMode(AirGroundAttack.Kind kind) {
        flight(true, md -> {
            if (groundRun != null) {
                groundRun.mode(md.currentEntity(), kind);
            }
        });
    }

    void editGroundRun(GpuGroundRun.Edit edit) {
        flight(true, md -> {
            if (groundRun != null) {
                groundRun.edit(edit, md.currentEntity());
            }
        });
    }

    void confirmGroundRun(GpuGroundRun.View view) {
        flight(true, md -> {
            if (groundRun != null && groundRun.confirms(view, md.getPlannedMovement())) {
                md.ready(view.preview());
            } else {
                toast(md, "AirGroundAttack.changed");
            }
        });
    }

    void previewFlight(int actor, @Nullable MoveStepType type) {
        flight(true, md -> {
            if (actor == entityId) {
                flightPreview = type;
            }
        });
    }

    /**
     * The flight dock's Ram (mock 7): MegaMek's ram gear, whose board click picks the target among the airborne units
     * the plan shows with their roll; in that gear or with a ram armed, back to flying the path as it was.
     */
    void ram() {
        flight(true, md -> {
            flightPreview = null;
            ramShown = null;
            MovePath path = md.getPlannedMovement();
            if ((md.getGear() == MovementDisplay.GEAR_RAM) || path.contains(MoveStepType.RAM)) {
                leaveRam(md);
            } else if (md.getGear() == MovementDisplay.GEAR_LAND && !ends(path)
                  && available(md, MoveCommand.MOVE_RAM) && ramTargets != null && steps(path).equals(ramKey.steps())
                  && ramTargets.stream().anyMatch(t -> t.ram().able())) {
                md.actionPerformed(new ActionEvent(md, ActionEvent.ACTION_PERFORMED, MoveCommand.MOVE_RAM.getCmd()));
            }
        });
    }

    /** Esc while it picks a ram's target or has one armed: the flight goes on from where it picked. */
    void leaveRam() {
        flight(true, this::leaveRam);
    }

    private void leaveRam(MovementDisplay md) {
        ramShown = null;
        if (md.getGear() == MovementDisplay.GEAR_RAM) {
            md.actionPerformed(new ActionEvent(md, ActionEvent.ACTION_PERFORMED, MoveCommand.MOVE_WALK.getCmd()));
        } else if (md.getPlannedMovement().contains(MoveStepType.RAM)) {
            undoFlight(md);
        }
    }

    /**
     * The flight dock's Launch drawer (mock 7): the path ends with MegaMek's UNDOCK step for the DropShips leaving
     * {@code collars} and its LAUNCH step for the craft leaving {@code bays} (unit ids by the index the server finds the
     * bay or collar at), as MegaMek's Launch dialogs add them, in place of any launch the path made. Nothing may follow a
     * launch, so it waits for the velocity to be flown. Both empty takes the launch back. One Undo takes it back.
     */
    void launch(Map<Integer, List<Integer>> bays, Map<Integer, List<Integer>> collars) {
        flight(true, md -> {
            MovePath path = md.getPlannedMovement();
            if (md.getGear() == MovementDisplay.GEAR_RAM) {
                return;
            }
            MovePath launching = path.clone();
            while ((launching.getLastStep() != null)
                  && ((launching.getLastStep().getType() == MoveStepType.LAUNCH)
                  || (launching.getLastStep().getType() == MoveStepType.UNDOCK))) {
                launching.removeLastStep();
            }
            if (ends(launching) || (!launching.getGame().useVectorMove() && launching.getFinalVelocityLeft() > 0)) {
                return;
            }
            MovePath before = launching.clone();
            if (!collars.isEmpty()) {
                launching.addStep(MoveStepType.UNDOCK, treeMap(collars));
            }
            if (!bays.isEmpty()) {
                launching.addStep(MoveStepType.LAUNCH, treeMap(bays));
            }
            if (launching.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
                toast(md, "GpuBoard.hud.flight.launch.refused");
                return;
            }
            md.plotPath(launching);
            if (launching.length() > before.length()) {
                recordFlight(md, before, false);
            }
        });
    }

    private static TreeMap<Integer, Vector<Integer>> treeMap(Map<Integer, List<Integer>> launched) {
        TreeMap<Integer, Vector<Integer>> map = new TreeMap<>();
        launched.forEach((index, units) -> map.put(index, new Vector<>(units)));
        return map;
    }

    /**
     * Flies the hexes the velocity still owes straight ahead, up to the map's edge (TW: a fighter flies its whole
     * velocity), or only up to the next turn point ({@link GpuFlight#flyOn}). One Undo takes the run back.
     */
    void flyOn() {
        flight(md -> {
            MovePath path = md.getPlannedMovement();
            Entity entity = path.getEntity();
            GpuFlight flight = GpuFlight.of((IAero) entity, entity, path, source.currentView().game.getBoard(entity));
            MovePath on = GpuFlight.flownOn(path, flight.flyOn().hexes());
            if (on != null) {
                MovePath before = path.clone();
                md.plotPath(on);
                recordFlight(md, before, false);
            }
        });
    }

    /** One space-flight edit: travel one hex, or change the drift by one thrust point. */
    void advanceSpace(boolean vector) {
        flight(md -> {
            MovePath path = md.getPlannedMovement();
            if (!path.getEntity().isSpaceborne() || md.getGear() != MovementDisplay.GEAR_LAND
                  || vector != path.getGame().useVectorMove() || vector && !available(md, MoveCommand.MOVE_THRUST)) {
                return;
            }
            MovePath next = vector ? GpuFlight.thrust(path) : GpuFlight.flownOn(path, 1);
            if (next != null) {
                md.plotPath(next);
                recordFlight(md, path, false);
            }
        });
    }

    /** Esc and "Clear route": back to the mode's start. */
    void clearRoute() {
        attackCommand(md -> {
            if (!cancelAttack()) {
                clear(md);
            }
        });
    }

    /**
     * A flight evades (TW p. 77), or no longer does: an EVADE step at the path's end, or the path without its EVADE
     * step. MegaMek's Evade stays disabled after an undo of its step, so the plan adds the step itself; a path that
     * can't take it (too little thrust, an illegal end) stays as it was.
     */
    void evade(boolean on) {
        flight(md -> {
            MovePath path = md.getPlannedMovement();
            if (on == path.contains(MoveStepType.EVADE)
                  || (path.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) && on) {
                return;
            }
            MovePath evading = path.clone();
            if (on) {
                evading.addStep(MoveStepType.EVADE);
                if (evading.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
                    return;
                }
            } else {
                evading.getStepVector().removeIf(step -> step.getType() == MoveStepType.EVADE);
            }
            md.plotPath(evading);
        });
    }

    /**
     * A flight arms its landing (TW p. 86): the path becomes MegaMek's single LAND or VERTICAL_LAND step, as its Land
     * plots before it asks to confirm, and confirming the move lands. MegaMek lands from the unit's hex before it flies,
     * so a path that flies keeps flying; without room to land, MegaMek's reason toasts. Undo disarms it.
     */
    void land(boolean down) {
        flight(true, md -> {
            flightPreview = null;
            MovePath path = md.getPlannedMovement();
            MoveStepType step = down ? MoveStepType.VERTICAL_LAND : MoveStepType.LAND;
            int armed = path.contains(MoveStepType.LAND) || path.contains(MoveStepType.VERTICAL_LAND) ? 1 : 0;
            if (path.contains(step) || (path.length() != armed) || !(path.getEntity() instanceof IAero aero)) {
                return;
            }
            String why = aero.hasRoomForLanding(down ? LandingDirection.VERTICAL : LandingDirection.HORIZONTAL);
            if (why != null) {
                toast(md, "GpuBoard.hud.flight.landRefused", why);
                return;
            }
            MovePath landing = new MovePath(path.getGame(), path.getEntity());
            landing.addStep(step);
            md.plotPath(landing);
        });
    }

    /**
     * A flight makes a maneuver (TW p. 84): its steps at the path's end, as MegaMek's addManeuver plots them. An
     * Immelmann or a Split-S keeps its facing until it is turned. One Undo takes the whole maneuver back; one that leaves
     * the path illegal is not plotted.
     */
    void maneuver(int type) {
        flight(md -> {
            MovePath path = md.getPlannedMovement();
            Entity entity = path.getEntity();
            Board board = source.currentView().game.getBoard(entity);
            MovePath made = maneuvered(path, type, (board != null) && board.isGround());
            if (made == null) {
                toast(md, "GpuBoard.hud.flight.man.refused", GpuFlightActions.name(type));
                return;
            }
            MovePath before = path.clone();
            md.plotPath(made);
            recordFlight(md, before, false);
        });
    }

    /** {@code path} with maneuver {@code type}'s steps (MovementDisplay.addManeuver), or null when illegal. */
    static @Nullable MovePath maneuvered(MovePath path, int type, boolean ground) {
        if (path.contains(MoveStepType.MANEUVER) || !path.getEntity().isAero()) {
            return null;
        }
        MovePath made = path.clone();
        made.addManeuver(type);
        switch (type) {
            case ManeuverType.MAN_LOOP -> made.addStep(MoveStepType.LOOP, true, true, type);
            case ManeuverType.MAN_IMMELMAN -> {
                for (MoveStepType step : List.of(MoveStepType.UP, MoveStepType.UP, MoveStepType.DEC,
                      MoveStepType.DEC)) {
                    made.addStep(step, true, true, type);
                }
            }
            case ManeuverType.MAN_SPLIT_S -> {
                for (MoveStepType step : List.of(MoveStepType.DOWN, MoveStepType.DOWN, MoveStepType.ACC)) {
                    made.addStep(step, true, true, type);
                }
            }
            case ManeuverType.MAN_HAMMERHEAD -> made.addStep(MoveStepType.YAW, true, true, type);
            case ManeuverType.MAN_HALF_ROLL -> made.addStep(MoveStepType.ROLL, true, true, type);
            case ManeuverType.MAN_BARREL_ROLL -> made.addStep(MoveStepType.DEC, true, true, type);
            case ManeuverType.MAN_SIDE_SLIP_LEFT, ManeuverType.MAN_SIDE_SLIP_RIGHT -> {
                MoveStepType slide = type == ManeuverType.MAN_SIDE_SLIP_LEFT ? MoveStepType.LATERAL_LEFT
                      : MoveStepType.LATERAL_RIGHT;
                // A ground map slides 8 hexes, then flies 8 straight (TW p. 85).
                int hexes = ground ? 8 : 1;
                for (int i = 0; i < hexes; i++) {
                    made.addStep(slide, true, true, type);
                }
                for (int i = 0; ground && (i < 8); i++) {
                    made.addStep(MoveStepType.FORWARDS, true, true, type);
                }
            }
            case ManeuverType.MAN_VIFF -> {
                MoveStep last = made.getLastStep();
                int velocity = last == null ? ((IAero) path.getEntity()).getCurrentVelocity() : last.getVelocityLeft();
                for (int i = 0; i < velocity; i++) {
                    made.addStep(MoveStepType.DEC, true, true, type);
                }
                made.addStep(MoveStepType.UP);
            }
            default -> {
                return null;
            }
        }
        return made.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL ? null : made;
    }

    /**
     * EDT: runs MegaMek's board drag or click on {@code hex}, its board tool outside the planner. A flight's that leaves
     * its path illegal, as a hex behind it that MegaMek's pathfinder reaches only by turning on the spot, keeps the
     * route as it was, as the planner refuses a hex its unit cannot reach. A flight with its landing or ram armed flies
     * nowhere: a click says why, a hover does nothing. A flight that picks a ram's target picks it here (see
     * {@link #ramTool}).
     */
    void boardTool(Runnable action, @Nullable Coords hex, boolean click) {
        MovementDisplay md = display;
        Entity entity = md == null ? null : acting(md);
        boolean ours = (entity != null) && (entity.getId() == entityId) && flies(entity) && !md.isSelectingHex()
              && !md.isSettingUpEntry();
        if (ours && groundRun != null) {
            if (click && !groundRun.pin(hex)) {
                toast(md, "GroundRun.offPath");
            }
            return;
        }
        if (ours && (md.getGear() == MovementDisplay.GEAR_RAM)) {
            ramTool(md, hex, click);
            return;
        }
        MovePath before = ours && (md.getGear() == MovementDisplay.GEAR_LAND) ? md.getPlannedMovement().clone() : null;
        if ((before != null) && ends(before)) {
            if (click) {
                toast(md, held(md));
            }
            return;
        }
        action.run();
        MovePath after = before == null ? null : md.getPlannedMovement();
        if (after == null || md.currentEntity() != entity) {
            return;
        }
        if (after.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
            md.plotPath(before);
            toast(md, "GpuBoard.hud.flight.unreachable");
        } else if (after.length() > before.length()) {
            // The board sends a drag then a click. MovementDisplay extends the path on the drag.
            recordFlight(md, before, false);
        }
    }

    /**
     * Picking a ram's target (mock 7): a hover on one the unit can ram shows the path that flies onto it, elsewhere the
     * path it picks from; a click on it arms the ram (the path, its RAM step and target, back in the walk gear, as
     * MegaMek's ram click plots before it asks), one it can't ram says why. One Undo takes the whole ram back.
     */
    private void ramTool(MovementDisplay md, @Nullable Coords hex, boolean click) {
        if ((ramFrom == null) || (ramTargets == null)) {
            return;
        }
        List<RamTarget> here = ramTargets.stream().filter(target -> target.ram().coords().equals(hex)).toList();
        RamTarget aimed = here.isEmpty() ? null : here.getFirst();
        if (!click) {
            if (aimed != ramShown) {
                ramShown = aimed;
                source.refresh();
            }
            return;
        }
        if (aimed == null) {
            toast(md, "GpuBoard.hud.flight.ramNoTarget");
            return;
        } else if (!aimed.ram().able()) {
            toast(md, "GpuBoard.hud.flight.ramRefused", aimed.ram().name(), aimed.ram().why());
            return;
        }
        List<RamTarget> choices = here.stream().filter(t -> t.ram().able()).toList();
        if (choices.size() > 1) {
            List<String> labels = choices.stream().map(t -> ramChoice(t.ram())).toList();
            MovePath original = md.getPlannedMovement();
            Object selected = ((ClientGUI) md.getClientGUI()).input(
                  Messages.getString("GpuBoard.hud.flight.ramChoose", hex.getBoardNum()),
                  Messages.getString("GpuBoard.hud.flight.ramPick"), JOptionPane.QUESTION_MESSAGE,
                  labels.toArray(), labels.getFirst());
            if (selected == null || acting(md) != original.getEntity() || md.getPlannedMovement() != original
                  || md.getGear() != MovementDisplay.GEAR_RAM || ramFrom == null) {
                return;
            }
            aimed = choices.get(labels.indexOf(selected));
        }
        armRam(md, aimed);
    }

    /** Both the nameplate and the hex picker commit the exact approach the player reviewed. */
    private void armRam(MovementDisplay md, RamTarget aimed) {
        Game game = source.currentView().game;
        Coords hex = aimed.ram().coords();
        Entity target = game.getEntity(aimed.ram().id());
        Entity actor = md.currentEntity();
        MovePath attack = aimed.approach().clone().addStep(MoveStepType.RAM);
        if (ramKey == null || !steps(md.getPlannedMovement()).equals(ramKey.steps())
              || !ramKey.end().equals(md.getPlannedMovement().getFinalCoords())
              || target == null || !ramCandidate(actor, target, attack.getFinalBoardId())
              || !hex.equals(target.getPosition())
              || (game.getBoard(actor).isGround() && attack.getFinalAltitude() != target.getAltitude())
              || !aimed.ram().equals(GpuFlightActions.ram(actor, attack, target,
                    new RamAttackAction(actor.getId(), target.getTargetType(), target.getId(), hex)
                          .toHit(game, attack.clone())))) {
            ramTargets = null;
            ramShown = null;
            toast(md, "GpuBoard.hud.attack.changed");
            return;
        }
        MovePath before = ramFrom.clone();
        ramShown = null;
        md.plotPath(attack);
        md.getPlannedMovement().getLastStep().setTarget(target);
        if (md.getGear() == MovementDisplay.GEAR_RAM) {
            md.actionPerformed(new ActionEvent(md, ActionEvent.ACTION_PERFORMED, MoveCommand.MOVE_WALK.getCmd()));
        }
        recordFlight(md, before, false);
    }

    private List<RamContact> ramContacts(Entity actor, MovePath path, GpuBattleStatus.Snapshot status) {
        List<RamContact> aircraft = new ArrayList<>();
        for (var unit : status.units()) {
            Entity other = actor.getGame().getEntity(unit.id());
            if (other instanceof IAero aero && !unit.sensorContact()
                  && (other == actor || ramCandidate(actor, other, path.getFinalBoardId()))) {
                aircraft.add(new RamContact(unit, aero.getCurrentVelocity(), other.isEvading()));
            }
        }
        return aircraft;
    }

    /**
     * Searches the ram targets from where the flight picks (EDT, in the plan's search job): identified craft on its
     * map, with RamAttackAction's roll. One the roll rules out without flying there (a friend, another altitude, not
     * done moving), or one farther than the hexes left to fly, gets no path search.
     */
    private boolean searchRams(MovementDisplay md, Entity entity) {
        PathKey current = key(md);
        if (ramKey == null || ramTargets != null || !ramKey.steps().equals(current.steps())) {
            return false;
        }
        Game game = source.currentView().game;
        GpuFlight flight = flight(entity, ramFrom, current, false);
        int reach = flight.spheroid() == null ? flight.togo()
              : Math.max(0, flight.spheroid().reach() - flight.flown());
        List<RamTarget> found = new ArrayList<>();
        for (RamContact contact : ramKey.aircraft()) {
            Entity other = game.getEntity(contact.unit().id());
            if (other != null && ramCandidate(entity, other, ramFrom.getFinalBoardId())) {
                found.add(ramTarget(game, entity, other, reach));
            }
        }
        found.sort(Comparator.comparing((RamTarget target) -> !target.ram().able())
              .thenComparing(target -> target.ram().name()));
        ramTargets = List.copyOf(found);
        return true;
    }

    private boolean ramCandidate(Entity actor, Entity other, int boardId) {
        return other.getId() != actor.getId() && other.isDeployed() && other.getPosition() != null
              && other.isAero() && other.isAirborne() && !other.isDestroyed() && !other.isHidden()
              && other.getTransportId() == Entity.NONE && other.getBoardId() == boardId
              && source.identified(other) && (other.isEnemyOf(actor)
                    || actor.getGame().getOptions().booleanOption(OptionsConstants.BASE_FRIENDLY_FIRE));
    }

    private RamTarget ramTarget(Game game, Entity entity, Entity other, int togo) {
        boolean wrongAltitude = game.getBoard(entity).isGround() && ramFrom.getFinalAltitude() != other.getAltitude();
        if (wrongAltitude || !other.isDone()) {
            String why = wrongAltitude ? Messages.getString("GpuBoard.hud.flight.ramAltitude", other.getAltitude(),
                  ramFrom.getFinalAltitude()) : Messages.getString("GpuBoard.hud.flight.ramPending");
            return new RamTarget(new GpuFlightActions.Ram(other.getId(), other.getChassis(), other.getPosition(),
                  other.getBoardId(), TargetRoll.IMPOSSIBLE, 0, 0, why), null,
                  new ToHitData(TargetRoll.IMPOSSIBLE, why));
        }
        RamAttackAction action = new RamAttackAction(entity.getId(), other.getTargetType(), other.getId(),
              other.getPosition());
        Coords from = ramFrom.getFinalCoords();
        // The roll from the target's own hex, which rules out what no path changes.
        ToHitData roll = action.toHit(game, other, other.getPosition(), ramFrom.getFinalElevation(), from,
              ramFrom.getLastStepMovementType());
        String why = null;
        MovePath approach = null;
        if (roll.getValue() != TargetRoll.IMPOSSIBLE) {
            if (((game.useVectorMove() || ramFrom.length() == 0) && entity.getPosition().equals(other.getPosition()))
                  || from.distance(other.getPosition()) > togo) {
                why = Messages.getString("GpuBoard.hud.flight.ramOutOfReach");
            } else {
                if (game.useVectorMove()) {
                    approach = SharedUtility.previewVectorMove(ramFrom);
                } else {
                    approach = ramFrom.clone();
                    approach.compile(game, entity, false);
                    approach.findPathTo(other.getPosition(), MoveStepType.FORWARDS);
                }
                MovePath ramming = approach.clone().addStep(MoveStepType.RAM);
                roll = action.toHit(game, ramming);
                if (!other.getPosition().equals(approach.getFinalCoords())
                      || (approach.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL)) {
                    why = Messages.getString("GpuBoard.hud.flight.ramOutOfReach");
                    approach = null;
                } else if (!game.useVectorMove() && ramming.getFinalVelocityLeft() > 0) {
                    why = Messages.getString("GpuBoard.hud.flight.ramTooSoon");
                } else {
                    return new RamTarget(GpuFlightActions.ram(entity, ramming, other, roll), approach, roll);
                }
            }
        }
        GpuFlightActions.Ram ram = GpuFlightActions.ram(entity, ramFrom, other, roll);
        return new RamTarget(new GpuFlightActions.Ram(ram.id(), ram.name(), ram.coords(), ram.boardId(),
              TargetRoll.IMPOSSIBLE, 0, 0, (why == null) ? ram.why() : why), approach, roll);
    }

    private static String ramChoice(GpuFlightActions.Ram ram) {
        return Messages.getString("GpuBoard.hud.flight.ramChoice", ram.name(), Integer.toString(ram.id()),
              ram.odds(), ram.deals(), ram.takes());
    }

    private static Roll ramGroup(List<RamTarget> group) {
        if (group.size() == 1) {
            return ramPlate(group.getFirst());
        }
        GpuFlightActions.Ram first = group.getFirst().ram();
        String label = Messages.getString("GpuBoard.hud.flight.ramStack", group.size(),
              group.stream().filter(t -> t.ram().able()).count());
        List<Check> checks = group.stream().map(RamTarget::ram).map(ram -> ram.able()
              ? new Check(ramChoice(ram), List.of(), ram.rolls())
              : new Check(ram.name() + ": " + ram.why(), List.of(), "")).toList();
        return new Roll(first.coords(), first.boardId(), label, label, checks);
    }

    /**
     * A ram target's plate shows the combined chance. Its card separates pilot resolve from the attack roll.
     */
    private static Roll ramPlate(RamTarget target) {
        GpuFlightActions.Ram ram = target.ram();
        String title = Messages.getString("GpuBoard.hud.roll.cardRam", ram.name());
        if (!ram.able()) {
            return new Roll(ram.coords(), ram.boardId(), Messages.getString("GpuBoard.hud.roll.ramCannot", ram.name()),
                  title, List.of(new Check(ram.why(), List.of(), Messages.getString("GpuBoard.hud.roll.cardFails"))));
        }
        Check check = check(target.roll(), false);
        return new Roll(ram.coords(), ram.boardId(),
              Messages.getString("GpuBoard.hud.roll.ram", ram.name(), ram.odds()), title,
              List.of(new Check(Messages.getString("GpuBoard.hud.roll.ramDamage", ram.deals(), ram.takes()),
                    check.modifiers(), ram.rolls())));
    }

    /**
     * A Mek down: stands it up in the plan, normally or carefully as {@link #standCarefully} chose, after any turns it
     * plotted; with the stand planned, takes the stand and the route after it back. MegaMek's Get Up clears the route
     * and asks about a careful stand in a dialog; the plan keeps the route and the dock asks inline.
     */
    void toggleStand() {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            GpuStandUp stand = GpuStandUp.of(path.getEntity(), path, available(md, MoveCommand.MOVE_GET_UP));
            if (stand == null) {
                return;
            }
            Entry before = entry(md);
            int at = GpuStandUp.index(path);
            if (at >= 0) {
                md.truncateTo(Math.max(base(path), at));
                keepPins(md.getPlannedMovement().length());
            } else if (stand.able()) {
                md.plotPath(path.clone().addStep(stand.careful() ? MoveStepType.CAREFUL_STAND : MoveStepType.GET_UP));
            } else {
                toast(md, stand.blockedKey(), stand.why());
                return;
            }
            record(md, before);
        });
    }

    /**
     * TO:AR careful stand, where the game allows it: the Mek stands carefully (all its walk MP, -2 to the roll) or
     * normally. A planned stand changes in place and the route after it stays as far as the MP left reach.
     */
    void standCarefully(boolean careful) {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            Entity entity = path.getEntity();
            GpuStandUp stand = GpuStandUp.of(entity, path, available(md, MoveCommand.MOVE_GET_UP));
            if ((stand == null) || (stand.carefulRoll() == null) || (stand.careful() == careful)) {
                return;
            }
            Entry before = entry(md);
            entity.setCarefulStand(careful);
            int at = GpuStandUp.index(path);
            if (at >= 0) {
                MovePath rebuilt = path.clone();
                while (rebuilt.length() > at) {
                    rebuilt.removeLastStep();
                }
                rebuilt.addStep(careful ? MoveStepType.CAREFUL_STAND : MoveStepType.GET_UP);
                for (int i = at + 1; i < path.length(); i++) {
                    rebuilt.addStep(path.getStep(i).getType());
                }
                rebuilt.clipToPossible();
                if (rebuilt.length() < path.length()) {
                    toast(md, "GpuBoard.hud.stand.cut");
                }
                md.plotPath(rebuilt);
                keepPins(rebuilt.length());
            }
            record(md, before);
        });
    }

    /** Drops the pins past a path cut to {@code length} steps. */
    private void keepPins(int length) {
        pins = pins.stream().filter(pin -> pin <= length).toList();
    }

    // ------------------------------------------------------------------ transport (TW p. 223)

    /**
     * Unloads a unit aboard where the route ends, or takes its unload back. A unit that leaves into the carrier's hex
     * does so at once; one set down beside the carrier opens its hex pick, whose next board click places it
     * ({@link #plot}), and pressing it again closes the pick. A unit that can't leave now stays aboard with a toast.
     */
    void unload(int unitId) {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            Entity unit = source.currentView().game.getEntity(unitId);
            if (unit == null) {
                return;
            }
            if (unloading == unitId) {
                unloading = Entity.NONE;
                return;
            }
            MoveStep planned = GpuTransport.step(path, MoveStepType.UNLOAD, unitId);
            if (planned != null) {
                drop(md, planned);
                return;
            }
            GpuTransport now = GpuTransport.of(path.getEntity(), path, Set.of(), Entity.NONE);
            GpuTransport.Cargo cargo = (now == null) ? null
                  : now.cargo().stream().filter(aboard -> aboard.id() == unitId).findFirst().orElse(null);
            if (cargo == null) {
                return;
            }
            if (!cargo.able()) {
                toast(md, "GpuBoard.hud.transport.cannot", cargo.name(), cargo.why());
            } else if (cargo.beside()) {
                unloading = unitId;
            } else {
                carry(md, path.clone().addStep(MoveStepType.UNLOAD, unit), cargo.name());
            }
        });
    }

    /** Esc: closes the hex pick of a unit to unload, which stays aboard. */
    void cancelUnloadPick() {
        command(md -> unloading = Entity.NONE);
    }

    /**
     * Loads a friendly unit that can board where the route ends ({@link GpuTransport#riders}), or takes its load
     * back.
     */
    void load(int unitId) {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            MoveStep planned = GpuTransport.step(path, MoveStepType.LOAD, unitId);
            if (planned != null) {
                drop(md, planned);
                return;
            }
            GpuTransport now = GpuTransport.of(path.getEntity(), path, Set.of(), Entity.NONE);
            Entity rider = source.currentView().game.getEntity(unitId);
            if ((now != null) && (rider != null) && now.riders().stream().anyMatch(other -> other.id() == unitId)) {
                carry(md, path.clone().addStep(MoveStepType.LOAD, rider, rider.getPosition()), rider.getShortName());
            }
        });
    }

    /** The open hex pick's click: sets the unit down on {@code hex} when it may stand there, else says why not. */
    private void unloadAt(MovementDisplay md, Coords hex, int boardId) {
        MovePath path = md.getPlannedMovement();
        Entity unit = source.currentView().game.getEntity(unloading);
        GpuTransport now = (unit == null) ? null : GpuTransport.of(path.getEntity(), path, Set.of(), unloading);
        GpuTransport.Pick pick = (now == null) ? null : now.pick();
        if (pick == null) {
            unloading = Entity.NONE;
            return;
        }
        if ((boardId != pick.boardId()) || !pick.open().contains(hex)) {
            String why = (boardId == pick.boardId()) ? pick.blocked().get(hex) : null;
            if (why != null) {
                toast(md, "GpuBoard.hud.transport.blockedHex", pick.name(), why);
            } else {
                toast(md, "GpuBoard.hud.transport.pickHint", pick.name());
            }
            return;
        }
        if (carry(md, path.clone().addStep(MoveStepType.UNLOAD, unit, hex), pick.name())) {
            unloading = Entity.NONE;
        }
    }

    /** Plots a path with a load or unload added, unless MegaMek finds it illegal; then the plan stays, with a toast. */
    private boolean carry(MovementDisplay md, MovePath next, String name) {
        if (next.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
            toast(md, "GpuBoard.hud.transport.refused", name);
            return false;
        }
        Entry before = entry(md);
        md.plotPath(next);
        record(md, before);
        return true;
    }

    /** Takes one end step (a load, an unload, a ground action) out of the plan; the others stay as they were. */
    private void drop(MovementDisplay md, MoveStep dropped) {
        MovePath path = md.getPlannedMovement();
        List<MoveStep> carried = GpuGroundActions.endSteps(path);
        MovePath rest = GpuGroundActions.bare(path);
        Game game = source.currentView().game;
        for (MoveStep step : carried) {
            if (step != dropped) {
                again(rest, step, game);
            }
        }
        Entry before = entry(md);
        md.plotPath(rest);
        record(md, before);
    }

    /** Adds an end step again as it was: a load or unload to its target and hex, the mine it lays. */
    private static void again(MovePath path, MoveStep step, Game game) {
        if (!TRANSPORT_STEPS.contains(step.getType())) {
            if (step.getType() == MoveStepType.LAY_MINE) {
                path.addStep(MoveStepType.LAY_MINE, step.getMineToLay());
            } else {
                path.addStep(step.getType());
            }
        } else if (step.getTargetPosition() != null) {
            path.addStep(step.getType(), step.getTarget(game), step.getTargetPosition());
        } else {
            path.addStep(step.getType(), step.getTarget(game));
        }
    }

    /**
     * Runs a route or facing change under the path's end steps (its ground actions, loads and unloads): they come off
     * first, the change runs, and those still legal where the route now ends go back on; a toast names the others. One
     * Undo puts the path back as it was. A change that changed nothing keeps the path whole.
     */
    private void keeping(MovementDisplay md, Runnable change) {
        MovePath path = md.getPlannedMovement();
        if (GpuGroundActions.ends(path) == 0) {
            change.run();
            return;
        }
        Entry original = entry(md);
        List<MoveStep> carried = List.copyOf(GpuGroundActions.endSteps(path));
        int depth = history.size();
        MovePath bare = GpuGroundActions.bare(path);
        List<StepKey> stripped = steps(bare);
        md.plotPath(bare);
        change.run();
        while (history.size() > depth) {
            history.pop();
        }
        MovePath after = md.getPlannedMovement();
        if (steps(after).equals(stripped)) {
            md.plotPath(original.path());
            pins = original.pins();
            return;
        }
        MovePath kept = after.clone();
        int dropped = 0;
        List<String> actions = new ArrayList<>();
        for (MoveStep step : carried) {
            MovePath again = carriedAgain(kept, step);
            if (again != null) {
                kept = again;
            } else if (TRANSPORT_STEPS.contains(step.getType())) {
                dropped++;
            } else {
                actions.add(Messages.getString("GpuBoard.hud.ground.step." + step.getType().name()));
            }
        }
        md.plotPath(kept);
        if (dropped > 0) {
            toast(md, "GpuBoard.hud.transport.dropped", dropped);
        }
        if (!actions.isEmpty()) {
            toast(md, "GpuBoard.hud.ground.dropped", String.join(", ", actions));
        }
        record(md, original);
    }

    /**
     * {@code path} with an end step added again, or null when it is no longer legal at the path's end: a ground action
     * MegaMek refuses there, a unit no longer in reach to load or unload.
     */
    private @Nullable MovePath carriedAgain(MovePath path, MoveStep step) {
        Game game = source.currentView().game;
        Entity carrier = path.getEntity();
        if (!TRANSPORT_STEPS.contains(step.getType())) {
            if (path.contains(step.getType())) {
                return path;
            } else if ((step.getType() == MoveStepType.EVADE)
                  && (GpuGroundActions.evadeWhy(GpuGroundActions.bare(path)) != null)) {
                return null;
            }
            MovePath next = path.clone();
            again(next, step, game);
            return (next.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) ? null : next;
        }
        if (!(step.getTarget(game) instanceof Entity unit)) {
            return null;
        }
        if (GpuTransport.step(path, step.getType(), unit.getId()) != null) {
            return path;
        }
        if (step.getType() == MoveStepType.UNLOAD) {
            boolean beside = !GpuTransport.airborne(carrier, path) && GpuTransport.beside(carrier, unit);
            Coords to = step.getTargetPosition();
            if ((to != null) != beside
                  || (to != null) && !GpuTransport.positions(carrier, path, unit).contains(to)) {
                return null;
            }
        } else if (!Compute.getLoadableCoords(carrier, path.getFinalCoords(), path.getFinalBoardId())
              .contains(unit.getPosition()) || !carrier.canLoad(unit, true, path.getFinalElevation())) {
            return null;
        }
        MovePath next = path.clone();
        again(next, step, game);
        return (next.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) ? null : next;
    }

    /**
     * The carrier's passengers ({@link GpuTransport}), computed again only when its path, reach or hex pick changed;
     * null for a unit the plan doesn't load or unload for.
     */
    private @Nullable GpuTransport transport(PathKey key, MovePath path, Entity entity, Map<Coords, Band> reach) {
        TransportKey wanted = new TransportKey(entity.getId(), key, reach, unloading, units(entity.getGame()));
        if (!wanted.equals(transportKey)) {
            Set<Coords> open = reach.entrySet().stream().filter(hex -> hex.getValue() != Band.ILLEGAL)
                  .map(Map.Entry::getKey).collect(Collectors.toUnmodifiableSet());
            transport = GpuTransport.of(entity, path, open, unloading);
            transportKey = wanted;
        }
        return transport;
    }

    /** Where the game's units stand and whom they ride with, as one number: a change re-reads the passengers. */
    private static int units(@Nullable Game game) {
        int hash = 1;
        if (game != null) {
            for (Entity unit : game.getEntitiesVector()) {
                hash = 31 * hash + Objects.hash(unit.getId(), unit.getPosition(), unit.getBoardId(),
                      unit.getTransportId(), unit.isDone(), unit.getElevation());
            }
        }
        return hash;
    }

    /**
     * The board plates of a carrier's plan: where it sets each unit down and whom it loads, in mint; the units farther
     * off it can drive to and load; and while a unit's hex is picked, why each hex around it is out, in coral.
     */
    private static List<Roll> plates(GpuTransport carried, MovePath path) {
        Map<Coords, List<String>> unloads = new LinkedHashMap<>();
        for (GpuTransport.Cargo cargo : carried.cargo()) {
            if (cargo.planned()) {
                unloads.computeIfAbsent((cargo.to() == null) ? path.getFinalCoords() : cargo.to(),
                      hex -> new ArrayList<>()).add(cargo.name());
            }
        }
        List<Roll> plates = new ArrayList<>();
        int boardId = path.getFinalBoardId();
        unloads.forEach((hex, names) -> plates.add(plate(hex, boardId,
              Messages.getString("GpuBoard.hud.transport.plate.unloads", String.join(", ", names)), Tone.GO)));
        for (GpuTransport.Rider rider : carried.riders()) {
            if (rider.planned()) {
                plates.add(plate(rider.at(), rider.boardId(),
                      Messages.getString("GpuBoard.hud.transport.plate.loads", rider.name()), Tone.GO));
            }
        }
        GpuTransport.Pick pick = carried.pick();
        if (pick == null) {
            for (GpuTransport.Rider rider : carried.reachable()) {
                plates.add(plate(rider.at(), rider.boardId(),
                      Messages.getString("GpuBoard.hud.transport.plate.canBoard"), Tone.GO));
            }
        } else {
            pick.blocked().forEach((hex, why) -> plates.add(plate(hex, pick.boardId(), why, Tone.BLOCKED)));
        }
        return plates;
    }

    private static Roll plate(Coords hex, int boardId, String text, Tone tone) {
        return new Roll(hex, boardId, text, text, List.of(), tone);
    }

    /**
     * {@code rolls} with an amber "FLEE · NORTH EDGE" plate where the route ends on a hex the unit may flee from; it
     * leads a roll's plate on that hex.
     */
    private static List<Roll> fleePlate(List<Roll> rolls, GpuGroundActions.Flee flee) {
        String text = (flee.edge() == null) ? Messages.getString("GpuBoard.hud.roll.flee")
              : Messages.getString("GpuBoard.hud.roll.fleeEdge", flee.edge().label());
        List<Roll> plates = new ArrayList<>(rolls);
        for (int i = 0; i < plates.size(); i++) {
            Roll there = plates.get(i);
            if ((there.tone() == Tone.ROLL) && there.coords().equals(flee.coords())
                  && (there.boardId() == flee.boardId())) {
                plates.set(i, new Roll(there.coords(), there.boardId(), text + " · " + there.text(), there.title(),
                      there.checks()));
                return List.copyOf(plates);
            }
        }
        plates.add(plate(flee.coords(), flee.boardId(), text, Tone.ROLL));
        return List.copyOf(plates);
    }

    /**
     * {@code rolls} with a mint "MINE · VIBRABOMB 20 T" plate on the hex the path lays its mine in: the lay step's,
     * where MegaMek lays it.
     */
    static List<Roll> minePlate(List<Roll> rolls, MovePath path, @Nullable GpuGroundActions ground) {
        GpuGroundActions.Mine laying = (ground == null) ? null : ground.laying();
        MoveStep laid = (laying == null) ? null : path.getStepVector().stream()
              .filter(step -> step.getType() == MoveStepType.LAY_MINE).findFirst().orElse(null);
        if ((laid == null) || (laid.getPosition() == null)) {
            return rolls;
        }
        String text = laying.set()
              ? Messages.getString("GpuBoard.hud.roll.mineSet", laying.name(), laying.setting())
              : Messages.getString("GpuBoard.hud.roll.mine", laying.name());
        return Stream.concat(rolls.stream(), Stream.of(plate(laid.getPosition(), laid.getBoardId(), text, Tone.GO)))
              .toList();
    }

    /**
     * A coral plate on the hovered hex when the unit can't end its move there for the units already in it
     * ({@link GpuStacking}); null elsewhere, and on a transport the unit can board.
     */
    private @Nullable Roll stackingPlate(MovePath path, @Nullable Coords hover, int boardId) {
        Game game = source.currentView().game;
        if ((hover == null) || (game == null)
              || (MountPathHelper.mountableTransport(path, hover, boardId, game) != null)) {
            return null;
        }
        boolean sameBoard = path.getFinalBoardId() == boardId;
        String why = GpuStacking.why(path.getEntity(), sameBoard ? path.getFinalCoords() : null,
              path.getFinalElevation(), hover, boardId, path.getFinalFacing());
        return (why == null) ? null : plate(hover, boardId, why, Tone.BLOCKED);
    }

    /**
     * Converts the unit to a mode before it moves ({@link Form}): MegaMek's command for that mode, which clears the
     * route; the unit's starting mode takes the conversion back. In flight, the same through MegaMek's plot.
     */
    void convert(String formCommand) {
        command(md -> {
            Entry before = entry(md);
            md.actionPerformed(new ActionEvent(md, ActionEvent.ACTION_PERFORMED, formCommand));
            pins = List.of();
            external = false;
            record(md, before);
        });
        flight(true, md -> md.actionPerformed(new ActionEvent(md, ActionEvent.ACTION_PERFORMED, formCommand)));
    }

    /** Esc on a walk-on unit's bare placement: the unit leaves its entry hex to be placed again. */
    void withdrawWalkOn() {
        command(this::withdraw);
    }

    /** The dock's Remove for a walk-on unit no edge hex takes: it leaves the game and its turn ends. */
    void removeWalkOn() {
        source.command(() -> {
            MovementDisplay md = display;
            Entity entity = acting(md);
            if ((entity != null) && (entity.getId() == entityId)) {
                md.removeWalkOn();
            }
        });
    }

    /** The dock's ✕: the route back to the mode's start, else a walk-on unit's placement; in flight, the same. */
    void clearOrWithdraw() {
        attackCommand(md -> {
            if (cancelAttack()) {
                return;
            }
            MovePath path = md.getPlannedMovement();
            if (path.length() > base(path)) {
                clear(md);
            } else {
                withdraw(md);
            }
        });
        flight(true, md -> {
            MovePath path = md.getPlannedMovement();
            if (path.length() > base(path)) {
                md.clear();
            } else if (!md.hasEntered() || !md.reopenEntry()) {
                md.withdrawWalkOn();
            }
        });
    }

    /** Takes a walk-on unit that entered back to setting up its entry, else off its entry hex. */
    private void withdraw(MovementDisplay md) {
        if (md.hasEntered() ? md.reopenEntry() : md.withdrawWalkOn()) {
            history.clear();
            pins = List.of();
            external = false;
        }
    }

    /**
     * G15: on the local movement turn, holds the selected unit now and every other own unit on the next own turns of
     * this movement phase, each with the phase display's skip (Hold position). Turns alternate by player, so this is
     * a mode: it starts with a toast and shows its count until it ends (see {@link #hold}).
     */
    void holdAll() {
        source.command(() -> {
            MovementDisplay md = display;
            if (holding || planned != null || (acting(md) == null)) {
                return;
            }
            Game game = source.currentView().game;
            holding = true;
            holdRound = game.getRoundCount();
            heldTurn = NO_TURN;
            toast(md, ToastLevel.INFO, "GpuBoard.hud.move.holdStarted",
                  GpuBattleStatus.unitsToAct(game, source.currentView().getLocalPlayer()));
            holdTurn(md);
        });
    }

    /** G15: Stop ends the hold. */
    void stopHolding() {
        source.command(() -> holding = false);
    }

    /** EDT: drops the plan, a pending search and the hold. */
    @Override
    public void close() {
        closed = true;
        holding = false;
        if (nativeDisplay != null) {
            nativeDisplay.setNativeMovePlanner(false);
            nativeDisplay = null;
        }
        discard();
    }

    // ------------------------------------------------------------------ ground actions (GpuGroundActions)

    /**
     * A ground unit evades where its route ends (TacOps), or no longer does. MegaMek's Evade is out after a jump or a
     * sprint; then a toast says so and the plan stays.
     */
    void groundEvade() {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            String name = Messages.getString("GpuBoard.hud.ground.step.EVADE");
            if (path.contains(MoveStepType.EVADE)) {
                act(md, MoveStepType.EVADE, null, name);
                return;
            }
            String why = GpuGroundActions.evadeWhy(GpuGroundActions.bare(path));
            if (why != null) {
                toast(md, "GpuBoard.hud.ground.cannot", name, why);
            } else {
                act(md, MoveStepType.EVADE, next -> next.addStep(MoveStepType.EVADE), name);
            }
        });
    }

    /** Switches the unit's searchlight where its route ends, or takes the switch back. */
    void searchlight() {
        command(md -> act(md, MoveStepType.SEARCHLIGHT, md.getPlannedMovement().contains(MoveStepType.SEARCHLIGHT)
              ? null : next -> next.addStep(MoveStepType.SEARCHLIGHT),
              Messages.getString("GpuBoard.hud.ground.step.SEARCHLIGHT")));
    }

    /**
     * Lays the mine of equipment {@code index} where the route ends (TO:AR p. 325), in place of any other the plan
     * lays. A vibrabomb or an EMP mine is first set to {@code setting} tons, which the server learns of at once, as it
     * reads the setting off its own copy of the unit when the mine is laid.
     */
    void layMine(int index, int setting) {
        command(md -> {
            Entity entity = md.getPlannedMovement().getEntity();
            if (!(entity.getEquipment(index) instanceof MiscMounted mount)) {
                return;
            }
            String name = Messages.getString("GpuBoard.hud.ground.mine.type" + mount.getMineType());
            int was = (mount.getMineType() == MiscMounted.MINE_EMP) ? mount.getEmpSetting() : mount.getVibraSetting();
            boolean set = (mount.getMineType() == MiscMounted.MINE_VIBRABOMB)
                  || (mount.getMineType() == MiscMounted.MINE_EMP);
            if (set) {
                setting(mount, Math.clamp(setting, GpuGroundActions.LEAST_SETTING, GpuGroundActions.MOST_SETTING));
            }
            if (!act(md, MoveStepType.LAY_MINE, next -> next.addStep(MoveStepType.LAY_MINE, index), name)) {
                setting(mount, was);
            } else if (set && (was != setting) && (md.getClientGUI() instanceof ClientGUI gui)) {
                gui.getClient().sendUpdateEntity(entity);
            }
        });
    }

    private static void setting(MiscMounted mount, int setting) {
        if (mount.getMineType() == MiscMounted.MINE_EMP) {
            mount.setEmpSetting(setting);
        } else if (mount.getMineType() == MiscMounted.MINE_VIBRABOMB) {
            mount.setVibraSetting(setting);
        }
    }

    /** Takes the mine the plan lays back. */
    void cancelMine() {
        command(md -> act(md, MoveStepType.LAY_MINE, null, ""));
    }

    /**
     * The unit flees the battle where the plan ends (its own hex before it moves, else the route's end), as MegaMek's
     * Flee does after its question: the route without its end steps, then FLEE, sent at once.
     */
    void flee() {
        command(md -> {
            MovePath path = md.getPlannedMovement();
            if (GpuGroundActions.of(path.getEntity(), path).flee() == null) {
                return;
            }
            MovePath fleeing = GpuGroundActions.bare(path);
            fleeing.addStep(MoveStepType.FLEE);
            if (fleeing.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
                toast(md, "GpuBoard.hud.ground.refused", Messages.getString("GpuBoard.hud.ground.step.FLEE"));
                return;
            }
            md.plotPath(fleeing);
            md.ready();
            md.clear();
        });
    }

    /**
     * Runs MegaMek's {@code command}, whose question the player answered in More, without asking again; only while
     * the plan's unit still acts in the local movement turn.
     */
    void confirmed(MoveCommand command) {
        source.command(() -> {
            MovementDisplay md = display;
            Entity entity = acting(md);
            if ((entity != null) && (entity.getId() == entityId) && planned == null) {
                md.performConfirmed(command);
            }
        });
    }

    /**
     * Adds a ground action's step ({@code add}) to the path's end steps in their order ({@link GpuGroundActions#rank}),
     * in place of any step of its {@code type}; a null {@code add} only takes that step out. A path MegaMek finds
     * illegal stays as it was, with a toast naming the action. One Undo takes it back. Whether the path changed.
     */
    private boolean act(MovementDisplay md, MoveStepType type, @Nullable Consumer<MovePath> add, String name) {
        MovePath path = md.getPlannedMovement();
        if (path.getEntity().isAero()) {
            return false;
        }
        Game game = source.currentView().game;
        MovePath next = GpuGroundActions.bare(path);
        boolean added = (add == null);
        for (MoveStep step : GpuGroundActions.endSteps(path)) {
            if (!added && (GpuGroundActions.rank(step.getType()) > GpuGroundActions.rank(type))) {
                add.accept(next);
                added = true;
            }
            if (step.getType() != type) {
                again(next, step, game);
            }
        }
        if (!added) {
            add.accept(next);
        }
        if ((add != null) && (next.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL)) {
            toast(md, "GpuBoard.hud.ground.refused", name);
            return false;
        }
        Entry before = entry(md);
        md.plotPath(next);
        record(md, before);
        return true;
    }

    // ------------------------------------------------------------------ commands

    /**
     * Runs a command body on the EDT behind the source's input guard, while the plan's unit still moves in a planner
     * gear in the local movement turn (B.5 recheck), or, placed on its entry hex, sets up its entry (a landed Fighter
     * LAM, which the planner leaves to MegaMek's clicks, turns and withdraws there too). Whatever path it leaves is the
     * plan's own.
     */
    private void command(Consumer<MovementDisplay> body) {
        attackCommand(md -> {
            if (planned == null) {
                body.accept(md);
            }
        });
    }

    /** An armed attack ends the movement; only its replacement, cancellation or confirmation can change it. */
    private void attackCommand(Consumer<MovementDisplay> body) {
        source.command(() -> {
            MovementDisplay md = display;
            Entity entity = acting(md);
            if ((entity == null) || (entity.getId() != entityId)
                  || !planner(md, entity) && !(md.isSettingUpEntry() && entity.isDeployed())) {
                return;
            }
            follow(md, key(md));
            // A prompt of the display (a jump type, a climb) can open a dialog whose nested loop captures the path
            // half-changed; the plan must not adopt that as a change made elsewhere.
            commanding = true;
            try {
                body.accept(md);
            } finally {
                commanding = false;
                if (md.getPlannedMovement() != null) {
                    lastKey = key(md);
                }
            }
        });
    }

    /**
     * Runs a flight command body on the EDT behind the source's input guard, while the plan's unit still flies in the
     * local movement turn. MegaMek plots a flight, so the path it leaves is MegaMek's, as after its own buttons.
     */
    private void flight(Consumer<MovementDisplay> body) {
        flight(false, body);
    }

    /**
     * As {@link #flight(Consumer)}; an armed landing or ram ends the path, and picking a ram's target holds the
     * flight, so only their own bodies ({@code lands}) run then.
     */
    private void flight(boolean lands, Consumer<MovementDisplay> body) {
        source.command(() -> {
            MovementDisplay md = display;
            Entity entity = acting(md);
            if ((entity == null) || (entity.getId() != entityId) || (md.getPlannedMovement() == null)
                  || !flies(entity) || md.isSelectingHex() || md.isSettingUpEntry()) {
                return;
            }
            String held = lands ? null : held(md);
            if (held != null) {
                toast(md, held);
                return;
            }
            body.accept(md);
        });
    }

    /** Whether the path ends the move: an armed LAND, VERTICAL_LAND, RAM or launch, which nothing may follow. */
    private static boolean ends(MovePath path) {
        return path.contains(MoveStepType.LAND) || path.contains(MoveStepType.VERTICAL_LAND)
              || path.contains(MoveStepType.RAM) || launches(path);
    }

    /** Whether the path launches craft: MegaMek lets no step but the other launch follow LAUNCH or UNDOCK. */
    private static boolean launches(MovePath path) {
        return path.contains(MoveStepType.LAUNCH) || path.contains(MoveStepType.UNDOCK);
    }

    /** Why the flight holds still: the key of its toast while a landing, ram or launch is armed or a ram picks. */
    private @Nullable String held(MovementDisplay md) {
        if (groundRun != null) {
            return "GroundRun.backTip";
        }
        MovePath path = md.getPlannedMovement();
        if (md.getGear() == MovementDisplay.GEAR_RAM) {
            return "GpuBoard.hud.flight.ramPicking";
        } else if (path.contains(MoveStepType.RAM)) {
            return "GpuBoard.hud.flight.ramHeld";
        } else if (launches(path)) {
            return "GpuBoard.hud.flight.launchHeld";
        }
        return ends(path) ? "GpuBoard.hud.flight.landHeld" : null;
    }

    /**
     * Runs a turning command body on the EDT behind the source's input guard, while the plan's unit moves outside the
     * planner (a flight, a landed aerospace unit, the charge, DFA or ram gear) in the local movement turn, on the
     * board, not picking a hex nor setting up its entry, and its facing matters. MegaMek turns it, so the path it
     * leaves is MegaMek's.
     */
    private void steer(Consumer<MovementDisplay> body) {
        source.command(() -> {
            MovementDisplay md = display;
            Entity entity = acting(md);
            if ((entity == null) || (entity.getId() != entityId) || (md.getPlannedMovement() == null)
                  || planner(md, entity) || !entity.isDeployed() || md.isSelectingHex() || md.isSettingUpEntry()
                  || !facingMatters(entity)) {
                return;
            }
            String held = flies(entity) ? held(md) : null;
            if (held != null) {
                toast(md, held);
                return;
            }
            body.accept(md);
        });
    }

    /**
     * G6, G7: cuts the path back to the last pin and plots to the hex as a click does, keeping the carrier's loads and
     * unloads that still apply where the route then ends ({@link #keeping}). While a unit's hex beside the carrier is
     * picked, the click picks it instead.
     */
    private void plot(MovementDisplay md, Coords hex, int boardId, boolean pin, @Nullable Integer elevation) {
        if (unloading != Entity.NONE) {
            unloadAt(md, hex, boardId);
            return;
        }
        keeping(md, () -> plotRoute(md, hex, boardId, pin, elevation));
    }

    /**
     * G6, G7: cuts the path back to the last pin and plots to the hex as a click does. A click on the hex the route
     * continues from is ignored unless another floor is selected. An explicit floor must be reached legally;
     * otherwise the previous draft stays. Without a picked floor an illegal tail is cut off with a toast. A click on
     * a unit the carrier can drive to and load ({@link GpuTransport#reachable}) only drives there: its Load chip
     * loads it, as for a unit already beside the carrier.
     */
    private void plotRoute(MovementDisplay md, Coords hex, int boardId, boolean pin, @Nullable Integer elevation) {
        if (pin && (md.getGear() == MovementDisplay.GEAR_JUMP)) {
            toast(md, "GpuBoard.hud.move.jumpSingleHex");
            return;
        }
        if (md.isSettingUpEntry()) {
            // A walk-on unit still setting up its entry takes another entry hex instead; a hex past them has it enter
            // as it is set up, and plans the move there.
            if (md.placeEntryAt(hex, boardId)) {
                history.clear();
                pins = List.of();
                external = false;
                return;
            }
            md.enter();
        }
        MovePath path = md.getPlannedMovement();
        int anchor = anchor(path);
        if (!pin && hex.equals(position(path, anchor)) && (boardId == board(path, anchor))
              && (elevation == null || elevation == elevation(path, anchor))) {
            return;
        }
        Entry before = entry(md);
        md.truncateTo(anchor);
        if (elevation != null && !path.contains(MoveStepType.JUMP_MEK_MECHANICAL_BOOSTER)) {
            MovePath start = md.getPlannedMovement();
            MovePath floorPath = start.getFinalBoardId() == boardId
                  ? start.findPathToElevation(hex, approach(md), elevation) : null;
            if (floorPath == null || !allowed(mode(md), floorPath.getLastStepMovementType())) {
                restore(md, before);
                toast(md, "GpuBoard.hud.move.floorUnreachable", elevation);
                return;
            }
            md.plotPath(floorPath);
        } else {
            md.plotTo(hex, boardId);
            if (elevation != null && (!hex.equals(md.getPlannedMovement().getFinalCoords())
                  || md.getPlannedMovement().getFinalBoardId() != boardId
                  || md.getPlannedMovement().getFinalElevation() != elevation
                  || !md.getPlannedMovement().isMoveLegal())) {
                restore(md, before);
                toast(md, "GpuBoard.hud.move.floorUnreachable", elevation);
                return;
            }
        }
        MovePath plotted = md.getPlannedMovement();
        MovePath possible = plotted.clone();
        possible.clipToPossible();
        boolean cut = possible.length() < plotted.length();
        MoveStep blocked = cut ? plotted.getStep(possible.length()) : null;
        boolean occupied = (blocked != null) && occupiedDestination(plotted, blocked);
        if (cut) {
            md.truncateTo(possible.length());
        }
        path = md.getPlannedMovement();
        Mode mode = mode(md);
        boolean vehicle = Traits.vehicle(path.getEntity());
        if ((path.length() > anchor) && !allowed(mode, path.getLastStepMovementType())) {
            restore(md, before);
            toast(md, "GpuBoard.hud.move.notReachable", label(mode, vehicle).toUpperCase(Locale.ROOT));
            return;
        }
        // A click on a transport: MegaMek's click stopped the path beside it, where its Mount command boards it.
        boolean mount = !cut && !hex.equals(path.getFinalCoords()) && (path.getFinalBoardId() == boardId)
              && (MountPathHelper.mountableTransport(path, hex, boardId, source.currentView().game) != null);
        if ((cut || !hex.equals(path.getFinalCoords())) && !mount) {
            if (occupied) {
                String why = GpuStacking.why(path.getEntity(), null, blocked.getElevation(), blocked.getPosition(),
                      blocked.getBoardId(), blocked.getFacing());
                if (why == null) {
                    toast(md, "GpuBoard.hud.move.hexOccupied", blocked.getPosition().getBoardNum());
                } else {
                    toast(md, "GpuBoard.hud.move.hexStacked", blocked.getPosition().getBoardNum(), why);
                }
            } else if (mode == Mode.AUTO) {
                toast(md, vehicle ? "GpuBoard.hud.move.beyondFlankingMp" : "GpuBoard.hud.move.beyondRunningMp");
            } else {
                toast(md, "GpuBoard.hud.move.notReachable", label(mode, vehicle).toUpperCase(Locale.ROOT));
            }
        } else if (pin) {
            addPin(md, path);
        }
        record(md, before);
    }

    /** G7: pins the destination when it moved and is not pinned already; a jump has no waypoints. */
    private void pin(MovementDisplay md) {
        if (md.getGear() == MovementDisplay.GEAR_JUMP) {
            toast(md, "GpuBoard.hud.move.jumpSingleHex");
            return;
        }
        Entry before = entry(md);
        addPin(md, md.getPlannedMovement());
        record(md, before);
    }

    private void addPin(MovementDisplay md, MovePath path) {
        if (pinnable(md, path)) {
            pins = Stream.concat(pins.stream(), Stream.of(path.length())).toList();
        }
    }

    /**
     * G9: without a route, or in a jump, one turn step at the path's end. With a walk or run route, the cheaper legal
     * one of the computed path from the last pin that ends on the destination in the new facing, and the route plus a
     * turn at the destination. Turning at the last pin includes the turn in that pin. Neither legal: the facing stays,
     * with a toast.
     */
    private void face(MovementDisplay md, int wanted) {
        keeping(md, () -> faceRoute(md, wanted));
    }

    /** {@link #face} without the carrier's loads and unloads, which {@link #keeping} takes off and puts back. */
    private void faceRoute(MovementDisplay md, int wanted) {
        MovePath path = md.getPlannedMovement();
        if ((path.length() == base(path)) && placesWalkOn(path) && md.turnWalkOnEntry(wanted)) {
            // A walk-on unit still setting up its entry turns there freely, as a deployed unit does; once it entered,
            // a turn costs MP.
            return;
        }
        if (wanted == path.getFinalFacing() || !facingMatters(path.getEntity())
              || !available(md, MoveCommand.MOVE_TURN)) { return; }
        boolean route = path.length() > base(path);
        boolean pinned = !pins.isEmpty() && (pins.getLast() == path.length());
        Entry before = entry(md);
        Mode mode = mode(md);
        if (path.getEntity() instanceof megamek.common.units.MobileStructure) {
            // This turn needs the display's pivot chooser.
            md.faceToward(path.getFinalCoords().translated(wanted), path.getFinalBoardId());
        } else {
            if (route && mode != Mode.JUMP) {
                searchEnvelope(md);
            }
            MovePath choice = facingPath(path, wanted, mode, envelope);
            if (choice != null) {
                md.plotPath(choice);
            }
        }
        MovePath after = md.getPlannedMovement();
        if ((after.getFinalFacing() != wanted) || !after.isMoveLegal()
              || !allowed(mode, after.getLastStepMovementType())) {
            restore(md, before);
            toast(md, route ? "GpuBoard.hud.move.noMpToFace" : "GpuBoard.hud.move.noMpToTurn");
            return;
        }
        if (pinned) {
            pins = Stream.concat(pins.stream().limit(pins.size() - 1), Stream.of(after.length())).toList();
        }
        record(md, before);
    }

    /** Total MP for each absolute facing, or -1 if unavailable. Never plot or search in a frame capture. */
    private List<Integer> facingCosts(MovementDisplay md, MovePath path, PathKey key, Mode mode) {
        FacingKey wanted = new FacingKey(key, mode, path.getFinalFacing(), available(md, MoveCommand.MOVE_TURN),
              md.isSettingUpEntry());
        var searched = envelopeKey(md, key).equals(envelopeKey) ? envelope : MovementDisplay.Envelope.NONE;
        if (wanted.equals(facingKey) && pricedEnvelope == searched) {
            return facingCosts;
        }
        List<Integer> costs = new ArrayList<>(6);
        MovePath bare = GpuGroundActions.bare(path);
        var ends = GpuGroundActions.endSteps(path);
        for (int i = 0; i < 6; i++) {
            if (i == wanted.facing() || wanted.placing()) {
                costs.add(path.getMpUsed());
                continue;
            }
            MovePath choice = wanted.enabled() ? facingPath(bare, i, mode, searched) : null;
            if (choice != null) {
                for (MoveStep step : ends) {
                    MovePath kept = carriedAgain(choice, step);
                    if (kept != null) {
                        choice = kept;
                    }
                }
            }
            costs.add(choice == null ? -1 : choice.getMpUsed());
        }
        facingKey = wanted;
        pricedEnvelope = searched;
        facingCosts = List.copyOf(costs);
        return facingCosts;
    }

    /** Price and apply the same legal alternative. A new facing replaces the previous end turn, not the move. */
    private @Nullable MovePath facingPath(MovePath path, int facing, Mode mode, MovementDisplay.Envelope searched) {
        MovePath turned = path.clone();
        // A stand's free turns anchor the next destination click, but another facing replaces them.
        int keep = pins.isEmpty() ? base(path) : pins.getLast();
        while (turned.length() > keep && TURN_STEPS.contains(turned.getLastStep().getType())) {
            turned.removeLastStep();
        }
        turned.rotatePathfinder(facing, false, ManeuverType.MAN_NONE);
        MovePath direct = turned.isMoveLegal() && allowed(mode, turned.getLastStepMovementType()) ? turned : null;
        if (path.length() == base(path) || mode == Mode.JUMP || path.getLastStep().isHasJustStood()) {
            return direct;
        }
        Coords destination = path.getFinalCoords();
        int boardId = path.getFinalBoardId();
        return searched.paths().stream()
              .filter(candidate -> destination.equals(candidate.getFinalCoords())
                    && (candidate.getFinalBoardId() == boardId) && (candidate.getFinalFacing() == facing)
                    && (candidate.getFinalElevation() == path.getFinalElevation())
                    && (candidate.getFinalAltitude() == path.getFinalAltitude())
                    && (direct == null || candidate.getMpUsed() < direct.getMpUsed())
                    && candidate.isMoveLegal() && allowed(mode, candidate.getLastStepMovementType()))
              .min(Comparator.comparingInt(MovePath::getMpUsed)).orElse(direct);
    }

    /**
     * G10: Walk and Run are MegaMek's walk gear with the plan's filter, Jump and Walk backwards its jump and back-up
     * gears (each through its own command); the same mode again is automatic. Switching between forward and backward
     * movement keeps the route and pins; other mode changes clear them.
     */
    private void switchMode(MovementDisplay md, Mode requested) {
        Mode next = (mode(md) == requested) ? Mode.AUTO : requested;
        MoveCommand command = command(gear(next));
        boolean switching = md.getGear() != gear(next);
        if (switching && !available(md, command)) {
            if (next == Mode.JUMP) {
                toast(md, (md.currentEntity().getAnyTypeMaxJumpMP() > 0) ? "GpuBoard.hud.move.jumpUnavailable"
                      : "GpuBoard.hud.move.noJumpJets");
            }
            return;
        }
        Entry before = entry(md);
        boolean directionChange = ((md.getGear() == MovementDisplay.GEAR_LAND) && (next == Mode.BACK))
              || ((md.getGear() == MovementDisplay.GEAR_BACKUP) && (gear(next) == MovementDisplay.GEAR_LAND));
        if (!directionChange) {
            md.truncateTo(base(md.getPlannedMovement()));
            pins = List.of();
            external = false;
        }
        if (switching) {
            press(md, command);
        }
        if (gear(next) == MovementDisplay.GEAR_LAND) {
            landMode = next;
        }
        record(md, before);
    }

    /**
     * G11: puts back the plan before the last command. A path changed elsewhere is undone as MegaMek's Backspace
     * (UNDO_LAST_STEP) does: its illegal tail, else its last step.
     */
    private void undoStep(MovementDisplay md) {
        MovePath path = md.getPlannedMovement();
        if (unloading != Entity.NONE) {
            // Undo during a unit's hex pick only closes the pick.
            unloading = Entity.NONE;
        } else if (history.isEmpty() && (path.length() == base(path)) && md.hasEntered()) {
            // A walk-on unit that entered without a move yet goes back to setting up its entry.
            md.reopenEntry();
        } else if (!history.isEmpty()) {
            restore(md, history.pop());
        } else if (external && (path.length() > base(path))) {
            MovePath possible = path.clone();
            possible.clipToPossible();
            int length = (possible.length() < path.length()) ? possible.length() : (path.length() - 1);
            md.truncateTo(Math.max(base(path), length));
            adopt(md.getPlannedMovement());
        }
    }

    private void clear(MovementDisplay md) {
        Entry before = entry(md);
        md.truncateTo(base(md.getPlannedMovement()));
        pins = List.of();
        external = false;
        unloading = Entity.NONE;
        record(md, before);
    }

    private Entry entry(MovementDisplay md) {
        return new Entry(md.getPlannedMovement().clone(), pins, landMode, md.getGear(), external);
    }

    /** Keeps the plan before a command as an undo step when the command changed it; at most UNDO_LIMIT steps. */
    private void record(MovementDisplay md, Entry before) {
        if ((before.gear() != md.getGear()) || (before.landMode() != landMode) || !before.pins().equals(pins)
              || (before.external() != external) || !steps(before.path()).equals(steps(md.getPlannedMovement()))) {
            history.push(before);
            while (history.size() > UNDO_LIMIT) {
                history.removeLast();
            }
        }
    }

    /** Puts a plan back: its gear (through the gear's own command), its path, pins and mode. */
    private void restore(MovementDisplay md, Entry entry) {
        if ((md.getGear() != entry.gear()) && !press(md, command(entry.gear()))) {
            return;
        }
        if (!steps(entry.path()).equals(steps(md.getPlannedMovement()))) {
            // The entity's careful flag follows the restored stand, as later steps compile with it (MoveStep).
            int stand = GpuStandUp.index(entry.path());
            if (stand >= 0) {
                entry.path().getEntity().setCarefulStand(
                      entry.path().getStep(stand).getType() == MoveStepType.CAREFUL_STAND);
            }
            md.plotPath(entry.path());
        }
        pins = entry.pins();
        landMode = entry.landMode();
        external = entry.external();
    }

    // ------------------------------------------------------------------ hold (G15)

    /**
     * G15, EDT at every capture: ends the hold with its round's movement phase and once no own unit is left to move;
     * on a new own turn it asks for that turn's skip in an event of its own, never inside a game event this capture
     * may run in (B.1 rule 4). Returns the own units left to move, 0 when no hold is on.
     */
    private int hold(@Nullable MovementDisplay md) {
        if (!holding) {
            return 0;
        }
        Game game = source.currentView().game;
        int left = GpuBattleStatus.unitsToAct(game, source.currentView().getLocalPlayer());
        if (!game.getPhase().isMovement() || (game.getRoundCount() != holdRound) || (left == 0)) {
            holding = false;
            return 0;
        }
        if ((md != null) && !holdQueued && (game.getTurnIndex() != heldTurn)
              && md.getClientGUI().getClient().isMyTurn()) {
            holdQueued = true;
            SwingUtilities.invokeLater(() -> {
                if (holdTurn(md)) {
                    source.refresh();
                }
            });
        }
        return left;
    }

    /**
     * G15, EDT in an event of its own: on a new own turn of the held phase, holds the selected unit with the button
     * the Hold position command (PhaseInfo.skipId) presses, GpuBoardActions.skipButton, which ends the turn. Waits
     * while a dialog is pending or the display ignores input, and a later capture asks again. A unit that cannot hold
     * (its Skip is disabled, or the skip leaves its turn open, as after a declined prompt) ends the hold with a
     * toast. True when it held a unit or ended the hold.
     */
    private boolean holdTurn(MovementDisplay md) {
        holdQueued = false;
        Game game = source.currentView().game;
        if (!holding || !source.acceptsInput() || md.isIgnoringEvents() || !game.getPhase().isMovement()
              || (game.getRoundCount() != holdRound) || (game.getTurnIndex() == heldTurn)
              || !md.getClientGUI().getClient().isMyTurn()) {
            return false;
        }
        heldTurn = game.getTurnIndex();
        if (md.currentEntity() == null) {
            // MegaMek starts a turn without a unit when its "auto-select next unit" is off; its Next unit command
            // picks one. That command is disabled once the turn has ended here and waits for the server.
            press(md, MoveCommand.MOVE_NEXT);
        }
        Entity unit = md.currentEntity();
        if (unit == null) {
            return false;
        }
        MegaMekButton skip = GpuBoardActions.skipButton(md);
        if ((skip != null) && skip.isEnabled()) {
            skip.doClick(0);
        }
        if (holding && (md.currentEntity() != null)) {
            holding = false;
            toast(md, "GpuBoard.hud.move.holdStopped", unit.getShortName());
        }
        return true;
    }

    // ------------------------------------------------------------------ plan state

    /** EDT: the display's selected unit while the local player moves it, else null. */
    private @Nullable Entity acting(@Nullable MovementDisplay md) {
        if (closed || (md == null) || (md.getPlannedMovement() == null)
              || !source.currentView().game.getPhase().isMovement() || !md.getClientGUI().getClient().isMyTurn()) {
            return null;
        }
        return md.currentEntity();
    }

    /** Forgets the plan: a unit switch discards it (G19). */
    private void discard() {
        display = null;
        entityId = Entity.NONE;
        landMode = Mode.AUTO;
        pins = List.of();
        external = false;
        history.clear();
        lastKey = null;
        factsKey = null;
        facingKey = null;
        pricedFlight = null;
        pricedEnvelope = null;
        envelopeKey = null;
        envelope = MovementDisplay.Envelope.NONE;
        hoverWanted = null;
        hoverKey = null;
        hoverRoute = List.of();
        flightHistory.clear();
        groundRun = null;
        ramFrom = null;
        ramKey = null;
        ramTargets = null;
        ramShown = null;
        flightPreview = null;
        resetAttacks();
        unloading = Entity.NONE;
        transportKey = null;
        groundKey = null;
        transport = null;
    }

    /**
     * Adopts a path changed elsewhere since the plan last saw it (a More command, a Swing key or click, a new
     * selection): the plan turns external and keeps it as it is, and its own undo steps no longer apply.
     */
    private void follow(MovementDisplay md, PathKey key) {
        if (!commanding && !key.equals(lastKey)) {
            groundRun = null;
            history.clear();
            trimFlightHistory(key.steps());
            unloading = Entity.NONE;
            adopt(md.getPlannedMovement());
            lastKey = key;
        }
    }

    /** A path the plan did not plot: pinned to its end, so a click continues it, and undone step by step. */
    private void adopt(MovePath path) {
        int length = path.length();
        external = length > base(path);
        pins = external ? List.of(length) : List.of();
    }

    /**
     * The planner plots for ground units on the board in the walk, jump and back-up gears; other movement keeps
     * plain clicks (G20), and so does a hex the display picks (an escape pod landing or a bridge build), which its own
     * board click selects. A unit that walks on (walk-on deployment) is not on the board yet: MegaMek's click on its
     * entry hex places it first, and the plan then continues from there.
     */
    private static boolean planner(MovementDisplay md, Entity entity) {
        return !entity.isAero() && entity.isDeployed() && plannerGear(md);
    }

    /** A walk-on unit that waits for MegaMek's click on its entry hex, after which the planner plots its move. */
    private static boolean entering(MovementDisplay md, Entity entity) {
        return !entity.isAero() && !entity.isDeployed() && plannerGear(md);
    }

    /**
     * The flight of an airborne or spaceborne aerospace unit, including advanced vector movement.
     */
    private @Nullable GpuFlight flight(Entity entity, @Nullable MovePath path, PathKey key, boolean placing) {
        if ((path == null) || !flies(entity)) {
            return null;
        }
        IAero aero = (IAero) entity;
        FlightKey wanted = new FlightKey(entity.getId(), key, aero.getCurrentVelocity(), entity.getWalkMP(),
              entity.getRunMPWithoutMASC(), aero.getCurrentFuel(), aero.getSI(),
              path.getGame().useVectorMove() ? path.getFinalCoords() : null, placing);
        if (!wanted.equals(flightKey)) {
            cachedFlight = GpuFlight.of(aero, entity, path, source.currentView().game.getBoard(entity), placing);
            flightKey = wanted;
        }
        return cachedFlight;
    }

    private boolean flies(Entity entity) {
        return entity.isAero() && entity instanceof IAero && (entity.isAirborne() || entity.isSpaceborne());
    }

    private static boolean plannerGear(MovementDisplay md) {
        int gear = md.getGear();
        return !md.isSelectingHex() && ((gear == MovementDisplay.GEAR_LAND) || (gear == MovementDisplay.GEAR_JUMP)
              || (gear == MovementDisplay.GEAR_BACKUP));
    }

    /** The charge, DFA and ram gears: MegaMek's next board click chooses the target (MovementDisplay.chooseTarget). */
    private static boolean targeting(MovementDisplay md) {
        int gear = md.getGear();
        return (gear == MovementDisplay.GEAR_CHARGE) || (gear == MovementDisplay.GEAR_DFA)
              || (gear == MovementDisplay.GEAR_RAM);
    }

    /**
     * The transports a click on which boards them: in the walk gear, MegaMek's click on one stops the path beside it
     * (MovementDisplay.currentMove), so the HUD plans to it instead of selecting it. That click trims only a path that
     * cannot end in the transport's hex, so a transport the unit may stand with (infantry with a DropShip, a vehicle
     * with a Small Craft) is left out: a click there would plan a plain stack.
     */
    private Set<Integer> mounts(MovementDisplay md, Entity entity) {
        if (md.getGear() != MovementDisplay.GEAR_LAND) {
            return Set.of();
        }
        Game game = source.currentView().game;
        return game.getEntitiesVector().stream()
              .filter(other -> other.isDeployed() && (other.getPosition() != null)
                    && (other.getBoardId() == entity.getBoardId()) && Compute.canMount(entity, other)
                    && (Compute.stackingViolation(game, entity, entity.getElevation(), other.getPosition(),
                    other.getBoardId(), null, entity.climbMode(), true) != null))
              .map(Entity::getId).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Whether the rules cut the route where it enters its destination because another unit stands there on the
     * ground: the step there is legal in itself but no legal end (an illegal stack), or the running or jumping MP
     * still cover it (a walking Mek entering an enemy Mek's hex). A cut on the way there, or one the MP explain, is
     * not.
     */
    private boolean occupiedDestination(MovePath path, MoveStep blocked) {
        Entity entity = path.getEntity();
        int mp = blocked.isJumping() ? entity.getAnyTypeMaxJumpMP() : entity.getRunMP();
        return (blocked.getPosition() != null) && blocked.getPosition().equals(path.getFinalCoords())
              && (blocked.getBoardId() == path.getFinalBoardId())
              && ((blocked.getMovementType(false) != EntityMovementType.MOVE_ILLEGAL) || (blocked.getMpUsed() <= mp))
              && source.currentView().game.getEntitiesVector(blocked.getPosition(), blocked.getBoardId()).stream()
                    .anyMatch(unit -> (unit.getId() != entityId) && !unit.isAirborne());
    }

    private Mode mode(MovementDisplay md) {
        return switch (md.getGear()) {
            case MovementDisplay.GEAR_JUMP -> Mode.JUMP;
            case MovementDisplay.GEAR_BACKUP -> Mode.BACK;
            default -> landMode;
        };
    }

    private static int gear(Mode mode) {
        return switch (mode) {
            case JUMP -> MovementDisplay.GEAR_JUMP;
            case BACK -> MovementDisplay.GEAR_BACKUP;
            default -> MovementDisplay.GEAR_LAND;
        };
    }

    /** The movement command that selects a planner gear. */
    private static MoveCommand command(int gear) {
        return switch (gear) {
            case MovementDisplay.GEAR_JUMP -> MoveCommand.MOVE_JUMP;
            case MovementDisplay.GEAR_BACKUP -> MoveCommand.MOVE_BACK_UP;
            default -> MoveCommand.MOVE_WALK;
        };
    }

    private static @Nullable MegaMekButton button(MovementDisplay md, MoveCommand command) {
        return md.getActionButtons().stream().filter(button -> command.getCmd().equals(button.getActionCommand()))
              .findFirst().orElse(null);
    }

    /**
     * Whether turning the unit means anything: not for infantry whose weapons all fire all around (a conventional
     * platoon's field guns, and one hitting the deck with them, fire forward), which no attack hits by side either,
     * nor for a turreted emplacement, whose single location no attack hits by side and whose turret turns freely.
     */
    static boolean facingMatters(Entity entity) {
        if (entity instanceof GunEmplacement emplacement) {
            return !emplacement.isTurret();
        }
        return !(entity instanceof Infantry) || entity.getWeaponList().stream()
              .anyMatch(weapon -> entity.getWeaponArc(entity.getEquipmentNum(weapon)) != Compute.ARC_360);
    }

    private static boolean available(MovementDisplay md, MoveCommand command) {
        MegaMekButton button = button(md, command);
        return (button != null) && button.isEnabled();
    }

    /** Runs a movement command as its button does, when it is enabled. */
    private static boolean press(MovementDisplay md, MoveCommand command) {
        if (!available(md, command)) {
            return false;
        }
        button(md, command).doClick(0);
        return true;
    }

    /**
     * The steps before any route: a jump's start and its mechanical booster step, and a walk-on unit's placement on
     * its entry hex (MegaMek's DEPLOY step, after the jump's start).
     */
    private static int base(MovePath path) {
        int base = 0;
        while ((base < path.length()) && START_STEPS.contains(path.getStep(base).getType())) {
            base++;
        }
        return base;
    }

    /** A destination click continues a stand and its free facing, without making the player pin their own hex. */
    private int anchor(MovePath path) {
        if (!pins.isEmpty()) {
            return Math.min(pins.getLast(), path.length());
        }
        int stand = GpuStandUp.index(path);
        if (stand < 0) {
            return base(path);
        }
        int next = stand + 1;
        while (next < path.length() && TURN_STEPS.contains(path.getStep(next).getType())) {
            next++;
        }
        return next;
    }

    /** Where the unit is after the first {@code length} steps of the path. */
    private static Coords position(MovePath path, int length) {
        return (length == 0) ? path.getEntity().getPosition() : path.getStep(length - 1).getPosition();
    }

    private static int board(MovePath path, int length) {
        return (length == 0) ? path.getEntity().getBoardId() : path.getStep(length - 1).getBoardId();
    }

    private static int elevation(MovePath path, int length) {
        return (length == 0) ? path.getEntity().getElevation() : path.getStep(length - 1).getElevation();
    }

    /** Interpret only building surfaces as a requested floor; other terrain keeps the normal hex-click behavior. */
    private @Nullable Integer floorElevation(@Nullable Coords coords, int boardId, float pointedZ) {
        if (coords == null || !Float.isFinite(pointedZ)
              || !source.currentView().game.hasBoardLocation(coords, boardId)) {
            return null;
        }
        Hex hex = source.currentView().game.getBoard(boardId).getHex(coords);
        return hex.containsTerrain(Terrains.BUILDING) ? GpuLosResult.pointedLevel(pointedZ) - hex.getLevel() : null;
    }

    private List<Step> pinned(MovePath path) {
        return pins.stream().filter(length -> length > 0 && length <= path.length())
              .map(length -> drawingStep(path.getStep(length - 1), length == path.length()))
              .toList();
    }

    /** Undo has a step to take back; a walk-on unit that entered without a move yet goes back to its setup. */
    private boolean canUndo(MovementDisplay md, MovePath path) {
        return !history.isEmpty() || (external && (path.length() > base(path)))
              || (md.hasEntered() && (path.length() == base(path)));
    }

    private static boolean placesWalkOn(MovePath path) {
        return path.getStepVector().stream().anyMatch(step -> step.getType() == MoveStepType.DEPLOY);
    }

    /** G7: a walk or run destination that cost MP and differs from the last pin's hex or floor can be pinned. */
    private boolean pinnable(MovementDisplay md, MovePath path) {
        return (md.getGear() != MovementDisplay.GEAR_JUMP) && (path.length() > base(path)) && (path.getMpUsed() > 0)
              && (pins.isEmpty() || !position(path, anchor(path)).equals(path.getFinalCoords())
                    || board(path, anchor(path)) != path.getFinalBoardId()
                    || elevation(path, anchor(path)) != path.getFinalElevation());
    }

    /**
     * G10: what an explicit walk or run lets a route be, by its movement type only: walking for Walk, walking or
     * running for Run. Never an illegal path.
     */
    private static boolean allowed(Mode mode, EntityMovementType type) {
        Band band = band(type);
        return (band != Band.ILLEGAL) && switch (mode) {
            case WALK -> band == Band.WALK;
            case RUN -> (band == Band.WALK) || (band == Band.RUN);
            default -> true;
        };
    }

    // ------------------------------------------------------------------ derived values

    private static PathKey key(MovementDisplay md) {
        return new PathKey(md.getGear(), steps(md.getPlannedMovement()));
    }

    private static List<StepKey> steps(MovePath path) {
        return path.getStepVector().stream()
              .map(step -> new StepKey(step.getType(), step.getPosition(), step.getBoardId(), step.getFacing(),
                    step.getElevation(), step.getAltitude(), step.getMovementMode(), launched(step),
                    (step.getType() == MoveStepType.LAY_MINE) ? step.getMineToLay()
                          : (TRANSPORT_STEPS.contains(step.getType()) || step.getType() == MoveStepType.RAM)
                                && (step.getTarget(path.getGame()) != null)
                          ? step.getTarget(path.getGame()).getId() : Entity.NONE, step.getTargetPosition()))
              .toList();
    }

    /** The craft a LAUNCH or UNDOCK step launches, by bay or collar; null for any other step. */
    private static @Nullable Map<Integer, List<Integer>> launched(MoveStep step) {
        if ((step.getType() != MoveStepType.LAUNCH) && (step.getType() != MoveStepType.UNDOCK)
              || (step.getLaunched() == null)) {
            return null;
        }
        Map<Integer, List<Integer>> launched = new TreeMap<>();
        step.getLaunched().forEach((bay, units) -> launched.put(bay, List.copyOf(units)));
        return launched;
    }

    /** The Mek's stand ({@link GpuStandUp}), computed again only when its path, flag or Get Up changed. */
    private @Nullable GpuStandUp stand(MovementDisplay md, PathKey key, Entity entity) {
        StandKey wanted = new StandKey(entity.getId(), key, entity.isProne(), entity.isHullDown(),
              entity.getWalkMP(), entity.getRunMP(), entity.isCarefulStand(), available(md, MoveCommand.MOVE_GET_UP));
        if (!wanted.equals(standKey)) {
            stand = GpuStandUp.of(entity, md.getPlannedMovement(), wanted.available());
            standKey = wanted;
        }
        return stand;
    }

    /** The ground unit's actions ({@link GpuGroundActions}), computed again only when what they depend on changed. */
    private GpuGroundActions ground(PathKey key, MovePath path, Entity entity) {
        int mines = 1;
        for (MiscMounted mount : entity.getMisc()) {
            if (mount.getType().hasFlag(MiscType.F_MINE)
                  || mount.getType().hasFlag(MiscType.F_VEHICLE_MINE_DISPENSER)) {
                mines = Objects.hash(mines, mount.getUsableShotsLeft(), mount.canFire(), mount.getMineType(),
                      mount.getVibraSetting(), mount.getEmpSetting());
            }
        }
        Game game = source.currentView().game;
        int rules = Objects.hash(game.getPlanetaryConditions().getLight(),
              game.getOptions().booleanOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_EVADE),
              game.getOptions().booleanOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_SKILLED_EVASION),
              entity.isLayingMines(), entity.canFlee());
        GroundKey wanted = new GroundKey(entity.getId(), key, entity.isUsingSearchlight(), mines,
              entity.getCrew().getPiloting(), rules);
        if (!wanted.equals(groundKey)) {
            ground = GpuGroundActions.of(entity, path);
            groundKey = wanted;
        }
        return ground;
    }

    /** The facts of the path, computed again only when it changed. */
    private Facts facts(PathKey key, MovePath path, Entity entity) {
        if (!key.equals(factsKey)) {
            facts = measure(path, entity);
            factsKey = key;
        }
        return facts;
    }

    private Facts measure(MovePath path, Entity entity) {
        List<Step> route = route(path);
        EntityMovementType type = path.getLastStepMovementType();
        boolean moved = !route.isEmpty();
        int budget = type == EntityMovementType.MOVE_WALK
              ? GpuBoardSource.walkMP(entity, path.getFinalCoords(), path.getFinalBoardId())
              : GpuBoardSource.movementMP(entity, type);
        List<SharedUtility.PathRoll> pathRolls = moved ? SharedUtility.getPathRolls(path) : List.of();
        return new Facts(route, moved ? path.getFinalCoords() : null, path.getFinalFacing(), path.getMpUsed(),
              budget, type, MovePathSummary.heat(path),
              MovePathSummary.tmm(path).getValue() + (path.contains(MoveStepType.EVADE) && !entity.isAero()
                    ? entity.getEvasionBonus() : 0), path.isMoveLegal(), warnings(pathRolls),
              rolls(path, entity, pathRolls));
    }

    /**
     * The path's steps after the mode's start steps, banded by movement type and boost use (last as an end step). A
     * carrier's load and unload steps are no route: the dock and the board show them on their own.
     */
    private List<Step> route(MovePath path) {
        List<Step> route = new ArrayList<>();
        int last = path.length() - GpuGroundActions.ends(path) - 1;
        for (int index = base(path); index <= last; index++) {
            MoveStep step = path.getStep(index);
            if (step.getPosition() != null) {
                route.add(drawingStep(step, index == last));
            }
        }
        return List.copyOf(route);
    }

    /** Routes and pinned waypoints use the same engine-supplied position and height. */
    private Step drawingStep(MoveStep step, boolean last) {
        Hex hex = source.currentView().game.getBoard(step.getBoardId()).getHex(step.getPosition());
        EntityMovementMode movement = step.getMovementMode();
        boolean flying = (step.getAltitude() > 0)
              || ((movement.isVTOL() || movement.isWiGE()) && (step.getClearance() > 0));
        // As GpuBoardSource's unitWaypoint places them: an aerospace flies its altitude above the hex. A landing step
        // keeps the airborne sentinel elevation at altitude 0; it sets down on the hex.
        int height = (step.getAltitude() > 0) ? step.getAltitude()
              : (step.getElevation() >= Aero.AERO_EFFECTIVE_ELEVATION) ? 0 : step.getElevation();
        float level = height + ((hex == null) ? 0 : hex.getLevel());
        EntityMovementType type = step.getMovementType(last);
        // Match StepSprite: the movement compiler marks each boosted step, including VTOL jet boosters.
        Band band = switch (type) {
            case MOVE_RUN, MOVE_VTOL_RUN, MOVE_OVER_THRUST ->
                  (step.isUsingMASC() || step.isUsingSupercharger()) ? Band.BOOST : Band.RUN;
            case MOVE_JUMP, MOVE_ILLEGAL -> band(type);
            default -> switch (step.getType()) {
                case BACKWARDS, LATERAL_LEFT_BACKWARDS, LATERAL_RIGHT_BACKWARDS -> Band.BACK;
                default -> band(type);
            };
        };
        return new Step(step.getPosition(), step.getBoardId(), level, step.getFacing(), band, flying);
    }

    /** A movement type's band, grouped as GpuBoardSource.movementMP groups the MP the type uses. */
    static Band band(EntityMovementType type) {
        return switch (type) {
            case MOVE_ILLEGAL -> Band.ILLEGAL;
            case MOVE_JUMP -> Band.JUMP;
            case MOVE_SPRINT, MOVE_VTOL_SPRINT -> Band.SPRINT;
            case MOVE_RUN, MOVE_VTOL_RUN, MOVE_SUBMARINE_RUN, MOVE_OVER_THRUST, MOVE_SKID -> Band.RUN;
            default -> Band.WALK;
        };
    }

    /** The reasons of the piloting rolls the path needs, as the server reports them. */
    private static List<String> warnings(List<SharedUtility.PathRoll> rolls) {
        return rolls.stream().map(roll -> roll.roll().getLastPlainDesc()).distinct().toList();
    }

    /**
     * The path's rolls by hex, in path order: each hex's targets after "PSR" or, for an aerospace unit, "Control". A
     * roll that can't fail shows none; one that can't succeed reads "fails". A maneuver's hex leads with its name and
     * thrust, with or without a roll.
     */
    private static List<Roll> rolls(MovePath path, Entity entity, List<SharedUtility.PathRoll> pathRolls) {
        record Place(Coords coords, int boardId) { }
        Map<Place, List<String>> targets = new LinkedHashMap<>();
        Map<Place, List<String>> endPhase = new LinkedHashMap<>();
        Map<Place, List<Check>> checks = new LinkedHashMap<>();
        for (SharedUtility.PathRoll pathRoll : pathRolls) {
            int value = pathRoll.roll().getValue();
            if (value == TargetRoll.AUTOMATIC_SUCCESS) {
                continue;
            }
            MoveStep step = (pathRoll.step() < 0) ? null : path.getStep(pathRoll.step());
            Coords coords = (step == null) ? entity.getPosition() : step.getPosition();
            if (coords == null) {
                continue;
            }
            int boardId = (step == null) ? entity.getBoardId() : step.getBoardId();
            boolean fails = (value == TargetRoll.IMPOSSIBLE) || (value == TargetRoll.AUTOMATIC_FAIL);
            Place place = new Place(coords, boardId);
            String target = fails ? Messages.getString("GpuBoard.hud.roll.fails") : value + "+";
            Check check = check(pathRoll.roll(), fails);
            switch (pathRoll.kind()) {
                case NORMAL -> targets.computeIfAbsent(place, key -> new ArrayList<>()).add(target);
                case END_PHASE_CONTROL -> endPhase.computeIfAbsent(place, key -> new ArrayList<>()).add(target);
                case STRUCTURE, PILOT -> {
                    String damage = Messages.getString(pathRoll.kind() == SharedUtility.RollKind.STRUCTURE
                          ? "SpaceFlight.structure" : "SpaceFlight.pilot", target);
                    check = new Check(check.reason(), check.modifiers(), check.needs(), damage);
                }
            }
            checks.computeIfAbsent(place, key -> new ArrayList<>()).add(check);
        }
        boolean aero = entity.isAero();
        String key = aero ? "GpuBoard.hud.roll.control" : "GpuBoard.hud.roll.psr";
        String title = Messages.getString(aero ? "GpuBoard.hud.roll.cardControl" : "GpuBoard.hud.roll.cardPsr");
        MoveStep maneuver = null;
        for (MoveStep step : path.getStepVector()) {
            if ((step.getType() == MoveStepType.MANEUVER) && (step.getPosition() != null)) {
                maneuver = step;
                break;
            }
        }
        Place flown = (maneuver == null) ? null : new Place(maneuver.getPosition(), maneuver.getBoardId());
        if (flown != null) {
            checks.putIfAbsent(flown, List.of());
        }
        MoveStep landing = null;
        for (MoveStep step : path.getStepVector()) {
            if (((step.getType() == MoveStepType.LAND) || (step.getType() == MoveStepType.VERTICAL_LAND))
                  && (step.getPosition() != null)) {
                landing = step;
                break;
            }
        }
        Place landed = (landing == null) ? null : new Place(landing.getPosition(), landing.getBoardId());
        if (landed != null) {
            checks.putIfAbsent(landed, List.of());
        }
        List<Roll> rolls = new ArrayList<>(checks.size());
        for (Place place : checks.keySet()) {
            List<String> values = targets.getOrDefault(place, List.of());
            String text = values.isEmpty() ? "" : Messages.getString(key, String.join(", ", values));
            for (Check check : checks.get(place)) {
                if (check.damageCheck() != null) {
                    text = text.isEmpty() ? check.damageCheck() : text + " · " + check.damageCheck();
                }
            }
            if (place.equals(flown)) {
                // The maneuver's plate names it and its thrust, where MegaMek flies it (mock 6)
                String named = Messages.getString("GpuBoard.hud.roll.maneuver",
                      GpuFlightActions.name(maneuver.getManeuverType()), maneuver.getMp());
                text = text.isEmpty() ? named : named + " · " + text;
            }
            if (place.equals(landed)) {
                String named = (landing.getType() == MoveStepType.VERTICAL_LAND) || !(entity instanceof IAero lander)
                      ? Messages.getString("GpuBoard.hud.roll.verticalLand")
                      : Messages.getString("GpuBoard.hud.roll.land", lander.getLandingLength());
                text = text.isEmpty() ? named : named + " · " + text;
            }
            if (endPhase.containsKey(place)) {
                String deferred = Messages.getString("SpaceFlight.control", String.join(", ", endPhase.get(place)));
                text = text.isEmpty() ? deferred : text + "\n" + deferred;
            }
            rolls.add(new Roll(place.coords(), place.boardId(), text, title, checks.get(place)));
        }
        Roll rammed = armedRam(path, entity);
        if (rammed != null) {
            addActionPlate(rolls, rammed);
        }
        return List.copyOf(rolls);
    }

    static @Nullable Roll launchPlate(Coords at, int boardId, GpuFlightActions.Launching launch) {
        List<GpuFlightActions.Rolling> rolling = launch.rolling();
        if (rolling.isEmpty()) {
            return null;
        }
        List<String> rows = rolling.stream().map(r -> r.craft().name() + " #" + r.craft().id() + "\t"
              + Messages.getString("GpuBoard.hud.flight.launch.roll", r.roll().label(), r.roll().odds())).toList();
        Check check = new Check(Messages.getString("GpuBoard.hud.flight.noteLaunchRolls", rows.size()), rows,
              Messages.getString("GpuBoard.hud.roll.launchDamage"));
        return new Roll(at, boardId, Messages.getString("GpuBoard.hud.roll.launch", rows.size()),
              Messages.getString("GpuBoard.hud.roll.cardLaunch"), List.of(check));
    }

    /** One hover card per hex, with the action before any other control rolls there. */
    private static void addActionPlate(List<Roll> rolls, Roll action) {
        for (int i = 0; i < rolls.size(); i++) {
            Roll there = rolls.get(i);
            if (there.coords().equals(action.coords()) && there.boardId() == action.boardId()) {
                rolls.set(i, new Roll(there.coords(), there.boardId(), action.text() + " · " + there.text(),
                      action.title(), Stream.concat(action.checks().stream(), there.checks().stream()).toList()));
                return;
            }
        }
        rolls.add(action);
    }

    /** The plate of the ram the path ends with (its RAM step and target), null without one. */
    private static @Nullable Roll armedRam(MovePath path, Entity entity) {
        MoveStep last = path.getLastStep();
        Game game = entity.getGame();
        if ((game == null) || (last == null) || (last.getType() != MoveStepType.RAM) || (last.getPosition() == null)
              || !(last.getTarget(game) instanceof Entity target) || !(entity instanceof IAero)) {
            return null;
        }
        ToHitData roll = new RamAttackAction(entity.getId(), target.getTargetType(), target.getId(),
              target.getPosition()).toHit(game, path.clone());
        return ramPlate(new RamTarget(GpuFlightActions.ram(entity, path, target, roll), null, roll));
    }

    /** A roll's breakdown: its reason, the base skill and the modifiers that change it, and what it needs. */
    private static Check check(TargetRoll roll, boolean fails) {
        List<String> modifiers = new ArrayList<>();
        boolean first = true;
        for (TargetRollModifier modifier : roll.getModifiers()) {
            if (first || (modifier.value() != 0 && modifier.value() < TargetRoll.AUTOMATIC_FAIL)) {
                modifiers.add(modifier.getDesc() + "\t" + (first ? String.valueOf(modifier.value())
                      : GpuHudKit.signed(modifier.value())));
            }
            first = false;
        }
        String reason = roll.getLastPlainDesc();
        String needs = fails ? Messages.getString("GpuBoard.hud.roll.cardFails")
              : Messages.getString("GpuBoard.hud.roll.cardNeeds", roll.getValue(),
                    (int) Math.round(Compute.oddsAbove(roll.getValue())));
        return new Check(reason == null || reason.isBlank() ? "" : capitalised(reason.strip()), modifiers, needs);
    }

    static String capitalised(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /**
     * The explicit mode's word, also in its refusal toasts; empty for automatic movement and other gears. A vehicle
     * cruises and flanks (TW), and backs up.
     */
    static String label(Mode mode, boolean vehicle) {
        return switch (mode) {
            case WALK -> Messages.getString(vehicle ? "GpuBoard.hud.move.cruise" : "GpuBoard.hud.move.walk");
            case RUN -> Messages.getString(vehicle ? "GpuBoard.hud.move.flank" : "GpuBoard.hud.move.run");
            case JUMP -> Messages.getString("GpuBoard.hud.move.jump");
            case BACK -> Messages.getString(vehicle ? "GpuBoard.hud.dock.backUp" : "GpuBoard.hud.dock.walkBackwards");
            default -> "";
        };
    }

    /** The route's movement as the dock foot and the tip name it; a walking route in an explicit run says so (G10). */
    private static String typeLabel(EntityMovementType type, Mode mode, boolean vehicle) {
        return Messages.getString(switch (band(type)) {
            case WALK, BACK -> (mode == Mode.RUN)
                  ? (vehicle ? "GpuBoard.hud.move.cruiseFlankOnly" : "GpuBoard.hud.move.walkRunOnly")
                  : (vehicle ? "GpuBoard.hud.move.cruise" : "GpuBoard.hud.move.walk");
            case RUN, BOOST -> vehicle ? "GpuBoard.hud.move.flank" : "GpuBoard.hud.move.run";
            case SPRINT -> "GpuBoard.hud.move.sprint";
            case JUMP -> "GpuBoard.hud.move.jump";
            case ILLEGAL -> "GpuBoard.hud.move.illegal";
        });
    }

    /**
     * The planner's envelope, from the last pin and banded for the mode. A new one is searched in the job after this
     * capture; until then the unit's previous one stays.
     */
    private Map<Coords, Band> plannedEnvelope(MovementDisplay md, PathKey key, Entity entity, Mode mode) {
        if (!envelopeKey(md, key).equals(envelopeKey)) {
            requestSearch();
        }
        return bands(envelope, entity, mode);
    }

    private EnvelopeKey envelopeKey(MovementDisplay md, PathKey key) {
        return new EnvelopeKey(key.gear(), key.steps().subList(0, anchor(md.getPlannedMovement())));
    }

    /**
     * An envelope banded as the board's envelope is (MovementEnvelopeSpriteHandler.bands with the unit's walk, run
     * and jump MP); an explicit walk shows its band only and an explicit run its whole reach as the run band (G1).
     */
    private Map<Coords, Band> bands(MovementDisplay.Envelope searched, Entity entity, Mode mode) {
        if ((searched != bandsSource) || (mode != bandsMode)) {
            Map<Coords, Band> banded = new HashMap<>();
            if (searched.entityId() == entity.getId()) {
                int walk = GpuBoardSource.walkMP(entity, entity.getPosition(), entity.getBoardId());
                MovementEnvelopeSpriteHandler.bands(searched.mp(), walk, Math.max(walk, entity.getRunMP()),
                      entity.getAnyTypeMaxJumpMP(), searched.gear()).forEach((coords, swing) -> {
                    Band band = Band.valueOf(swing.name());
                    Band shown = switch (mode) {
                        case WALK -> (band == Band.WALK) ? band : null;
                        case RUN -> (band == Band.SPRINT) ? null : Band.RUN;
                        default -> band;
                    };
                    if (shown != null) {
                        banded.put(coords, shown);
                    }
                });
            }
            bandsSource = searched;
            bandsMode = mode;
            bands = Map.copyOf(banded);
        }
        return bands;
    }

    /**
     * G3: the route a click on the hovered hex would plot, while nothing is plotted. Ordinary hexes use the shown
     * envelope; explicit building floors need their own legality check. Searched in the job after this capture;
     * retain the previous ordinary-hex route while waiting, but never show a preview for a different floor.
     */
    private List<Step> hover(MovementDisplay md, PathKey key, @Nullable Coords hex, @Nullable Integer elevation,
          Map<Coords, Band> reach) {
        MovePath path = md.getPlannedMovement();
        if ((hex == null) || (elevation == null && (!reach.containsKey(hex) || hex.equals(position(path, anchor(path)))))
              || path.contains(MoveStepType.JUMP_MEK_MECHANICAL_BOOSTER)) {
            hoverWanted = null;
            return List.of();
        }
        HoverKey wanted = new HoverKey(hex, elevation, key, landMode);
        if (wanted.equals(hoverKey)) {
            return hoverRoute;
        }
        hoverWanted = wanted;
        requestSearch();
        return ((hoverKey != null) && elevation == null && hoverKey.elevation() == null
              && hoverKey.plan().equals(key) && (hoverKey.mode() == landMode)) ? hoverRoute
              : List.of();
    }

    private void requestSearch() {
        if (!searchPending) {
            searchPending = true;
            SwingUtilities.invokeLater(this::search);
        }
    }

    /**
     * EDT, in its own event after a capture (rule 9): the envelope from the last pin, then the hover route, and a
     * republish. Never inside a dialog's nested loop (B.1 rule 4), and only for the plan the capture saw.
     */
    private void search() {
        searchPending = false;
        MovementDisplay md = display;
        Entity entity = acting(md);
        if ((entity == null) || (entity.getId() != entityId) || !source.acceptsInput()) {
            return;
        }
        if (!planner(md, entity)) {
            if (flies(entity) && searchRams(md, entity)) {
                source.refresh();
            }
            return;
        }
        boolean changed = searchEnvelope(md);
        changed |= searchAttacks(md, entity);
        HoverKey wanted = hoverWanted;
        if ((wanted != null) && !wanted.equals(hoverKey) && wanted.plan().equals(key(md))
              && (wanted.mode() == landMode)) {
            // Key first, so a search that fails is not repeated for the same hex.
            hoverKey = wanted;
            hoverRoute = List.of();
            hoverRoute = hoverRoute(md, wanted.hex(), wanted.elevation());
            changed = true;
        }
        if (changed) {
            source.refresh();
        }
    }

    /**
     * Searches the envelope from the last pin (MovementDisplay.computeMovementEnvelope with the steps up to it) unless
     * the current one is from there; true when it searched.
     */
    private boolean searchEnvelope(MovementDisplay md) {
        MovePath path = md.getPlannedMovement();
        EnvelopeKey wanted = envelopeKey(md, key(md));
        if (wanted.equals(envelopeKey)) {
            return false;
        }
        // Key first, so a search that fails is not repeated for the same start.
        envelopeKey = wanted;
        envelope = MovementDisplay.Envelope.NONE;
        MovePath start = path.clone();
        while (start.length() > anchor(path)) {
            // Only the plan's own steps after the last pin are removed.
            start.removeLastStep();
        }
        md.computeMovementEnvelope(start);
        MovementDisplay.Envelope searched = md.getLastEnvelope();
        if ((searched.entityId() == entityId) && (searched.gear() == wanted.gear())) {
            envelope = searched;
        }
        return true;
    }

    /** The route a click on the hex would plot now, without plotting it; empty when the plan would refuse it. */
    private List<Step> hoverRoute(MovementDisplay md, Coords hex, @Nullable Integer elevation) {
        MovePath plotted = md.getPlannedMovement().clone();
        if (plotted.getFinalBoardId() != source.currentView().getBoardId()) {
            return List.of();
        }
        if (elevation != null) {
            plotted = plotted.findPathToElevation(hex, approach(md), elevation);
            if (plotted == null) {
                return List.of();
            }
        } else {
            // The click's search in the walk, jump and back-up gears (MovementDisplay.currentMove).
            plotted.findPathTo(hex, approach(md));
        }
        plotted.clipToPossible();
        return (hex.equals(plotted.getFinalCoords()) && allowed(mode(md), plotted.getLastStepMovementType()))
              ? route(plotted) : List.of();
    }

    private static MoveStepType approach(MovementDisplay md) {
        return md.getGear() == MovementDisplay.GEAR_BACKUP ? MoveStepType.BACKWARDS : MoveStepType.FORWARDS;
    }

    private static void toast(MovementDisplay md, String key, Object... args) {
        toast(md, ToastLevel.WARNING, key, args);
    }

    private static void toast(MovementDisplay md, ToastLevel level, String key, Object... args) {
        if (md.getClientGUI() instanceof ClientGUI gui) {
            gui.addToast(level, (args.length == 0) ? Messages.getString(key) : Messages.getString(key, args));
        }
    }
}
