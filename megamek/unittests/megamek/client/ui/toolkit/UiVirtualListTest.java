/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import megamek.client.ui.toolkit.UiVirtualList.Range;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import org.junit.jupiter.api.Test;

class UiVirtualListTest {

    @Test
    void onlyTheRowsInViewAreBound() {
        // 100 rows of 20 in a list 2000 high; y runs up from the bottom, so the first rows sit at the top.
        assertEquals(new Range(0, 4), UiVirtualList.visible(2000, 20, 100, 1900, 2000));
        assertEquals(new Range(50, 54), UiVirtualList.visible(2000, 20, 100, 900, 1000));
        assertEquals(new Range(95, 99), UiVirtualList.visible(2000, 20, 100, -50, 100));
    }

    @Test
    void aRowPartlyInViewIsBound() {
        assertEquals(new Range(0, 5), UiVirtualList.visible(2000, 20, 100, 1890, 2000));
        assertEquals(new Range(1, 5), UiVirtualList.visible(2000, 20, 100, 1890, 1975));
    }

    @Test
    void nothingIsBoundWithoutRowsOrView() {
        assertEquals(Range.NONE, UiVirtualList.visible(0, 20, 0, 0, 100));
        assertEquals(Range.NONE, UiVirtualList.visible(2000, 0, 100, 0, 100));
        assertEquals(Range.NONE, UiVirtualList.visible(2000, 20, 100, 100, 100));
        assertEquals(0, Range.NONE.count());
        assertFalse(Range.NONE.contains(0));
        assertTrue(new Range(2, 4).contains(4));
    }

    @Test
    void keysMoveTheSelectionWithinTheList() {
        assertEquals(0, UiVirtualList.step(-1, 10, Keys.DOWN, 5));
        assertEquals(9, UiVirtualList.step(-1, 10, Keys.UP, 5));
        assertEquals(9, UiVirtualList.step(9, 10, Keys.DOWN, 5));
        assertEquals(0, UiVirtualList.step(0, 10, Keys.UP, 5));
        assertEquals(7, UiVirtualList.step(2, 10, Keys.PAGE_DOWN, 5));
        assertEquals(0, UiVirtualList.step(2, 10, Keys.PAGE_UP, 5));
        assertEquals(9, UiVirtualList.step(2, 10, Keys.END, 5));
        assertEquals(0, UiVirtualList.step(6, 10, Keys.HOME, 5));
        assertEquals(-1, UiVirtualList.step(3, 0, Keys.DOWN, 5));
    }

    /**
     * A grid of two columns in a scroll pane 400 units high, which shows four of its rows of 122: only those and one on
     * each side exist, a card that leaves is kept hidden, cards far away are removed and made again when they return,
     * and a titled section starts a new row under its full-width header.
     */
    @Test
    void aCardGridCreatesOnlyTheRowsNearTheViewAndItsCardsStayClickable() {
        UiTestStage.run(ui -> {
            UiCardGrid grid = new UiCardGrid(2, 116, 30, 6);
            ScrollPane scroll = ui.kit.scrollList(grid);
            scroll.setBounds(50, 50, 240, 400);
            ui.stage.addActor(scroll);
            AtomicInteger chosen = new AtomicInteger(-1), created = new AtomicInteger();
            IntFunction<Actor> card = index -> {
                created.incrementAndGet();
                UiButton button = ui.kit.button("hud-plain", null, "Choice " + index, null);
                button.setName("choice-" + index);
                UiKit.onChange(button, () -> chosen.set(index));
                return button;
            };
            grid.items(List.of(new UiCardGrid.Section(null, 1000)), card);
            scrollTo(ui, scroll, 0);
            assertTrue(grid.getChildren().size() <= 12, "offscreen choices create no cards");
            Actor first = grid.findActor("choice-0"), second = grid.findActor("choice-1");
            assertEquals(first.getY(), second.getY(), .01f);
            assertEquals(grid.getWidth(), second.getRight(), .5f, "two columns fill the width");
            int before = created.get();
            scrollTo(ui, scroll, 0);
            assertEquals(before, created.get(), "an unchanged view creates nothing");

            scrollTo(ui, scroll, 5 * 122);
            assertFalse(first.isVisible(), "rows that left the view are hidden");
            before = created.get();
            scrollTo(ui, scroll, 0);
            assertEquals(before, created.get(), "scrolling back a little shows the kept cards");
            assertTrue(first.isVisible());
            scrollTo(ui, scroll, scroll.getMaxY());
            assertNull(first.getStage(), "far rows leave the stage, which releases their previews");
            assertTrue(grid.getChildren().size() <= (6 + 2 * UiCardGrid.KEEP_ROWS) * 2,
                  "a bounded window of cards stays, not every card scrolled past: " + grid.getChildren().size());
            ui.click(grid.findActor("choice-999"));
            assertEquals(999, chosen.get());
            before = created.get();
            scrollTo(ui, scroll, 0);
            assertTrue(created.get() > before && grid.findActor("choice-0").isVisible(),
                  "returning far rows are created again");

            Label light = ui.kit.caption("Light"), heavy = ui.kit.caption("Heavy");
            grid.items(List.of(new UiCardGrid.Section(light, 3), new UiCardGrid.Section(heavy, 400)), card);
            scrollTo(ui, scroll, 0);
            Actor odd = grid.findActor("choice-2"), next = grid.findActor("choice-3");
            assertEquals(grid.getWidth(), light.getWidth(), .5f, "a header spans the grid");
            assertEquals(0, next.getX(), .01f, "the second section starts a new row");
            assertTrue(heavy.getTop() <= odd.getY() + .01f, "its header stands below the first section's last row");
            assertTrue(next.getTop() <= heavy.getY() + .01f, "its cards stand below its header");
            scrollTo(ui, scroll, scroll.getMaxY());
            ui.click(grid.findActor("choice-402"));
            assertEquals(402, chosen.get());
        });
    }

    /** Scrolls the pane to {@code y} at once and draws the two frames a grid takes to follow it. */
    private static void scrollTo(UiTestStage ui, ScrollPane scroll, float y) {
        scroll.setScrollY(y);
        scroll.updateVisualScroll();
        ui.draw();
        ui.draw();
    }

    @Test
    void theStepperKeepsItsValueInRange() {
        assertEquals(1, UiStepper.clamp(-2, 1, 12));
        assertEquals(12, UiStepper.clamp(13, 1, 12));
        assertEquals(6, UiStepper.clamp(6, 1, 12));
    }
}
