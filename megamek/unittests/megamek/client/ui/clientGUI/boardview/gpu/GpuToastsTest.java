/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.overlay.ToastLevel;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Touchable;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;

class GpuToastsTest {

    @Test
    void aToastRepeatingOneStillShowingIsDroppedUntilItsDurationEnds() throws Exception {
        AtomicLong now = new AtomicLong(1000);
        GpuToasts toasts = new GpuToasts(mock(GpuBoardSource.class), now::get);
        int duration = ToastLevel.WARNING.getDefaultDurationMs();
        List<String> texts = GpuTestSupport.onSwing(() -> {
            toasts.add(ToastLevel.WARNING, "Not enough MP", null);
            toasts.add(ToastLevel.WARNING, "Not enough MP", null);
            toasts.add(ToastLevel.INFO, "Not enough MP", null);
            toasts.add(ToastLevel.WARNING, "Something else", null);
            now.addAndGet(duration - 1);
            toasts.add(ToastLevel.WARNING, "Not enough MP", null);
            now.addAndGet(1);
            toasts.add(ToastLevel.WARNING, "Not enough MP", null);
            return toasts.capture().toasts().stream().map(toast -> toast.level() + " " + toast.text()).toList();
        });
        assertEquals(List.of("WARNING Not enough MP", "INFO Not enough MP", "WARNING Something else",
              "WARNING Not enough MP"), texts);
    }

    /**
     * The stack shows each toast once, the newest lowest, and takes no press from the board under it. A toast the full
     * stack dropped leaves at once and the others after their own durations; the snapshot goes on holding them, and a
     * later snapshot shows only what is new. A long text wraps within the stack's width.
     */
    @Test
    void theStackShowsEachToastOnceForItsDurationNewestLowestAndTakesNoPress() {
        GpuHudTestStage.run(hud -> {
            GpuToastStack stack = new GpuToastStack(hud.kit, mock(GpuBoardSource.class),
                  new GpuHudState(new GpuPlaybackHistory(new UnitPlayback())));
            // As the HUD's toast slot: as wide as a toast may be, the stack at its bottom.
            Container<Actor> slot = new Container<>(stack.actor()).bottom();
            slot.setTouchable(Touchable.childrenOnly);
            slot.setBounds(640, 232, GpuToastStack.MAX_WIDTH, 700);
            hud.window.addActor(slot);
            String wordy = "Atlas cannot reach that hex: ".repeat(12).strip();
            GpuToasts.Toast sent = new GpuToasts.Toast(1, ToastLevel.INFO, "Order sent", null, 3000);
            GpuToasts.Toast refused = new GpuToasts.Toast(2, ToastLevel.ERROR, wordy, null, 6000);
            GpuToasts.Toast contact = new GpuToasts.Toast(3, ToastLevel.WARNING, "Sensor contact", null, 3000);

            show(hud, stack, .3f, sent, refused);
            assertEquals(List.of("Order sent", wordy), UiTestStage.texts(stack.actor()));
            List<Actor> rows = List.of(((Group) stack.actor()).getChildren().toArray(Actor[]::new));
            Rectangle older = GpuHudTestStage.bounds(rows.get(0));
            Rectangle newer = GpuHudTestStage.bounds(rows.get(1));
            assertTrue(newer.y + newer.height <= older.y, "the newest toast stands lowest");
            assertTrue(newer.width <= GpuToastStack.MAX_WIDTH + .5f && newer.height > 2 * older.height,
                  "a long text wraps within the stack's width: " + newer);
            Actor pressed = hud.stage.hit(newer.x + 20, newer.y + 10, true);
            assertTrue(pressed == null || !pressed.isDescendantOf(slot), "a press passes through the toasts");

            show(hud, stack, .3f, refused, contact);
            assertEquals(List.of(wordy, "Sensor contact"), UiTestStage.texts(stack.actor()),
                  "the toast the full stack dropped leaves at once");
            show(hud, stack, 4, refused, contact);
            assertEquals(List.of(wordy), UiTestStage.texts(stack.actor()), "each toast stays for its own duration");
            show(hud, stack, 2.5f, refused, contact, new GpuToasts.Toast(4, ToastLevel.SUCCESS, "Hit", null, 3000));
            assertEquals(List.of("Hit"), UiTestStage.texts(stack.actor()), "a toast that left does not show again");
        });
    }

    /** The stack takes a snapshot of these toasts, then its clock runs for {@code seconds} in 50 Hz frames. */
    private static void show(GpuHudTestStage hud, GpuToastStack stack, float seconds, GpuToasts.Toast... toasts) {
        GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, new GpuToasts.Snapshot(List.of(toasts)),
              RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY);
        stack.update(new GpuHud.Inputs(GpuHudFixtures.frame(GpuBattleStatus.Snapshot.EMPTY, panels),
              GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences(), GpuHud.Metrics.of(hud.width(), hud.height()),
              List.of()));
        for (int frame = 0; frame < Math.round(seconds * 50); frame++) {
            hud.stage.act(.02f);
        }
        hud.draw();
    }
}
