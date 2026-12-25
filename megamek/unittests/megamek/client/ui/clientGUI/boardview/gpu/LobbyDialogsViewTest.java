/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.answerVoid;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.ignoreStubs;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import megamek.client.Client;
import megamek.client.bot.AIType;
import megamek.client.bot.princess.BehaviorSettings;
import megamek.client.bot.princess.PriorityTargetChoices.Candidate;
import megamek.client.bot.princess.PriorityTargetChoices.ForceRole;
import megamek.client.generator.enums.SkillGeneratorMethod;
import megamek.client.lobby.AssetForm;
import megamek.client.lobby.AutoResolveRun;
import megamek.client.lobby.BalancedArmy;
import megamek.client.lobby.BattleValueArmy;
import megamek.client.lobby.BotFacingForm;
import megamek.client.lobby.BotSetupForm;
import megamek.client.lobby.BotTargetPicker;
import megamek.client.lobby.CamoCatalog;
import megamek.client.lobby.CamoChoice;
import megamek.client.lobby.ForceNameRequest;
import megamek.client.lobby.GameOptionsForm;
import megamek.client.lobby.HelpDocument;
import megamek.client.lobby.IconCatalog;
import megamek.client.lobby.LanceRoleForm;
import megamek.client.lobby.LobbyCommands;
import megamek.client.lobby.LobbyPrompts;
import megamek.client.lobby.PlanetaryConditionsForm;
import megamek.client.lobby.PlayerSettingsForm;
import megamek.client.lobby.PortraitCatalog;
import megamek.client.lobby.RandomArmyForm;
import megamek.client.lobby.RandomSkillsForm;
import megamek.client.lobby.RatBrowser;
import megamek.client.lobby.TrainOrderForm;
import megamek.client.lobby.VictoryConditionsForm;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.audio.SoundType;
import megamek.client.ui.entityreadout.EntityReadout;
import megamek.client.ui.settings.ClientSettingsForm;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiCollapsible;
import megamek.client.ui.toolkit.UiDialog;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiSelect;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTextField;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.util.PlayerColour;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Slider;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextField;
import megamek.common.Hex;
import megamek.common.OffBoardDirection;
import megamek.common.Player;
import megamek.common.alphaStrike.ASUnitType;
import megamek.common.battlefieldSupport.BattlefieldSupportAsset;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.equipment.SensorFamily;
import megamek.common.game.Game;
import megamek.common.icons.Camouflage;
import megamek.common.icons.Portrait;
import megamek.common.loaders.MapSettings;
import megamek.common.loaders.MekSummary;
import megamek.common.options.GameOptions;
import megamek.common.options.IBasicOption;
import megamek.common.options.OptionsConstants;
import megamek.common.orders.LanceRole;
import megamek.common.orders.LanceRoles;
import megamek.common.orders.UnitOrders;
import megamek.common.planetaryConditions.PlanetaryConditions;
import megamek.common.planetaryConditions.Weather;
import megamek.common.preference.ClientPreferences;
import megamek.common.preference.PreferenceStore;
import megamek.common.units.Entity;
import megamek.common.units.UnitType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * Clicks and types through the lobby's own dialogs, as a pointer and keyboard would: the kit's dialog blocks the lobby
 * behind it and answers Enter, Escape and Tab, and each dialog of {@link LobbyNativeDialogs} sends what was set on OK,
 * nothing on Cancel, and takes no input its form refuses.
 */
class LobbyDialogsViewTest {

    private static final LobbyPromptViews.Edt EDT = (work, then) -> {
        work.run();
        then.run();
    };

    // ---- The kit's dialog ----

    @Test
    void aDialogBlocksWhatIsBehindItAndAnswersTheKeys() {
        UiTestStage.run(ui -> {
            int[] behind = { 0 };
            UiButton lobby = ui.kit.button("button-quiet", null, "Lobby", null);
            UiKit.onChange(lobby, () -> behind[0]++);
            ui.window.addActor(lobby);
            lobby.setBounds(0, 0, ui.stage.getWidth(), ui.stage.getHeight());
            List<String> said = new ArrayList<>();
            UiDialog dialog = new UiDialog(ui.kit, "Test", () -> said.add("cancel")).width("dialog.sm");
            dialog.body().add(new Actor()).size(200, 40);
            dialog.primary("OK", () -> said.add("ok"));
            Button cancel = dialog.cancelButton("Cancel");
            dialog.show(ui.stage, false);
            ui.draw();

            ui.stage.touchDown(4, 4, 0, Buttons.LEFT);
            ui.stage.touchUp(4, 4, 0, Buttons.LEFT);
            assertEquals(0, behind[0], "the lobby behind takes no click");
            assertTrue(dialog.isOpen(), "a click on the scrim does not dismiss a dialog that wants an answer");

            ui.stage.keyDown(Keys.ENTER);
            assertEquals(List.of("ok"), said, "Enter presses OK");
            for (int i = 0; i < 6; i++) {
                ui.stage.keyDown(Keys.TAB);
                Actor focus = ui.stage.getKeyboardFocus();
                assertTrue(focus != null && focus.isDescendantOf(dialog.card()), "Tab stays in the dialog");
            }
            ui.stage.setKeyboardFocus(cancel);
            ui.stage.keyDown(Keys.ENTER);
            assertEquals("cancel", said.getLast(), "Enter presses the focused button");
            ui.stage.keyDown(Keys.ESCAPE);
            assertEquals(List.of("ok", "cancel", "cancel"), said, "Escape cancels");

            dialog.close();
            ui.click(lobby);
            assertEquals(1, behind[0], "the lobby takes clicks again once it closes");
        });
    }

    @Test
    void theFirstFocusIsATextFieldElseOkElseTheFirstButtonAndEscapeCancelsFromTheField() {
        UiTestStage.run(ui -> {
            List<String> said = new ArrayList<>();
            UiDialog asking = new UiDialog(ui.kit, "Test", () -> said.add("cancel")).width("dialog.sm");
            UiTextField name = ui.kit.input("Vicente", false);
            asking.body().add(name).width(200);
            asking.primary("OK", () -> said.add("ok"));
            asking.cancelButton("Cancel");
            asking.show(ui.stage, false);
            ui.draw();
            assertEquals(name, ui.stage.getKeyboardFocus(), "the text field takes the first focus");
            ui.stage.keyDown(Keys.ESCAPE);
            assertEquals(List.of("cancel"), said, "Escape cancels though the text field takes every key");
            ui.stage.setKeyboardFocus(null);
            ui.stage.act(1 / 60f);
            ui.stage.keyDown(Keys.ESCAPE);
            assertEquals(List.of("cancel", "cancel"), said, "Escape cancels once a slider dropped the focus");
            asking.close();

            UiDialog withOk = new UiDialog(ui.kit, "Test", () -> { }).width("dialog.sm");
            withOk.body().add(ui.kit.button("button-quiet", null, "Other", null));
            Button ok = withOk.primary("OK", () -> { });
            withOk.cancelButton("Cancel");
            withOk.show(ui.stage, false);
            ui.draw();
            assertEquals(ok, ui.stage.getKeyboardFocus(), "OK takes the first focus when there is one");
            withOk.close();

            UiDialog plain = new UiDialog(ui.kit, "Test", () -> { }).width("dialog.sm");
            Button first = ui.kit.button("button-quiet", null, "First", null);
            plain.body().add(first);
            plain.cancelButton("Close");
            plain.show(ui.stage, false);
            ui.draw();
            assertEquals(first, ui.stage.getKeyboardFocus(), "without OK the first button, not the title's close");
        });
    }

