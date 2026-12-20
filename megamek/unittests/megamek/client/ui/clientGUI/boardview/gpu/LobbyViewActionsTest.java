/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import megamek.client.lobby.LobbyBattlefield;
import megamek.client.lobby.LobbyForces;
import megamek.client.lobby.LobbyGameMaster;
import megamek.client.lobby.LobbyGameMaster.Ballot;
import megamek.client.lobby.LobbyGameMaster.Choice;
import megamek.client.lobby.LobbyGameMaster.Seat;
import megamek.client.lobby.LobbyMenuEntry;
import megamek.client.lobby.LobbyReadiness;
import megamek.client.lobby.LobbyRequisition;
import megamek.client.lobby.LobbySnapshot;
import megamek.client.lobby.LobbySnapshot.PlayerRow;
import megamek.client.lobby.LobbySnapshot.TeamGroup;
import megamek.client.lobby.LobbyUnit;
import megamek.client.lobby.RequisitionDossier;
import megamek.client.ui.Messages;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiChipRow;
import megamek.client.ui.toolkit.UiDialog;
import megamek.client.ui.toolkit.UiFilterChip;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Layout;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextField;
import megamek.common.board.Board;
import megamek.common.force.Force;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector2;
import org.mockito.InOrder;

/**
 * Clicks the lobby's own controls through the stage, as a pointer and keyboard would, and checks what they ask of the
 * lobby: the Game Master seat, the player cards and their pickers, the top bar, the forces' toggles, cards, menus,
 * Delete key and drags, and the requisition's Filters drawer.
 */
class LobbyViewActionsTest {

    private static final int ME = 1;
    private static final int BOT = 2;
    private static final int OTHER = 3;
    private static final int GHOST = 4;

    // ---- The Game Master seat ----

    @Test
    void theSeatsCardAsksForWhatTheSeatAllows() {
        UiTestStage.run(ui -> {
            LobbyGameMasterSeat.SeatActions moves = mock(LobbyGameMasterSeat.SeatActions.class);
            LobbyGameMasterSeat seat = seat(ui, moves, seat(Seat.OPEN, ""));

            ui.click(seat.button());
            assertTrue(seat.card().isVisible(), "a click opens the seat's card");
            Actor claim = seat.card().findActor("lobby-gm-claim");
            assertTrue(UiTestStage.contains(seat.card(), claim), "the card holds its whole content, its button too");
            ui.click(claim);
            verify(moves).claim();
            assertFalse(seat.card().isVisible(), "the card closes on its action");

            show(ui, seat, seat(Seat.MINE, "Local"));
            assertTrue(seat.button().isChecked(), "the local Game Master's seat is lit");
            ui.click(seat.button());
            ui.click(seat.card().findActor("lobby-gm-step-down"));
            verify(moves, times(2)).claim();

            show(ui, seat, new LobbyGameMaster(Seat.VOTE, "", "Local", List.of(
                  new Ballot("Local", Choice.YES, true), new Ballot("Other", Choice.PENDING, false)), false));
            assertFalse(seat.card().isVisible(), "the requester's own vote does not ask for a ballot");
            ui.click(seat.button());
            ui.click(seat.card().findActor("lobby-gm-withdraw"));
            verify(moves).withdraw();

            show(ui, seat, seat(Seat.HELD, "Other"));
            ui.click(seat.button());
            assertTrue(seat.card().isVisible(), "a taken seat's card says who holds it");
            assertNull(seat.card().findActor("lobby-gm-claim"));
            assertNull(seat.card().findActor("lobby-gm-step-down"));

            show(ui, seat, LobbyGameMaster.OFF);
            assertFalse(seat.card().isVisible(), "the card goes with the seat");
            assertTrue(seat.button().isDisabled());
            ui.click(seat.button());
            assertFalse(seat.card().isVisible(), "a locked seat opens no card");
            verifyNoMoreInteractions(moves);
        });
    }

    @Test
    void aVoteThatWaitsForThePlayerOpensItsCardAndTakesTheBallot() {
        UiTestStage.run(ui -> {
            LobbyGameMasterSeat.SeatActions moves = mock(LobbyGameMasterSeat.SeatActions.class);
            LobbyGameMasterSeat seat = seat(ui, moves, seat(Seat.OPEN, ""));

            show(ui, seat, vote(Choice.PENDING));
            assertTrue(seat.card().isVisible(), "a vote waiting for the player opens the card on its own");
            ui.click(seat.card().findActor("lobby-gm-allow"));
            verify(moves).vote(true);
            assertFalse(seat.card().isVisible());

            show(ui, seat, vote(Choice.YES));
            assertFalse(seat.card().isVisible(), "the same vote does not open the card again");
            ui.click(seat.button());
            assertNull(seat.card().findActor("lobby-gm-allow"), "a cast ballot leaves nothing to vote");

            show(ui, seat, vote(Choice.PENDING));
            assertTrue(seat.card().isVisible(), "an open card follows the vote");
            ui.click(seat.card().findActor("lobby-gm-deny"));
            verify(moves).vote(false);
            verifyNoMoreInteractions(moves);
        });
    }

