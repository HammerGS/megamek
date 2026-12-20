/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardActions.DONE_ID;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardActions.SKIP_ID;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Group;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The board's Move chip on a flat board under an isometric camera: the tag where a flight's owed hexes leave the map,
 * a VTOL's Go down and Go up, and Hold before a route, which commits a walked-on unit's entry.
 */
class GpuMoveConfirmTest {
    private static final Coords AT = new Coords(4, 7);
    private static final String GO_UP = MoveCommand.MOVE_RAISE_ELEVATION.getCmd();
    private static final String GO_DOWN = MoveCommand.MOVE_LOWER_ELEVATION.getCmd();
    private static final BoardScene BOARD = BoardScenes.scene(hex -> BoardScenes.tile(hex, 0, 0));

    /** The chip in the harness's window over a mocked source, the commands it ran and the camera that places it. */
    private static final class Chip {
        final GpuHudTestStage hud;
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuMovePlan moves = mock(GpuMovePlan.class);
        final BoardCamera camera = new BoardCamera();
        final GpuMoveConfirm confirm;
        final Group root;
        final List<String> ran = new ArrayList<>();

        Chip(GpuHudTestStage hud) {
            this.hud = hud;
            when(source.moves()).thenReturn(moves);
            GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            confirm = new GpuMoveConfirm(hud.kit, source, state, camera, new GpuNameplates(hud.kit, source, state),
                  new GpuDeployHeight(source));
            root = (Group) confirm.actor();
            hud.window.addActor(root);
            root.setBounds(0, 0, hud.width(), hud.height());
            camera.resize(hud.width(), hud.height());
            camera.setIsometric(true);
            camera.fit(BOARD);
        }

        /** A command of the movement display that records its id when the chip runs it. */
        BoardScene.Command command(String id, boolean enabled) {
            return new BoardScene.Command(id, id, "", enabled, false, List.of(), () -> ran.add(id));
        }

        /** One frame of the local movement turn: the unit stands at {@link #AT} and plans {@code move}. */
        void show(GpuMovePlan.Snapshot move, BoardScene.Command... commands) {
            BoardScene scene = new BoardScene(BOARD.boardId(), BOARD.width(), BOARD.height(), BOARD.tiles(),
                  List.of(new BoardScene.Unit(FIRST, -1, "Unit", new BoardScene.Waypoint(AT, 0, 0), null, false, null,
                        2, false)), List.of(), FIRST, "", List.of(commands));
            GpuBattleStatus.Snapshot status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, FIRST, 0,
                  GpuHudFixtures.with(GpuHudFixtures.unit(FIRST, Side.OWN, true, true), Map.of("position", AT)));
            GpuHudData panels = GpuHudFixtures.with(GpuHudData.EMPTY, Map.of("move", move, "phase",
                  new GpuBoardActions.PhaseInfo("", false, DONE_ID, SKIP_ID, "", List.of(), List.of())));
            confirm.update(new GpuHud.Inputs(GpuHudFixtures.frame(status, panels, scene), GpuHud.HudView.EMPTY, null,
                  GpuHudFixtures.preferences(), GpuHud.Metrics.of(hud.width(), hud.height()), List.of()));
            hud.draw();
        }

