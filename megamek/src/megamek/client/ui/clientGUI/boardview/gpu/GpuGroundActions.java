/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.common.battleArmor.BattleArmor;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.MiscMounted;
import megamek.common.equipment.MiscType;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.Mek;
import megamek.common.units.Tank;

/**
 * What a ground unit may do with its move besides moving (the movement dock's actions row): evade (TacOps), switch its
 * searchlight at night, lay a mine (TO:AR p. 325) and flee the battle from its flee zone. Evade, the searchlight and
 * the mine are steps at the route's end, after it and before a carrier's loads and unloads ({@link #rank}).
 * {@code evade} is null where the game's rules give the unit no evading (the option is off, it is no Mek or
 * vehicle); {@code light} null without a searchlight to use (by day, or none carried); {@code mines} the mines it
 * carries, empty for most units, with {@code mineWhy} saying why it can't lay one now (null when it can); {@code flee}
 * null while it can't leave the battle where the plan ends.
 */
record GpuGroundActions(@Nullable Evade evade, @Nullable Light light, List<Mine> mines, @Nullable String mineWhy,
      @Nullable Flee flee) {

    static final GpuGroundActions NONE = new GpuGroundActions(null, null, List.of(), null, null);

    GpuGroundActions {
        mines = List.copyOf(mines);
    }

    /**
     * Evading: {@code planned} in the path, the {@code bonus} attackers add, the {@code heat} it adds (a Mek's 2,
     * without a working supercooled myomer system) and {@code why} it can't now, null when it can.
     */
    record Evade(boolean planned, int bonus, int heat, @Nullable String why) { }

    /** The searchlight: {@code on} once the move ends, {@code planned} the path switches it. */
    record Light(boolean on, boolean planned) { }

    /**
     * The mines of one type the unit carries, across all its dispensers: the {@code index} of the one laid from (the
     * path's, else the first with mines left), its {@link MiscMounted} mine {@code type}, the mines {@code left} in all
     * of them and the {@code setting}, the least tonnage a vibrabomb or an EMP mine goes off under; {@code planned}:
     * the path lays it.
     */
    record Mine(int index, int type, int left, int setting, boolean planned) {
        /** Whether it is set to a tonnage before it is laid: a vibrabomb or an EMP mine. */
        boolean set() {
            return type == MiscMounted.MINE_VIBRABOMB || type == MiscMounted.MINE_EMP;
        }

        String name() {
            return Messages.getString("GpuBoard.hud.ground.mine.type" + type);
        }
    }

    /**
     * Fleeing: the unit leaves the battle from {@code coords}, the route's end or its own hex, across {@code edge}
     * (null for a flee zone not on the map's edge).
     */
    record Flee(Coords coords, int boardId, @Nullable GpuFlight.Edge edge) { }

    /** The least and greatest tonnage a vibrabomb or an EMP mine may be set to, and its steps. */
    static final int LEAST_SETTING = 10;
    static final int MOST_SETTING = 200;
    static final int SETTING_STEP = 5;

    boolean shows() {
        return (evade != null) || (light != null) || !mines.isEmpty();
    }

    /** Whether the path evades, switches the searchlight or lays a mine. */
    boolean planned() {
        return (evade != null) && evade.planned() || (light != null) && light.planned() || (laying() != null);
    }

    /** The mine the path lays, null for none. */
    @Nullable Mine laying() {
        return mines.stream().filter(Mine::planned).findFirst().orElse(null);
    }

    /** The mines left to lay, of every type. */
    int minesLeft() {
        return mines.stream().mapToInt(Mine::left).sum();
    }

    static GpuGroundActions of(Entity entity, MovePath path) {
        Game game = entity.getGame();
        if ((game == null) || entity.isAero()) {
            return NONE;
        }
        MovePath bare = bare(path);
        Evade evade = evade(entity, path, bare, game);
        boolean night = game.getPlanetaryConditions().getLight().isDuskOrFullMoonOrMoonlessOrPitchBack();
        Light light = night && entity.hasSearchlight() && (entity.getPosition() != null)
              ? new Light(entity.isUsingSearchlight() != path.contains(MoveStepType.SEARCHLIGHT),
              path.contains(MoveStepType.SEARCHLIGHT)) : null;
        MoveStep laid = path.getStepVector().stream().filter(step -> step.getType() == MoveStepType.LAY_MINE)
              .findFirst().orElse(null);
        int layingIndex = (laid != null) ? laid.getMineToLay() : -1;
        // A unit's dispensers of one type are one choice: where each is mounted matters only for damage
        Map<Integer, List<MiscMounted>> byType = new LinkedHashMap<>();
        for (MiscMounted mount : entity.getMisc()) {
            if ((mount.getType().hasFlag(MiscType.F_MINE) || mount.getType().hasFlag(MiscType.F_VEHICLE_MINE_DISPENSER))
                  && mount.canFire()) {
                byType.computeIfAbsent(mount.getMineType(), type -> new ArrayList<>()).add(mount);
            }
        }
        List<Mine> mines = new ArrayList<>();
        for (Map.Entry<Integer, List<MiscMounted>> group : byType.entrySet()) {
            List<MiscMounted> mounts = group.getValue();
            MiscMounted used = mounts.stream().filter(mount -> entity.getEquipmentNum(mount) == layingIndex)
                  .findFirst().orElse(mounts.stream().filter(mount -> mount.getUsableShotsLeft() > 0).findFirst()
                        .orElse(mounts.getFirst()));
            int setting = (group.getKey() == MiscMounted.MINE_EMP) ? used.getEmpSetting() : used.getVibraSetting();
            int index = entity.getEquipmentNum(used);
            mines.add(new Mine(index, group.getKey(), mounts.stream().mapToInt(MiscMounted::getUsableShotsLeft).sum(),
                  setting, index == layingIndex));
        }
        String mineWhy = mines.isEmpty() || (laid != null) ? null : mineWhy(entity, path, bare, mines.getFirst());
        return new GpuGroundActions(evade, light, mines, mineWhy, flee(entity, path, bare, game));
    }

    private static @Nullable Evade evade(Entity entity, MovePath path, MovePath bare, Game game) {
        if (!game.getOptions().booleanOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_EVADE)
              || !((entity instanceof Mek) || (entity instanceof Tank))) {
            return null;
        }
        boolean planned = path.contains(MoveStepType.EVADE);
        int heat = (entity instanceof Mek) && !entity.hasWorkingSCM() ? 2 : 0;
        return new Evade(planned, bonus(entity, path.getFinalProne()), heat, planned ? null : evadeWhy(bare));
    }

    /** Why the path can't evade, null when it can: MegaMek's Evade is out after a jump or a sprint. */
    static @Nullable String evadeWhy(MovePath bare) {
        EntityMovementType type = bare.getLastStepMovementType();
        if (type == EntityMovementType.MOVE_JUMP) {
            return Messages.getString("GpuBoard.hud.ground.evadeJump");
        } else if (type == EntityMovementType.MOVE_SPRINT) {
            return Messages.getString("GpuBoard.hud.ground.evadeSprint");
        }
        MovePath evading = bare.clone().addStep(MoveStepType.EVADE);
        return (evading.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL)
              ? Messages.getString("GpuBoard.hud.ground.notHere") : null;
    }

    /** The bonus attackers add against a ground unit that evades (Entity.getEvasionBonus), where its move ends. */
    private static int bonus(Entity entity, boolean prone) {
        if (prone) {
            return 0;
        } else if (!entity.getGame().getOptions()
              .booleanOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_SKILLED_EVASION)) {
            return 1;
        }
        int piloting = entity.getCrew().getPiloting();
        return (piloting < 2) ? 3 : (piloting < 4) ? 2 : (piloting < 6) ? 1 : 0;
    }

    private static @Nullable String mineWhy(Entity entity, MovePath path, MovePath bare, Mine mine) {
        if (!entity.canLayMine()) {
            return Messages.getString("GpuBoard.hud.ground.mineBusy");
        } else if (path.contains(MoveStepType.LOAD) || path.contains(MoveStepType.UNLOAD)) {
            return Messages.getString("GpuBoard.hud.ground.mineCarrying");
        }
        MovePath laying = bare.clone();
        for (MoveStep step : path.getStepVector().subList(bare.length(), path.length())) {
            if ((step.getType() == MoveStepType.EVADE) || (step.getType() == MoveStepType.SEARCHLIGHT)) {
                laying.addStep(step.getType());
            }
        }
        laying.addStep(MoveStepType.LAY_MINE, mine.index());
        if (laying.getLastStepMovementType() != EntityMovementType.MOVE_ILLEGAL) {
            return null;
        }
        return Messages.getString((entity instanceof BattleArmor) ? "GpuBoard.hud.ground.mineBattleArmor"
              : "GpuBoard.hud.ground.notHere");
    }

    /**
     * Fleeing where the plan ends, as MegaMek's Flee allows it: from the unit's own hex before it moves, or from the
     * route's end while MP are left and the route is legal. Null where it can't.
     */
    private static @Nullable Flee flee(Entity entity, MovePath path, MovePath bare, Game game) {
        Coords at;
        int boardId;
        if (bare.length() == 0) {
            if ((entity.getPosition() == null) || !entity.canFlee()) {
                return null;
            }
            at = entity.getPosition();
            boardId = entity.getBoardId();
        } else {
            if ((bare.getMpUsed() >= bare.getMaxMP())
                  || (path.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL)
                  || (bare.getFinalCoords() == null) || !game.canFleeFrom(entity, bare.getFinalCoords())) {
                return null;
            }
            at = bare.getFinalCoords();
            boardId = bare.getFinalBoardId();
        }
        return new Flee(at, boardId, edge(game.getBoard(boardId), at));
    }

    /** The map edge a hex lies on, null for one inside the map. */
    static @Nullable GpuFlight.Edge edge(@Nullable Board board, Coords at) {
        if (board == null) {
            return null;
        } else if (at.getY() == 0) {
            return GpuFlight.Edge.NORTH;
        } else if (at.getY() == board.getHeight() - 1) {
            return GpuFlight.Edge.SOUTH;
        } else if (at.getX() == 0) {
            return GpuFlight.Edge.WEST;
        } else if (at.getX() == board.getWidth() - 1) {
            return GpuFlight.Edge.EAST;
        }
        return null;
    }

    // ------------------------------------------------------------------ the route's end steps

    /**
     * The order of the steps that end a ground path after its route: evading, the searchlight, the mine, then a
     * carrier's loads and unloads, which nothing else may follow. -1 for any other step.
     */
    static int rank(MoveStepType type) {
        return switch (type) {
            case EVADE -> 0;
            case SEARCHLIGHT -> 1;
            case LAY_MINE -> 2;
            case LOAD, UNLOAD -> 3;
            default -> -1;
        };
    }

    /**
     * The end steps the path ends with ({@link #rank}). An aerospace unit's evading is part of its flight, so only its
     * loads and unloads count.
     */
    static int ends(MovePath path) {
        boolean aero = path.getEntity().isAero();
        int count = 0;
        while (count < path.length()) {
            int rank = rank(path.getStep(path.length() - 1 - count).getType());
            if ((rank < 0) || aero && (rank < 3)) {
                break;
            }
            count++;
        }
        return count;
    }

    /** The path's end steps, in the plan's order. */
    static List<MoveStep> endSteps(MovePath path) {
        return path.getStepVector().subList(path.length() - ends(path), path.length()).stream()
              .sorted(Comparator.comparingInt(step -> rank(step.getType()))).toList();
    }

    /** The path without its end steps. */
    static MovePath bare(MovePath path) {
        MovePath bare = path.clone();
        for (int i = ends(path); i > 0; i--) {
            bare.removeLastStep();
        }
        return bare;
    }
}