    private static LobbyGameMaster seat(Seat seat, String holder) {
        return new LobbyGameMaster(seat, holder, "", List.of(), false);
    }

    /** Another player's request, with the local player's ballot {@code local}. */
    private static LobbyGameMaster vote(Choice local) {
        return new LobbyGameMaster(Seat.VOTE, "", "Other", List.of(new Ballot("Other", Choice.YES, false),
              new Ballot("Local", local, true), new Ballot("Third", Choice.PENDING, false)), true);
    }

    private static LobbyGameMasterSeat seat(UiTestStage ui, LobbyGameMasterSeat.SeatActions moves,
          LobbyGameMaster shown) {
        LobbyGameMasterSeat seat = new LobbyGameMasterSeat(ui.kit, moves, false);
        seat.attach(ui.stage.getRoot());
        Table holder = new Table();
        holder.add(seat);
        ui.window.addActor(holder);
        holder.setBounds(400, 600, 400, 60);
        show(ui, seat, shown);
        return seat;
    }

    private static void show(UiTestStage ui, LobbyGameMasterSeat seat, LobbyGameMaster shown) {
        seat.show(shown);
        ui.draw();
    }

    // ---- The player cards ----

    @Test
    void aPlayerCardsIconsAskForItsPlayersActions() {
        UiTestStage.run(ui -> {
            LobbyPlayersPanel.Actions actions = mock(LobbyPlayersPanel.Actions.class);
            Table panel = players(ui, actions);

            ui.click(panel.findActor("lobby-player-settings-" + ME));
            ui.click(panel.findActor("lobby-player-bot-" + BOT));
            ui.click(panel.findActor("lobby-player-settings-" + BOT));
            ui.click(panel.findActor("lobby-player-remove-" + BOT));
            ui.click(panel.findActor("lobby-player-replace-" + GHOST));
            InOrder asked = inOrder(actions);
            asked.verify(actions).playerSettings(ME);
            asked.verify(actions).botSettings(BOT);
            asked.verify(actions).playerSettings(BOT);
            asked.verify(actions).removeBot(BOT);
            asked.verify(actions).replaceWithBot(GHOST);

            assertNull(panel.findActor("lobby-player-bot-" + ME), "the local player is no bot");
            assertNull(panel.findActor("lobby-player-remove-" + ME), "nor can they remove themselves");
            for (String kind : List.of("settings", "bot", "remove", "team", "start")) {
                assertNull(panel.findActor("lobby-player-" + kind + "-" + OTHER),
                      "another player's card has no " + kind);
            }
        });
    }

    @Test
    void theTeamAndStartPickersSendTheChoiceAndClose() {
        UiTestStage.run(ui -> {
            LobbyPlayersPanel.Actions actions = mock(LobbyPlayersPanel.Actions.class);
            Table panel = players(ui, actions);
            Group root = ui.stage.getRoot();
            Actor picker = root.findActor("lobby-player-menu");

            Actor team = panel.findActor("lobby-player-team-" + BOT);
            ui.click(team);
            ui.click(root.findActor("lobby-team-3"));
            verify(actions).changeTeam(BOT, 3);
            assertFalse(picker.isVisible(), "choosing closes the list");
            ui.click(team);
            assertTrue(picker.isVisible());
            ui.click(team);
            assertFalse(picker.isVisible(), "a second press on the button closes the list");

            Actor start = panel.findActor("lobby-player-start-" + ME);
            ui.click(start);
            assertTrue(((UiButton) root.findActor("lobby-deploy-2")).isChecked(),
                  "the player's own area is checked, its offset and width aside");
            assertFalse(((UiButton) root.findActor("lobby-deploy-1")).isChecked(), "NW is not N");
            int zone = Board.encodeCustomDeploymentZoneID(5);
            ui.click(root.findActor("lobby-deploy-" + zone));
            verify(actions).changeDeployment(ME, zone);
            ui.click(start);
            ui.click(root.findActor("lobby-deploy-4"));
            verify(actions).changeDeployment(ME, 4);
            assertFalse(picker.isVisible(), "choosing closes the compass");
        });
    }

