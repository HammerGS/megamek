/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static megamek.client.ui.toolkit.UiTestStage.bounds;
import static megamek.client.ui.toolkit.UiTestStage.contains;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.ChangeListener;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Slider;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.TextField;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The kit's small input controls through the stage's own input: what a click, a key or a drag does to each, and the
 * changes its view hears.
 */
class UiKitInputTest {
    private static final String[] ITEMS = { "Standard", "Total Warfare", "Experimental", "Unofficial" };
    private static final List<String> PICKS = List.of("Battle Fists", "Command Mek", "Compact Heat Sinks", "Rugged");

    /** A value a UiNumber previewed, or committed when {@code finished}. */
    private record Change(String value, boolean finished) { }

    // ------------------------------------------------------------------ choices and option bars

    @Test
    void aClickOrKeyFlipsAChoiceOnceADisabledOneIgnoresBothAndGroupedRadiosStaySelected() {
        UiTestStage.run(ui -> {
            UiChoice check = place(ui, ui.kit.check("Double blind", false).mixed(true));
            AtomicInteger changes = count(check);
            ui.click(check);
            assertTrue(check.isChecked(), "a click checks a mixed box");
            assertFalse(check.isMixed());
            ui.click(check.label());
            assertFalse(check.isChecked(), "the label is part of the target");
            ui.stage.setKeyboardFocus(check);
            ui.stage.keyDown(Keys.SPACE);
            assertTrue(check.isChecked());
            ui.stage.keyDown(Keys.ENTER);
            assertFalse(check.isChecked());
            ui.stage.keyDown(Keys.A);
            assertEquals(4, changes.get(), "one change per click, Space or Enter");
            check.setChecked(true);
            assertEquals(4, changes.get(), "a view's own change fires nothing");

            check.setDisabled(true);
            ui.click(check);
            ui.stage.keyDown(Keys.SPACE);
            assertTrue(check.isChecked(), "a disabled choice ignores clicks and keys");
            assertEquals(4, changes.get());

            // Radio buttons of one group.
            UiChoice standard = UiTestStage.place(ui.window, ui.kit.radio("Standard", true), 100, 200);
            UiChoice total = UiTestStage.place(ui.window, ui.kit.radio("Total warfare", false), 100, 300);
            ui.kit.radioGroup(standard, total);
            ui.click(total);
            assertTrue(total.isChecked());
            assertFalse(standard.isChecked());
            ui.click(total);
            assertTrue(total.isChecked(), "a click leaves a selected radio button selected");
            ui.stage.setKeyboardFocus(total);
            ui.stage.keyDown(Keys.SPACE);
            assertTrue(total.isChecked(), "so does Space");
        });
    }

    @Test
    void anOptionBarSelectsByClickOrArrowKeyAndIgnoresBothWhenDisabled() {
        UiTestStage.run(ui -> {
            for (UiOptionBar bar : new UiOptionBar[] { ui.kit.tokenTabs(false, "Unit", "Pilot", "Equipment"),
                  ui.kit.tokenSegmented(true, "Map", "List", "Cards") }) {
                place(ui, bar);
                AtomicInteger changes = count(bar);
                ui.click(bar.option(2));
                assertEquals(2, bar.getSelectedIndex());
                ui.click(bar.option(2));
                assertEquals(1, changes.get(), "a click on the selected option fires nothing");
                bar.select(1);
                assertEquals(1, changes.get(), "a view's own change fires nothing");

                ui.stage.setKeyboardFocus(bar);
                ui.stage.keyDown(Keys.RIGHT);
                ui.stage.keyDown(Keys.RIGHT);
                assertEquals(2, bar.getSelectedIndex(), "the last option stays selected");
                ui.stage.keyDown(Keys.LEFT);
                assertEquals(1, bar.getSelectedIndex());
                assertEquals(3, changes.get(), "one change per move");

                bar.setDisabled(true);
                ui.click(bar.option(0));
                ui.stage.keyDown(Keys.RIGHT);
                assertEquals(1, bar.getSelectedIndex(), "a disabled bar ignores clicks and keys");
                assertEquals(3, changes.get());
                bar.remove();
            }
        });
    }

    // ------------------------------------------------------------------ buttons, checkboxes and search fields