    // ---- Questions and menus ----

    @Test
    void theQuestionsAnswerThroughTheirButtonsAndAWarningShowsOnceUntilDismissed() {
        dialogs((ui, dialogs) -> {
            List<String> said = new ArrayList<>();
            LobbyNativeDialogs.YesNoAnswer answer = (yes, checked) -> said.add(yes + "/" + checked);
            dialogs.yesNo("Record?", List.of("First line.", "Second line."), "Remember", answer);
            press(ui, "yes-no-check");
            press(ui, "yes-no-no");
            assertEquals(List.of("false/true"), said, "No answers, with the box as ticked");
            assertFalse(dialogs.isOpen());
            dialogs.yesNo("Record?", List.of("Line."), "Remember", answer);
            ui.key(Keys.ESCAPE);
            assertFalse(dialogs.isOpen(), "Escape closes the question");
            assertEquals(1, said.size(), "and answers nothing");
            dialogs.botReadme("Remember", answer);
            press(ui, "yes-no-yes");
            assertEquals("true/false", said.getLast(), "the bot guide's question answers Yes, its box untouched");

            said.clear();
            for (String control : List.of("save-first-save", "save-first-leave", "save-first-cancel", "Escape")) {
                UiDialog leaving = dialogs.saveFirst(save -> said.add("save " + save), () -> said.add("stayed"));
                ui.draw();
                if (control.equals("Escape")) {
                    ui.key(Keys.ESCAPE);
                } else {
                    assertTrue(UiTestStage.contains(leaving.card(), find(ui, control)), control + " is in the card");
                    press(ui, control);
                }
                assertFalse(dialogs.isOpen());
            }
            assertEquals(List.of("save true", "save false", "stayed", "stayed"), said,
                  "Save… saves, Don't save leaves, Cancel and Escape stay");

            dialogs.warning("A", "Version", "First");
            dialogs.warning("B", "Version", "Second");
            dialogs.warning("A", "Version", "Again");
            press(ui, "message-ok");
            assertTrue(dialogs.isOpen());
            press(ui, "message-ok");
            assertFalse(dialogs.isOpen(), "a warning that already shows is not shown twice");
            dialogs.warning("A", "Version", "Retry");
            assertTrue(dialogs.isOpen(), "once dismissed it may come back");
        });
    }

    @Test
    void theSystemMenuRunsEachItemOnceAndEscapeGoesBackThenResumes() {
        dialogs((ui, dialogs) -> {
            LobbyNativeDialogs.SystemActions actions = mock(LobbyNativeDialogs.SystemActions.class);
            when(actions.loads()).thenReturn(true);
            for (String item : List.of("menu.resume", "menu.settings", "menu.leave", "menu.helpContents",
                  "menu.reportBug", "menu.about", "gameMenu.save", "gameMenu.quickSave", "gameMenu.load",
                  "gameMenu.quickLoad")) {
                dialogs.systemMenu(actions);
                if (List.of("menu.helpContents", "menu.reportBug", "menu.about").contains(item)) {
                    press(ui, "Lobby.menu.help");
                }
                press(ui, "Lobby." + item);
                assertFalse(dialogs.isOpen(), item + " closes the menu");
            }
            verify(actions).save();
            verify(actions).quickSave();
            verify(actions).load();
            verify(actions).quickLoad();
            verify(actions).settings();
            verify(actions).leave();
            verify(actions).helpContents();
            verify(actions).reportBug();
            verify(actions).about();

            dialogs.systemMenu(actions);
            press(ui, "Lobby.menu.help");
            assertNull(ui.stage.getRoot().findActor("Lobby.menu.leave"), "Help shows in the menu's place");
            ui.key(Keys.ESCAPE);
            assertTrue(dialogs.isOpen(), "Escape on a page goes back");
            assertEquals("Lobby.menu.help", ui.stage.getKeyboardFocus().getName(), "Help has the focus again");
            ui.key(Keys.ESCAPE);
            assertFalse(dialogs.isOpen(), "Escape resumes");
            verifyNoMoreInteractions(ignoreStubs(actions));

            when(actions.loads()).thenReturn(false);
            dialogs.systemMenu(actions);
            find(ui, "Lobby.gameMenu.save");
            assertNull(ui.stage.getRoot().findActor("Lobby.gameMenu.load"), "a MekHQ game loads nothing");
            assertNull(ui.stage.getRoot().findActor("Lobby.gameMenu.quickLoad"));
        });
    }

    @Test
    void thePromptsAnswerThroughTheirControls() {
        Game game = new Game();
        Player local = new Player(1, "Local");
        game.addPlayer(1, local);
        dialogs((ui, dialogs) -> {
            List<Object> said = new ArrayList<>();
            dialogs.forceName(ForceNameRequest.of(game, local, ""), EDT, said::add);
            press(ui, "prompt-suggestion-0");
            String picked = ((TextField) find(ui, "prompt-name")).getText();
            assertFalse(picked.isBlank(), "a suggestion fills the name");
            press(ui, "prompt-ok");
            assertEquals(List.of(picked), said);
            assertFalse(dialogs.isOpen());

            BattlefieldSupportAsset asset = new BattlefieldSupportAsset();
            asset.setODestroyCheck(6);
            asset.setDestroyCheck(6);
            dialogs.assetDamage(new AssetForm(asset, true), EDT, () -> said.add("damage"));
            press(ui, "prompt-destroy-check-down");
            press(ui, "prompt-ok");
            assertEquals(5, asset.getDestroyCheck(), "the stepper lowers the Destroy Check");
            assertEquals("damage", said.getLast());

            Entity a = unit("A");
            Entity b = unit("B");
            dialogs.trainOrder(new TrainOrderForm(unit("Tractor"), List.of(a, b)), EDT, said::add);
            press(ui, "prompt-down-0");
            press(ui, "prompt-ok");
            assertEquals(List.of(b, a), said.getLast(), "the order buttons reorder the train");

            dialogs.squadron(EDT, said::add);
            assertTrue(((Button) find(ui, "prompt-ok")).isDisabled(), "a blank designation cannot be OKed");
            press(ui, "prompt-cancel");
            assertFalse(dialogs.isOpen());
            assertEquals(3, said.size(), "Cancel answers nothing");

            dialogs.confirm("Title", "Sure?", () -> said.add("sure"));
            press(ui, "confirm-ok");
            assertEquals("sure", said.getLast());
        });
    }

    private static Entity unit(String name) {
        Entity unit = mock(Entity.class);
        when(unit.getShortName()).thenReturn(name);
        return unit;
    }

    // ---- Players and bots ----

