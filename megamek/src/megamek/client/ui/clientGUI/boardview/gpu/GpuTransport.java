/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.MoveStepType;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.units.AirborneDismountRules;
import megamek.common.units.CraneRules;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.EntityWeightClass;
import megamek.common.units.MobileStructure;
import megamek.common.units.Terrains;

/**
 * A ground carrier's passengers in the movement plan (TW p. 223): the units aboard and whether the plan unloads each,
 * the friendly units that can board where the route ends, and those farther off it can drive to and then load.
 * MegaMek's rules apply as its Load and Unload commands apply them (MovementDisplay): a path loads or unloads, never
 * both, and nothing follows. {@code pick} is the hex choice of a unit set down beside the carrier, null while none is
 * open.
 */
record GpuTransport(List<Cargo> cargo, List<Rider> riders, List<Rider> reachable, @Nullable Pick pick) {
    /** A carrier with no one aboard and no one to board. */
    static final GpuTransport NONE = new GpuTransport(List.of(), List.of(), List.of(), null);

    /**
     * A unit aboard. {@code beside}: it leaves into a hex next to the carrier, which the player picks (a unit other
     * than infantry, or any unit of a large support vehicle); else it leaves into the carrier's hex. {@code planned}:
     * the path unloads it, into {@code to} (null: the carrier's hex). {@code why}: why it can't leave now, null when
     * it can or already does.
     */
    record Cargo(int id, String name, boolean beside, boolean planned, @Nullable Coords to, @Nullable String why) {
        boolean able() {
            return why == null;
        }
    }

    /** A friendly unit that can board, standing at {@code at}; {@code planned}: the path loads it. */
    record Rider(int id, String name, Coords at, int boardId, boolean planned) { }

    /**
     * The hex choice of the unit {@code unitId} set down beside the carrier: the {@code open} hexes it may take and,
     * of the others around the carrier, why each is {@code blocked}.
     */
    record Pick(int unitId, String name, int boardId, List<Coords> open, Map<Coords, String> blocked) {
        Pick {
            open = List.copyOf(open);
            blocked = Map.copyOf(blocked);
        }
    }

    GpuTransport {
        cargo = List.copyOf(cargo);
        riders = List.copyOf(riders);
        reachable = List.copyOf(reachable);
    }

    /** Whether the dock shows the carrier's rows: someone is aboard or can board where the route ends. */
    boolean shows() {
        return !cargo.isEmpty() || !riders.isEmpty();
    }

    /** The units the path unloads. */
    int unloads() {
        return (int) cargo.stream().filter(Cargo::planned).count();
    }

    /** The units the path loads. */
    int loads() {
        return (int) riders.stream().filter(Rider::planned).count();
    }

    /** Whether the path loads or unloads anyone: a move to confirm even without a route. */
    boolean planned() {
        return (unloads() > 0) || (loads() > 0);
    }