    /**
     * One change per click, and none for a view's own change: a button never presses or releases itself, a checkbox
     * flips, and the search field's clear button, shown only over text, empties it.
     */
    @Test
    void aClickFiresOneChangeAButtonNeverPressesItselfAndClearEmptiesTheSearch() {
        UiTestStage.run(ui -> {
            UiButton walk = place(ui, ui.kit.button("hud", null, "Walk", "3 MP"));
            AtomicInteger clicks = count(walk);
            ui.click(walk);
            assertFalse(walk.isChecked(), "a click never presses the button; its view does");
            walk.pressed(true);
            ui.click(walk);
            assertTrue(walk.isChecked(), "nor releases a pressed one");
            walk.pressed(false);
            assertEquals(2, clicks.get(), "one change per click");
            walk.remove();

            UiKit.Checkbox box = place(ui, ui.kit.checkbox("An option", false));
            AtomicInteger ticks = count(box);
            ui.click(box);
            assertTrue(box.isTicked(), "a click ticks the checkbox");
            ui.click(box.getChildren().getFirst());
            assertFalse(box.isTicked(), "a click on the box itself clears it");
            box.ticked(true);
            assertEquals(2, ticks.get());
            box.remove();

            UiKit.SearchField search = ui.kit.search("Search units...");
            Table row = new Table();
            row.add(search).width(280);
            place(ui, row);
            AtomicInteger edits = count(search.field);
            assertFalse(search.clear.isVisible(), "no clear button over an empty field");
            search.field.setText("atlas");
            ui.draw();
            assertTrue(search.clear.isVisible());
            int typed = edits.get();
            ui.click(search.clear);
            assertEquals("", search.field.getText());
            assertEquals(typed + 1, edits.get(), "clearing reaches the view as one change");
            assertFalse(search.clear.isVisible());
        });
    }

    /** A caption its button cuts short shows whole in a tooltip, ahead of the button's own tip; one that fits none. */
    @Test
    void aCutCaptionShowsWholeInItsTooltipAheadOfTheButtonsOwnTip() {
        UiTestStage.run(ui -> {
            ui.kit.cutTips(ui.stage);
            UiButton cut = ui.kit.button("hud", null, "Engage the nearest enemy unit", null);
            UiButton tipped = ui.kit.button("hud", null, "Withdraw to the northern edge", null);
            UiButton whole = ui.kit.button("hud", null, "Hold", null);
            Table root = new Table();
            for (UiButton button : List.of(cut, tipped, whole)) {
                button.getLabel().setEllipsis(true);
                button.getCell(button.getLabel()).minWidth(0);
                root.add(button).width(90).padRight(20);
            }
            ui.kit.tip(tipped).setText("Ctrl+W");
            place(ui, root);
            assertEquals("ENGAGE THE NEAREST ENEMY UNIT", hoverTip(ui, cut), "a cut caption gets its whole text");
            assertEquals("WITHDRAW TO THE NORTHERN EDGE\nCtrl+W", hoverTip(ui, tipped),
                  "the whole caption leads the button's own tip");
            assertEquals("", hoverTip(ui, whole), "a caption that fits gets no tooltip");
            tipped.getLabel().setText("Go");
            ui.draw();
            assertEquals("Ctrl+W", hoverTip(ui, tipped), "the tip has its own text again once nothing is cut");
        });
    }

