/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.common.actions;

import java.io.Serializable;
import java.util.List;

import megamek.common.Report;
import megamek.common.moves.MovePath;
import megamek.common.units.Entity;

/**
 * One binding weapon order declared with movement instead of taking a firing turn. Store only immutable choices
 * (IDs, hexes, etc.), never live units or client-built shots. Only commit may change the actor during movement.
 */
public interface MovementAttack extends Serializable {
    /** Check the proposed move, both in the planner and on the server's recompiled path. */
    boolean canDeclare(MovePath path);

    /** Check the actual outcome before spending anything. The actor has already moved. */
    boolean canCommit(Entity actor, MovePath path);

    /** Pay declaration costs once. The first report, if present, is also announced immediately. */
    default List<Report> commit(Entity actor) {
        return List.of();
    }

    /** Recheck attack-specific requirements after intervening phases. Losing the attack does not refund the turn. */
    boolean canFire(Entity actor);

    /** Expand into ordinary weapon orders for the existing firing resolution, without paying declaration costs again. */
    List<WeaponAttackAction> attacks(Entity actor);
}