    @Test
    void theCamoAndPortraitChoosersHandBackTheClickedPicture() {
        dialogs((ui, dialogs) -> {
            BufferedImage picture = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
            LobbyCamoView.Source camos = mock(LobbyCamoView.Source.class);
            when(camos.thumbnail(any(), anyInt())).thenReturn(picture);
            when(camos.preview(any())).thenReturn(List.of(picture));
            List<Object> chosen = new ArrayList<>();
            LobbyCamoView camo = dialogs.camo(camos, new CamoCatalog(null, List.of("BLUE", "CYAN", "RED")),
                  new CamoChoice(new Camouflage(Camouflage.COLOUR_CAMOUFLAGE, "CYAN"), false), false, chosen::add);
            await(ui, () -> camo.previewShown() && camo.item(0) != null);
            assertEquals(3, camo.items().size(), "the colour camos show, as the initial camo's category");
            ui.click(camo.item(0));
            press(ui, "camo-ok");
            assertFalse(dialogs.isOpen(), "OK closes the chooser");
            assertEquals(List.of(new Camouflage(Camouflage.COLOUR_CAMOUFLAGE, "BLUE")), chosen);

            LobbyPortraitView.Source portraits = mock(LobbyPortraitView.Source.class);
            when(portraits.thumbnail(any(), anyInt())).thenReturn(picture);
            PortraitCatalog catalog = new PortraitCatalog(new IconCatalog.Folder("", "", List.of(),
                  List.of(new IconCatalog.Folder("Pilot", "Pilot/", List.of("Ace.png", "Rookie.png"), List.of()))));
            LobbyPortraitView portrait = dialogs.portrait(portraits, catalog, new Portrait("Pilot/", "Ace.png"),
                  chosen::add);
            await(ui, () -> portrait.previewShown() && portrait.item(1) != null);
            ui.click(portrait.item(1));
            press(ui, "portrait-ok");
            assertEquals(new Portrait("Pilot/", "Rookie.png"), chosen.getLast());

            dialogs.portrait(portraits, catalog, null, chosen::add);
            press(ui, "portrait-cancel");
            assertFalse(dialogs.isOpen(), "Cancel closes the chooser");
            assertEquals(2, chosen.size(), "and chooses nothing");
        });
    }

    @Test
    void thePlayerSettingsRefuseABadNumberAndSendTheStartPosition() {
        dialogs((ui, dialogs) -> {
            Game game = new Game();
            Player local = new Player(1, "Local");
            game.addPlayer(1, local);
            Client client = mock(Client.class);
            when(client.getGame()).thenReturn(game);
            when(client.getLocalPlayer()).thenReturn(local);
            MapSettings settings = MapSettings.getInstance();
            settings.setBoardSize(16, 17);
            when(client.getMapSettings()).thenReturn(settings);
            when(client.getSkillGenerator()).thenReturn(SkillGeneratorMethod.TOTAL_WARFARE.getGenerator());
            Hex[] hexes = new Hex[16 * 17];
            for (int i = 0; i < hexes.length; i++) {
                hexes[i] = new Hex();
            }
            PlayerSettingsForm form = new PlayerSettingsForm(client,
                  new LobbyCommands(() -> client, mock(LobbyPrompts.class)), new Board(16, 17, hexes),
                  List.of(new PlayerSettingsForm.Faction("IS", "Inner Sphere")));
            dialogs.playerSettings(form, form.positions(), null, host(LobbyPlayerSettingsView.Host.class));
            press(ui, "settings-start-5");
            assertEquals(5, form.startPos());

            Actor offset = press(ui, "settings-offset");
            ui.type("\b\b\b\b");
            Button ok = find(ui, "settings-ok");
            assertTrue(ok.isDisabled(), "an empty number disables OK");
            ui.click(ok);
            verify(client, never()).sendPlayerInfo(local);

            ui.stage.setKeyboardFocus(offset);
            ui.type("2");
            ui.click(ok);
            verify(client).sendPlayerInfo(local);
            assertEquals(5, local.getStartingPos());
            assertEquals(2, local.getStartOffset());
            assertFalse(dialogs.isOpen(), "OK closes the settings");
        });
    }

    @Test
    void theBotSetupHandsBackWhatWasClicked() {
        dialogs((ui, dialogs) -> {
            BehaviorSettings berserk = new BehaviorSettings();
            berserk.setDescription("BERSERK");
            berserk.setBraveryIndex(9);
            berserk.setHyperAggressionIndex(9);
            BotSetupForm.Presets presets = mock(BotSetupForm.Presets.class);
            when(presets.names()).thenReturn(List.of("BERSERK"));
            when(presets.get("BERSERK")).thenReturn(berserk);
            BotTargetPicker picker = new BotTargetPicker(true, List.of(
                  new Candidate(1, "Atlas", 5, "Enemy", 2, 10, "Lance", ForceRole.NONE, true, false),
                  new Candidate(2, "Locust", 5, "Enemy", 2, 10, "Lance", ForceRole.NONE, true, false)), Map.of(),
                  Map.of());
            BotSetupForm form = new BotSetupForm(null, "Princess", Set.of("Local"), new BehaviorSettings(), null,
                  false, false, presets, Map.of(), null, picker);
            LobbyBotSetupView.Host host = host(LobbyBotSetupView.Host.class);
            dialogs.botSetup(form, host);

            press(ui, "bot-personality-berserker");
            assertEquals(9, Math.round(((Slider) find(ui, "bot-slider-bravery")).getValue()),
                  "the personality shows in the sliders");
            press(ui, "bot-slider-aggression");
            assertEquals(5, form.value(BotSetupForm.Slider.AGGRESSION), "a click on the slider's middle sets it");
            press(ui, "bot-name");
            ui.type("X");
            assertNull(ui.stage.getRoot().findActor("bot-flag-pirate"), "the expert settings start folded away");
            ui.click(((UiCollapsible) find(ui, "bot-advanced")).header());
            Label retreatHint = find(ui, "bot-retreat-hint");
            String withdrawal = retreatHint.getText().toString();
            press(ui, "bot-flag-pirate");
            assertTrue(retreatHint.isVisible(), "Pirate must not hide the bot's withdrawal instructions");
            assertEquals(withdrawal, retreatHint.getText().toString());

            press(ui, "bot-targets-open");
            assertNull(ui.stage.getRoot().findActor("bot-name"), "the targets page replaces the main page");
            ui.key(Keys.ESCAPE);
            assertTrue(dialogs.isOpen(), "Escape on the inner page goes back");
            find(ui, "bot-name");
            press(ui, "bot-targets-open");
            press(ui, "bot-tick-force-5:10");
            press(ui, "bot-hex-coords");
            ui.type("3, 4");
            press(ui, "bot-hex-add");
            press(ui, "bot-targets-back");

            verify(host, never()).confirm(any());
            press(ui, "bot-ok");
            assertFalse(dialogs.isOpen(), "OK closes the setup");
            ArgumentCaptor<LobbyPlayerController.BotSetup> confirmed = ArgumentCaptor.captor();
            verify(host).confirm(confirmed.capture());
            BehaviorSettings behavior = confirmed.getValue().behavior();
            assertEquals("PrincessX", confirmed.getValue().name());
            assertEquals(AIType.PRINCESS, confirmed.getValue().type());
            assertEquals("BERSERK", behavior.getDescription());
            assertEquals(9, behavior.getBraveryIndex());
            assertEquals(5, behavior.getHyperAggressionIndex());
            assertTrue(behavior.iAmAPirate());
            assertTrue(behavior.isForcedWithdrawal());
            assertEquals(Set.of(1, 2), behavior.getPriorityUnitTargets(), "the lance's tick chose its units");
            assertEquals(Set.of(new Coords(2, 3).toString()), behavior.getStrategicBuildingTargets());

            // A bot that connects in the player's place keeps the name it connects under
            LobbyBotSetupView.Host joining = host(LobbyBotSetupView.Host.class);
            dialogs.botSetup(BotSetupForm.connecting("Visitor"), joining);
            assertNull(ui.stage.getRoot().findActor("bot-name"));
            press(ui, "bot-cancel");
            assertFalse(dialogs.isOpen());
            dialogs.botSetup(BotSetupForm.connecting("Visitor"), joining);
            verify(joining, never()).confirm(any());
            press(ui, "bot-ok");
            verify(joining).confirm(argThat(bot -> bot.name().equals("Visitor") && bot.type() == AIType.PRINCESS));
        });
    }