    /** The local player and another on team 1, the local player's bot and a disconnected player on team 2. */
    private static Table players(UiTestStage ui, LobbyPlayersPanel.Actions actions) {
        LobbyPlayersPanel players = new LobbyPlayersPanel(ui.kit, actions, true);
        players.attach(ui.stage.getRoot());
        Table panel = place(ui, players.panel());
        List<TeamGroup> teams = List.of(
              new TeamGroup(1, "Team 1", List.of(row(ME, "Me", 1, false, true, false),
                    row(OTHER, "Other", 1, false, false, false))),
              new TeamGroup(2, "Team 2", List.of(row(BOT, "Bot", 2, true, true, false),
                    row(GHOST, "Gone", 2, false, false, true))));
        players.show(new LobbySnapshot(ME, false, false, LobbyGameMaster.OFF, teams, List.of(), List.of(5), "", "",
              LobbyForces.EMPTY, LobbyBattlefield.EMPTY, LobbyReadiness.EMPTY, LobbyRequisition.EMPTY), null);
        panel.validate();
        ui.draw();
        return panel;
    }

    private static PlayerRow row(int id, String name, int team, boolean bot, boolean local, boolean ghost) {
        return new PlayerRow(id, name, team, bot, id == ME, local, false, false, false, ghost, false, 0, 0, 0,
              "N, 1, 3", true, 0x808080, "");
    }

    // ---- The top bar ----

    @Test
    void theTopBarsButtonsOpenTheMenuAndTheGameOptionsFoldedToo() {
        UiTestStage.run(ui -> {
            int[] menu = new int[1];
            int[] options = new int[1];
            LobbyTopBar bar = new LobbyTopBar(ui.kit, new LobbyGameMasterSeat(ui.kit,
                  mock(LobbyGameMasterSeat.SeatActions.class), false), () -> options[0]++, () -> menu[0]++, () -> { },
                  warning -> { });
            bar.attach(ui.stage.getRoot());
            ui.window.addActor(bar);
            bar.setBounds(100, 600, 1200, 80);
            bar.validate();
            ui.draw();
            ui.click(bar.findActor("lobby-menu"));
            assertEquals(1, menu[0], "the menu button opens the system menu");
            float named = bar.findActor("lobby-game-options").getWidth();
            ui.click(bar.findActor("lobby-game-options"));
            assertEquals(1, options[0], "Game options opens the game options");

            bar.setBounds(100, 600, 380, 80);
            bar.validate();
            ui.draw();
            Actor gavel = bar.findActor("lobby-game-options");
            assertTrue(gavel.getWidth() < named, "a bar with no room for its name folds Game options to its gavel");
            ui.click(gavel);
            assertEquals(2, options[0], "the gavel opens the game options too");
        });
    }

    // ---- The forces ----

    @Test
    void theCompactAndGroupTogglesHoldThroughSnapshotsAndALockedOneAsksNothing() {
        UiTestStage.run(ui -> {
            LobbyForcesPanel.Actions actions = mock(LobbyForcesPanel.Actions.class);
            LobbyForcesPanel forces = forces(ui, actions, sorted(new LobbyForces.Grouping(true, false)));
            assertTrue(forces.groupToggle().isChecked(), "formations are kept together by default");

            ui.click(forces.compactToggle());
            assertTrue(forces.compact() && forces.compactToggle().isChecked(), "a click turns compact rows on");
            ui.click(forces.groupToggle());
            verify(actions).groupByFormation(false);

            show(ui, forces, sorted(LobbyForces.Grouping.OFF));
            assertTrue(forces.compact() && forces.compactToggle().isChecked(), "a new snapshot keeps the compact rows");
            assertFalse(forces.groupToggle().isChecked(), "the group toggle follows the snapshot");

            show(ui, forces, sorted(new LobbyForces.Grouping(true, true)));
            assertTrue(forces.groupToggle().isChecked(), "a formation sort keeps formations together");
            assertTrue(forces.groupToggle().isDisabled() && forces.groupToggle().isVisible(),
                  "and the toggle cannot turn that off, but stays in place");
            ui.click(forces.groupToggle());
            verify(actions).groupByFormation(anyBoolean()); // the locked toggle asked nothing more

            forces.showFormations();
            ui.draw();
            assertTrue(forces.compact(), "the formations view keeps the compact rows too");
            ui.click(forces.compactToggle());
            assertFalse(forces.compact() || forces.compactToggle().isChecked(), "a second click turns them off");
        });
    }

