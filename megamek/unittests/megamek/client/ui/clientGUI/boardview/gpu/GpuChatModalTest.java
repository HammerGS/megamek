/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.ClearRows;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogAnswer;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogField;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogKind;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRequest;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRow;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.FieldKind;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiMenuList;
import megamek.client.ui.toolkit.UiPopover;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.TextField;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.mockito.ArgumentCaptor;

/**
 * The chat panel and the native modal dialog (C.1 G15) in the real HUD over a mocked source, with the keys and
 * presses the window passes on: the chat's Enter, Esc, draft and unread dot, and every kind of modal request answered
 * exactly once with what the player chose, ticked or typed.
 */
class GpuChatModalTest {
    private static final String DRAFT = "Moving Alpha to the ridge";
    private static final int BLUE = 0xFF2D6CC4;

    /** The real HUD over a mocked source, one stage unit a pixel of the harness's window. */
    private static final class Hud implements AutoCloseable {
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuChat chat = mock(GpuChat.class);
        final GpuHud hud;

        Hud(GpuHudTestStage harness) {
            when(source.record()).thenReturn(mock(GpuUnitRecord.class));
            when(source.chat()).thenReturn(chat);
            hud = new GpuHud(source, harness.theme.skin, new TestBatch(harness.host), new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            hud.resize(harness.width(), harness.height(), 1);
        }

        /** One frame of the window: the chat lines and the pending dialog, then a draw, which lays the HUD out. */
        void show(List<GpuChat.ChatLine> lines, DialogRequest dialog) {
            show(GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0),
                  new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
                        GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
                        GpuFirePreview.Snapshot.NONE, new GpuChat.Snapshot(lines), GpuToasts.Snapshot.EMPTY,
                        RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY)), dialog);
        }

        void show(GpuBoardSource.Frame frame, DialogRequest dialog) {
            hud.update(frame, GpuHud.HudView.EMPTY, dialog, GpuHudFixtures.preferences());
            hud.draw();
        }

        /** A movement turn's frame with the pending dialog, twice: the dialog takes its size in the first layout. */
        void ask(DialogRequest dialog) {
            show(List.of(), dialog);
            show(List.of(), dialog);
        }

        /** A key press and release, as the board view passes them on; true when the HUD consumed the press. */
        boolean key(int key, int awt) {
            boolean consumed = hud.keyDown(key, awt, 0);
            hud.keyUp(key, awt);
            return consumed;
        }

        void type(String text) {
            for (char character : text.toCharArray()) {
                hud.keyTyped(character);
            }
        }

        void click(Actor actor) {
            UiTestStage.click(hud.stage, actor, Buttons.LEFT);
        }

        <T extends Actor> T find(String name) {
            return hud.stage.getRoot().findActor(name);
        }

        Actor focus() {
            return hud.stage.getKeyboardFocus();
        }

        /** Request {@code id} was answered exactly once, with {@code expected}. */
        void answered(long id, DialogAnswer expected) {
            ArgumentCaptor<DialogAnswer> answer = ArgumentCaptor.forClass(DialogAnswer.class);
            verify(source, times(1)).answer(eq(id), answer.capture());
            assertEquals(expected, answer.getValue());
        }

        @Override
        public void close() {
            hud.dispose();
        }
    }

    @Test
    void theChatOpensFocusedSendsItsDraftOnceAndKeepsItWhileClosed() {
        GpuHudTestStage.run(harness -> {
            try (Hud hud = new Hud(harness)) {
                String system = Messages.getString("GpuBoard.hud.chat.system");
                List<GpuChat.ChatLine> lines = new ArrayList<>(List.of(
                      new GpuChat.ChatLine(1, system, "Game saved to quicksave", true, 0),
                      new GpuChat.ChatLine(2, "Princess", "Good luck", false, BLUE)));
                hud.show(lines, null);
                UiButton button = hud.find("chat-button");
                Actor panel = hud.find("chat-panel");
                TextField field = hud.find("chat-input");
                assertFalse(UiTestStage.shown(panel), "the chat starts collapsed");
                assertTrue(dot(button), "lines nobody read light the button's dot");

                // Enter opens the chat with its field focused; the window types Enter's newline next.
                assertTrue(hud.key(Keys.ENTER, KeyEvent.VK_ENTER));
                hud.hud.keyTyped('\n');
                hud.type(DRAFT);
                hud.show(lines, null);
                assertTrue(UiTestStage.shown(panel) && button.isChecked());
                assertFalse(dot(button), "opening the chat reads its lines");
                assertEquals(DRAFT, field.getText());
                assertSame(field, hud.focus());

                // The first Esc ends the typing and the second closes the chat; the draft stays in the field.
                assertTrue(hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE));
                assertNull(hud.focus());
                assertTrue(hud.hud.state.chatOpen);
                assertTrue(hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE));
                hud.show(lines, null);
                assertFalse(UiTestStage.shown(panel));
                hud.click(button);
                hud.show(lines, null);
                assertTrue(UiTestStage.shown(panel), "the button opens the chat again");
                assertEquals(DRAFT, field.getText(), "with the draft kept");
                assertSame(field, hud.focus(), "and the field focused");

                // Enter sends the draft once and keeps the focus; a blank line is never sent. Send posts the same way.
                assertTrue(hud.key(Keys.ENTER, KeyEvent.VK_ENTER));
                verify(hud.chat).send(DRAFT);
                assertEquals("", field.getText());
                assertSame(field, hud.focus());
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                hud.type("   ");
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                verify(hud.chat, times(1)).send(any());
                field.setText("");
                hud.type("Roger");
                hud.click(hud.find("chat-send"));
                verify(hud.chat).send("Roger");
                assertSame(field, hud.focus(), "Send gives the focus back to the field");

                // More lines than the panel holds: a player's consecutive lines share one heading, and the newest
                // is in view.
                for (int id = 3; id <= 16; id++) {
                    lines.add(new GpuChat.ChatLine(id, "Player", "Line " + id, false, BLUE));
                }
                hud.show(lines, null);
                hud.show(lines, null);
                ScrollPane scroll = all(panel, ScrollPane.class).getFirst();
                List<String> shown = UiTestStage.texts(scroll.getActor());
                assertEquals(List.of(system, "Game saved to quicksave", "Princess", "Good luck", "Player", "Line 3",
                      "Line 4"), shown.subList(0, 7));
                assertEquals(lines.size() + 3, shown.size(), "one heading for the player's fourteen lines");
                assertTrue(scroll.getMaxY() > 0, "the lines overflow the panel");
                assertEquals(scroll.getMaxY(), scroll.getScrollY(), .5f, "the newest line is in view");

                // A line that arrives while the chat is closed lights the dot until the chat opens.
                hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE);
                hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE);
                hud.show(lines, null);
                assertFalse(dot(button), "every line was read");
                lines.add(new GpuChat.ChatLine(17, system, "Princess has disconnected.", true, 0));
                hud.show(lines, null);
                assertTrue(dot(button));

                // The command key opens the chat focused, and its "/" starts the message.
                field.setText("");
                assertTrue(hud.key(Keys.SLASH, KeyEvent.VK_SLASH));
                hud.type("/who");
                assertTrue(hud.hud.state.chatOpen);
                assertEquals("/who", field.getText());
            }
        });
    }

    @Test
    void aMessageIsAnsweredOnceByItsButtonsEnterOrEscAlsoBeforeABoardExists() {
        GpuHudTestStage.run(harness -> {
            try (Hud hud = new Hud(harness)) {
                GpuBoardSource.Frame noBoard = new GpuBoardSource.Frame(null, List.of(), null, List.of(), "", null, 0,
                      "", null, GpuReportLog.Snapshot.EMPTY, GpuBattleStatus.Snapshot.EMPTY, GpuHudData.EMPTY);
                // A bother nag: no default button, Esc is the close box, the checkbox as the player left it.
                DialogRequest nag = message(11, "This unit will make a piloting skill roll:\r\n- entering rubble\n\t"
                      + "from the north.", List.of("Yes", "No"), -1, "Do not ask me again");
                hud.show(noBoard, nag);
                hud.show(noBoard, nag);
                Actor modal = hud.find("modal-dialog");
                assertTrue(UiTestStage.shown(modal), "the dialog shows without a board");
                List<String> texts = UiTestStage.texts(modal);
                assertTrue(texts.contains("This unit will make a piloting skill roll:\n- entering rubble\n    from the "
                      + "north."), "one break for a Windows line break, spaces for a tab: " + texts);
                assertTrue(hud.key(Keys.ENTER, KeyEvent.VK_ENTER));
                verify(hud.source, never()).answer(anyLong(), any());
                assertTrue(hud.key(Keys.SPACE, KeyEvent.VK_SPACE), "Space ticks the checkbox");
                assertTrue(hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE));
                DialogAnswer closed = new DialogAnswer(-1, List.of(), null, true, List.of());
                hud.answered(11, closed);
                hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE);
                hud.click(button(modal, "YES"));
                hud.answered(11, closed);
                assertTrue(button(modal, "YES").isDisabled(), "an answered dialog takes no more input");

                // Enter presses the default button; a click its own; the dialog's close button is the close box.
                hud.show(noBoard, message(12, "Charge the Atlas?", List.of("Yes", "No"), 0, ""));
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                hud.answered(12, new DialogAnswer(0, List.of(), null, false, List.of()));
                List<String> options = List.of("Deploy", "Leave it", "Cancel");
                hud.show(noBoard, message(13, "This unit cannot survive there.", options, 2, ""));
                hud.click(button(hud.find("modal-dialog"), "LEAVE IT"));
                hud.answered(13, new DialogAnswer(1, List.of(), null, false, List.of()));
                hud.show(noBoard, message(14, "This unit cannot survive there.", options, 2, ""));
                hud.click(all(hud.find("modal-dialog"), UiButton.class).getFirst());
                hud.answered(14, new DialogAnswer(-1, List.of(), null, false, List.of()));
                hud.show(noBoard, null);
                assertFalse(UiTestStage.shown(modal));
            }
        });
    }

    @Test
    void aListChoosesOrTicksItsRowsWithinTheMaximumAndAnswersThem() {
        GpuHudTestStage.run(harness -> {
            try (Hud hud = new Hud(harness)) {
                List<DialogRow> units = List.of(new DialogRow("Atlas AS7-D (100t)", "Pilot R. Hayes", null, true),
                      new DialogRow("Locust LCT-1V (20t)", "", null, false),
                      new DialogRow("Archer ARC-2R (70t)", "", null, true));
                hud.ask(list(21, DialogKind.CHOICE, units, List.of(0), null));
                Actor modal = hud.find("modal-dialog");
                assertTrue(rows(modal).getFirst().isChecked(), "the initial row is the choice");
                hud.key(Keys.DOWN, KeyEvent.VK_DOWN);
                assertTrue(rows(modal).get(2).isChecked(), "Down skips the row that cannot be chosen");
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                hud.answered(21, new DialogAnswer(0, List.of(2), null, false, List.of()));

                // A double click confirms its row; Esc answers the cancel button without a row.
                hud.ask(list(22, DialogKind.CHOICE, units, List.of(), null));
                hud.click(rows(modal).get(2));
                hud.click(rows(modal).get(2));
                hud.answered(22, new DialogAnswer(0, List.of(2), null, false, List.of()));
                hud.ask(list(23, DialogKind.CHOICE, units, List.of(0), null));
                hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE);
                hud.answered(23, new DialogAnswer(1, List.of(), null, false, List.of()));

                // A long list scrolls and opens with its initial row in view.
                List<DialogRow> hexes = new ArrayList<>();
                for (int row = 1; row <= 40; row++) {
                    hexes.add(new DialogRow(String.format("Hex 08%02d", row), "", null, true));
                }
                DialogRequest far = list(24, DialogKind.CHOICE, hexes, List.of(33), null);
                hud.ask(far);
                hud.show(List.of(), far);
                ScrollPane scroll = all(modal, ScrollPane.class).stream()
                      .filter(pane -> pane.getActor() instanceof UiMenuList).findFirst().orElseThrow();
                Rectangle view = GpuHudTestStage.bounds(scroll);
                Rectangle chosen = GpuHudTestStage.bounds(rows(modal).get(33));
                assertTrue(scroll.getMaxY() > 0, "the list scrolls");
                assertTrue(chosen.y >= view.y - .5f && chosen.y + chosen.height <= view.y + view.height + .5f,
                      "the initial row " + chosen + " is in view " + view);

                // MULTI with a maximum of 2: a third tick is refused until one is cleared, and Select All with it.
                List<DialogRow> bays = List.of(new DialogRow("Bay 1: Atlas", "", null, true),
                      new DialogRow("Bay 2: Archer", "", null, true), new DialogRow("Bay 3: Locust", "", null, true),
                      new DialogRow("Bay 4: empty", "", null, false));
                hud.ask(list(31, DialogKind.MULTI, bays, List.of(), 2));
                List<UiButton> rows = rows(modal);
                assertTrue(button(modal, "SELECT ALL").isDisabled(), "all three rows would exceed the maximum");
                hud.click(rows.get(0));
                hud.click(rows.get(1));
                assertTrue(ticked(rows.get(0)) && ticked(rows.get(1)));
                assertTrue(rows.get(2).isDisabled(), "a third tick is refused");
                hud.click(rows.get(2));
                assertFalse(ticked(rows.get(2)));
                assertTrue(hud.key(Keys.SPACE, KeyEvent.VK_SPACE), "Space clears the highlighted row");
                assertFalse(ticked(rows.get(1)));
                hud.click(rows.get(2));
                hud.click(button(modal, "OK"));
                hud.answered(31, new DialogAnswer(0, List.of(0, 2), null, false, List.of()));

                // It opens with its initial rows ticked, and Clear All unticks them. Select All ticks every row that can
                // be ticked. The request's own button clears the ticks of its rows alone and is spent once none of
                // them is ticked.
                hud.ask(new DialogRequest(32, DialogKind.MULTI, "Load unit", "Which unit do you want to load?", false,
                      List.of("OK", "Cancel"), 0, 1, bays, List.of(0, 2), "", false, null, null, null, List.of(),
                      null, new ClearRows("Leave the heavy units", "", List.of(0, 1))));
                rows = rows(modal);
                assertTrue(ticked(rows.get(0)) && !ticked(rows.get(1)) && ticked(rows.get(2)), "the initial rows");
                hud.click(button(modal, "CLEAR ALL"));
                assertTrue(rows.stream().noneMatch(GpuChatModalTest::ticked), "Clear All unticks them");
                UiButton leave = button(modal, "LEAVE THE HEAVY UNITS");
                assertTrue(leave.isDisabled(), "none of its rows is ticked yet");
                hud.click(button(modal, "SELECT ALL"));
                assertTrue(ticked(rows.get(0)) && ticked(rows.get(1)) && ticked(rows.get(2)) && !ticked(rows.get(3)));
                hud.click(leave);
                assertTrue(!ticked(rows.get(0)) && !ticked(rows.get(1)) && ticked(rows.get(2)), "only its own rows");
                assertTrue(leave.isDisabled());
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                hud.answered(32, new DialogAnswer(0, List.of(2), null, false, List.of()));
            }
        });
    }

    @Test
    void anInputTakesOnlyItsRangeAndAFormAnswersEveryField() {
        GpuHudTestStage.run(harness -> {
            try (Hud hud = new Hud(harness)) {
                hud.ask(new DialogRequest(41, DialogKind.INPUT, "Vibrabomb setting",
                      "Select a setting (10-200 tons):", false, List.of("OK"), 0, -1, List.of(), List.of(), "", false,
                      "10", 10, 200, List.of()));
                Actor modal = hud.find("modal-dialog");
                TextField field = all(modal, TextField.class).getFirst();
                assertSame(field, hud.focus(), "the field takes the keyboard");
                hud.type("5");
                assertEquals("5", field.getText(), "typing replaces the initial value");
                assertTrue(button(modal, "OK").isDisabled(), "5 is out of the range");
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                verify(hud.source, never()).answer(anyLong(), any());
                hud.type("x0");
                assertEquals("50", field.getText(), "numbers only");
                hud.key(Keys.ENTER, KeyEvent.VK_ENTER);
                hud.answered(41, new DialogAnswer(0, List.of(), "50", false, List.of()));

                // A FORM answers each field's value: Tab moves between its text fields, a choice opens its list.
                DialogRequest form = new DialogRequest(51, DialogKind.FORM, "Minefield", "Set the minefield.", false,
                      List.of("OK", "Cancel"), 0, 1, List.of(), List.of(), "", false, null, null, null, List.of(
                      new DialogField("Density", FieldKind.INTEGER, List.of(), 5, 35, "20"),
                      new DialogField("Name", FieldKind.TEXT, List.of(), 0, 0, "Gate"),
                      new DialogField("Server Password:", FieldKind.PASSWORD, List.of(), 0, 0, ""),
                      new DialogField("Facing", FieldKind.CHOICE, List.of("N", "NE", "SE"), 0, 0, "NE"),
                      new DialogField("Armed", FieldKind.CHECKBOX, List.of(), 0, 0, "false")));
                hud.ask(form);
                hud.type("30");
                hud.key(Keys.TAB, KeyEvent.VK_TAB);
                hud.type("North");
                hud.key(Keys.TAB, KeyEvent.VK_TAB);
                hud.type("atlas-7d");
                assertTrue(all(modal, TextField.class).get(2).isPasswordMode(), "the password shows as bullets");
                UiButton facing = button(modal, "NE");
                hud.click(facing);
                hud.show(List.of(), form);
                UiPopover choices = all(modal, UiPopover.class).getFirst();
                assertTrue(choices.isVisible(), "the choice opens its list");
                hud.key(Keys.ESCAPE, KeyEvent.VK_ESCAPE);
                assertFalse(choices.isVisible(), "Esc closes the open list first");
                verify(hud.source, never()).answer(eq(51L), any());
                hud.click(facing);
                hud.show(List.of(), form);
                hud.click(button(choices, "SE"));
                assertFalse(choices.isVisible());
                hud.click(all(modal, Label.class).stream().filter(label -> label.textEquals("Armed")).findFirst()
                      .orElseThrow());
                hud.click(button(modal, "OK"));
                hud.answered(51, new DialogAnswer(0, List.of(), null, false, List.of("30", "North", "atlas-7d", "SE",
                      "true")));
            }
        });
    }

    /**
     * Changing a live FORM field answers the form at once with CHANGED and its values as left, so the asker can show
     * the form again as the change makes it; other fields wait for the buttons.
     */
    @Test
    void aLiveFieldsChangeAnswersTheFormAtOnceWithItsValues() {
        GpuHudTestStage.run(harness -> {
            try (Hud hud = new Hud(harness)) {
                List<String> options = List.of("Okay", "Remove Flag", "Cancel");
                DialogRequest form = new DialogRequest(81, DialogKind.FORM, "Objective 0505 Properties", "", false,
                      options, 0, -1, List.of(), List.of(), "", false, null, null, null, List.of(
                      new DialogField("Scoring scheme:", FieldKind.CHOICE, List.of("Standard", "Hold"), 0, 0,
                            "Standard", true),
                      new DialogField("Starts controlled by:", FieldKind.CHOICE, List.of("No one", "Princess"), 0, 0,
                            "No one"),
                      new DialogField("Keep control when empty:", FieldKind.CHECKBOX, List.of(), 0, 0, "false", true),
                      new DialogField("Victory points:", FieldKind.INTEGER, List.of(), 1, 99, "1")));
                hud.ask(form);
                Actor modal = hud.find("modal-dialog");
                hud.type("5");
                // Each choice opens the form's one list, which the next frame lays out.
                for (String[] pick : new String[][] { { "No one", "Princess" }, { "Standard", "Standard" } }) {
                    hud.click(button(modal, pick[0]));
                    hud.show(List.of(), form);
                    hud.click(button(all(modal, UiPopover.class).getFirst(), pick[1]));
                }
                verify(hud.source, never()).answer(anyLong(), any());
                hud.click(button(modal, "Standard"));
                hud.show(List.of(), form);
                hud.click(button(all(modal, UiPopover.class).getFirst(), "Hold"));
                hud.answered(81, new DialogAnswer(DialogAnswer.CHANGED, List.of(), null, false,
                      List.of("Hold", "Princess", "false", "5")));
                assertTrue(button(modal, "OKAY").isDisabled(), "the answered form waits for the next one");

                hud.ask(new DialogRequest(82, DialogKind.FORM, "Objective 0505 Properties", "", false, options, 0, -1,
                      List.of(), List.of(), "", false, null, null, null, List.of(
                      new DialogField("Keep control when empty:", FieldKind.CHECKBOX, List.of(), 0, 0, "false", true),
                      new DialogField("Victory points:", FieldKind.INTEGER, List.of(), 1, 99, "5"))));
                hud.click(all(modal, Label.class).stream()
                      .filter(label -> label.textEquals("Keep control when empty:")).findFirst().orElseThrow());
                hud.answered(82, new DialogAnswer(DialogAnswer.CHANGED, List.of(), null, false, List.of("true", "5")));
            }
        });
    }

    /**
     * A story's message shows its image, from the image file, left of its text. The dialog owns the image's texture:
     * it stands here without a HUD to dispose it, so the run fails unless the dialog frees it as it goes. An image
     * that does not decode leaves the text.
     */
    @Test
    void aMessageShowsItsImageBesideItsTextAndFreesItWhenItGoes() throws Exception {
        ByteArrayOutputStream portrait = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(120, 160, BufferedImage.TYPE_INT_ARGB), "png", portrait);
        GpuHudTestStage.run(hud -> {
            GpuModalDialog modal = new GpuModalDialog(hud.kit, mock(GpuBoardSource.class),
                  new GpuHudState(new GpuPlaybackHistory(new UnitPlayback())));
            Group root = (Group) modal.actor();
            root.setBounds(0, 0, hud.width(), hud.height());
            hud.window.addActor(root);
            story(hud, modal, 71, portrait.toByteArray());
            Rectangle picture = GpuHudTestStage.bounds(root.findActor("modal-image"));
            assertEquals(List.of(120f, 160f), List.of(picture.width, picture.height), "the file's size");
            Label text = all(root, Label.class).stream().filter(label -> label.textEquals("Hold the ridge."))
                  .findFirst().orElseThrow();
            assertTrue(GpuHudTestStage.bounds(text).x >= picture.x + picture.width, "the text right of the image");
            story(hud, modal, 72, "not an image".getBytes());
            assertNull(root.findActor("modal-image"));
            assertTrue(UiTestStage.texts(root).contains("Hold the ridge."));
        });
    }

    /** The dialog alone shows a story message with this image file, and is laid out. */
    private static void story(GpuHudTestStage hud, GpuModalDialog modal, long id, byte[] image) {
        modal.update(new GpuHud.Inputs(GpuHudFixtures.frame(GpuBattleStatus.Snapshot.EMPTY, GpuHudData.EMPTY),
              GpuHud.HudView.EMPTY, new DialogRequest(id, DialogKind.MESSAGE, "Ambush", "Hold the ridge.", false,
              List.of("OK"), 0, -1, List.of(), List.of(), "", false, null, null, null, List.of(),
              Base64.getEncoder().encodeToString(image)), GpuHudFixtures.preferences(),
              GpuHud.Metrics.of(hud.width(), hud.height()), List.of()));
        hud.draw();
    }

    /** A MESSAGE request; an empty {@code checkbox} is none, and Esc is the close box. */
    private static DialogRequest message(long id, String text, List<String> buttons, int defaultButton,
          String checkbox) {
        return new DialogRequest(id, DialogKind.MESSAGE, "Confirm", text, false, buttons, defaultButton, -1, List.of(),
              List.of(), checkbox, false, null, null, null, List.of());
    }

    /** A CHOICE or MULTI request as ClientGUI.askRows builds it: OK confirms, Cancel and Esc cancel. */
    private static DialogRequest list(long id, DialogKind kind, List<DialogRow> rows, List<Integer> selected,
          Integer max) {
        return new DialogRequest(id, kind, "Load unit", "Which unit do you want to load?", false,
              List.of("OK", "Cancel"), 0, 1, rows, selected, "", false, null, null, max, List.of());
    }

    /** The rows of the dialog's list. */
    private static List<UiButton> rows(Actor modal) {
        return all(all(modal, UiMenuList.class).getFirst(), UiButton.class);
    }

    /** A MULTI row's check mark shows. */
    private static boolean ticked(UiButton row) {
        return row.icons.getFirst().isVisible();
    }

    /** The button's unread dot shows. */
    private static boolean dot(UiButton button) {
        return all(button, Image.class).stream()
              .anyMatch(image -> image.isVisible() && image.getDrawable() == button.getSkin().getDrawable("dot"));
    }

    private static UiButton button(Actor actor, String text) {
        return all(actor, UiButton.class).stream().filter(button -> button.getText().toString().equals(text))
              .findFirst().orElseThrow(() -> new AssertionError("No button " + text + " in "
                    + UiTestStage.texts(actor)));
    }

    /** Every actor of the type at or below {@code actor}, depth first. */
    private static <T extends Actor> List<T> all(Actor actor, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(actor)) {
            found.add(type.cast(actor));
        }
        if (actor instanceof Group group) {
            group.getChildren().forEach(child -> found.addAll(all(child, type)));
        }
        return found;
    }
}
