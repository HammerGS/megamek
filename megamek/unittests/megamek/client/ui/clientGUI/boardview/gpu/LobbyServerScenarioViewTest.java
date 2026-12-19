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
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import megamek.common.scenario.ScenarioSummary;
import org.junit.jupiter.api.Test;

class LobbyServerScenarioViewTest {

    private static final ScenarioSummary BASIC = new ScenarioSummary("Basic.mms", "Basic Duel", "");
    private static final ScenarioSummary BOOM = new ScenarioSummary("Kell Hounds/Boom/LoweringTheBoom.mms",
          "Lowering the Boom", "");
    private static final ScenarioSummary AMBUSH = new ScenarioSummary("Kell Hounds/Ambush.mms", "ambush", "");
    private static final ScenarioSummary UNTITLED = new ScenarioSummary("Examples/Untitled.mms", " ", "");

    @Test
    void theGroupIsTheFirstFolder() {
        assertEquals("Kell Hounds", LobbyServerScenarioView.group(BOOM.fileName()));
        assertEquals("", LobbyServerScenarioView.group(BASIC.fileName()));
    }

    @Test
    void ungroupedScenariosComeFirstThenByGroupAndName() {
        assertEquals(List.of(BASIC, UNTITLED, AMBUSH, BOOM),
              LobbyServerScenarioView.sorted(List.of(BOOM, AMBUSH, UNTITLED, BASIC)));
        assertEquals(List.of("", "Examples", "Kell Hounds"),
              LobbyServerScenarioView.groups(LobbyServerScenarioView.sorted(List.of(BOOM, AMBUSH, UNTITLED, BASIC))));
    }

    @Test
    void aScenarioWithoutTitleShowsItsFileName() {
        assertEquals("Untitled.mms", LobbyServerScenarioView.name(UNTITLED));
    }

    @Test
    void theSearchMatchesEveryWordInTheNameOrGroup() {
        assertTrue(LobbyServerScenarioView.matches(BOOM, "kell boom"));
        assertTrue(LobbyServerScenarioView.matches(BOOM, "  "));
        assertFalse(LobbyServerScenarioView.matches(BOOM, "kell duel"));
    }

    @Test
    void theCommandCarriesThePasswordOnlyWhenOneWasTyped() {
        assertEquals("/loadScenario Kell Hounds/Ambush.mms", LobbyServerScenarioView.loadCommand(AMBUSH.fileName(), ""));
        assertEquals("/loadScenario Basic.mms secret", LobbyServerScenarioView.loadCommand(BASIC.fileName(), "secret"));
    }
}
