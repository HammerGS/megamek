/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import megamek.client.Client;
import megamek.client.generator.enums.SkillGeneratorMethod;
import megamek.client.lobby.UnitConfigForm;
import megamek.client.lobby.UnitEquipmentForm;
import megamek.client.ui.toolkit.UiSelect;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.TextField;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.equipment.AmmoMounted;
import megamek.common.equipment.EquipmentType;
import megamek.common.game.Game;
import megamek.common.loaders.MapSettings;
import megamek.common.loaders.MekFileParser;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Crew;
import megamek.common.units.CrewType;
import megamek.common.units.Entity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The unit bay through the stage, as a pointer and keyboard use it: its tabs' controls edit the unit's form, a form
 * that cannot be applied disables OK, Next and OK apply it, and the deployment tab's board picture chooses the zone
 * and is given up with the bay.
 */
class LobbyUnitBayViewTest {
    private final Game game = new Game();
    private final Player local = new Player(1, "Local");

    @BeforeAll
    static void loadEquipment() {
        EquipmentType.initializeTypes();
    }

    @BeforeEach
    void joinTheGame() {
        game.addPlayer(local.getId(), local);
    }

    @Test
    void theBayIsClickedThroughAndApplied() throws Exception {
        game.getOptions().getOption(OptionsConstants.RPG_TOUGHNESS).setValue(true);
        Entity first = mek("Atlas AS7-D.mtf");
        mek("Atlas AS7-D.mtf");
        UnitConfigForm form = form(first, null);
        UiTestStage.run(ui -> {
            Window window = new Window();
            LobbyUnitBayView bay = open(ui, form, window);
            click(ui, bay, "bay-gunnery-0-up");
            assertEquals("5", form.member(0).text(UnitConfigForm.Skill.GUNNERY), "+ steps the gunnery");

            click(ui, bay, "bay-tab-deployment");
            click(ui, bay, "bay-zone-" + Board.START_NE);
            assertEquals(Board.START_NE, form.zone(), "the grid chooses the zone");
            assertTrue(((Button) bay.control("bay-zone-" + Board.START_NE)).isChecked());
            click(ui, bay, "bay-offset-up");
            click(ui, bay, "bay-offset-up");
            assertEquals("2", form.text(UnitConfigForm.Field.OFFSET), "the offset steps");
            click(ui, bay, "bay-prone");
            assertTrue(form.prone(), "the stance chip lays the unit down");

            click(ui, bay, "bay-tab-pilot");
            TextField toughness = (TextField) bay.control("bay-toughness-0");
            click(ui, bay, "bay-toughness-0");
            toughness.setCursorPosition(toughness.getText().length());
            for (int i = 0; i < 3; i++) {
                ui.stage.keyTyped('\b');
            }
            ui.draw();
            assertEquals("", form.member(0).text(UnitConfigForm.Skill.TOUGHNESS));
            assertTrue(((Button) bay.control("bay-ok")).isDisabled(), "a blank toughness disables OK");
            click(ui, bay, "bay-ok");
            assertTrue(window.said.isEmpty(), "a disabled OK applies nothing");
            ui.stage.keyTyped('1');
            ui.draw();
            assertFalse(((Button) bay.control("bay-ok")).isDisabled(), "a number enables OK again");
            click(ui, bay, "bay-next");
            assertEquals(List.of("apply", "next"), window.said, "Next applies, then asks for the next unit");
            assertEquals(5, first.getCrew().getGunnery(0));
            assertEquals(Board.START_NE, first.getStartingPos(false));
            assertEquals(2, first.getStartingOffset(false));
            assertTrue(first.isProne());
            click(ui, bay, "bay-ok");
            assertEquals(List.of("apply", "next", "apply", "close"), window.said, "OK applies and closes");
            bay.dispose();
        });
    }

    @Test
    void aMunitionAndAnAbilityChosenOnTheirTabsReachTheUnit() throws Exception {
        game.getOptions().getOption(OptionsConstants.RPG_PILOT_ADVANTAGES).setValue(true);
        Entity archer = mek("Archer ARC-2R.mtf");
        UnitConfigForm form = form(archer, null);
        UnitEquipmentForm.AmmoBin bin = form.equipment().orElseThrow().ammo().stream()
              .filter(row -> row.munitions().size() > 1).findFirst().orElseThrow();
        int other = (bin.munition() == 0) ? 1 : 0;
        String dodge = "bay-ability-" + OptionsConstants.PILOT_DODGE_MANEUVER;
        String jumper = "bay-ability-" + OptionsConstants.PILOT_JUMPING_JACK;
        UiTestStage.run(ui -> {
            Window window = new Window();
            LobbyUnitBayView bay = open(ui, form, window);
            click(ui, bay, "bay-tab-equipment");
            String ammo = "bay-ammo-" + bin.number();
            UiSelect munition = (UiSelect) bay.control(ammo + "-munition");
            click(ui, bay, ammo + "-munition");
            ui.click(munition.popup().label(other));
            assertEquals(other, bin.munition(), "the list chooses the munition");
            String chosen = bin.selected().getInternalName();
            int full = bin.shots();
            click(ui, bay, ammo + "-shots-down");
            assertEquals(full - 1, bin.shots(), "- takes a shot out");

            click(ui, bay, "bay-tab-abilities");
            click(ui, bay, jumper);
            assertTrue(((Button) bay.control(jumper)).isChecked(), "a click takes the ability");
            click(ui, bay, jumper);
            assertFalse(((Button) bay.control(jumper)).isChecked(), "a second click drops it");
            click(ui, bay, "bay-ability-search");
            for (char typed : "dodge".toCharArray()) {
                ui.stage.keyTyped(typed);
            }
            ui.draw();
            assertNull(bay.body().findActor(jumper), "the search hides the others");
            click(ui, bay, dodge);

            click(ui, bay, "bay-ok");
            assertEquals(List.of("apply", "close"), window.said);
            AmmoMounted mount = (AmmoMounted) archer.getEquipment(bin.number());
            assertEquals(chosen, mount.getType().getInternalName(), "OK loads the munition");
            assertEquals(full - 1, mount.getBaseShotsLeft());
            assertTrue(archer.hasAbility(OptionsConstants.PILOT_DODGE_MANEUVER), "and teaches the pilot");
            assertFalse(archer.hasAbility(OptionsConstants.PILOT_JUMPING_JACK));
            bay.dispose();
        });
    }

