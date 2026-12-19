/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.common.TargetRollModifier;
import megamek.common.compute.Compute;
import megamek.common.enums.MoveStepType;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.PilotingRollData;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import megamek.common.units.Mek;

/**
 * A Mek down at the start of its move, prone or hull down, and its stand in the plan (TW p. 54; TO:AR careful stand).
 * {@code rise}: it is hull down, so it rises rather than stands up. {@code planned}: the path holds its stand step
 * (MegaMek's pathfinder adds one to a route plotted while down). {@code careful}: the stand is (or would be) a careful
 * stand. {@code normal} and {@code carefulRoll} are the two ways to stand, the second null unless TacOps careful
 * standing is on and the unit has more than 2 walk MP. {@code retry}: a failed normal stand leaves the unit its turn
 * with the MP left to try again (MovePathHandler: unless falls end movement). {@code why} says why it can't stand
 * now, null when it can or already does. {@code immobile}: it can't move at all, not even turn in place.
 */
record GpuStandUp(boolean rise, boolean planned, boolean careful, Roll normal, @Nullable Roll carefulRoll,
      boolean retry, @Nullable String why, boolean immobile) {
    /**
     * One way to stand: its MP, its piloting roll's target ({@link TargetRoll#AUTOMATIC_SUCCESS} for none, as a quad
     * with all its legs stands) and the roll's modifiers, one line each.
     */
    record Roll(int mp, int target, List<String> modifiers) {
        Roll {
            modifiers = List.copyOf(modifiers);
        }

        /** Whether it takes a roll at all. */
        boolean rolls() {
            return target != TargetRoll.AUTOMATIC_SUCCESS && target != TargetRoll.CHECK_FALSE;
        }

        /** The odds of the roll in whole percent, 100 without one. */
        int odds() {
            return rolls() ? (int) Math.round(Compute.oddsAbove(target)) : 100;
        }

        /** "7+", or "no roll". */
        String label() {
            return rolls() ? target + "+" : Messages.getString("GpuBoard.hud.stand.noRoll");
        }
    }

    /** The way to stand the plan uses: careful when chosen and offered. */
    Roll chosen() {
        return careful && carefulRoll != null ? carefulRoll : normal;
    }

    /** Whether the unit can stand now, or already does in the plan. */
    boolean able() {
        return why == null;
    }

    String blockedKey() {
        return immobile ? "GpuBoard.hud.stand.noteStill" : "GpuBoard.hud.stand.noteBlocked";
    }

    /**
     * The stand of {@code entity} as {@code path} plans it, or null while it is not a Mek down. {@code available}:
     * MegaMek's Get Up command is enabled (it is not while the path already stands).
     */
    static @Nullable GpuStandUp of(Entity entity, MovePath path, boolean available) {
        if (!(entity instanceof Mek mek) || GpuMovePlan.Traits.vehicle(entity)
              || !entity.isProne() && !entity.isHullDown()) {
            return null;
        }
        int at = index(path);
        boolean planned = at >= 0;
        boolean wasCareful = entity.isCarefulStand();
        Game game = entity.getGame();
        boolean offered = game != null
              && game.getOptions().booleanOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_TAC_OPS_CAREFUL_STAND)
              && entity.getWalkMP() > 2;
        MovePath before = path.clone();
        while (before.length() > (planned ? at : path.length())) {
            before.removeLastStep();
        }
        // The careful stand's -2 follows the entity's flag (Entity.getBasePilotingRoll): each roll is read with it
        // set as that stand would have it, then the flag is restored.
        Roll normal;
        Roll careful = null;
        boolean legal;
        try {
            entity.setCarefulStand(false);
            MovePath stood = before.clone().addStep(MoveStepType.GET_UP);
            legal = stood.isMoveLegal();
            normal = roll(entity, before, stood);
            if (offered) {
                entity.setCarefulStand(true);
                careful = roll(entity, before, before.clone().addStep(MoveStepType.CAREFUL_STAND));
            }
        } finally {
            entity.setCarefulStand(wasCareful);
        }
        boolean chosenCareful = planned ? path.getStep(at).getType() == MoveStepType.CAREFUL_STAND
              : offered && wasCareful;
        boolean fallsEnd = game != null
              && game.getOptions().booleanOption(OptionsConstants.ADVANCED_GROUND_MOVEMENT_FALLS_END_MOVEMENT);
        String why = planned ? null : why(mek, available, legal, normal);
        // A failed careful stand ends the move (MovePathHandler); a normal one only with the option, or no MP left.
        return new GpuStandUp(entity.isHullDown() && !entity.isProne(), planned, chosenCareful, normal, careful,
              !fallsEnd && !chosenCareful && normal.mp() < entity.getRunMP(), why, entity.isImmobile());
    }

    /** The index of the path's stand step, or -1. */
    static int index(MovePath path) {
        for (int i = 0; i < path.length(); i++) {
            MoveStepType type = path.getStep(i).getType();
            if (type == MoveStepType.GET_UP || type == MoveStepType.CAREFUL_STAND) {
                return i;
            }
        }
        return -1;
    }

    private static Roll roll(Entity entity, MovePath before, MovePath stood) {
        MoveStep step = stood.getLastStep();
        PilotingRollData roll = entity.checkGetUp(step, stood.getLastStepMovementType());
        List<String> lines = new ArrayList<>();
        if (roll.needsRoll()) {
            boolean first = true;
            for (TargetRollModifier modifier : roll.getModifiers()) {
                if (first || modifier.value() != 0) {
                    lines.add(modifier.getDesc() + "\t" + (first ? String.valueOf(modifier.value())
                          : GpuHudKit.signed(modifier.value())));
                }
                first = false;
            }
        }
        return new Roll(stood.getMpUsed() - before.getMpUsed(), roll.getValue(), lines);
    }

    /** Why the Mek can't stand now, or null when it can. */
    private static @Nullable String why(Mek mek, boolean available, boolean legal, Roll normal) {
        if (available && legal && normal.target() != TargetRoll.IMPOSSIBLE) {
            return null;
        }
        String reason;
        if (mek.isShutDown()) {
            reason = "shutDown";
        } else if (mek.getCrew() != null && mek.getCrew().isUnconscious()) {
            reason = "unconscious";
        } else if (mek.isImmobile()) {
            reason = "immobile";
        } else if (mek.isStuck()) {
            reason = "stuck";
        } else if (mek.isHullDown() && !mek.isProne() && mek.cannotStandUpFromHullDown()) {
            reason = "hullDown";
        } else if (normal.target() == TargetRoll.IMPOSSIBLE || !legal && mek.isLocationBad(Mek.LOC_LEFT_ARM)
              && mek.isLocationBad(Mek.LOC_RIGHT_ARM)) {
            reason = "limbs";
        } else if (mek.getRunMP() <= 0 || !legal) {
            reason = "mp";
        } else {
            reason = "other";
        }
        return Messages.getString("GpuBoard.hud.stand.why." + reason);
    }
}