    @Test
    void groupedUnitsSitUnderTheirFormationsBandAndUngroupedCardsNameTheirFormation() {
        UiTestStage.run(ui -> {
            LobbyForcesPanel forces = forces(ui, mock(LobbyForcesPanel.Actions.class),
                  inFormations(new LobbyForces.Grouping(true, false)));
            Table panel = forces.panel();
            assertEquals(
                  List.of(LobbyForcesPanel.FORMATION_BAND + 12, LobbyForcesPanel.FORMATION_BAND + Force.NO_FORCE),
                  named(panel, LobbyForcesPanel.FORMATION_BAND),
                  "one band over each block: the lance's two units, then the unit in no formation");
            assertEquals(List.of("A-1 Assault Lance", "1st Company < 2nd Battalion"),
                  texts(panel.findActor(LobbyForcesPanel.FORMATION_BAND + 12)),
                  "the band shows the lance's short name, then the formations above it, nearest first");
            assertEquals(List.of(Messages.getString("Lobby.forces.noFormation")),
                  texts(panel.findActor(LobbyForcesPanel.FORMATION_BAND + Force.NO_FORCE)));
            assertTrue(named(panel, LobbyForcesPanel.CARD_FORMATION).isEmpty(),
                  "under a band the cards leave their formation out");

            show(ui, forces, inFormations(LobbyForces.Grouping.OFF));
            assertTrue(named(panel, LobbyForcesPanel.FORMATION_BAND).isEmpty(), "a single list has no bands");
            assertEquals(List.of(LobbyForcesPanel.CARD_FORMATION + 1, LobbyForcesPanel.CARD_FORMATION + 2),
                  named(panel, LobbyForcesPanel.CARD_FORMATION), "each card in a formation names it");
            assertEquals(List.of("A-1 Assault Lance"), texts(panel.findActor(LobbyForcesPanel.CARD_FORMATION + 1)));
        });
    }

    @Test
    void aUnitCardsIconsActOnItsUnitAndItsMenuLeavesThemOut() {
        UiTestStage.run(ui -> {
            LobbyForcesPanel.Actions actions = mock(LobbyForcesPanel.Actions.class);
            LobbyUnit asset = new LobbyUnit(5, 1, "Asset", "", "", 0, 100, "100", "", "", List.of(), 0,
                  LobbyUnit.Link.NONE, false, null, Force.NO_FORCE, true, false, null, true, false);
            LobbyForcesPanel forces = forces(ui, actions, owned(unit(1, true, true, true), unit(2, true, false, true),
                  unit(3, false, false, false), unit(4, true, false, false), asset));
            Table panel = forces.panel();

            for (String icon : List.of("view-1", "configure-1", "damage-1", "camo-1", "c3-1", "delete-2", "view-3")) {
                ui.click(panel.findActor("lobby-unit-" + icon));
            }
            InOrder asked = inOrder(actions);
            asked.verify(actions).unitCommand(1, "VIEW");
            asked.verify(actions).configure(1);
            asked.verify(actions).unitCommand(1, "DAMAGE");
            asked.verify(actions).unitCommand(1, "INDI_CAMO");
            asked.verify(actions).c3(1);
            asked.verify(actions).delete(List.of(2), List.of());
            asked.verify(actions).unitCommand(3, "VIEW");

            assertNull(panel.findActor("lobby-unit-c3-2"), "a unit without C3 has no C3 icon");
            for (String kind : List.of("configure", "camo", "delete", "secondary")) {
                assertNull(panel.findActor("lobby-unit-" + kind + "-3"), "another player's unit has no " + kind);
            }
            assertNull(panel.findActor("lobby-unit-damage-4"),
                  "a unit whose status may not open, an asset a Game Master keeps, has no icon");
            assertNotNull(panel.findActor("lobby-unit-camo-4"));

            ui.click(panel.findActor("lobby-unit-randomize-1"));
            Group menu = ui.stage.getRoot().findActor("lobby-unit-menu");
            assertTrue(menu.isVisible(), "the randomize icon opens its own short menu");
            ui.click(menu.findActor("lobby-unit-randomize-skills"));
            verify(actions).unitCommand(1, "SKILLS");

            ui.click(more(panel, 1));
            verify(actions).menu(eq(List.of(1)), any(), anyBoolean(), eq(Set.of("C3", "CONFIGURE", "DAMAGE", "DELETE",
                  "DEPLOY", "INDI_CAMO", "RANDOMIZE", "VIEW")));
            ui.click(more(panel, 5));
            verify(actions).menu(eq(List.of(5)), any(), anyBoolean(), eq(Set.of("CONFIGURE", "DAMAGE", "DELETE",
                  "INDI_CAMO", "RANDOMIZE", "VIEW")));

            forces.compact(true);
            ui.draw();
            assertNull(panel.findActor("lobby-unit-configure-1"), "a compact row keeps only its ⋮");
        });
    }