    /**
     * A scrolling list holds the wheel only while the pointer is over it, so that elsewhere the wheel reaches the
     * view's own use of it, such as a board's zoom; inside a scrolling pane a list takes it over its rows, and a list
     * with nothing to scroll leaves it to the pane round it.
     */
    @Test
    void aScrollingListHoldsTheWheelOnlyWhileThePointerIsOverItsRows() {
        UiTestStage.run(ui -> {
            Table rows = new Table();
            for (int item = 0; item < 30; item++) {
                rows.add(ui.kit.button("hud-row", null, "Row " + item, null)).growX().row();
            }
            ScrollPane list = ui.kit.scrollList(rows, true);
            Table single = new Table();
            single.add(ui.kit.button("hud-row", null, "Only row", null)).growX();
            ScrollPane still = ui.kit.scrollList(single, true);
            Table body = new Table();
            body.add(list).size(240, 200).row();
            body.add(still).size(240, 80).row();
            body.add().height(400);
            ScrollPane pane = ui.kit.scrollList(body, true, false);
            Table frame = new Table();
            frame.add(pane).size(300, 360);
            place(ui, frame);
            Rectangle area = bounds(list), other = bounds(still), around = bounds(pane);

            hover(ui, area.x + area.width / 3, area.y + area.height - 12);
            assertSame(list, ui.stage.getScrollFocus(), "a row of the list takes the wheel");
            assertTrue(ui.stage.scrolled(0, 1) && list.getScrollY() > 0, "the wheel scrolls the list");
            Vector2 row = hover(ui, area.x + area.width / 3, area.y + 12);
            assertSame(list, ui.stage.getScrollFocus(), "another row keeps it");
            press(ui, row.x, row.y);
            release(ui, row.x, row.y);
            ui.draw();
            assertSame(list, ui.stage.getScrollFocus(), "so does a press on a row");
            hover(ui, other.x + other.width / 3, other.y + other.height - 12);
            assertSame(pane, ui.stage.getScrollFocus(), "a list that cannot scroll leaves the wheel to the pane");
            hover(ui, around.x + around.width + 200, around.y + around.height / 2);
            assertNull(ui.stage.getScrollFocus(), "leaving the lists gives the wheel back");
            float scrolled = list.getScrollY();
            assertFalse(ui.stage.scrolled(0, 1), "so no widget takes the wheel there");
            assertEquals(scrolled, list.getScrollY());
        });
    }

    // ------------------------------------------------------------------ selects and pick lists

    @Test
    void aSelectOpensItsListChoosesOnceAndClosesOnAPressOutsideOrOnItsFace() {
        UiTestStage.run(ui -> {
            UiSelect select = place(ui, ui.kit.tokenSelect(false, ITEMS));
            AtomicInteger changes = count(select);
            ui.click(select);
            UiListPopup list = select.popup();
            assertTrue(select.isOpen());
            assertTrue(bounds(list).y + list.getHeight() <= bounds(select).y, "the list opens below the face");
            ui.move(list.label(3));
            assertEquals(3, list.active(), "the row under the pointer is the active one");
            assertTrue(select.isOpen() && changes.get() == 0, "which neither chooses it nor closes the list");

            ui.click(list.label(2));
            assertFalse(select.isOpen());
            assertEquals("Experimental", select.getSelected());
            assertEquals(1, changes.get());
            ui.click(select);
            ui.click(list.label(2));
            assertEquals(1, changes.get(), "choosing the current item fires nothing");
            select.select(0);
            assertEquals(1, changes.get(), "a view's own change fires nothing");

            ui.click(select);
            clickAway(ui);
            assertFalse(select.isOpen(), "a press outside closes the list");
            ui.click(select);
            ui.click(select);
            assertFalse(select.isOpen(), "a press on the face closes the list and does not reopen it");
            assertEquals(0, select.getSelectedIndex());

            ui.click(select);
            select.setDisabled(true);
            assertFalse(select.isOpen(), "disabling closes the list");
            ui.click(select);
            ui.stage.setKeyboardFocus(select);
            ui.stage.keyDown(Keys.ENTER);
            assertFalse(select.isOpen(), "a disabled select opens by neither click nor key");
        });
    }

    @Test
    void aLongListOpensAboveAFaceWithoutRoomBelowAndFollowsTheKeys() {
        UiTestStage.run(ui -> {
            String[] many = new String[UiListPopup.MAX_ROWS + 5];
            for (int i = 0; i < many.length; i++) {
                many[i] = "Item " + i;
            }
            UiSelect select = place(ui, ui.kit.tokenSelect(true, many));
            select.setY(20);
            AtomicInteger changes = count(select);
            ui.stage.setKeyboardFocus(select);
            ui.stage.keyDown(Keys.DOWN);
            assertTrue(select.isOpen());
            UiListPopup list = select.popup();
            assertTrue(bounds(list).y >= bounds(select).y + select.getHeight(), "the list flips above");
            assertTrue(contains(ui.window, list), "and stays inside the window");
            assertTrue(list.getHeight() < many.length * list.label(0).getParent().getHeight(),
                  "the list caps its rows and scrolls");

            ui.stage.keyDown(Keys.DOWN);
            ui.stage.keyDown(Keys.DOWN);
            assertEquals(2, list.active());
            ui.stage.keyDown(Keys.END);
            ui.stage.keyDown(Keys.DOWN);
            assertEquals(many.length - 1, list.active(), "the last row stays active");
            ui.stage.keyDown(Keys.HOME);
            ui.stage.keyDown(Keys.UP);
            assertEquals(0, list.active(), "the first row stays active");
            ui.stage.keyDown(Keys.DOWN);
            ui.stage.keyDown(Keys.ENTER);
            assertFalse(select.isOpen());
            assertEquals(1, select.getSelectedIndex());
            assertEquals(1, changes.get());
            assertSame(select, ui.stage.getKeyboardFocus(), "the focus comes back to the face");

            ui.stage.keyDown(Keys.SPACE);
            assertTrue(select.isOpen());
            assertEquals(1, list.active(), "the list opens on the current item");
            ui.stage.keyDown(Keys.DOWN);
            ui.stage.keyDown(Keys.ESCAPE);
            assertFalse(select.isOpen());
            assertEquals(1, select.getSelectedIndex(), "Escape closes without a choice");
            assertEquals(1, changes.get());
            assertSame(select, ui.stage.getKeyboardFocus());
        });
    }