    @Test
    void theFacingAndLanceRoleCardsSendOnlyOnOk() {
        dialogs((ui, dialogs) -> {
            BotFacingForm facing = new BotFacingForm("Atlas AS7-D", UnitOrders.FACING_AUTO, 3);
            List<String> sent = new ArrayList<>();
            dialogs.facing(facing, EDT, () -> sent.add(facing.whileMoving() + "/" + facing.whenStopped()));
            assertTrue(((Button) find(ui, "facing-stopped-3")).isChecked(), "the unit's facing shows chosen");
            press(ui, "facing-moving-2");
            assertFalse(((Button) find(ui, "facing-moving-auto")).isChecked(), "one side at a time");
            press(ui, "facing-stopped-auto");
            assertTrue(sent.isEmpty(), "nothing is sent before OK");
            press(ui, "facing-ok");
            assertEquals(List.of("2/" + UnitOrders.FACING_AUTO), sent);
            assertFalse(dialogs.isOpen());
            dialogs.facing(facing, EDT, () -> sent.add("again"));
            press(ui, "facing-cancel");
            assertEquals(1, sent.size(), "Cancel sends nothing");

            LanceRoleForm escort = new LanceRoleForm("Alpha", List.of(new LanceRoles.ConvoyChoice(7, "Trucks", 4, true,
                  OffBoardDirection.SOUTH)), OffBoardDirection.NORTH, LanceRole.defaultEscort(7));
            for (LanceRole.Position position : LanceRole.Position.values()) {
                if (escort.holds(position)) {
                    escort.toggle(position);
                }
            }
            List<LanceRole> roles = new ArrayList<>();
            dialogs.lanceRole(escort, EDT, () -> roles.add(escort.role()));
            assertTrue(((Button) find(ui, "role-ok")).isDisabled(),
                  "an escort with no place round the convoy cannot be sent");
            press(ui, "role-escort-lead");
            press(ui, "role-ok");
            assertTrue(roles.getFirst().isEscort() && roles.getFirst().getConvoyForceId() == 7);
            assertTrue(roles.getFirst().getPositions().contains(LanceRole.Position.LEAD));
        });
    }

    // ---- The game's setup ----

    @Test
    void theConditionsTakeTheChosenWeatherRefuseABadTemperatureAndSendOnOk() {
        dialogs((ui, dialogs) -> {
            PlanetaryConditionsForm form = new PlanetaryConditionsForm(new PlanetaryConditions());
            LobbyConditionsView.Host host = host(LobbyConditionsView.Host.class);
            dialogs.conditions(form, host);
            press(ui, "conditions-weather");
            ui.key(Keys.DOWN);
            ui.key(Keys.ENTER);
            assertEquals(Weather.values()[1], form.weather(), "the weather list's next entry is chosen");

            Actor temperature = press(ui, "conditions-temperature");
            ui.type("\b\b\b\b500");
            Button ok = find(ui, "conditions-ok");
            assertTrue(!form.valid() && ok.isDisabled(), "a temperature out of range disables OK");
            ui.click(ok);
            verify(host, never()).send(any());

            ui.stage.setKeyboardFocus(temperature);
            ui.type("\b\b");
            ui.click(ok);
            verify(host).send(argThat(sent -> sent.getTemperature() == 5 && sent.getWeather() == Weather.values()[1]));
            assertFalse(dialogs.isOpen(), "OK closes the conditions");
        });
    }

    @Test
    void theGameOptionsSearchMarkAskAndSendTheChangesAndALockedOneTakesNoClick() {
        dialogs((ui, dialogs) -> {
            GameOptions options = new GameOptions();
            boolean fire = options.booleanOption(OptionsConstants.BASE_FRIENDLY_FIRE);
            GameOptionsForm form = new GameOptionsForm(options, Set.of(), true);
            form.lock(Set.of(OptionsConstants.BASE_FRIENDLY_FIRE));
            LobbyGameOptionsView.Host host = host(LobbyGameOptionsView.Host.class);
            LobbyGameOptionsView view = dialogs.gameOptions(form, host);

            press(ui, "options-search");
            ui.type("friendly fire");
            assertTrue(form.visiblePages().size() < form.pages().size(), "the search narrows the groups");
            press(ui, "options-page-" + page(form, OptionsConstants.BASE_FRIENDLY_FIRE).id());
            press(ui, "option-" + OptionsConstants.BASE_FRIENDLY_FIRE);
            assertEquals(fire, form.bool(OptionsConstants.BASE_FRIENDLY_FIRE), "a locked option keeps its value");

            press(ui, "options-search");
            ui.type("\b".repeat(13) + "double blind");
            GameOptionsForm.Page sensors = page(form, OptionsConstants.ADVANCED_DOUBLE_BLIND);
            press(ui, "options-page-" + sensors.id());
            assertEquals(sensors.id(), view.pageId());
            Actor changed = find(ui, "option-" + OptionsConstants.ADVANCED_DOUBLE_BLIND + "-changed");
            assertFalse(changed.isVisible(), "an untouched option carries no mark");
            press(ui, "option-" + OptionsConstants.ADVANCED_DOUBLE_BLIND);
            assertTrue(form.bool(OptionsConstants.ADVANCED_DOUBLE_BLIND));
            assertTrue(changed.isVisible(), "a changed option is marked");

            press(ui, "options-unofficial");
            press(ui, "confirm-cancel");
            assertTrue(form.unofficialShown(), "hiding the unofficial rules asks first, and Cancel keeps them shown");

            press(ui, "options-ok");
            verify(host).send(any(), argThat(sent -> sent.stream().map(IBasicOption::getName).toList()
                  .equals(List.of(OptionsConstants.ADVANCED_DOUBLE_BLIND))), any());
            assertFalse(dialogs.isOpen(), "OK closes the options");
        });
    }

