/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.FIRST;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudTestStage.bounds;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Group;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/** The deployment HUD: its incoming walk-on edges, the rail's unit names and the chip over a placed unit. */
class GpuDeploymentHudTest {
    @Test
    void incomingEdgesGroupOnlyTheOwnUnitsStillToWalkOn() {
        GpuBattleStatus.Snapshot status = GpuHudFixtures.status(1, GamePhase.MOVEMENT, true, 1,
              0, walkOn(1, GpuBattleStatus.Side.OWN, Board.START_N, 1, null),
              walkOn(2, GpuBattleStatus.Side.OWN, Board.START_N, 2, null),
              walkOn(3, GpuBattleStatus.Side.OWN, Board.START_W, 1, null),
              walkOn(4, GpuBattleStatus.Side.ENEMY, Board.START_S, 1, null),
              walkOn(5, GpuBattleStatus.Side.OWN, Board.START_N, 1, new Coords(3, 0)));

        List<GpuIncomingCues.Edge> edges = GpuIncomingCues.edges(status, 16, 17);

        assertEquals(List.of(Board.START_N, Board.START_W), edges.stream().map(GpuIncomingCues.Edge::zone).toList());
        GpuIncomingCues.Edge north = edges.getFirst();
        assertEquals(2, north.count(), "the placed unit no longer waits");
        assertEquals(1, north.round());
        assertEquals(2, north.lastRound());
        assertEquals(new Coords(7, 0), north.hex());
        assertEquals(new Coords(0, 8), edges.get(1).hex());
    }

    /** The rail names a unit by its model only when that is a designation, else by its chassis' first word. */
    @Test
    void theRailNamesAUnitByADesignationElseByItsChassis() {
        assertEquals(List.of("STU-K10", "PXH-1", "SAVANNA", "BASILIS", "BASILIS", "TIMBER", "MANTICO"), List.of(
              GpuForcesPanel.code(named("Stuka", "STU-K10")), GpuForcesPanel.code(named("Phoenix Hawk", "PXH-1")),
              GpuForcesPanel.code(named("Savannah Master Hovercraft", "(SL)")),
              GpuForcesPanel.code(named("Basilisk ProtoMek", "B")), GpuForcesPanel.code(named("Basilisk", "3")),
              GpuForcesPanel.code(named("Timber Wolf (Mad Cat)", "Prime")),
              GpuForcesPanel.code(named("Manticore Heavy Tank", ""))));
    }

    /**
     * The chip over a placed unit: Deploy sends MegaMek's Done, the unit's height reads on Deploy's second line and
     * the chip's ends step it, and a setup that differs from how the unit began stands above as a tag that names the
     * changes in short and lists them under the pointer, opening upward so nothing below it moves.
     */
    @Test
    void aPlacedUnitsChipDeploysStepsItsHeightAndListsItsChangedSetupUnderThePointer() {
        GpuDeploySetup.Tile masc = new GpuDeploySetup.Tile("equip-4", "MASC", List.of("Armed", "Off"), 1, 0,
              GpuDeploySetup.Kind.TOGGLE, 1, "");
        GpuDeploySetup.Tile ecm = new GpuDeploySetup.Tile("equip-7", "ECM Suite (Guardian)", List.of("ECM", "Off"), 1,
              0, GpuDeploySetup.Kind.TOGGLE, 1, "");
        GpuDeploySetup.Tile sinks = new GpuDeploySetup.Tile("sinks", "Heat sinks",
              List.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10"), 8, 10, GpuDeploySetup.Kind.STEP, 0, "");
        List<GpuDeploySetup.Tile> changed = List.of(masc, ecm, sinks);
        assertEquals(List.of("MASC Off", "MASC Off \u00B7 8/10 sinks", "MASC Off \u00B7 +2"),
              List.of(GpuDeploySetup.brief(List.of(masc)), GpuDeploySetup.brief(List.of(masc, sinks)),
                    GpuDeploySetup.brief(changed)), "what does not fit is counted");
        GpuHudTestStage.run(hud -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            when(source.setupChoice()).thenReturn(new GpuDeploySetup.Choice(FIRST, changed, 3,
                  List.of("2 heat sinks switched off"), GpuDeploySetup.brief(changed)));
            when(source.heightChoice()).thenReturn(new GpuBoardSource.HeightChoice(FIRST, 2, List.of(0, 1, 2, 3),
                  GpuDeployHeight.Kind.LIFT));
            GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            BoardCamera camera = new BoardCamera();
            camera.resize(hud.width(), hud.height());
            camera.center(BoardGeometry.center(new Coords(FIRST, FIRST), 0));
            camera.camera.zoom = BoardGeometry.width() / 80;
            camera.update();
            GpuDeployConfirm confirm = new GpuDeployConfirm(hud.kit, source, state,
                  new GpuNameplates(hud.kit, source, state), new GpuDeployHeight(source), camera);
            Group root = (Group) confirm.actor();
            hud.window.addActor(root);
            root.setBounds(0, 0, hud.width(), hud.height());
            List<String> ran = new ArrayList<>();
            place(hud, confirm, state, ran);
            assertEquals(List.of(UiTheme.upper(GpuDeployHeight.label(GpuDeployHeight.Kind.LIFT, 2))),
                  UiTestStage.texts(root.findActor("deploy-confirm-stats")));
            Actor arrow = root.findActor("deploy-confirm-facing-3");
            assertTrue(UiTestStage.shown(arrow) && !GpuHudTestStage.overlap(bounds(arrow),
                  bounds(root.findActor("deploy-confirm-done").getParent()), 0), "the turn arrows keep off the chip");
            hud.click(arrow);
            verify(source).facePlaced(FIRST, new Coords(FIRST, FIRST), 0, 3);
            assertTrue(ran.isEmpty());
            hud.click(root.findActor("deploy-confirm-height-up"));
            hud.click(root.findActor("deploy-confirm-done"));
            verify(source).setPlacedHeight(FIRST, 3);
            assertEquals(List.of("deployNext"), ran);

            GpuSetupTag tag = root.findActor("deploy-setup-tag-box");
            assertEquals(List.of("MASC OFF \u00B7 +2"), UiTestStage.texts(tag));
            Rectangle collapsed = bounds(tag);
            hud.move(tag);
            hud.draw();
            assertTrue(tag.isOpen() && tag.getHeight() > collapsed.height, "the pointer over the tag opens it");
            assertEquals(collapsed.y, tag.getY(), .5f, "it opens upward: its bottom keeps its place");
            assertEquals(collapsed.x + collapsed.width / 2, tag.getX() + tag.getWidth() / 2, 1, "and its middle");
            assertEquals(List.of("MASC", "OFF", "ECM SUITE (GUARDIAN)", "OFF", "HEAT SINKS", "8 / 10",
                  "\u25B2 2 heat sinks switched off"), UiTestStage.texts(tag));
            hud.stage.mouseMoved(1, 1);
            hud.draw();
            assertFalse(tag.isOpen(), "off the tag it closes");

            // Without a choice of heights the chip has no ends and Deploy reads on one line.
            when(source.heightChoice()).thenReturn(null);
            place(hud, confirm, state, ran);
            assertFalse(UiTestStage.shown(root.findActor("deploy-confirm-height-up")));
            assertFalse(UiTestStage.shown(root.findActor("deploy-confirm-stats")));
        });
    }