    @Test
    void typingInAnOpenListJumpsToTheFirstMatchingRow() {
        UiTestStage.run(ui -> {
            UiListPopup list = new UiListPopup(ui.kit, PICKS.toArray(String[]::new));
            assertTrue(list.typeAhead('c', 0));
            assertEquals(1, list.active());
            assertTrue(list.typeAhead('O', 100));
            assertTrue(list.typeAhead('m', 200));
            assertTrue(list.typeAhead('p', 300));
            assertEquals(2, list.active(), "the prefix grows while keys come quickly");
            assertTrue(list.typeAhead('r', 300 + UiTypeAhead.PAUSE_MS + 1));
            assertEquals(3, list.active(), "a pause starts a new prefix");
            assertFalse(list.typeAhead(' ', 5000), "a space alone is not a prefix");
            assertFalse(list.typeAhead('\n', 5000));
        });
    }

    @Test
    void aPickBecomesAChipThatSwitchesOnAClickAndLeavesByItsCloseGlyph() {
        UiTestStage.run(ui -> {
            UiPickList picks = ui.kit.pickList("Add…", PICKS, true);
            picks.setWidth(400);
            place(ui, picks);
            AtomicInteger changes = count(picks);
            ui.click(picks.select());
            ui.click(picks.select().popup().label(2));
            assertEquals(Map.of(2, true), picks.picks(), "the choice is a must-have");
            assertEquals(-1, picks.select().getSelectedIndex(), "the select goes back to its placeholder");
            place(ui, picks);

            ui.click(picks.chips().get(0));
            assertEquals(Map.of(2, false), picks.picks(), "a click on the chip turns it to must-not-have");
            place(ui, picks);
            ui.click(picks.chips().get(0).getChildren().getLast());
            assertTrue(picks.picks().isEmpty(), "its close glyph removes it, without switching it first");
            assertEquals(3, changes.get(), "one change each");
            picks.set(Map.of(0, true, 3, true));
            assertEquals(2, picks.chips().size());
            assertEquals(3, changes.get(), "set fires nothing");

            // A list without must-nots: the click anywhere on the chip takes it out.
            UiPickList plain = ui.kit.pickList("Add…", PICKS, false).set(Map.of(1, true));
            plain.setWidth(400);
            UiTestStage.place(ui.window, plain, 100, 400);
            ui.click(plain.chips().get(0));
            assertTrue(plain.picks().isEmpty());
        });
    }

    // ------------------------------------------------------------------ steppers

    @Test
    void aStepperStepsOncePerClickAndItsButtonsStayWhateverTheValue() {
        UiTestStage.run(ui -> {
            UiStepper stepper = place(ui, ui.kit.stepper("G", 4, 1, 12));
            AtomicInteger changes = count(stepper);
            float upAt = stepper.up().getX();
            ui.click(stepper.up());
            assertEquals(5, stepper.value());
            ui.click(stepper.down());
            ui.click(stepper.down());
            assertEquals(3, stepper.value());
            assertEquals(3, changes.get(), "one change per step");

            stepper.value(12);
            ui.draw();
            assertEquals(upAt, stepper.up().getX(), .5f, "the value's cell fits the widest value");
            assertTrue(stepper.shown().getPrefWidth() <= stepper.shown().getWidth() + .5f, "which shows whole");
            assertEquals(3, changes.get(), "a view's own change fires nothing");
        });
    }

