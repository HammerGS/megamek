/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.UnitStatusWords;
import megamek.client.ui.clientGUI.boardview.gpu.GpuUnitConditions.Condition;
import megamek.client.ui.clientGUI.boardview.gpu.GpuUnitConditions.Kind;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import org.junit.jupiter.api.Test;

/**
 * The self-destruct's blast as the HUD tells it: the engine explosion's damage by distance, which blasts the board
 * shows to whom, and the movement dock's warning for a plan that ends inside one.
 */
class GpuUnitConditionsTest {
    private static final Coords AT = new Coords(10, 10);

    private static Condition selfDestruct(boolean secret) {
        return new Condition(Kind.SELF_DESTRUCT, secret, 4, 5, 72, GpuUnitConditions.blast(300), false);
    }

    private static GpuBattleStatus.UnitStatus unit(int id, Coords at, Condition... conditions) {
        return GpuHudFixtures.with(GpuHudFixtures.unit(id, GpuBattleStatus.Side.OWN, false, false),
              Map.of("chassis", "Warhammer", "position", at, "conditions", List.of(conditions)));
    }

    @Test
    void theBlastRoundsEachDistanceToTheNearestWithHalvesDown() {
        // TWGameManager.doFusionEngineExplosion: ceil(x - .5), so 300/40 = 7.5 is 7 and 250/20 = 12.5 is 12.
        assertEquals(List.of(300, 30, 15, 7), GpuUnitConditions.blast(300));
        assertEquals(List.of(250, 25, 12, 6), GpuUnitConditions.blast(250));
        assertEquals(3, selfDestruct(false).reach());
        assertEquals(1, new Condition(Kind.SELF_DESTRUCT, false, 4, 5, 72, GpuUnitConditions.blast(10), false)
              .reach(), "a 10 engine's blast does damage only out to 1 hex");
    }

    @Test
    void announcingSelfDestructDoesNotMoveTheRollToTheRoundThatJustEnded() throws Exception {
        try (var fixture = GpuBoardFixture.create()) {
            SwingUtilities.invokeAndWait(() -> {
                var game = fixture.game;
                var mek = fixture.entity;
                mek.setSelfDestructing(true);
                assertEquals(4, GpuUnitConditions.of(game, mek, true, 3).getFirst().round());
                assertTrue(GpuUnitConditions.of(game, mek, false, 3).isEmpty());

                game.setPhase(GamePhase.END);
                mek.setSelfDestructing(false);
                mek.setSelfDestructInitiated(true);
                var announced = GpuUnitConditions.of(game, mek, false, 3).getFirst();
                assertEquals(4, announced.round());
                game.setPhase(GamePhase.END_REPORT);
                assertEquals(announced, GpuUnitConditions.of(game, mek, true, 3).getFirst());
                game.setPhase(GamePhase.FIRING);
                assertEquals(announced, GpuUnitConditions.of(game, mek, true, 4).getFirst());
            });
        }
    }

    @Test
    void anArmedSelfDestructShowsOnTheBoardOnlyWhileItsUnitIsRevealed() {
        List<GpuBattleStatus.UnitStatus> units = List.of(unit(1, AT, selfDestruct(true)),
              unit(2, new Coords(2, 2), selfDestruct(false)), unit(3, new Coords(5, 5)));
        assertEquals(List.of(2), GpuUnitConditions.shown(units, Set.of()).stream()
              .map(GpuUnitConditions.Blast::unitId).toList());
        assertEquals(List.of(1, 2), GpuUnitConditions.shown(units, Set.of(1)).stream()
              .map(GpuUnitConditions.Blast::unitId).toList());
        GpuBattleStatus.UnitStatus destroyed = GpuHudFixtures.with(units.get(1), Map.of("destroyed", true));
        assertTrue(GpuUnitConditions.blasts(List.of(destroyed)).isEmpty(), "a destroyed unit no longer explodes");
    }

    @Test
    void thePlanNoteNamesTheWorstBlastAtTheEndHex() {
        List<GpuBattleStatus.UnitStatus> units = List.of(unit(1, AT, selfDestruct(false)), unit(9, new Coords(1, 1)));
        assertEquals(Messages.getString("GpuBoard.hud.cond.blastNote", 2, "Warhammer", 15),
              GpuUnitConditions.blastNote(units, 9, AT.translated(0, 2), 0));
        assertEquals(Messages.getString("GpuBoard.hud.cond.blastNoteHex", "Warhammer", 300),
              GpuUnitConditions.blastNote(units, 9, AT, 0));
        assertNull(GpuUnitConditions.blastNote(units, 9, AT.translated(0, 4), 0), "outside the blast");
        assertNull(GpuUnitConditions.blastNote(units, 9, AT, 1), "on another board");
        assertNull(GpuUnitConditions.blastNote(units, 1, AT.translated(0, 1), 0), "its own blast is not a warning");
    }

    @Test
    void aConditionHidesTheStatusWordItTells() {
        GpuBattleStatus.UnitStatus unit = unit(1, AT, selfDestruct(false), new Condition(Kind.SHUTDOWN, 5));
        assertTrue(GpuUnitConditions.tells(unit, word("SELFDESTRUCT")));
        assertTrue(GpuUnitConditions.tells(unit, word("SHUTDOWN")));
        assertFalse(GpuUnitConditions.tells(unit, word("ABANDONING")));
        assertFalse(GpuUnitConditions.tells(unit, word("PRONE")));
    }

    private static UnitStatusWords.StatusWord word(String key) {
        return new UnitStatusWords.StatusWord(key, key, UnitStatusWords.Severity.CAUTION);
    }
}