    @Test
    void theBoardPictureChoosesTheZoneAndIsGivenUpWithTheBay() throws Exception {
        local.setStartingPos(Board.START_N);
        UnitConfigForm form = form(mek("Atlas AS7-D.mtf"), new Board(16, 17));
        UiTestStage.run(ui -> {
            Window window = new Window();
            LobbyUnitBayView bay = open(ui, form, window);
            click(ui, bay, "bay-tab-deployment");
            assertTrue(bay.control("bay-edge-only").isVisible(), "the owner's zone says why there is no offset");
            click(ui, bay, "bay-zone-" + Board.START_S);
            assertEquals(Board.START_S, form.zone(), "a click on the board's south third chooses the south");
            assertNotNull(window.pictureReady, "the bay asks for its picture without waiting for it");
            BufferedImage terrain = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
            window.pictureReady.accept(terrain);
            ui.draw();
            assertEquals(Board.START_S, form.zone(), "the arriving picture keeps the choice");
            click(ui, bay, "bay-zone-" + Board.START_EDGE);
            assertEquals(Board.START_EDGE, form.zone(), "the chips beside the picture choose the rest");

            bay.dispose();
            assertTrue(window.pictureJob.isCancelled(), "closing the bay cancels a picture still being drawn");
            // A picture that arrives late must make no texture: the stage fails a page left as it closes
            window.pictureReady.accept(terrain);
        });
    }

    /** One of the local player's Meks, read from the test resources into the game. */
    private Entity mek(String file) throws Exception {
        Entity unit = new MekFileParser(new File("testresources/megamek/common/units/" + file)).getEntity();
        unit.setGame(game);
        unit.setId(game.getNextEntityId());
        Crew crew = new Crew(CrewType.SINGLE);
        crew.setGunnery(4, 0);
        crew.setPiloting(5, 0);
        unit.setCrew(crew);
        unit.setOwner(local);
        game.addEntity(unit);
        return unit;
    }

    /** The bay's form of {@code unit} in a lobby whose map is {@code board}, or not yet known. */
    private UnitConfigForm form(Entity unit, Board board) {
        Client client = mock(Client.class);
        when(client.getGame()).thenReturn(game);
        when(client.getLocalPlayer()).thenReturn(local);
        MapSettings settings = MapSettings.getInstance();
        settings.setBoardSize(16, 17);
        settings.setMapSize(1, 1);
        settings.setMedium(MapSettings.MEDIUM_GROUND);
        when(client.getMapSettings()).thenReturn(settings);
        when(client.getSkillGenerator()).thenReturn(SkillGeneratorMethod.TOTAL_WARFARE.getGenerator());
        return new UnitConfigForm(client, client, List.of(unit), true, board);
    }

    private static LobbyUnitBayView open(UiTestStage ui, UnitConfigForm form, Window window) {
        LobbyUnitBayView bay = new LobbyUnitBayView(ui.kit, form,
              List.of(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)), List.of(), window);
        bay.body().setBounds(100, 100, 1100, 900);
        ui.window.addActor(bay.body());
        ui.draw();
        return bay;
    }

    /** Scrolls the bay's page until its control {@code name} shows, then clicks it. */
    private static void click(UiTestStage ui, LobbyUnitBayView bay, String name) {
        ui.click(bay.control(name));
    }

    /** The bay's window: runs the Swing thread's work at once and keeps what the bay asks of it. */
    private static final class Window implements LobbyUnitBayView.Host {
        final List<String> said = new ArrayList<>();
        final CompletableFuture<Void> pictureJob = new CompletableFuture<>();
        Consumer<BufferedImage> pictureReady;

        @Override
        public void edt(Runnable work, Runnable then) {
            work.run();
            then.run();
        }

        @Override
        public boolean apply(UnitConfigForm applied) {
            said.add("apply");
            return applied.apply();
        }

        @Override
        public void next(UnitConfigForm applied, boolean forward) {
            said.add(forward ? "next" : "previous");
        }

        @Override
        public void portrait(UnitConfigForm shown, int slot, Consumer<BufferedImage> chosen) {
        }

        @Override
        public void close() {
            said.add("close");
        }

        @Override
        public Future<?> boardPicture(Consumer<BufferedImage> ready) {
            pictureReady = ready;
            return pictureJob;
        }
    }
}