    @Test
    void aClickOnAStepperValueTypesItEnterOrBlurSetsItWithinTheBoundsAndEscapeDropsIt() {
        UiTestStage.run(ui -> {
            UiStepper stepper = place(ui, ui.kit.stepper("W", 16, -5, 200));
            float downAt = stepper.down().getX();
            float upAt = stepper.up().getX();
            AtomicInteger changes = count(stepper);
            ui.click(stepper.shown());
            assertTrue(stepper.typing());
            assertSame(stepper.field(), ui.stage.getKeyboardFocus(), "the field takes the keys");
            assertEquals(downAt, stepper.down().getX(), .5f, "the − stays put while typing");
            assertEquals(upAt, stepper.up().getX(), .5f, "the + stays put while typing");
            ui.type("200");
            assertEquals(16, stepper.value(), "keys alone do not set the value");
            assertEquals(0, changes.get());
            // The widest value fills the field: the caret at its first digit must scroll none of it out.
            ui.key(Keys.HOME);
            assertEquals(3, glyphs(stepper.field()), "the typed value shows whole");
            ui.key(Keys.ENTER);
            assertFalse(stepper.typing());
            assertEquals(200, stepper.value());
            assertEquals(1, changes.get(), "one change for the typed value");
            assertEquals(upAt, stepper.up().getX(), .5f, "the buttons are back where they were");

            ui.click(stepper.shown());
            ui.type("-9");
            ui.key(Keys.ENTER);
            assertEquals(-5, stepper.value(), "brought within the bounds; a minus leads when they go below zero");
            ui.click(stepper.shown());
            ui.type("4");
            ui.key(Keys.ESCAPE);
            assertFalse(stepper.typing());
            assertEquals(-5, stepper.value(), "Escape drops the typed value");
            ui.click(stepper.shown());
            ui.type("12");
            ui.stage.setKeyboardFocus(null);
            ui.draw();
            assertFalse(stepper.typing());
            assertEquals(12, stepper.value(), "leaving the field sets it");
            assertEquals(3, changes.get());

            UiStepper selector = UiTestStage.place(ui.window, ui.kit.selector(List.of("Low", "High"), 0), 100, 200);
            ui.click(selector.shown());
            assertFalse(selector.typing(), "a selector takes no typing");
        });
    }

    // ------------------------------------------------------------------ numbers

    @Test
    void aNumbersCaptionOpensItsSliderOnAClickScrubsOnADragAndTypingCommitsOnBlur() {
        UiTestStage.run(ui -> {
            List<Change> events = new ArrayList<>();
            AtomicBoolean enabled = new AtomicBoolean();
            UiNumber number = number(ui, events, "Height", 2, -10, 30, .1);
            number.withCheckbox(false, enabled::set);
            ui.draw();
            ui.click(number.findActor("number-enabled"));
            assertTrue(enabled.get());
            assertTrue(events.isEmpty() && !number.editing(), "the checkbox neither edits nor opens the slider");

            // A click opens the slider without an edit; a press outside closes it.
            Actor caption = number.findActor("editor-scrub-Height");
            Actor popup = ui.stage.getRoot().findActor("editor-number-popup");
            Label readout = ui.stage.getRoot().findActor("editor-slider-value-Height");
            ui.click(caption);
            assertTrue(number.editing() && popup.isVisible());
            assertTrue(events.isEmpty(), "opening the slider does not edit the value");
            assertTrue(contains(popup, readout) && readout.getWidth() >= readout.getPrefWidth(),
                  "the value shows whole inside the popup");
            clickAway(ui);
            assertFalse(number.editing());

            // A drag scrubs a tenth per four units, the pointer held meanwhile: previews until the release commits
            // once and closes the slider.
            Vector2 at = UiTestStage.move(ui.stage, caption);
            press(ui, at.x, at.y);
            assertTrue(UiCursorCapture.active());
            drag(ui, at.x + 40, at.y);
            assertEquals(new Change("3", false), events.getLast());
            assertEquals("3", readout.getText().toString(), "the popup follows the scrub");
            release(ui, at.x + 40, at.y);
            assertFalse(UiCursorCapture.active());
            assertEquals(new Change("3", true), events.getLast());
            assertEquals(1, finished(events));
            assertFalse(number.editing(), "releasing a caption drag closes its slider");

            // Typing commits on blur; Escape and an entry that is no number keep the value.
            TextField field = number.findActor("editor-Height");
            enter(ui, field, "4.5");
            assertEquals(new Change("4.5", true), events.getLast());
            ui.stage.setKeyboardFocus(field);
            field.setText("99");
            ui.stage.keyDown(Keys.ESCAPE);
            assertEquals("4.5", field.getText());
            enter(ui, field, "NaN");
            assertEquals("4.5", field.getText());
            assertEquals(2, finished(events));

            press(ui, at.x, at.y);
            drag(ui, at.x + 20, at.y);
            ui.stage.cancelTouchFocus();
            assertEquals(new Change("5", true), events.getLast(), "a cancelled drag commits its last preview");
            assertFalse(number.editing() || UiCursorCapture.active());

            int before = events.size();
            number.value(-2.5);
            assertEquals(before, events.size(), "a snapshot's value is silent");
            ui.click(caption);
            assertEquals("-2.5", readout.getText().toString(), "and shows when the slider opens again");

            // However else a press on the caption ends, the pointer it held is free again.
            for (Runnable end : new Runnable[] { number::dismiss, number::remove, number::close }) {
                press(ui, at.x, at.y);
                assertTrue(UiCursorCapture.active());
                end.run();
                assertFalse(number.editing() || UiCursorCapture.active(), "the gesture's end restores the cursor");
                ui.stage.addActor(number);
            }
        });
    }