    @Test
    void aSubmenuOpensInTheMenusPlaceAndBackEscapeAndLeftReturn() {
        UiTestStage.run(ui -> {
            LobbyForcesPanel.Actions actions = mock(LobbyForcesPanel.Actions.class);
            LobbyForcesPanel forces = forces(ui, actions, owned(unit(1, true, false, true)));
            ui.click(more(forces.panel(), 1));
            forces.showMenu(List.of(LobbyMenuEntry.item("View...", true), LobbyMenuEntry.SEPARATOR,
                  LobbyMenuEntry.submenu("Deploy", true, List.of(LobbyMenuEntry.item("Round 1", true),
                        LobbyMenuEntry.item("Round 2", true))),
                  LobbyMenuEntry.item("Delete", true)));
            ui.draw();
            Group menu = ui.stage.getRoot().findActor("lobby-unit-menu");
            assertTrue(menu.isVisible());
            assertNull(menu.findActor("lobby-unit-menu-back"), "the top of the menu has no Back row");

            ui.click(row(menu, "Deploy"));
            assertTrue(menu.isVisible(), "a submenu keeps the menu open");
            assertEquals(List.of(2), forces.menuPath());
            assertNotNull(row(menu, "Round 2"), "the submenu's items replace the menu's");
            assertNull(row(menu, "View..."));
            ui.click(menu.findActor("lobby-unit-menu-back"));
            assertEquals(List.of(), forces.menuPath());
            assertNotNull(row(menu, "View..."), "Back shows the menu's top again");

            ui.click(row(menu, "Deploy"));
            assertTrue(forces.back(), "Escape goes up a level first");
            assertTrue(menu.isVisible());
            assertEquals(List.of(), forces.menuPath());
            ui.click(row(menu, "Deploy"));
            ui.stage.keyDown(Keys.LEFT);
            assertEquals(List.of(), forces.menuPath(), "Left goes up a level");

            ui.click(row(menu, "Deploy"));
            ui.click(row(menu, "Round 2"));
            verify(actions).choose(List.of(2, 1));
            assertFalse(menu.isVisible(), "choosing an item closes the menu");
        });
    }

    /** A right click anywhere on a unit's card opens its menu, over its text and sheet as much as at its ends. */
    @Test
    void aRightClickAnywhereOnACardOpensItsMenu() {
        UiTestStage.run(ui -> {
            int[] menus = new int[1];
            LobbyForcesPanel.Actions actions = mock(LobbyForcesPanel.Actions.class);
            doAnswer(call -> menus[0]++).when(actions).menu(any(), any(), anyBoolean(), any());
            LobbyUnit.Sheet sheet = new LobbyUnit.Sheet(4, 6, 0, 208, 107, 10, 20,
                  List.of(new RequisitionDossier.Line("Medium Laser", 2),
                        new RequisitionDossier.Line("AC/20", 1)));
            LobbyForcesPanel forces = forces(ui, actions, owned(new LobbyUnit(1, 1, "Unit 1", "50 t", "Medium", 50,
                  1000, "1,000", "Pilot", "4/5", List.of(), 0, LobbyUnit.Link.NONE, false, null, Force.NO_FORCE, true,
                  false, sheet)));
            Actor card = forces.panel().findActor("lobby-unit-1");
            List<String> missed = new ArrayList<>();
            for (int step = 1; step < 20; step++) {
                for (float height : new float[] { 0.25f, 0.5f, 0.75f }) {
                    float x = card.getWidth() * step / 20;
                    float y = card.getHeight() * height;
                    if (card.hit(x, y, true) instanceof Button) {
                        continue;
                    }
                    int before = menus[0];
                    Vector2 point = ui.stage.stageToScreenCoordinates(card.localToStageCoordinates(new Vector2(x, y)));
                    ui.stage.touchDown(Math.round(point.x), Math.round(point.y), 0, Buttons.RIGHT);
                    ui.stage.touchUp(Math.round(point.x), Math.round(point.y), 0, Buttons.RIGHT);
                    ui.draw();
                    if (menus[0] == before) {
                        missed.add(Math.round(x) + "," + Math.round(y));
                    }
                }
            }
            assertTrue(menus[0] > 20 && missed.isEmpty(), "the menu opens everywhere on the card: missed " + missed);
        });
    }

