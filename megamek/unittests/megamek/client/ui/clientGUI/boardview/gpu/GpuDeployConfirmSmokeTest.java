/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.FIRST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Rectangle;
import megamek.client.ui.widgets.Vector2;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The deployment chip over a placed unit is the movement chip: Deploy with the unit's height on its second line, the
 * height stepped by the chip's ends, ✕ beside Deploy, and the quiet turn arrows below the chip.
 */
@Tag("on-demand")
class GpuDeployConfirmSmokeTest {
    private static final String DONE = "deployNext";
    private static final Vector2 HEAD = new Vector2(960, 500);

    @Test
    void aPlacedUnitGetsTheMovementChip() {
        GpuHudTestStage.run(hud -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            GpuDeployConfirm confirm = new GpuDeployConfirm(hud.kit, source, state,
                  new GpuNameplates(hud.kit, source, state), new GpuDeployHeight(source));
            Group root = (Group) confirm.actor();
            hud.window.addActor(root);
            root.setBounds(0, 0, hud.width(), hud.height());

            when(source.heightChoice()).thenReturn(new GpuBoardSource.HeightChoice(FIRST, 2, List.of(0, 1, 2, 3),
                  GpuDeployHeight.Kind.LIFT));
            update(hud, confirm, state);
            hud.draw();
            hud.capture("deploy-chip-height").dispose();
            UiButton deploy = root.findActor("deploy-confirm-done");
            Actor down = root.findActor("deploy-confirm-height-down");
            Actor up = root.findActor("deploy-confirm-height-up");
            Actor clear = root.findActor("deploy-confirm-clear");
            assertTrue(GpuBoardTestUi.shown(deploy), "Deploy stands over the placed unit");
            assertEquals(List.of(UiTheme.upper(GpuDeployHeight.label(GpuDeployHeight.Kind.LIFT, 2))),
                  GpuBoardTestUi.texts(root.findActor("deploy-confirm-stats")), "The height is Deploy's second line");
            assertTrue(GpuBoardTestUi.shown(down) && GpuBoardTestUi.shown(up), "The ends step the height");
            Rectangle chip = GpuHudTestStage.bounds(deploy.getParent());
            assertTrue(GpuHudTestStage.bounds(down).x < GpuHudTestStage.bounds(deploy).x, "Lower leads the chip");
            assertTrue(GpuHudTestStage.bounds(up).x > GpuHudTestStage.bounds(deploy).x, "Higher follows Deploy");
            assertTrue(GpuHudTestStage.bounds(clear).x > GpuHudTestStage.bounds(up).x, "✕ ends the chip");
            assertTrue(GpuBoardTestUi.shown(clear), "✕ takes the unit back off the board");
            assertNull(root.findActor("deploy-height"), "No separate height row");
            Actor left = root.findActor("deploy-confirm-turn-left");
            assertTrue(GpuBoardTestUi.shown(left), "The turn arrows");
            assertTrue(GpuHudTestStage.bounds(left).y + left.getHeight() <= chip.y, "The arrows sit below the chip");
            click(hud, up);
            verify(source).setPlacedHeight(FIRST, 3);

            when(source.heightChoice()).thenReturn(null);
            update(hud, confirm, state);
            hud.draw();
            hud.capture("deploy-chip").dispose();
            assertFalse(GpuBoardTestUi.shown(root.findActor("deploy-confirm-height-up")), "No ends without a choice");
            assertFalse(GpuBoardTestUi.shown(root.findActor("deploy-confirm-stats")), "Deploy reads on one line");
        });
    }

    private static void update(GpuHudTestStage hud, GpuDeployConfirm confirm, GpuHudState state) {
        BoardScene scene = mock(BoardScene.class);
        when(scene.boardId()).thenReturn(0);
        when(scene.commands()).thenReturn(List.of(new BoardScene.Command(DONE, "Deploy", "", true, true, false,
              List.of(), () -> { }, "", null, null)));
        GpuBattleStatus.UnitStatus unit = GpuHudFixtures.unit(FIRST, GpuBattleStatus.Side.OWN, true, true);
        GpuBattleStatus.Snapshot status = GpuHudFixtures.status(1, GamePhase.DEPLOYMENT, true, FIRST, 0, unit);
        GpuHudData panels = new GpuHudData(new GpuBoardActions.PhaseInfo("", false, DONE, "", "", List.of(),
              List.of()), GpuMovePlan.Snapshot.EMPTY, GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY,
              GpuUnitRecord.Snapshot.EMPTY, GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY,
              GpuToasts.Snapshot.EMPTY, RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY);
        GpuBoardSource.Frame frame = GpuHudFixtures.frame(status, panels, scene);
        state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
        GpuHud.HudView view = new GpuHud.HudView(false, false, Map.of(FIRST, new Rectangle(HEAD.x - 30, HEAD.y - 70,
              60, 70)), Map.of(FIRST, HEAD), Map.of(), null, Entity.NONE);
        confirm.update(new GpuHud.Inputs(frame, view, null, GpuHudFixtures.preferences(),
              GpuHud.Metrics.of(hud.width(), hud.height()), List.of()));
    }

    private static void click(GpuHudTestStage hud, Actor actor) {
        var point = hud.stage.stageToScreenCoordinates(
              actor.localToStageCoordinates(new megamek.client.ui.widgets.Vector2(actor.getWidth() / 2, actor.getHeight() / 2)));
        hud.stage.touchDown((int) point.x, (int) point.y, 0, Buttons.LEFT);
        hud.stage.touchUp((int) point.x, (int) point.y, 0, Buttons.LEFT);
    }
}