    @Test
    void aNumbersSliderPreviewsWhileHeldCommitsOnReleaseAndKeepsTheArrowKeysUntilBlur() {
        UiTestStage.run(ui -> {
            List<Change> events = new ArrayList<>();
            UiNumber number = number(ui, events, "Height", 2, -10, 30, .1);
            ui.click(number.findActor("editor-scrub-Height"));
            Slider slider = ui.stage.getRoot().findActor("editor-slider-Height");
            Vector2 track = UiTestStage.move(ui.stage, slider);
            press(ui, track.x, track.y);
            drag(ui, track.x + 35, track.y);
            Change dragged = events.getLast();
            assertTrue(!dragged.finished() && Double.parseDouble(dragged.value()) > 10, "a preview: " + dragged);
            assertEquals(0, finished(events));
            release(ui, track.x + 35, track.y);
            assertEquals(new Change(dragged.value(), true), events.getLast());
            assertTrue(number.editing(), "the slider stays open for the arrow keys");
            assertSame(slider, ui.stage.getKeyboardFocus());

            float value = slider.getValue();
            assertTrue(ui.stage.keyDown(Keys.RIGHT));
            assertEquals(value + .1f, slider.getValue(), .0001f);
            assertEquals(new Change(UiNumber.format(slider.getValue()), false), events.getLast());
            assertTrue(ui.stage.keyUp(Keys.RIGHT));
            assertEquals(new Change(UiNumber.format(slider.getValue()), true), events.getLast());

            // A press outside while a key is held commits once and closes; the keys then go elsewhere.
            assertTrue(ui.stage.keyDown(Keys.LEFT));
            clickAway(ui);
            assertNull(ui.stage.getKeyboardFocus());
            assertFalse(number.editing());
            assertEquals(new Change(UiNumber.format(value), true), events.getLast());
            ui.stage.keyUp(Keys.LEFT);
            assertFalse(ui.stage.keyDown(Keys.RIGHT));
            assertEquals(value, slider.getValue(), .0001f);
            assertEquals(3, finished(events), "the release, the key and the blur commit once each");
        });
    }