    @Test
    void deleteUsesTheSelectionWhileTheForcesHaveKeyboardFocus() {
        UiTestStage.run(ui -> {
            LobbyForcesPanel.Actions actions = mock(LobbyForcesPanel.Actions.class);
            LobbyForcesPanel forces = forces(ui, actions, sorted(LobbyForces.Grouping.OFF));
            Table panel = forces.panel();
            ui.stage.setKeyboardFocus(panel);
            ui.stage.keyDown(Keys.FORWARD_DEL);
            verify(actions, never()).delete(any(), any()); // nothing is selected yet

            TextField chat = ui.kit.input("abc", false);
            ui.window.addActor(chat);
            chat.setBounds(1100, 100, 200, 40);
            ui.stage.setKeyboardFocus(chat);
            ui.click(panel.findActor("lobby-unit-1"));
            assertSame(panel, ui.stage.getKeyboardFocus(), "selecting a card takes focus out of chat");
            ui.stage.keyDown(Keys.BACKSPACE);
            verify(actions, never()).delete(any(), any()); // Backspace is not the Delete shortcut
            ui.stage.keyDown(Keys.FORWARD_DEL);
            verify(actions).delete(List.of(1), List.of());

            forces.redraw();
            ui.draw();
            ui.stage.keyDown(Keys.FORWARD_DEL);
            verify(actions, times(2)).delete(List.of(1), List.of()); // redrawn cards keep the selection

            // Delete typed into the chat stays there; the next card clicked is the selection
            ui.stage.setKeyboardFocus(chat);
            ui.stage.keyDown(Keys.FORWARD_DEL);
            ui.click(panel.findActor("lobby-unit-2"));
            ui.stage.keyDown(Keys.FORWARD_DEL);
            verify(actions).delete(List.of(2), List.of());

            // Neither a dialog over the forces nor another centre view in their place lets Delete through
            UiDialog dialog = new UiDialog(ui.kit, "Test", () -> { });
            dialog.cancelButton("Cancel");
            dialog.show(ui.stage, false);
            ui.stage.keyDown(Keys.FORWARD_DEL);
            dialog.close();
            LobbyCentre centre = new LobbyCentre(ui.kit, panel, false);
            ui.window.addActor(centre);
            centre.setBounds(100, 100, 900, 800);
            ui.stage.setKeyboardFocus(panel);
            centre.show("map", "Map setup", new Table());
            ui.stage.keyDown(Keys.FORWARD_DEL);
            verify(actions, times(3)).delete(any(), any());
        });
    }

    @Test
    void theForcesMenuOffersNoSecondPrintWhileMegaMekLabPrints() {
        UiTestStage.run(ui -> {
            LobbyForcesPanel.Actions actions = mock(LobbyForcesPanel.Actions.class);
            LobbyForcesPanel forces = forces(ui, actions, owned(unit(1, true, false, true)));
            Group root = ui.stage.getRoot();

            ui.click(forces.panel().findActor("forces-menu"));
            ui.click(root.findActor("Lobby.forces.print"));
            verify(actions).command(LobbyForcesPanel.Command.PRINT_LIST);

            when(actions.printing()).thenReturn(true);
            ui.click(forces.panel().findActor("forces-menu"));
            assertNull(root.findActor("Lobby.forces.print"), "no second print while one runs");
            UiButton busy = root.findActor("Lobby.forces.printing");
            assertTrue(busy.isDisabled(), "the menu says MegaMekLab is printing");
            ui.click(busy);
            verify(actions).command(any()); // the printing row asked for nothing more
        });
    }

    @Test
    void aDraggedUnitDropsOnThePlaceOrTheFormationUnderThePointer() {
        UiTestStage.run(ui -> {
            LobbyForcesPanel.Actions actions = mock(LobbyForcesPanel.Actions.class);
            LobbyForcesPanel forces = forces(ui, actions, formationOfThree());
            Table panel = forces.panel();
            forces.showFormations();
            ui.draw();
            Actor first = panel.findActor("lobby-unit-1");
            Actor third = panel.findActor("lobby-unit-3");
            float firstTop = top(first);

            Vector2 start = screen(ui, third, third.getHeight() / 2);
            Vector2 over = screen(ui, first, first.getHeight() - 2);
            drag(ui, start, over);
            Actor slot = panel.findActor("lobby-drop-slot");
            assertEquals(firstTop, top(slot), 1, "the lifted card's slot opens where the first unit stood");
            assertTrue(top(first) < firstTop - third.getHeight() / 2, "and the first unit slides down out of its way");
            assertFalse(third.isDescendantOf(panel), "the card itself is lifted out of the list");
            ui.stage.touchUp(Math.round(over.x), Math.round(over.y), 0, Buttons.LEFT);
            ui.draw();
            verify(actions).drop(eq(List.of(3)), any(), eq(LobbyForcesController.Target.place(0)));
            assertNull(slot.getStage(), "the slot goes with the drag");
            assertTrue(third.isDescendantOf(panel), "the card lands back in the list");

            show(ui, forces, formationOfThree());
            Actor alpha = panel.findActor("lobby-formation-10");
            Vector2 onAlpha = screen(ui, alpha, alpha.getHeight() / 2);
            drag(ui, start, onAlpha);
            assertEquals(firstTop, top(panel.findActor("lobby-unit-1")), 1,
                  "over a formation's middle the slot stays home and no row moves");
            ui.stage.touchUp(Math.round(onAlpha.x), Math.round(onAlpha.y), 0, Buttons.LEFT);
            verify(actions).drop(eq(List.of(3)), any(), eq(LobbyForcesController.Target.formation(10)));
        });
    }

