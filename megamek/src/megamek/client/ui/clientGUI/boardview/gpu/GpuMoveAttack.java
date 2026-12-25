/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.panels.phaseDisplay.MovementDisplay;
import megamek.client.ui.toolkit.UiTheme;
import megamek.common.ToHitData;
import megamek.common.actions.ChargeAttackAction;
import megamek.common.actions.DfaAttackAction;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.enums.MoveStepType;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.options.OptionsConstants;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import org.megamek.render.math.Color;

/** One legal approach to an identified enemy. The mutable path stays with the planner on the EDT. */
record GpuMoveAttack(int actor, int target, Coords at, int boardId, String name, MoveStepType type,
      String roll, double odds, int deals, int takes, String landing, int landingOdds) {
    private static final Color CHARGE = Color.valueOf("80D9E5");

    record Options(List<GpuMoveAttack> choices, @Nullable GpuMoveAttack shown, boolean planned) {
        static final Options NONE = new Options(List.of(), null, false);

        Options {
            choices = List.copyOf(choices);
        }
    }

    boolean dfa() {
        return type == MoveStepType.DFA;
    }

    Color accent() {
        return type == MoveStepType.RAM ? UiTheme.AMBER : dfa() ? UiTheme.VIOLET : CHARGE;
    }

    String icon() {
        return type == MoveStepType.RAM ? "ram" : dfa() ? "south" : "charge";
    }

    String label() {
        if (type == MoveStepType.RAM) {
            return Messages.getString("GpuBoard.hud.flight.act.ram");
        }
        return Messages.getString(dfa() ? "GpuBoard.hud.attack.dfa" : "MovementDisplay.moveCharge");
    }

    String damage() {
        if (type == MoveStepType.RAM) {
            return Messages.getString("GpuBoard.hud.roll.ramDamage", deals, takes);
        }
        return Messages.getString("GpuBoard.hud.attack.damage", roll, deals, takes);
    }

    /** Same final step as MovementDisplay.currentMove, but never change the player's movement on a hover. */
    static @Nullable MovePath approach(MovePath start, Entity target, MoveStepType type) {
        MovePath path = start.clone();
        // A shallow clone shares its last step, whose end-of-path status changes when steps are appended.
        if (path.length() > 0) {
            path.compile(start.getGame(), start.getEntity(), false);
        }
        if (type == MoveStepType.DFA && !path.isJumping()) {
            path.addStep(MoveStepType.START_JUMP);
        }
        Coords at = target.getPosition();
        if (path.getFinalCoords().equals(at)) {
            return null;
        }
        int length = path.length();
        path.findPathTo(at, type);
        if (path.length() <= length || !at.equals(path.getFinalCoords())) {
            return null;
        }
        if (path.getLastStep().getType() != type || !path.contains(type)) {
            path.removeLastStep();
            path.addStep(type);
        }
        return path;
    }

    /** The rules recompile the path. Check that it still reaches the intended unit before using its numbers. */
    static @Nullable GpuMoveAttack evaluate(MovePath path, Entity target) {
        Entity actor = path.getEntity();
        Game game = path.getGame();
        MoveStepType type = path.getLastStep().getType();
        boolean dfa = type == MoveStepType.DFA;
        if (!target.getPosition().equals(path.getFinalCoords()) || target.getBoardId() != path.getFinalBoardId()
              || (dfa ? !actor.canDFA() : type != MoveStepType.CHARGE || !actor.canCharge()
                    || path.getSecondLastStep() == null)) {
            return null;
        }
        ToHitData hit = dfa ? DfaAttackAction.toHit(game, actor.getId(), target, path)
              : new ChargeAttackAction(actor.getId(), target.getTargetType(), target.getId(), target.getPosition())
                    .toHit(game, path);
        if (hit == null || odds(hit) == 0 || path.getLastStep() == null || path.getLastStep().getType() != type
              || !target.getPosition().equals(path.getFinalCoords()) || target.getBoardId() != path.getFinalBoardId()
              || !path.isMoveLegal()) {
            return null;
        }
        String name = target.getChassis().isBlank() ? target.getShortName() : target.getChassis();
        int deals;
        int takes;
        String landing = "";
        int landingOdds = 0;
        if (dfa) {
            deals = DfaAttackAction.getDamageFor(actor, target.isConventionalInfantry());
            takes = DfaAttackAction.getDamageTakenBy(actor);
            var pilot = MovementDisplay.dfaLandingRoll(actor);
            landing = needs(pilot);
            landingOdds = odds(pilot);
        } else {
            boolean tacOps = game.getOptions().booleanOption(OptionsConstants.ADVANCED_COMBAT_TAC_OPS_CHARGE_DAMAGE);
            int distance = path.getHexesMoved();
            deals = ChargeAttackAction.hasFrontMountedSaw(actor)
                  ? ChargeAttackAction.getMaxSawChargeDamage(actor, target)
                  : ChargeAttackAction.getDamageFor(actor, target, tacOps, 0, distance);
            takes = ChargeAttackAction.getDamageTakenBy(actor, target, tacOps, distance);
        }
        return new GpuMoveAttack(actor.getId(), target.getId(), target.getPosition(), target.getBoardId(), name,
              type, needs(hit), odds(hit), deals, takes, landing, landingOdds);
    }

    private static String needs(TargetRoll roll) {
        return roll.isAutomaticSuccess() || roll.cannotSucceed() ? roll.getValueAsString() : roll.getValue() + "+";
    }

    private static int odds(TargetRoll roll) {
        return roll.isAutomaticSuccess() ? 100 : roll.cannotSucceed() ? 0
              : (int) Math.round(Compute.oddsAbove(roll.getValue()));
    }
}