    @Test
    void straightDragsTurnAnAngleAcrossTheSeamAndAClickOnItsDialPointsIt() {
        UiTestStage.run(ui -> {
            List<Change> events = new ArrayList<>();
            UiNumber number = number(ui, events, "Z", 170, -180, 180, 1).angle();
            ui.draw();
            Vector2 at = UiTestStage.move(ui.stage, number.findActor("editor-scrub-Z"));
            // From the caption, half a degree per unit: right and up add, left and down subtract, across the seam.
            press(ui, at.x, at.y);
            drag(ui, at.x + 30, at.y);
            assertEquals(new Change("-175", false), events.getLast(), "right adds");
            drag(ui, at.x + 30, at.y - 20);
            assertEquals(new Change("-165", false), events.getLast(), "up adds");
            drag(ui, at.x - 30, at.y + 40);
            assertEquals(new Change("135", false), events.getLast(), "left and down subtract");
            release(ui, at.x - 30, at.y + 40);
            assertEquals(new Change("135", true), events.getLast());
            assertEquals(1, finished(events));
            assertFalse(number.editing());

            // A caption click opens the dial, which a straight drag turns the same way.
            ui.click(number.findActor("editor-scrub-Z"));
            Actor dial = ui.stage.getRoot().findActor("editor-dial-Z");
            // Zero points up and values turn clockwise, so 135 degrees lies at -45 from the right.
            Vector2 grip = dialPoint(ui, dial, -45);
            press(ui, grip.x, grip.y);
            assertTrue(UiCursorCapture.active());
            drag(ui, grip.x, grip.y - 50);
            assertEquals(new Change("160", false), events.getLast(), "up on the dial adds");
            release(ui, grip.x, grip.y - 50);
            assertEquals(new Change("160", true), events.getLast());
            assertFalse(UiCursorCapture.active());
            assertFalse(number.editing());

            // A click on the dial points it there, as a compass reads: the right is 90, the left -90, the top 0.
            for (int[] aim : new int[][] { { 0, 90 }, { 180, -90 }, { 90, 0 } }) {
                ui.click(number.findActor("editor-scrub-Z"));
                Vector2 point = dialPoint(ui, dial, aim[0]);
                press(ui, point.x, point.y);
                release(ui, point.x, point.y);
                assertEquals(new Change(String.valueOf(aim[1]), true), events.getLast());
            }
            TextField field = number.findActor("editor-Z");
            enter(ui, field, "725");
            assertEquals("5", field.getText(), "a typed angle wraps too");
        });
    }

    @Test
    void scrubbingANumberStopsAtItsMinimumWhileTypingDoesNot() {
        UiTestStage.run(ui -> {
            List<Change> events = new ArrayList<>();
            UiNumber number = number(ui, events, "Offset", 2, 0, 30, .1);
            Vector2 at = UiTestStage.move(ui.stage, number.findActor("editor-scrub-Offset"));
            TextField field = number.findActor("editor-Offset");
            Slider slider = ui.stage.getRoot().findActor("editor-slider-Offset");
            // A tenth per four units: 400 to the left would reach -8.
            press(ui, at.x, at.y);
            drag(ui, at.x - 400, at.y);
            release(ui, at.x - 400, at.y);
            assertEquals(new Change("0", true), events.getLast(), "scrubbing stops at the minimum");
            enter(ui, field, "-3");
            assertEquals(new Change("-3", true), events.getLast(), "typing is not limited");

            int before = events.size();
            press(ui, at.x, at.y);
            drag(ui, at.x - 400, at.y);
            assertEquals(before, events.size(), "scrubbing never takes a typed value further below the minimum");
            assertEquals(-3, slider.getMinValue(), 1e-4, "the slider reaches down to the typed value only");
            drag(ui, at.x + 40, at.y);
            release(ui, at.x + 40, at.y);
            assertEquals(new Change("-2", true), events.getLast(), "scrubbing upward works");

            enter(ui, field, "1");
            press(ui, at.x, at.y);
            drag(ui, at.x - 400, at.y);
            assertEquals(0, slider.getMinValue(), 1e-4, "an earlier typed value does not widen a later gesture");
            release(ui, at.x - 400, at.y);
            assertEquals(new Change("0", true), events.getLast());
        });
    }

    @Test
    void aDoubleClickOnANumbersCaptionResetsItOnceToTheValueNearestZero() {
        UiTestStage.run(ui -> {
            List<Change> events = new ArrayList<>();
            UiNumber offset = number(ui, events, "Offset", 7.5, 0, 30, .1);
            UiNumber scale = number(ui, events, "Scale", 2, .05, 8, .05);
            scale.setY(250);
            ui.draw();
            Actor caption = offset.findActor("editor-scrub-Offset");
            UiTestStage.click(ui.stage, caption, Buttons.LEFT);
            UiTestStage.click(ui.stage, caption, Buttons.LEFT);
            assertEquals(List.of(new Change("0", true)), events, "one committed reset and no scrub steps");
            assertFalse(offset.editing(), "the reset closes the slider");
            UiTestStage.click(ui.stage, caption, Buttons.LEFT);
            assertEquals(1, events.size(), "a third click opens the slider instead of resetting again");
            assertTrue(offset.editing());
            offset.dismiss();

            // Zero lies outside this range: the reset takes the value nearest to it.
            UiTestStage.click(ui.stage, scale.findActor("editor-scrub-Scale"), Buttons.LEFT);
            UiTestStage.click(ui.stage, scale.findActor("editor-scrub-Scale"), Buttons.LEFT);
            assertEquals(new Change("0.05", true), events.getLast());
            assertEquals(2, events.size());
        });
    }