    /** One frame of the local deployment turn with the first unit placed and on screen, MegaMek's Done enabled. */
    private static void place(GpuHudTestStage hud, GpuDeployConfirm confirm, GpuHudState state, List<String> ran) {
        String done = "deployNext";
        BoardScene scene = mock(BoardScene.class);
        Coords at = new Coords(FIRST, FIRST);
        when(scene.tile(at)).thenReturn(BoardScenes.tile(at, 0, 0));
        when(scene.units()).thenReturn(List.of(new BoardScene.Unit(FIRST, -1, "Unit",
              new BoardScene.Waypoint(at, 0, 0), null, false, null, 2, false)));
        when(scene.commands()).thenReturn(List.of(new BoardScene.Command(done, "Deploy", "", true, true,
              List.of(), () -> ran.add(done))));
        GpuBattleStatus.Snapshot status = GpuHudFixtures.status(1, GamePhase.DEPLOYMENT, true, FIRST, 0,
              GpuHudFixtures.unit(FIRST, GpuBattleStatus.Side.OWN, true, true));
        GpuHudData panels = GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY);
        GpuBoardSource.Frame frame = GpuHudFixtures.frame(status, new GpuHudData(new GpuBoardActions.PhaseInfo("",
              false, done, "", "", List.of(), List.of()), panels.move(), panels.fire(), panels.physical(),
              panels.record(), panels.preview(), panels.chat(), panels.toasts(), panels.los(), panels.players()),
              scene);
        state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
        Vector2 head = new Vector2(960, 500);
        confirm.update(new GpuHud.Inputs(frame, new GpuHud.HudView(false, false, Map.of(FIRST,
              new Rectangle(head.x - 30, head.y - 70, 60, 70)), Map.of(FIRST, head), Map.of(), null, Entity.NONE),
              null, GpuHudFixtures.preferences(), GpuHud.Metrics.of(hud.width(), hud.height()), List.of()));
        hud.draw();
    }

    private static GpuBattleStatus.UnitStatus named(String chassis, String model) {
        return new GpuBattleStatus.UnitStatus(1, GpuBattleStatus.Side.OWN, false, chassis, chassis, model, 0, "Medium",
              "", "", 0, 0, 1, 1, 0, 0, "", 0, "", 0, "", 0, 0, 0, 0, false, false, false, false, Entity.DMG_NONE,
              List.of(), "", null, 0, null, List.of(), 2, 0, Player.PLAYER_NONE, List.of(), "",
              GpuBattleStatus.Marks.NONE, -1, 0, false, Board.START_NONE, 1, GpuBattleStatus.Wait.NONE);
    }

    private static GpuBattleStatus.UnitStatus walkOn(int id, GpuBattleStatus.Side side, int zone, int round,
          Coords position) {
        return new GpuBattleStatus.UnitStatus(id, side, false, "Unit " + id, "", "", 0, "Medium", "", "", 0, 0, 1, 1,
              0, 0, "", 0, "", 0, "", 0, 0, 0, 0, false, false, false, false, Entity.DMG_NONE, List.of(), "",
              position, 0, null, List.of(), 2, 0, Player.PLAYER_NONE, List.of(), "", GpuBattleStatus.Marks.NONE, -1,
              0, false, zone, round, GpuBattleStatus.Wait.NONE);
    }
}