        <T extends Actor> T find(String name) {
            return root.findActor(name);
        }
    }

    /**
     * A fighter that flies 2 of its owed hexes: an amber tag over the hex where the rest leave the map says it flies
     * off with them unused; a flight that ends on the map has none.
     */
    @Test
    void aFlightLeavingTheMapIsTaggedOverTheHexItLeavesFrom() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            Coords from = new Coords(4, 0);
            chip.show(flight(new GpuFlight.Exit(GpuFlight.Edge.NORTH, from, 18)));
            Actor tag = chip.find("move-confirm-fly-off");
            assertTrue(UiTestStage.shown(tag));
            assertEquals(List.of("FLIES OFF \u00B7 18 HEXES UNUSED"), UiTestStage.texts(tag));
            Rectangle box = GpuHudTestStage.bounds(tag.getParent());
            Vector2 hex = GpuNameplates.project(chip.camera.camera, BoardGeometry.center(from, 0));
            assertEquals(hex.x, box.x + box.width / 2, 1.5f, "centred over the hex it leaves from");
            assertTrue(box.y > hex.y, "above it");

            chip.show(flight(null));
            assertFalse(UiTestStage.shown(tag));
        });
    }

    /** A VTOL's chip leads with its elevation, and its ends run MegaMek's Go down and Go up while enabled. */
    @Test
    void aVtolsChipEndsChangeItsElevation() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            GpuMovePlan.Snapshot vtol = GpuHudFixtures.with(GpuHudFixtures.move(true, List.of(
                  new GpuMovePlan.Step(new Coords(4, 4), BOARD.boardId(), 4, 0, GpuMovePlan.Band.WALK, false))),
                  Map.of("traits", new GpuMovePlan.Traits(true, false, true, 4, false)));
            chip.show(vtol, chip.command(DONE_ID, true), chip.command(GO_UP, true), chip.command(GO_DOWN, false));
            assertTrue(UiTestStage.texts(chip.find("move-confirm-stats")).getFirst().startsWith("ELEV 4 \u00B7 "),
                  () -> "the elevation leads the second line: " + UiTestStage.texts(chip.find("move-confirm-stats")));
            UiButton down = chip.find("move-confirm-height-down");
            assertTrue(UiTestStage.shown(down) && down.isDisabled());
            hud.click(down);
            hud.click(chip.find("move-confirm-height-up"));
            chip.show(vtol, chip.command(DONE_ID, true), chip.command(GO_UP, true), chip.command(GO_DOWN, true));
            hud.click(down);
            assertEquals(List.of(GO_UP, GO_DOWN), chip.ran);
        });
    }

    /**
     * Before a route the chip on the unit holds it with MegaMek's Skip; a walked-on unit, whose Skip is off, holds
     * with Done, which commits its entry, and its ✕ takes the walk-on back.
     */
    @Test
    void holdSkipsButCommitsAWalkedOnUnitsEntry() {
        GpuHudTestStage.run(hud -> {
            Chip chip = new Chip(hud);
            GpuMovePlan.Snapshot unmoved = GpuHudFixtures.move(true, List.of());
            chip.show(unmoved, chip.command(SKIP_ID, true), chip.command(DONE_ID, true));
            UiButton hold = chip.find("move-confirm-done");
            assertEquals("HOLD", hold.getText().toString());
            assertFalse(UiTestStage.shown(chip.find("move-confirm-clear")), "nothing to take back");
            hud.click(hold);

            chip.show(GpuHudFixtures.with(unmoved, Map.of("walkedOn", true)), chip.command(SKIP_ID, false),
                  chip.command(DONE_ID, true));
            hud.click(hold);
            assertEquals(List.of(SKIP_ID, DONE_ID), chip.ran);
            hud.click(chip.find("move-confirm-clear"));
            verify(chip.moves).clearOrWithdraw();
        });
    }

    /** A fighter at {@link #AT} that flew 2 hexes north, whose owed hexes leave the map at {@code exit} (null: not). */
    private static GpuMovePlan.Snapshot flight(GpuFlight.Exit exit) {
        GpuFlight flight = new GpuFlight(3, 3, 0, 0, 5, 8, 46, 16, 2, GpuFlight.Turn.NONE, GpuFlight.Turn.NONE,
              List.of(), exit, List.of(), -1, -1);
        List<GpuMovePlan.Step> route = List.of(
              new GpuMovePlan.Step(AT.translated(0), BOARD.boardId(), 0, 0, GpuMovePlan.Band.WALK, true),
              new GpuMovePlan.Step(AT.translated(0, 2), BOARD.boardId(), 0, 0, GpuMovePlan.Band.WALK, true));
        return GpuHudFixtures.with(GpuHudFixtures.move(true, route), Map.of("traits",
              new GpuMovePlan.Traits(false, false, true, 5, false, flight)));
    }
}
