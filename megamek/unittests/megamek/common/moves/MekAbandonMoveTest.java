/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package megamek.common.moves;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import megamek.common.GameBoardTestCase;
import megamek.common.enums.MoveStepType;
import megamek.common.units.Entity;
import megamek.testUtilities.MMTestUtilities;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A Mek can only be abandoned while prone and shut down (TacOps:AR p.165), so it is always immobile when its crew
 * announces it. The Abandon step must survive that, or the client clips it and sends an empty movement.
 */
class MekAbandonMoveTest extends GameBoardTestCase {

    static {
        initializeBoard("OPEN_2X2", """
              size 2 2
              hex 0101 0 "" ""
              hex 0201 0 "" ""
              hex 0102 0 "" ""
              hex 0202 0 "" ""
              end""");
    }

    private Entity mek;

    @BeforeEach
    void setUp() {
        setBoard("OPEN_2X2");
        mek = MMTestUtilities.getEntityForUnitTesting("Atlas AS7-D", false);
        assertNotNull(mek, "the Atlas test unit should load");
        mek.setProne(true);
        mek.setShutDown(true);
    }

    @Test
    void shutDownMekCanAnnounceAbandonment() {
        MovePath abandon = getMovePathFor(mek, 0, null, MoveStepType.ABANDON);
        abandon.clipToPossible();

        assertEquals(1, abandon.length(), "the Abandon step should survive clipping");
    }

    /** The control: the same shut-down Mek can't turn, so the test above is not vacuous. */
    @Test
    void shutDownMekCannotTurn() {
        MovePath turn = getMovePathFor(mek, 0, null, MoveStepType.TURN_LEFT);

        assertFalse(turn.isMoveLegal());
    }
}
