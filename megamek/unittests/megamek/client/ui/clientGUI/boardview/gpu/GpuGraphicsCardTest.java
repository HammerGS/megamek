/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.ClickListener;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Touchable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The saved graphics card is the one store of the choice: nothing saved is no choice (the start screen asks) while
 * the board still draws on the NVIDIA card; either saved card is a choice; the system property chooses for one run.
 * The start screen's question takes only a card for an answer and saves it: the card in use goes on, the other one
 * starts the program again.
 */
class GpuGraphicsCardTest {
    private String property;

    @BeforeEach
    void noProperty() {
        property = System.clearProperty(GpuGraphicsCard.PROPERTY);
    }

    @AfterEach
    void restore() {
        GUIPreferences.getInstance().setBoardGraphicsCard("");
        if (property == null) {
            System.clearProperty(GpuGraphicsCard.PROPERTY);
        } else {
            System.setProperty(GpuGraphicsCard.PROPERTY, property);
        }
    }

    @Test
    void nothingSavedIsNoChoiceAndDrawsOnTheNvidiaCard() {
        GUIPreferences.getInstance().setBoardGraphicsCard("");
        assertFalse(GpuGraphicsCard.chosen(), "an unset card must not read as a choice of DISCRETE");
        assertEquals(GpuGraphicsCard.DISCRETE, GpuGraphicsCard.preferred());
    }

    @Test
    void displayFallsBackToTheRunningDeviceWithoutChangingStartup() {
        GUIPreferences.getInstance().setBoardGraphicsCard("");
        try {
            GpuGraphicsCard.activeVendor(0x8086);
            assertEquals(GpuGraphicsCard.INTEGRATED, GpuGraphicsCard.selection(""));
            assertEquals(GpuGraphicsCard.DISCRETE, GpuGraphicsCard.selection("discrete"));
            assertFalse(GpuGraphicsCard.chosen());
            assertEquals(GpuGraphicsCard.DISCRETE, GpuGraphicsCard.preferred());
        } finally {
            GpuGraphicsCard.activeVendor(0x10DE);
        }
    }

    @Test
    void eitherSavedCardIsAChoice() {
        for (GpuGraphicsCard card : GpuGraphicsCard.values()) {
            GUIPreferences.getInstance().setBoardGraphicsCard(card.name());
            assertEquals(card.name(), GUIPreferences.getInstance().getBoardGraphicsCard(), "saved as itself");
            assertTrue(GpuGraphicsCard.chosen(), card + " saved");
            assertEquals(card, GpuGraphicsCard.preferred());
        }
    }

    @Test
    void vulkanUsesTheSavedOptimusVendorGroup() {
        GUIPreferences.getInstance().setBoardGraphicsCard(GpuGraphicsCard.INTEGRATED.name());
        assertTrue(GpuGraphicsCard.preferred().matches(0x8086));
        assertTrue(GpuGraphicsCard.preferred().matches(0x1002));
        assertFalse(GpuGraphicsCard.preferred().matches(0x10DE));
        System.setProperty(GpuGraphicsCard.PROPERTY, "DISCRETE");
        assertTrue(GpuGraphicsCard.preferred().matches(0x10DE));
        assertFalse(GpuGraphicsCard.preferred().matches(0x8086));
    }

    @Test
    void thePropertyChoosesForTheRun() {
        GUIPreferences.getInstance().setBoardGraphicsCard("");
        System.setProperty(GpuGraphicsCard.PROPERTY, "integrated");
        assertTrue(GpuGraphicsCard.chosen(), "a run with the property never asks");
        assertFalse(GpuGraphicsCard.asks());
        assertTrue(GpuGraphicsCard.selectableCards().isEmpty(), "a forced card cannot be changed in Display");
        assertEquals(GpuGraphicsCard.INTEGRATED, GpuGraphicsCard.preferred());
    }

    @Test
    void theQuestionStaysUntilACardIsChosenAndTheCardInUseGoesOn() {
        GUIPreferences.getInstance().setBoardGraphicsCard("");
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
            List<GpuGraphicsCard> relaunched = new ArrayList<>();
            StartGraphicsCardChoice choice = question(ui, relaunched);
            boolean[] next = { false };
            choice.then(() -> next[0] = true);
            choice.show(ui.stage, false);
            ui.draw();
            assertEquals(choice.buttons().reversed(), choice.dialog().focusables(),
                  "the card in use, then the other, and no close button");

            // The window's corner, beside the question
            ui.stage.touchDown(4, 4, 0, Buttons.LEFT);
            ui.stage.touchUp(4, 4, 0, Buttons.LEFT);
            ui.stage.keyDown(Keys.ESCAPE);
            ui.stage.keyUp(Keys.ESCAPE);
            ui.draw();
            assertTrue(choice.isOpen(), "neither the scrim nor Escape closes the question");
            assertEquals(0, behind[0], "the screen behind takes no click");
            SwingUtilities.invokeAndWait(() -> { });
            assertEquals("", GUIPreferences.getInstance().getBoardGraphicsCard(), "nothing saved");

            ui.click(choice.buttons().get(GpuGraphicsCard.DISCRETE.ordinal()));
            assertFalse(choice.isOpen());
            assertTrue(next[0], "what waits for the answer goes on");
            SwingUtilities.invokeAndWait(() -> { });
            assertEquals("DISCRETE", GUIPreferences.getInstance().getBoardGraphicsCard());
            assertTrue(GpuGraphicsCard.chosen());
            assertEquals(List.of(), relaunched, "the card in use needs no new start");
        });
    }

    @Test
    void theOtherCardIsSavedAndStartsTheProgramAgain() {
        UiTestStage.run(ui -> {
            List<GpuGraphicsCard> relaunched = new ArrayList<>();
            StartGraphicsCardChoice choice = question(ui, relaunched);
            boolean[] next = { false };
            choice.then(() -> next[0] = true);
            choice.show(ui.stage, false);
            ui.draw();
            ui.click(choice.buttons().get(GpuGraphicsCard.INTEGRATED.ordinal()));
            assertFalse(choice.isOpen());
            assertFalse(next[0], "nothing goes on in a run that ends");
            SwingUtilities.invokeAndWait(() -> { });
            assertEquals("INTEGRATED", GUIPreferences.getInstance().getBoardGraphicsCard());
            assertEquals(List.of(GpuGraphicsCard.INTEGRATED), relaunched);
        });
    }

    /** The start screen's question on a laptop drawing with its NVIDIA card. */
    private static StartGraphicsCardChoice question(UiTestStage ui, List<GpuGraphicsCard> relaunched) {
        return new StartGraphicsCardChoice(ui.kit, "MegaMek",
              List.of("Intel(R) Iris(R) Xe Graphics", "NVIDIA GeForce RTX 4070 Laptop GPU"),
              GpuGraphicsCard.DISCRETE, () -> ui.stage.getWidth() * 0.7, relaunched::add);
    }
}