    /**
     * The passengers of {@code carrier} as {@code path} plans its move, or null for a unit the plan doesn't load or
     * unload for: an aerospace unit or a mobile structure (MegaMek's own commands handle them), or one not on the
     * board. {@code reach} holds the hexes the carrier can still reach, where a ringed unit may be loaded;
     * {@code picking} is the unit whose hex choice is open, or {@link Entity#NONE}.
     */
    static @Nullable GpuTransport of(Entity carrier, MovePath path, Set<Coords> reach, int picking) {
        Game game = carrier.getGame();
        Coords end = path.getFinalCoords();
        int boardId = path.getFinalBoardId();
        if ((game == null) || carrier.isAero() || (carrier instanceof MobileStructure) || !carrier.isDeployed()
              || (end == null) || !game.hasBoardLocation(end, boardId)) {
            return null;
        }
        boolean loads = path.contains(MoveStepType.LOAD);
        boolean unloads = path.contains(MoveStepType.UNLOAD);
        Hex hex = game.getHex(end, boardId);
        boolean airborne = airborne(carrier, path);
        List<Entity> unloadable = carrier.getUnloadableUnits();
        Pick pick = null;
        List<Cargo> cargo = new ArrayList<>();
        for (Entity unit : carrier.getLoadedUnits()) {
            MoveStep step = step(path, MoveStepType.UNLOAD, unit.getId());
            boolean beside = !airborne && beside(carrier, unit);
            String why = null;
            List<Coords> open = List.of();
            if (step == null) {
                if (!unloadable.contains(unit)) {
                    why = why(unit.wasLoadedThisTurn() ? "boarded" : "held");
                } else if (loads) {
                    why = why("loading");
                } else if (airborne && !AirborneDismountRules.canDismountFromAirborneCarrier(game, carrier, unit)) {
                    why = why("airborne");
                } else if (beside) {
                    open = positions(carrier, path, unit);
                    why = open.isEmpty() ? why("noRoom") : null;
                } else if (!airborne && !unit.isElevationValid(path.getFinalElevation(), hex)
                      && (unit.getJumpMP() <= 0)) {
                    why = why("height");
                } else if (path.clone().addStep(MoveStepType.UNLOAD, unit).getLastStepMovementType()
                      == EntityMovementType.MOVE_ILLEGAL) {
                    why = why("here");
                }
            }
            if ((unit.getId() == picking) && (step == null) && (why == null) && beside) {
                pick = pick(carrier, path, unit, open);
            }
            cargo.add(new Cargo(unit.getId(), unit.getShortName(), beside, step != null,
                  step == null ? null : step.getTargetPosition(), why));
        }
        List<Rider> riders = new ArrayList<>();
        List<Rider> reachable = new ArrayList<>();
        Set<Integer> planned = new HashSet<>();
        for (MoveStep step : path.getStepVector()) {
            if ((step.getType() == MoveStepType.LOAD) && (step.getTarget(game) instanceof Entity rider)) {
                planned.add(rider.getId());
                riders.add(new Rider(rider.getId(), rider.getShortName(), rider.getPosition(), rider.getBoardId(),
                      true));
            }
        }
        if (!unloads && boards(carrier)) {
            List<Coords> loadable = Compute.getLoadableCoords(carrier, end, boardId);
            for (Coords coords : loadable) {
                for (Entity other : game.getEntitiesVector(coords, boardId)) {
                    if (!planned.contains(other.getId()) && rides(carrier, other)
                          && carrier.canLoad(other, true, path.getFinalElevation())) {
                        riders.add(new Rider(other.getId(), other.getShortName(), coords, boardId, false));
                    }
                }
            }
            // A carrier that loads from its own hex drives to a unit farther off; one loading from around it is left
            // to the hexes around its route's end.
            if ((loadable.size() == 1) && loadable.getFirst().equals(end)) {
                for (Entity other : game.getEntitiesVector()) {
                    Coords at = other.getPosition();
                    if ((at != null) && (other.getBoardId() == boardId) && reach.contains(at) && !at.equals(end)
                          && !planned.contains(other.getId()) && rides(carrier, other)
                          && carrier.canLoad(other, false)) {
                        reachable.add(new Rider(other.getId(), other.getShortName(), at, boardId, false));
                    }
                }
            }
        }
        return new GpuTransport(cargo, riders, reachable, pick);
    }

    /** The path's {@code type} step (LOAD or UNLOAD) of the unit {@code id}, or null. */
    static @Nullable MoveStep step(MovePath path, MoveStepType type, int id) {
        for (MoveStep step : path.getStepVector()) {
            if ((step.getType() == type) && (step.getTarget(path.getGame()) instanceof Entity target)
                  && (target.getId() == id)) {
                return step;
            }
        }
        return null;
    }

    /**
     * Whether the unit leaves into a hex beside the carrier, as MegaMek's Unload decides: a unit other than infantry,
     * or any unit of a large support vehicle or a carrier in a train. Infantry leave into the carrier's hex.
     */
    static boolean beside(Entity carrier, Entity unit) {
        return !unit.isInfantry()
              || carrier.isSupportVehicle() && (carrier.getWeightClass() == EntityWeightClass.WEIGHT_LARGE_SUPPORT)
              || !carrier.getAllTowedUnits().isEmpty() || (carrier.getTowedBy() != Entity.NONE);
    }

    /** Whether the carrier is still in the air where the path ends, so units leave it into its own hex. */
    static boolean airborne(Entity carrier, MovePath path) {
        Hex hex = carrier.getGame().getHex(path.getFinalCoords(), path.getFinalBoardId());
        return AirborneDismountRules.isCarrierAirborne(carrier, hex, path.getFinalElevation());
    }

    /** Whether the carrier can take anyone aboard now: it has MP (MovementDisplay.updateLoadButton). */
    private static boolean boards(Entity carrier) {
        return carrier.getWalkMP() > 0;
    }

    /** Whether {@code other} may board the carrier this turn, its height aside. */
    private static boolean rides(Entity carrier, Entity other) {
        return (other.getId() != carrier.getId()) && other.isDeployed() && !carrier.canTow(other.getId())
              && other.isLoadableThisTurn() && !CraneRules.mustBoardByCrane(carrier, other);
    }

