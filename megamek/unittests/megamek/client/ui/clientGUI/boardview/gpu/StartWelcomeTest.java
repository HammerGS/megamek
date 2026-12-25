/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.Messages;
import megamek.client.ui.toolkit.UiDialog;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.ClickListener;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Touchable;
import org.junit.jupiter.api.Test;

/**
 * The start screen's welcome: it unfolds from a line and its sections rise in after it, the screen behind takes no
 * click, its links open their pages, and Acknowledge (with or without the box ticked), Quit and Escape answer as the
 * Swing form did.
 */
class StartWelcomeTest {

    @Test
    void theWelcomeUnfoldsThenItsSectionsRiseIn() {
        UiTestStage.run(ui -> {
            StartWelcome welcome = megaMek(ui, true, new ArrayList<>());
            welcome.show(ui.stage);
            ui.draw();
            UiDialog dialog = welcome.dialog();
            assertTrue(dialog.unfolding(), "the card opens from a line");
            assertEquals(0, welcome.bands().shown(0), "the sections wait for the card");
            for (int frame = 0; frame < 120; frame++) {
                ui.stage.act(1 / 60f);
            }
            assertFalse(dialog.unfolding(), "the card has unfolded");
            assertEquals(1, dialog.card().getScaleY());
            assertTrue(welcome.bands().done(), "every section has risen in");
            ui.draw();
        });
    }

    @Test
    void theWelcomeBlocksTheScreenAndAnswersEachButton() {
        UiTestStage.run(ui -> {
            int[] behind = { 0 };
            Actor screen = new Actor();
            screen.setBounds(0, 0, ui.stage.getWidth(), ui.stage.getHeight());
            screen.setTouchable(Touchable.enabled);
            screen.addListener(new ClickListener() {
                @Override
                public void clicked(InputEvent event, float x, float y) {
                    behind[0]++;
                }
            });
            ui.window.addActor(screen);
            List<String> said = new ArrayList<>();
            StartWelcome welcome = megaMek(ui, false, said);
            welcome.show(ui.stage);
            ui.draw();
            assertFalse(welcome.dialog().unfolding(), "without motion the welcome opens at once");
            assertTrue(welcome.bands().done());

            // The window's corner, beside the card
            ui.stage.touchDown(4, 4, 0, Buttons.LEFT);
            ui.stage.touchUp(4, 4, 0, Buttons.LEFT);
            ui.draw();
            assertEquals(0, behind[0], "the screen behind takes no click");
            assertTrue(welcome.isOpen());

            for (String link : List.of("welcome-rules", "welcome-wiki", "welcome-discord")) {
                ui.click(ui.stage.getRoot().findActor(link));
            }
            assertEquals(List.of("browse " + Messages.getString("LicensingDialog.gameContentRulesUrl"),
                  "browse " + Messages.getString("LicensingDialog.wikiUrl"),
                  "browse " + Messages.getString("LicensingDialog.discordUrl")), said);
            assertTrue(welcome.isOpen(), "a link leaves the welcome open");

            said.clear();
            ui.click(welcome.dontShowAgain());
            ui.click(welcome.acknowledge());
            assertEquals(List.of("acknowledged true"), said);
            assertFalse(welcome.isOpen(), "Acknowledge closes the welcome");

            said.clear();
            megaMek(ui, false, said).show(ui.stage);
            ui.draw();
            ui.stage.keyDown(Keys.ENTER);
            assertEquals(List.of("acknowledged false"), said, "Enter acknowledges, the box unticked");

            said.clear();
            StartWelcome quit = megaMek(ui, false, said);
            quit.show(ui.stage);
            ui.draw();
            ui.click(quit.quit());
            ui.stage.keyDown(Keys.ESCAPE);
            assertEquals(List.of("quit", "quit"), said, "Quit and Escape end MegaMek, as closing the Swing form did");
        });
    }

    @Test
    void theSwingTextsReadAsPlainSentences() {
        assertEquals("an unofficial game", SuiteLegalNotice.plain("an <b>unofficial</b> game"));
        assertEquals("visit our wiki.", SuiteLegalNotice.sentence("visit our wiki: "));
        assertEquals("join us.", SuiteLegalNotice.sentence("join us."));
    }

    /** MegaMek's welcome, as its start screen makes it, saying each answer to {@code said}. */
    private static StartWelcome megaMek(UiTestStage ui, boolean motion, List<String> said) {
        return new StartWelcome(ui.kit, motion, Messages.getString("LicensingDialog.title"), "MegaMek",
              new StartWelcome.Answer() {
                  @Override
                  public void acknowledged(boolean dontShowAgain) {
                      said.add("acknowledged " + dontShowAgain);
                  }

                  @Override
                  public void quit() {
                      said.add("quit");
                  }

                  @Override
                  public void browse(String url) {
                      said.add("browse " + url);
                  }
              });
    }
}
