/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.common.board.Coords;
import megamek.common.compute.Compute;
import megamek.common.units.BuildingFlightDeckRules;
import megamek.common.units.Dropship;
import megamek.common.units.Entity;
import megamek.common.units.IBuilding;
import megamek.common.units.LandAirMek;
import megamek.common.units.LargeSupportTank;
import megamek.common.units.Mek;
import megamek.common.units.SmallCraft;
import megamek.common.units.VTOL;

/**
 * Why a unit can't end its move in a hex because of the units already there, as MegaMek's move checks it (MoveStep:
 * {@link Compute#stackingViolation}). Flying aerospace units and maps other than ground maps have no stacking limit,
 * a VTOL above the units in a hex doesn't share their levels, and a VTOL may land beside another on a flight deck.
 */
final class GpuStacking {
    private static final int HEX_LIMIT = 4;

    private GpuStacking() { }

    /**
     * The reason {@code unit} can't end at {@code hex}, coming from {@code from} at {@code elevation}; null when it can.
     */
    static @Nullable String why(Entity unit, @Nullable Coords from, int elevation, Coords hex, int boardId,
          int facing) {
        var game = unit.getGame();
        if ((game == null) || !game.hasBoardLocation(hex, boardId)) {
            return null;
        }
        Entity blocker = Compute.stackingViolation(game, unit, from, elevation, hex, boardId, null,
              unit.climbMode(), true);
        if (blocker == null) {
            return null;
        }
        if ((unit instanceof VTOL) && (blocker instanceof VTOL)) {
            var deck = BuildingFlightDeckRules.landingDeck(unit, boardId, hex, facing, true);
            if ((deck != null) && (elevation == deck.elevation(hex))) {
                return null;
            }
        }
        if (large(unit)) {
            return Messages.getString("GpuBoard.hud.move.stack.largeSelf");
        }
        if (large(blocker)) {
            return Messages.getString("GpuBoard.hud.move.stack.large", blocker.getShortName());
        }
        if (mekLike(unit) && mekLike(blocker)) {
            return Messages.getString(((unit instanceof SmallCraft) || (blocker instanceof SmallCraft))
                  ? "GpuBoard.hud.move.stack.craft" : "GpuBoard.hud.move.stack.mek");
        }
        long there = game.getEntitiesVector(hex, boardId).stream()
              .filter(other -> (other != unit) && !(other instanceof IBuilding) && !other.isAirborne()
                    && !(other.isHidden() && other.isEnemyOf(unit)))
              .count();
        return Messages.getString((there >= HEX_LIMIT) ? "GpuBoard.hud.move.stack.full"
              : "GpuBoard.hud.move.stack.friendly");
    }

    /** A Mek, or a grounded small craft, which MegaMek stacks as one; not a LAM in fighter mode. */
    private static boolean mekLike(Entity unit) {
        return ((unit instanceof Mek) && !((unit instanceof LandAirMek lam)
              && (lam.getConversionMode() == LandAirMek.CONV_MODE_FIGHTER))) || (unit instanceof SmallCraft);
    }

    /** Units only infantry may share a hex with: large support vehicles, grounded DropShips, superheavy Meks. */
    private static boolean large(Entity unit) {
        return (unit instanceof LargeSupportTank) || (unit instanceof Dropship)
              || ((unit instanceof Mek) && unit.isSuperHeavy());
    }
}