    /**
     * The hexes the unit may be set down in around the route's end, as MovementDisplay.unloadPositions finds them:
     * the hexes next to the carrier (its own too while it flies) that the unit may enter and stand in, within two
     * levels of the carrier's height unless the unit jumps or flies, and not held by the carrier's train. The height
     * is the carrier's own above sea level (MegaMek compares the hex's level with its elevation above the ground).
     */
    static List<Coords> positions(Entity carrier, MovePath path, Entity unit) {
        Game game = carrier.getGame();
        int boardId = path.getFinalBoardId();
        int height = height(game, path);
        Set<Coords> taken = taken(path, unit);
        List<Coords> open = new ArrayList<>();
        for (Coords coords : ring(carrier, path)) {
            if (!taken.contains(coords) && Compute.isAcceptableUnloadPosition(coords, boardId, unit, game, height)) {
                open.add(coords);
            }
        }
        return open;
    }

    /**
     * The hexes the path already sets another unit down in that {@code unit} can't share: MegaMek's stacking check
     * sees only the units on the board, so two vehicles set down in one hex would pass it. Infantry stack freely.
     */
    private static Set<Coords> taken(MovePath path, Entity unit) {
        Set<Coords> taken = new HashSet<>();
        if (unit.isInfantry()) {
            return taken;
        }
        for (MoveStep step : path.getStepVector()) {
            if ((step.getType() == MoveStepType.UNLOAD) && (step.getTargetPosition() != null)
                  && (step.getTarget(path.getGame()) instanceof Entity other) && (other.getId() != unit.getId())
                  && !other.isInfantry()) {
                taken.add(step.getTargetPosition());
            }
        }
        return taken;
    }

    /** The pick of {@code unit}: its {@code open} hexes and why each other hex around the carrier is blocked. */
    private static Pick pick(Entity carrier, MovePath path, Entity unit, List<Coords> open) {
        Game game = carrier.getGame();
        int boardId = path.getFinalBoardId();
        int height = height(game, path);
        Map<Coords, String> blocked = new LinkedHashMap<>();
        Set<Coords> train = train(carrier);
        Set<Coords> taken = taken(path, unit);
        for (Coords coords : path.getFinalCoords().allAdjacent()) {
            Hex hex = game.getHex(coords, boardId);
            if ((hex == null) || open.contains(coords)) {
                continue;
            }
            String why;
            if (train.contains(coords)) {
                why = "train";
            } else if (unit.isLocationProhibited(coords, boardId, unit.getElevation())) {
                why = hex.terrainLevel(Terrains.WATER) > 0 ? "water"
                      : hex.containsTerrain(Terrains.BUILDING) ? "building"
                      : hex.containsTerrain(Terrains.WOODS) || hex.containsTerrain(Terrains.JUNGLE) ? "woods"
                      : "terrain";
            } else if (taken.contains(coords)
                  || (Compute.stackingViolation(game, unit.getId(), coords, unit.climbMode()) != null)) {
                why = "full";
            } else if (Math.abs(hex.getLevel() - height) >= 3) {
                why = "steep";
            } else {
                why = "terrain";
            }
            blocked.put(coords, Messages.getString("GpuBoard.hud.transport.blocked." + why));
        }
        return new Pick(unit.getId(), unit.getShortName(), boardId, open, blocked);
    }

    /** The hexes a unit leaving the carrier may be set down in, before the unit's own limits. */
    private static List<Coords> ring(Entity carrier, MovePath path) {
        Coords end = path.getFinalCoords();
        List<Coords> ring = new ArrayList<>();
        if (path.getFinalElevation() > 0) {
            ring.add(end);
        }
        ring.addAll(end.allAdjacent());
        ring.removeAll(train(carrier));
        return ring;
    }

    /** The hexes the carrier's train (the units it tows, or its tractor and that one's) stands in. */
    private static Set<Coords> train(Entity carrier) {
        Game game = carrier.getGame();
        Set<Coords> train = new HashSet<>();
        Entity tractor = (carrier.getTractor() != Entity.NONE) ? game.getEntity(carrier.getTractor()) : null;
        Entity head = (tractor != null) ? tractor : (carrier.getTowing() != Entity.NONE) ? carrier : null;
        if (head == null) {
            return train;
        }
        if ((head != carrier) && (head.getPosition() != null)) {
            train.add(head.getPosition());
        }
        for (int id : head.getAllTowedUnits()) {
            Entity towed = game.getEntity(id);
            if ((towed != null) && (towed.getId() != carrier.getId()) && (towed.getPosition() != null)) {
                train.add(towed.getPosition());
            }
        }
        return train;
    }

    /** The carrier's height above sea level where the path ends. */
    private static int height(Game game, MovePath path) {
        Hex hex = game.getHex(path.getFinalCoords(), path.getFinalBoardId());
        return ((hex == null) ? 0 : hex.getLevel()) + path.getFinalElevation();
    }

    private static String why(String key) {
        return Messages.getString("GpuBoard.hud.transport.why." + key);
    }
}