    /** The page that shows the option {@code name}. */
    private static GameOptionsForm.Page page(GameOptionsForm form, String name) {
        return form.visiblePages().stream()
              .filter(page -> form.visibleSections(page).stream()
                    .flatMap(section -> form.visibleRows(page, section).stream())
                    .anyMatch(row -> row.name().equals(name)))
              .findFirst().orElseThrow();
    }

    @Test
    void theVictoryCardsAndTheSkillsSendWhatWasSet() {
        dialogs((ui, dialogs) -> {
            GameOptions options = new GameOptions();
            options.getOption(OptionsConstants.VICTORY_USE_KILL_COUNT).setValue(false);
            options.getOption(OptionsConstants.VICTORY_GAME_KILL_COUNT).setValue(4);
            VictoryConditionsForm victory = new VictoryConditionsForm(options);
            LobbyVictoryView.Host host = host(LobbyVictoryView.Host.class);
            dialogs.victory(victory, host);
            press(ui, "victory-" + OptionsConstants.VICTORY_USE_KILL_COUNT.replace('_', '-'));
            assertTrue(victory.bool(OptionsConstants.VICTORY_USE_KILL_COUNT), "the switch arms the card");
            TextField count = press(ui, "victory-" + OptionsConstants.VICTORY_GAME_KILL_COUNT.replace('_', '-'));
            count.setCursorPosition(count.getText().length());
            ui.type("\b9");
            assertEquals(9, victory.number(OptionsConstants.VICTORY_GAME_KILL_COUNT), "the typed count is taken");
            press(ui, "victory-ok");
            verify(host).send(victory);
            assertFalse(dialogs.isOpen());

            Client client = mock(Client.class);
            when(client.getName()).thenReturn("Me");
            when(client.getSkillGenerator()).thenReturn(SkillGeneratorMethod.TOTAL_WARFARE.getGenerator());
            RandomSkillsForm skills = new RandomSkillsForm(List.of(client));
            LobbyCrewToolsView.Host crews = host(LobbyCrewToolsView.Host.class);
            dialogs.skills(skills, crews);
            press(ui, "skills-force-close");
            assertTrue(skills.forceClose(), "the check sets force close");
            press(ui, "skills-save");
            verify(crews).save();
            verify(crews, never()).randomize();
            assertFalse(dialogs.isOpen(), "Save closes the tool");
        });
    }

    // ---- The random army ----