    @Test
    void chipsThatDoNotFitFoldIntoACountWhole() {
        UiTestStage.run(ui -> {
            List<Actor> chips = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                chips.add(ui.kit.chip("Warning number " + index, UiKit.Tone.WARN, false));
            }
            UiChipRow row = ui.kit.chipRow(chips, 1, n -> "+" + n);
            Table holder = new Table();
            holder.add(row).width(260).height(30);
            holder.setFillParent(true);
            ui.stage.addActor(holder);
            ui.draw();

            assertTrue(row.shownChips() >= 1 && row.shownChips() < 4, "only what fits shows: " + row.shownChips());
            for (int index = 0; index < row.shownChips(); index++) {
                Actor chip = chips.get(index);
                assertEquals(((Layout) chip).getPrefWidth(), chip.getWidth(), 0.5f, "a shown chip keeps its size");
                assertTrue(chip.getX() + chip.getWidth() <= row.getWidth() + 0.5f, "and stays inside");
            }
            assertEquals("+" + (4 - row.shownChips() + 1), row.more().getText().toString(),
                  "the rest, and those folded before, count in the +n");
        });
    }

    // ---- The requisition ----

    @Test
    void theFiltersButtonOpensAndShutsTheDrawerOntoTheChosenFiltersTags() {
        UiTestStage.run(ui -> {
            LobbyRequisitionPanel requisition = new LobbyRequisitionPanel(ui.kit,
                  mock(LobbyRequisitionPanel.Actions.class, CALLS_REAL_METHODS), key -> null, false);
            Table body = place(ui, requisition.body());

            ui.click(requisition.filtersToggle());
            assertTrue(requisition.drawerOpen() && requisition.filtersToggle().isChecked(), "a click opens the drawer");
            Group drawer = body.findActor("lobby-requisition-drawer");
            String clan = Messages.getString("Lobby.requisition.tech.clan");
            ui.click(all(drawer, UiFilterChip.class, chip -> chip.text().equalsIgnoreCase(clan)).getFirst());

            ui.click(requisition.filtersToggle());
            assertFalse(requisition.drawerOpen() || requisition.filtersToggle().isChecked(), "a second click shuts it");
            assertNull(body.findActor("lobby-requisition-drawer"), "the shut drawer leaves the view");
            Actor tags = body.findActor("lobby-requisition-tags");
            assertTrue(tags != null && tags.getHeight() > 0, "the clan filter shows as a tag once the drawer is shut");
        });
    }

    // ---- Helpers ----

    private static Table place(UiTestStage ui, Table table) {
        ui.window.addActor(table);
        table.setBounds(100, 100, 900, 800);
        table.validate();
        ui.draw();
        return table;
    }

    private static LobbyForcesPanel forces(UiTestStage ui, LobbyForcesPanel.Actions actions, LobbyForces shown) {
        LobbyForcesPanel forces = new LobbyForcesPanel(ui.kit, actions, id -> null);
        forces.attach(ui.stage.getRoot());
        place(ui, forces.panel());
        show(ui, forces, shown);
        return forces;
    }

    private static void show(UiTestStage ui, LobbyForcesPanel forces, LobbyForces shown) {
        forces.show(shown);
        ui.draw();
    }

    private static void run(UiTestStage ui, float seconds) {
        for (float t = 0; t < seconds; t += 1 / 60f) {
            ui.stage.act(1 / 60f);
            ui.draw();
        }
    }

    private static LobbyUnit unit(int id, boolean editable, boolean c3, boolean damage) {
        return new LobbyUnit(id, 1, "Unit " + id, "", "", 50, 1000, "1,000", "", "", List.of(), 0,
              LobbyUnit.Link.NONE, false, null, Force.NO_FORCE, editable, c3, null, damage);
    }

    /** The units under their owner, so the units view draws their cards. */
    private static LobbyForces owned(LobbyUnit... units) {
        List<Integer> ids = Arrays.stream(units).map(LobbyUnit::id).toList();
        LobbyForces.Owner owner = new LobbyForces.Owner(1, "Player", true, true, false, false, 3000, 150, ids);
        return new LobbyForces(List.of(units), List.of(owner), List.of(), List.of(), List.of(), -1);
    }

    /** Two owned units with orders to choose from, so the sort row shows, kept together as {@code grouping}. */
    private static LobbyForces sorted(LobbyForces.Grouping grouping) {
        LobbyForces owned = owned(unit(1, true, false, true), unit(2, true, false, true));
        return new LobbyForces(owned.units(), owned.owners(), List.of(), List.of(), List.of("ID", "Formation BV"), 0,
              grouping);
    }

    /** Three of one owner's units: two in a lance of a company of a battalion, one in no formation. */
    private static LobbyForces inFormations(LobbyForces.Grouping grouping) {
        List<LobbyForces.Formation> formations = List.of(
              new LobbyForces.Formation(10, "2nd Battalion", 1, "Owner", Force.NO_FORCE, 0, true, false, false, 2,
                    0, 0, 1),
              new LobbyForces.Formation(11, "1st Company", 1, "Owner", 10, 1, true, false, false, 2, 0, 0, 1),
              new LobbyForces.Formation(12, "A-1 Assault Lance (Heavy Mek Lance (Assault))", 1, "Owner", 11, 2, true,
                    false, false, 2, 0, 0, 2));
        List<LobbyUnit> units = new ArrayList<>();
        for (int id = 1; id <= 3; id++) {
            units.add(new LobbyUnit(id, 1, "Unit " + id, "50 t", "Medium", 50, 1000, "1,000", "Pilot", "4/5",
                  List.of(), 0, LobbyUnit.Link.NONE, false, null, (id < 3) ? 12 : Force.NO_FORCE, true, false, null));
        }
        return new LobbyForces(units, List.of(new LobbyForces.Owner(1, "Owner", true, true, false, false, 3000, 150,
              List.of(1, 2, 3))), formations, List.of(), List.of("ID", "Formation BV"), 0, grouping);
    }

    /** One editable formation of the local player's units 1, 2 and 3. */
    private static LobbyForces formationOfThree() {
        LobbyForces.Owner owner = new LobbyForces.Owner(1, "Player", true, true, false, false, 3000, 150,
              List.of(1, 2, 3));
        LobbyForces.Formation alpha = new LobbyForces.Formation(10, "Alpha", 1, "Player", Force.NO_FORCE, 0, true,
              false, false, 3, 3000, 150, 3);
        List<LobbyForces.Row> rows = List.of(new LobbyForces.Row(0, 10, -1, Force.NO_FORCE),
              new LobbyForces.Row(1, Force.NO_FORCE, 1, 10), new LobbyForces.Row(1, Force.NO_FORCE, 2, 10),
              new LobbyForces.Row(1, Force.NO_FORCE, 3, 10));
        return new LobbyForces(List.of(unit(1, true, false, true), unit(2, true, false, true),
              unit(3, true, false, true)), List.of(owner), List.of(alpha), rows, List.of(), -1);
    }

    /** The ⋮ of unit {@code id}'s card, the last of its first row of tools. */
    private static Actor more(Table panel, int id) {
        return panel.findActor("lobby-unit-configure-" + id).getParent().getChildren().getLast();
    }

    /** The actors of class {@code type} under {@code group} that {@code wanted} accepts, in order. */
    private static <T extends Actor> List<T> all(Group group, Class<T> type, Predicate<T> wanted) {
        List<T> found = new ArrayList<>();
        for (Actor actor : group.getChildren()) {
            if (type.isInstance(actor) && wanted.test(type.cast(actor))) {
                found.add(type.cast(actor));
            }
            if (actor instanceof Group inner) {
                found.addAll(all(inner, type, wanted));
            }
        }
        return found;
    }

    /** The names of the actors under {@code group} that start with {@code prefix}, in order. */
    private static List<String> named(Group group, String prefix) {
        return all(group, Actor.class, actor -> actor.getName() != null && actor.getName().startsWith(prefix)).stream()
              .map(Actor::getName).toList();
    }

    /** The texts of the labels under {@code group}, in order. */
    private static List<String> texts(Group group) {
        return all(group, Label.class, label -> true).stream().map(label -> label.getText().toString()).toList();
    }

    /** The menu row that shows {@code text}, or null. */
    private static UiButton row(Group menu, String text) {
        return all(menu, UiButton.class, button -> texts(button).contains(text)).stream().findFirst().orElse(null);
    }

    private static float top(Actor actor) {
        return actor.localToStageCoordinates(new Vector2(0, actor.getHeight())).y;
    }

    /** Where the pointer is over the middle of {@code actor}'s width at {@code localY}, in the window's pixels. */
    private static Vector2 screen(UiTestStage ui, Actor actor, float localY) {
        return ui.stage.stageToScreenCoordinates(actor.localToStageCoordinates(new Vector2(actor.getWidth() / 2,
              localY)));
    }

    /** Presses at {@code start}, drags up to {@code end} and lets the rows slide; the button stays down. */
    private static void drag(UiTestStage ui, Vector2 start, Vector2 end) {
        ui.stage.touchDown(Math.round(start.x), Math.round(start.y), 0, Buttons.LEFT);
        for (int step = 1; step <= 4; step++) {
            ui.stage.touchDragged(Math.round(end.x), Math.round(end.y + (4 - step) * 6), 0);
        }
        run(ui, 0.5f);
    }
}