    // ------------------------------------------------------------------ helpers

    /** Puts {@code actor} in the window at its preferred size, a table at a width set before, and draws a frame. */
    private static <T extends Actor> T place(UiTestStage ui, T actor) {
        UiTestStage.place(ui.window, actor, 100, 100);
        ui.draw();
        return actor;
    }

    /** A number 320 units wide on the stage, whose previews and commits go to {@code events}. */
    private static UiNumber number(UiTestStage ui, List<Change> events, String name, double value, double min,
          double max, double step) {
        UiNumber number = new UiNumber(ui.kit, ui.stage, name, value, min, max, step,
              (text, finished) -> events.add(new Change(text, finished)));
        ui.stage.addActor(number);
        number.setBounds(100, 350, 320, 36);
        ui.draw();
        return number;
    }

    private static long finished(List<Change> events) {
        return events.stream().filter(Change::finished).count();
    }

    /** Where the dial's ring lies at {@code angle} degrees from its right, counter-clockwise, in pointer pixels. */
    private static Vector2 dialPoint(UiTestStage ui, Actor dial, double angle) {
        double radians = Math.toRadians(angle);
        return ui.stage.stageToScreenCoordinates(dial.localToStageCoordinates(new Vector2(
              dial.getWidth() / 2 + 46 * (float) Math.cos(radians),
              dial.getHeight() / 2 + 46 * (float) Math.sin(radians))));
    }

    /** Counts every ChangeEvent that reaches {@code actor}, its parts' included. */
    private static AtomicInteger count(Actor actor) {
        AtomicInteger changes = new AtomicInteger();
        actor.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor target) {
                changes.incrementAndGet();
            }
        });
        return changes;
    }

    /** How many glyphs of its text {@code field} draws: those its width shows. */
    private static int glyphs(TextField field) {
        TestBatch batch = new TestBatch(field.getStage().host());
        field.draw(batch, 1);
        return field.getStyle().font.textures().stream().mapToInt(batch::quads).sum();
    }

    /** Replaces the field's text and leaves the field, as typing and a click elsewhere do. */
    private static void enter(UiTestStage ui, TextField field, String text) {
        ui.stage.setKeyboardFocus(field);
        field.setText(text);
        ui.stage.setKeyboardFocus(null);
    }

    /** Moves the pointer to a stage point and draws a frame, which fires its enter and exit; returns its pixel. */
    private static Vector2 hover(UiTestStage ui, float x, float y) {
        Vector2 pixel = ui.stage.stageToScreenCoordinates(new Vector2(x, y));
        ui.stage.mouseMoved(Math.round(pixel.x), Math.round(pixel.y));
        ui.draw();
        return pixel;
    }

    /** The tooltip text the actor shows once the pointer comes onto it from the bare window; "" for none. */
    private static String hoverTip(UiTestStage ui, Actor actor) {
        hover(ui, 0, 0);
        ui.move(actor);
        String text = "";
        for (var listener : actor.getListeners()) {
            if (listener instanceof UiTip tip) {
                text = tip.shown();
            }
        }
        return text;
    }

    /** A click on the bare window, away from every control. */
    private static void clickAway(UiTestStage ui) {
        press(ui, 5, 5);
        release(ui, 5, 5);
    }

    private static void press(UiTestStage ui, float x, float y) {
        ui.stage.touchDown((int) x, (int) y, 0, Buttons.LEFT);
    }

    private static void drag(UiTestStage ui, float x, float y) {
        ui.stage.touchDragged((int) x, (int) y, 0);
    }

    private static void release(UiTestStage ui, float x, float y) {
        ui.stage.touchUp((int) x, (int) y, 0, Buttons.LEFT);
    }
}