    @Test
    void theRandomArmyBrowsesRollsKeepsAndAdds() {
        dialogs((ui, dialogs) -> {
            int[] serial = { 0 };
            RandomArmyForm form = new RandomArmyForm(List.of("Table", "Davion Heavy", "Davion Light"), "Table",
                  List.of("Me"), (count, table) -> {
                List<MekSummary> units = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    units.add(mek("Unit", ++serial[0]));
                }
                return units;
            });
            form.count(2);
            RatBrowser browser = new RatBrowser(new RatBrowser.Folder("RATs", List.of(new RatBrowser.Folder(
                  "(3039) - War of 39", List.of(new RatBrowser.Folder("Davion", List.of(),
                        List.of("Davion Heavy", "Davion Light"))), List.of())), List.of("Table")));
            // The Swing thread's work is held back while a roll is to stay under way
            List<Runnable> held = new ArrayList<>();
            boolean[] hold = { false };
            LobbyRandomArmyView.Host host = mock(LobbyRandomArmyView.Host.class);
            when(host.lastTab()).thenReturn(-1);
            doAnswer(answerVoid((Runnable work, Runnable then) -> {
                Runnable both = () -> {
                    work.run();
                    then.run();
                };
                if (hold[0]) {
                    held.add(both);
                } else {
                    both.run();
                }
            })).when(host).edt(any(), any());
            dialogs.randomArmy(form, browser, generators(), key -> null, host);

            press(ui, "army-folder-0");
            assertEquals(List.of("War of 39"), browser.path(), "a folder row opens the folder");
            press(ui, "army-folder-0");
            press(ui, "army-rat-0");
            assertEquals("Davion Heavy", form.table(), "a table row chooses the table");
            press(ui, "army-search-field");
            ui.type("light");
            press(ui, "army-rat-0");
            assertEquals("Davion Light", form.table(), "typing searches every folder, and a result chooses its table");

            press(ui, "army-roll");
            assertEquals(2, form.cards().size(), "Roll deals the unit count");
            press(ui, "army-keep-0");
            MekSummary kept = form.cards().get(0).unit();
            press(ui, "army-roll");
            assertEquals(kept, form.cards().get(0).unit(), "a kept card survives the roll");

            hold[0] = true;
            press(ui, "army-reroll-1");
            assertEquals(1, held.size(), "the reroll waits on the Swing thread");
            for (String name : List.of("army-keep-0", "army-discard-0", "army-discard-1", "army-clear")) {
                assertTrue(((UiButton) find(ui, name)).isDisabled(), name + " is disabled while rolling");
                press(ui, name);
            }
            assertTrue(form.cards().size() == 2 && form.cards().get(0).kept(), "nothing changed the hand mid-roll");
            hold[0] = false;
            held.removeFirst().run();
            press(ui, "army-discard-1");
            assertEquals(1, form.cards().size(), "Discard drops the card once the roll is over");

            press(ui, "army-readout-0");
            verify(host).readout(kept);
            dialogs.readoutOver(List.of(new LobbyReadoutView.Dossier(kept.getName(), "", null,
                  List.of(List.of(), List.of(), List.of(), List.of()))));
            ui.draw();
            assertNotNull(dialogs.readoutView(), "the readout shows over the random army");
            dialogs.cancel();
            assertTrue(dialogs.readoutView() == null && dialogs.randomArmyView() != null && form.cards().size() == 1,
                  "closing the readout leaves the random army and its hand");
            press(ui, "army-add");
            verify(host).add(form);
            assertFalse(dialogs.isOpen(), "Add closes the random army");

            // Standalone, the generator saves the hand without a recipient and stays open with it
            when(host.saveOnly()).thenReturn(true);
            RandomArmyForm alone = new RandomArmyForm(List.of("Table"), "Table", List.of(),
                  (count, table) -> List.of(mek("Unit", 0)));
            dialogs.randomArmy(alone, browser, generators(), key -> null, host);
            assertTrue(((UiButton) find(ui, "army-add")).isDisabled(), "an empty hand cannot be saved");
            press(ui, "army-roll");
            press(ui, "army-add");
            verify(host).add(alone);
            assertTrue(dialogs.isOpen() && alone.cards().size() == 1, "saving keeps the generator and its cards");
            assertFalse(((UiButton) find(ui, "army-add")).isDisabled());
        });
    }

    @Test
    void theRandomArmyGeneratorsDealByTheirChoices() {
        dialogs((ui, dialogs) -> {
            RandomArmyForm form = new RandomArmyForm(List.of("Table"), "Table", List.of("Me"),
                  (count, table) -> List.of());
            form.count(2);
            RatBrowser browser = new RatBrowser(new RatBrowser.Folder("RATs", List.of(), List.of("Table")));
            LobbyRandomArmyView.Host host = host(LobbyRandomArmyView.Host.class);
            LobbyRandomArmyView view = dialogs.randomArmy(form, browser, generators(), key -> null, host);
            ui.draw();
            assertEquals(LobbyRandomArmyView.Mode.BATTLE_VALUE, view.mode(),
                  "the army opens on the generator last dealt by, tab 0");
            assertNull(ui.stage.getRoot().findActor("army-count"), "a Battle Value army counts its own units");
            press(ui, "army-bv-mek-down");
            press(ui, "army-roll");
            assertEquals(3, form.cards().size(), "Roll deals the counted units");

            press(ui, "army-filter");
            assertTrue(view.filtering(), "the unit filter takes the random army's place");
            press(ui, "lobby-requisition-advanced-done");
            assertFalse(view.filtering(), "Done goes back to the random army");

            // Balanced: two units at 2000 BV each make the 4000 target
            press(ui, "army-clear");
            press(ui, "army-mode-balanced");
            find(ui, "army-count");
            press(ui, "army-roll");
            assertEquals(2, form.cards().size(), "Roll deals the balanced lance");

            // The faction and force generators wait for the RAT Generator, and nothing deals or adds meanwhile
            press(ui, "army-mode-faction");
            find(ui, "army-loading");
            assertTrue(((UiButton) find(ui, "army-roll")).isDisabled(), "nothing deals while the factions load");
            press(ui, "army-mode-force");
            assertTrue(((UiButton) find(ui, "army-add")).isDisabled(), "no command, nothing to add");
            press(ui, "army-mode-tables");
            find(ui, "army-browser");
            InOrder remembered = inOrder(host);
            for (int tab : List.of(1, 3, 5, 2)) {
                remembered.verify(host).lastTab(tab);
            }
        });
    }

    /** A Battle Value army and a balanced lance dealt from six Meks of 2000 BV, designed in 3040. */
    private static LobbyRandomArmyView.Generators generators() {
        MekSummary[] roster = new MekSummary[6];
        for (int i = 0; i < roster.length; i++) {
            roster[i] = mek("Mek", i);
            roster[i].setAsUnitType(ASUnitType.BM);
            roster[i].setUnitType(UnitType.getTypeName(UnitType.MEK));
            roster[i].setBV(2000);
            roster[i].setYear(3040);
        }
        return new LobbyRandomArmyView.Generators(new BattleValueArmy(() -> roster, 3050),
              new BalancedArmy(() -> roster));
    }

    private static MekSummary mek(String chassis, int model) {
        MekSummary unit = new MekSummary();
        unit.setName(chassis + " " + model);
        unit.setChassis(chassis);
        unit.setModel(String.valueOf(model));
        unit.setBV(1000);
        unit.setTons(50);
        return unit;
    }

    // ---- Readouts and reports ----

    @Test
    void theReadoutTurnsItsUnitsKeepsItsPlaceThroughAnUpdateAndReadsTheFactionsOnce() {
        dialogs((ui, dialogs) -> {
            List<EntityReadout.Row> rows = List.of(
                  new EntityReadout.Row(EntityReadout.Row.Kind.LABELED, List.of("Tonnage", "80")));
            LobbyReadoutView.LaterRows factions = mock(LobbyReadoutView.LaterRows.class);
            when(factions.rows()).thenReturn(null);
            LobbyReadoutView.Dossier first = new LobbyReadoutView.Dossier(1, "First", "80 t", null,
                  List.of(rows, rows, rows, rows, rows), null, factions);
            LobbyReadoutView.Dossier second = new LobbyReadoutView.Dossier(2, "Second", "80 t", null,
                  List.of(rows, rows, rows, rows, rows, rows), new BufferedImage(64, 90, BufferedImage.TYPE_INT_ARGB));
            LobbyReadoutView view = dialogs.readout(List.of(first, second));
            ui.draw();
            verify(factions, never()).read(any());
            view.page(LobbyReadoutView.Page.FACTIONS);
            find(ui, "readout-loading");
            // The view's refresh after the read is posted to the window's task queue, which nothing runs here, so it is
            // not checked. Turning to the page again shows what is: read rows take the note's place, not read twice.
            when(factions.rows()).thenReturn(rows);
            view.page(LobbyReadoutView.Page.FACTIONS);
            assertNull(ui.stage.getRoot().findActor("readout-loading"), "a page whose rows are read shows no note");
            verify(factions).read(any());

            press(ui, "readout-next");
            assertEquals(1, view.shown(), "Next shows the next unit");
            view.page(LobbyReadoutView.Page.ALPHA_STRIKE);
            find(ui, "readout-card");
            view.update(List.of(first, new LobbyReadoutView.Dossier(2, "Renamed", "85 t", null,
                  List.of(rows, rows, rows, rows, rows, rows), null)));
            ui.draw();
            assertEquals(1, view.shown(), "an update stays on the unit that shows");
            assertEquals(LobbyReadoutView.Page.ALPHA_STRIKE.ordinal(), view.tabs().getSelectedIndex(), "and its tab");
            assertEquals("Renamed", ((Label) find(ui, "readout-name")).getText().toString());
            view.update(List.of(first));
            assertEquals(0, view.shown(), "a unit that has gone gives way to the first");
            press(ui, "readout-close");
            assertFalse(dialogs.isOpen());
        });
    }

    @Test
    void theDocumentTurnsItsChaptersFromTheRailAndTheFooter() {
        dialogs((ui, dialogs) -> {
            HelpDocument report = HelpDocument.battleReport("""
                  <h1>Battle</h1><p>Two lances met.</p>
                  <a name="round-1"><h2>Initiative</h2></a>
                  <h3>Movement</h3>&ensp;<span style='color:#8686bf'>Lance A</span> moved<br>
                  <a name="round-2"><h2>Initiative</h2></a><h3>Firing</h3>&ensp;Lance B fired<br>
                  <a name="victory"><h2><i>Team 2 is victorious!</i></h2></a>
                  """, "Summary", round -> "Round " + round);
            LobbyDocumentView view = dialogs.document("Report", report, false);
            assertEquals(report.chapters().size(), view.chapterCount());
            assertEquals(0, view.shown());
            press(ui, "document-chapter-1");
            assertEquals(1, view.shown());
            assertEquals("ROUND 1", ((Label) find(ui, "document-title")).getText().toString().toUpperCase());
            press(ui, "document-next");
            assertEquals(2, view.shown());
            press(ui, "document-previous");
            assertEquals(1, view.shown());
            press(ui, "document-close");
            assertTrue(!dialogs.isOpen() && dialogs.documentView() == null);
        });
    }

    @Test
    void theAutoResolveBriefingMovesFromTheOddsToTheOutcome() {
        dialogs((ui, dialogs) -> {
            LobbyAutoResolveView.Host host = mock(LobbyAutoResolveView.Host.class);
            Runnable closed = mock(Runnable.class);
            LobbyAutoResolveView view = dialogs.autoResolve(true, List.of("Chatter one", "Chatter two"), host, closed);
            ui.draw();
            assertEquals(LobbyAutoResolveView.Phase.ODDS, view.phase());
            view.odds(3, 10);
            view.choice(new AutoResolveRun.Score(10, 6, 3, 1, 0));
            ui.draw();
            assertEquals(LobbyAutoResolveView.Phase.CHOICE, view.phase());
            Button proceed = find(ui, "autoresolve-proceed");
            assertEquals(proceed, ui.stage.getKeyboardFocus(), "Resolve takes the focus");
            ui.click(proceed);
            verify(host).proceed();

            view.resolving();
            assertNull(ui.stage.getRoot().findActor("autoresolve-proceed"), "the footer has moved on");
            view.result(AutoResolveRun.Outcome.VICTORY, "Team 1 won the scenario.", true);
            press(ui, "autoresolve-report");
            verify(host).report();
            verify(closed, never()).run();
            press(ui, "autoresolve-close");
            assertTrue(!view.isOpen() && dialogs.autoResolveView() == null);
            verify(closed).run();
        });
    }

    // ---- The client settings ----

    @Test
    void displayMarksLineUpWithTheControlsRatherThanTheirLabels() {
        for (float scale : new float[] { 1f, 1.5f }) {
            dialogs((ui, dialogs) -> {
                ui.stage.resize(1920, 1080, 1 / scale);
                String graphics = GUIPreferences.BOARD_VIEW_3D_GRAPHICS_CARD;
                PreferenceStore store = new PreferenceStore();
                store.setValue(graphics, GpuGraphicsCard.DISCRETE.name());
                store.setValue(GUIPreferences.BOARD_UI_SCALE, 1f);
                ClientSettingsForm form = new ClientSettingsForm(store, new ClientPreferences(new PreferenceStore()),
                      () -> { }, List.of("Integrated", "Discrete"));
                form.text(graphics, GpuGraphicsCard.INTEGRATED.name());
                form.text(ClientPreferences.LOCALE, "es");
                form.text(GUIPreferences.BOARD_UI_SCALE, "85");
                form.bool(GUIPreferences.REDUCE_MOTION, true);
                dialogs.clientSettings(form, ClientSettingsForm.DISPLAY, host(ClientSettingsView.Host.class));
                for (String key : List.of(graphics, ClientPreferences.LOCALE, GUIPreferences.BOARD_UI_SCALE,
                      GUIPreferences.REDUCE_MOTION)) {
                    Actor input = find(ui, "client-setting-" + key);
                    Actor dot = find(ui, input.getName() + "-changed");
                    assertTrue(dot.isVisible(), key);
                    assertEquals(centerY(input), centerY(dot), 0.5f, key);
                }
                assertRestartBounds(ui, graphics, "client-graphics-restart");
                assertRestartBounds(ui, ClientPreferences.LOCALE, "client-restart");
            });
        }
    }

    private static void assertRestartBounds(UiTestStage ui, String key, String name) {
        Actor input = find(ui, "client-setting-" + key);
        Table badge = find(ui, name);
        assertTrue(badge.isVisible(), name);
        assertEquals(UiTestStage.bounds(input).y, UiTestStage.bounds(badge).y, name);
        assertEquals(input.getHeight(), badge.getHeight(), name);
        for (Actor part : badge.getChildren()) {
            assertEquals(centerY(input), centerY(part), 0.5f, name);
        }
    }

    private static float centerY(Actor actor) {
        return UiTestStage.bounds(actor).y + actor.getHeight() / 2;
    }

    @Test
    void displayShowsAdapterNamesButSavesTheStartupChoiceOnlyOnOk() {
        dialogs((ui, dialogs) -> {
            String key = GUIPreferences.BOARD_VIEW_3D_GRAPHICS_CARD;
            PreferenceStore store = new PreferenceStore();
            store.setValue(key, GpuGraphicsCard.DISCRETE.name());
            ClientPreferences client = new ClientPreferences(new PreferenceStore());
            List<String> names = List.of("Intel(R) Graphics", "NVIDIA GeForce RTX 5090");
            ClientSettingsView.Host host = host(ClientSettingsView.Host.class);
            dialogs.clientSettings(new ClientSettingsForm(store, client, () -> { }, names),
                  ClientSettingsForm.DISPLAY, host);
            UiSelect adapter = press(ui, "client-setting-" + key);
            float width = adapter.getWidth();
            assertEquals(names.size(), adapter.count(), "only the detected adapters are selectable");
            assertEquals(names.getLast(), adapter.getSelected());
            ui.key(Keys.UP);
            ui.key(Keys.ENTER);
            assertEquals(names.getFirst(), adapter.getSelected());
            assertTrue(find(ui, "client-graphics-restart").isVisible());
            assertEquals(width, adapter.getWidth(), "showing the badge does not resize the selector");
            assertFalse(find(ui, "client-restart").isVisible(), "language did not change");
            press(ui, "client-cancel");
            assertEquals(GpuGraphicsCard.DISCRETE.name(), store.getString(key));
            verify(host, never()).save();

            dialogs.clientSettings(new ClientSettingsForm(store, client, () -> { }, names),
                  ClientSettingsForm.DISPLAY, host);
            press(ui, "client-setting-" + key);
            ui.key(Keys.UP);
            ui.key(Keys.ENTER);
            press(ui, "client-ok");
            assertEquals(GpuGraphicsCard.INTEGRATED.name(), store.getString(key));
            verify(host).save();
        });
    }

    @Test
    void theClientSettingsApplyAtOnceCancelPutsThemBackAndOkStoresThem() {
        dialogs((ui, dialogs) -> {
            List<String> sensors = SensorFamily.defaultOrder().stream().map(Enum::name).toList();
            PreferenceStore store = new PreferenceStore();
            store.setDefault(GUIPreferences.SOUND_MUTE_CHAT, true);
            store.setDefault(GUIPreferences.SOUND_BING_FILENAME_CHAT, "chat.wav");
            store.setDefault(GUIPreferences.SENSOR_PREFERENCE_ORDER, String.join(",", sensors));
            ClientPreferences client = new ClientPreferences(new PreferenceStore());
            client.setReportKeywords("Hit\nFalls");
            ClientSettingsView.Host host = host(ClientSettingsView.Host.class);
            String chat = "client-setting-" + GUIPreferences.SOUND_MUTE_CHAT;
            ClientSettingsView view = dialogs.clientSettings(new ClientSettingsForm(store, client),
                  ClientSettingsForm.AUDIO, host);
            assertEquals(ClientSettingsForm.AUDIO, view.pageId());
            press(ui, chat);
            assertFalse(store.getBoolean(GUIPreferences.SOUND_MUTE_CHAT), "the switch unmutes the chat at once");
            assertTrue(find(ui, chat + "-changed").isVisible(), "and is marked as changed");
            press(ui, "client-play-chat");
            verify(host).play(SoundType.BING_CHAT);

            // A report phrase goes in by its field and Add and out by its chip's button; a sensor goes up by its arrow.
            String phrases = "client-setting-" + ClientPreferences.REPORT_KEYWORDS;
            press(ui, "client-group-" + ClientSettingsForm.MESSAGES);
            press(ui, "client-page-" + ClientSettingsForm.REPORTS);
            press(ui, phrases + "-entry");
            ui.type("Locust");
            press(ui, phrases + "-add");
            assertEquals("Hit\nFalls\nLocust", client.getReportKeywords(), "an added phrase is written at once");
            press(ui, phrases + "-remove-0");
            assertEquals("Falls\nLocust", client.getReportKeywords(), "and so is a removed one");
            press(ui, "client-group-" + ClientSettingsForm.GAMEPLAY);
            press(ui, "client-page-" + ClientSettingsForm.AUTOMATION);
            press(ui, "client-setting-" + GUIPreferences.SENSOR_PREFERENCE_ORDER + "-" + sensors.get(1) + "-up");
            UiTestStage.settle(ui.stage);
            List<String> ranked = new ArrayList<>(sensors);
            ranked.addFirst(ranked.remove(1));
            assertEquals(String.join(",", ranked), store.getString(GUIPreferences.SENSOR_PREFERENCE_ORDER),
                  "the second sensor is ranked first once its row has moved");

            press(ui, "client-cancel");
            assertFalse(dialogs.isOpen(), "Cancel closes the settings");
            assertTrue(store.getBoolean(GUIPreferences.SOUND_MUTE_CHAT), "Cancel puts the chat's mute back");
            assertEquals("Hit\nFalls", client.getReportKeywords(), "and the phrases");
            assertEquals(String.join(",", sensors), store.getString(GUIPreferences.SENSOR_PREFERENCE_ORDER),
                  "and the ranking");
            verify(host, never()).save();

            dialogs.clientSettings(new ClientSettingsForm(store, client), null, host);
            press(ui, chat);
            press(ui, "client-ok");
            assertFalse(dialogs.isOpen(), "OK closes the settings");
            assertFalse(store.getBoolean(GUIPreferences.SOUND_MUTE_CHAT), "OK keeps what was set");
            verify(host).save();
        });
    }

    @Test
    void aColourAndAKeyAreSetAtOnceAndEscapeEndsOnlyThePickerOrTheWaitForAKey() {
        int key = KeyCommandBind.FIRE.key;
        int modifiers = KeyCommandBind.FIRE.modifiers;
        try {
            dialogs((ui, dialogs) -> {
                PreferenceStore store = new PreferenceStore();
                store.setDefault(GUIPreferences.MY_UNIT_COLOR, "255 0 0");
                store.setDefault(PlayerColour.values()[0].getText(), "16 32 48");
                ClientSettingsView.Host host = host(ClientSettingsView.Host.class);
                ClientSettingsView view = dialogs.clientSettings(new ClientSettingsForm(store,
                      new ClientPreferences(new PreferenceStore())), ClientSettingsForm.TRACE, host);
                press(ui, "client-group-" + ClientSettingsForm.COLOURS);
                press(ui, "client-page-" + ClientSettingsForm.FORCES);
                assertEquals(ClientSettingsForm.FORCES, view.pageId(), "the rail's group and page turn the page");
                press(ui, "client-setting-" + GUIPreferences.MY_UNIT_COLOR);
                Actor picker = find(ui, "client-color");
                assertTrue(picker.isVisible() && picker.getStage() != null, "a click on the tile opens the picker");
                press(ui, "color-preset-0");
                assertEquals("16 32 48", store.getString(GUIPreferences.MY_UNIT_COLOR), "a preset applies at once");
                ui.key(Keys.ESCAPE);
                assertTrue(dialogs.isOpen(), "Escape closes the picker, not the settings");
                assertFalse(picker.isVisible() && picker.getStage() != null);
                press(ui, "client-cancel");
                assertEquals("255 0 0", store.getString(GUIPreferences.MY_UNIT_COLOR), "Cancel puts the colour back");

                KeyCommandBind.FIRE.key = KeyCommandBind.FIRE.keyDefault;
                KeyCommandBind.FIRE.modifiers = KeyCommandBind.FIRE.modifiersDefault;
                int[] stored = { 0 };
                dialogs.clientSettings(new ClientSettingsForm(new PreferenceStore(),
                      new ClientPreferences(new PreferenceStore()), () -> stored[0]++),
                      ClientSettingsForm.KEYS + "combat", host);
                String fire = "client-setting-" + ClientSettingsForm.BIND + KeyCommandBind.FIRE.cmd;
                press(ui, fire);
                ui.key(Keys.ESCAPE);
                assertTrue(dialogs.isOpen(), "Escape while a key is awaited keeps the settings open");
                assertEquals(KeyCommandBind.FIRE.keyDefault, KeyCommandBind.FIRE.key, "and the binding as it was");

                press(ui, fire);
                ui.key(Keys.F7);
                assertEquals(KeyEvent.VK_F7, KeyCommandBind.FIRE.key, "the pressed key binds at once");
                assertEquals(0, KeyCommandBind.FIRE.modifiers);
                assertEquals(1, stored[0], "the bindings are stored as they change");
                press(ui, fire + "-unbind");
                assertEquals(0, KeyCommandBind.FIRE.key, "unbound");
                press(ui, fire + "-restore");
                assertEquals(KeyCommandBind.FIRE.keyDefault, KeyCommandBind.FIRE.key, "back to the default key");

                press(ui, fire);
                ui.key(Keys.F8);
                press(ui, "client-cancel");
                assertFalse(dialogs.isOpen());
                assertEquals(KeyCommandBind.FIRE.keyDefault, KeyCommandBind.FIRE.key, "Cancel puts the binding back");
            });
        } finally {
            KeyCommandBind.FIRE.key = key;
            KeyCommandBind.FIRE.modifiers = modifiers;
        }
    }

    // ---- Helpers ----

    /** The test body, with the lobby's dialogs on its stage. */
    private interface Body {
        void run(UiTestStage ui, LobbyNativeDialogs dialogs) throws Exception;
    }

    private static void dialogs(Body body) {
        UiTestStage.run(ui -> {
            LobbyNativeDialogs dialogs = new LobbyNativeDialogs(ui.kit, ui.stage, false);
            try {
                body.run(ui, dialogs);
            } finally {
                dialogs.dispose();
            }
        });
    }

    /** A view's host that runs the Swing thread's work and what follows it at once, and records what it is asked. */
    private static <T> T host(Class<T> type) {
        return mock(type, call -> {
            if (call.getMethod().getName().equals("edt")) {
                call.<Runnable>getArgument(0).run();
                call.<Runnable>getArgument(1).run();
                return null;
            }
            return RETURNS_DEFAULTS.answer(call);
        });
    }

    /** The control {@code name}, after a frame that lays out a dialog just opened or changed. */
    @SuppressWarnings("unchecked")
    private static <T extends Actor> T find(UiTestStage ui, String name) {
        ui.draw();
        Actor actor = ui.stage.getRoot().findActor(name);
        assertNotNull(actor, name + " shows");
        return (T) actor;
    }

    /** Clicks the control {@code name}, scrolled into view. */
    private static <T extends Actor> T press(UiTestStage ui, String name) {
        T actor = find(ui, name);
        ui.click(actor);
        return actor;
    }

    /** Draws frames until {@code done}, as the choosers' pictures arrive from their thread, three seconds at most. */
    private static void await(UiTestStage ui, BooleanSupplier done) throws InterruptedException {
        for (int frame = 0; frame < 300 && !done.getAsBoolean(); frame++) {
            ui.draw();
            Thread.sleep(10);
        }
        assertTrue(done.getAsBoolean(), "the dialog's pictures arrived");
    }
}
