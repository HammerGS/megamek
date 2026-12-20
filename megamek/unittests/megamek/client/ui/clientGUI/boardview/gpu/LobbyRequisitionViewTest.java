/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import megamek.client.lobby.ChatLine;
import megamek.client.lobby.LobbyBattlefield;
import megamek.client.lobby.LobbyForces;
import megamek.client.lobby.LobbyGameMaster;
import megamek.client.lobby.LobbyReadiness;
import megamek.client.lobby.LobbyRequisition;
import megamek.client.lobby.LobbyRequisition.Recipient;
import megamek.client.lobby.LobbySnapshot;
import megamek.client.lobby.LobbySnapshot.PlayerRow;
import megamek.client.lobby.LobbySnapshot.Relation;
import megamek.client.lobby.LobbySnapshot.TeamGroup;
import megamek.client.lobby.LobbyUnit;
import megamek.client.lobby.RequisitionAdvancedSearch;
import megamek.client.lobby.RequisitionAdvancedSearch.Field;
import megamek.client.lobby.RequisitionAdvancedSearch.Range;
import megamek.client.lobby.RequisitionCatalog;
import megamek.client.lobby.RequisitionCatalog.Category;
import megamek.client.lobby.RequisitionCatalog.Filters;
import megamek.client.lobby.RequisitionCatalog.TechBase;
import megamek.client.lobby.RequisitionCatalog.Weight;
import megamek.client.lobby.RequisitionDossier;
import megamek.client.lobby.RequisitionFactions;
import megamek.client.lobby.RequisitionRecord;
import megamek.client.lobby.RequisitionRow;
import megamek.client.lobby.RequisitionSearch;
import megamek.client.lobby.RequisitionSkills;
import megamek.client.lobby.RequisitionSort;
import megamek.client.lobby.SavedAdvancedSearches;
import megamek.client.ui.Messages;
import megamek.client.ui.TableSort;
import megamek.client.ui.TableSort.Direction;
import megamek.client.ui.toolkit.UiArcDiagram;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiFilterChip;
import megamek.client.ui.toolkit.UiOptionBar;
import megamek.client.ui.toolkit.UiPickList;
import megamek.client.ui.toolkit.UiRangeInput;
import megamek.client.ui.toolkit.UiSelect;
import megamek.client.ui.toolkit.UiSortControl;
import megamek.client.ui.toolkit.UiSortHeader;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Drawable;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextureRegionDrawable;
import megamek.common.alphaStrike.ASUnitType;
import megamek.common.equipment.EquipmentType;
import megamek.common.force.Force;
import megamek.common.loaders.MekFileParser;
import megamek.common.loaders.MekSummary;
import megamek.common.units.Entity;
import megamek.common.units.UnitType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.megamek.render.math.Color;
import org.megamek.render.math.Rectangle;

/**
 * The lobby's Requisition as a Commander uses it, through the stage: the search's order, kept filters and advanced
 * criteria, its saved searches, the dossier of the picked unit, who the added units go to and how they are taken back,
 * and the chat dock that folds beside it.
 */
class LobbyRequisitionViewTest {
    private static final int ME = 1;
    private static final int MY_BOT = 2;
    private static final int ENEMY = 3;
    private static final MekSummary ARCHER = unit("Archer", "ARC-2R", 4, 70, 1477, 60, 208);
    private static final MekSummary ATLAS = unit("Atlas", "AS7-D", 3, 100, 1897, 52, 304);
    private static final MekSummary LOCUST = unit("Locust", "LCT-1V", 8, 20, 432, 18, 64);

    @BeforeAll
    static void loadEquipment() {
        EquipmentType.initializeTypes();
    }

    @Test
    void theHeadersAndTheSortControlSetOneOrder() {
        UiTestStage.run(ui -> {
            Catalogue catalogue = new Catalogue(ARCHER, ATLAS, LOCUST);
            LobbyRequisitionPanel requisition = open(ui, catalogue, LobbyRequisition.EMPTY);
            assertEquals(List.of("Archer", "Atlas", "Locust"), names(requisition));
            UiSortHeader name = requisition.sortHeader(RequisitionSort.NAME);
            assertEquals(Direction.ASCENDING, name.direction(), "the name shows the order the results start in");

            UiSortHeader armor = requisition.sortHeader(RequisitionSort.ARMOR);
            ui.click(armor);
            TableSort<RequisitionSort> byArmor = new TableSort<>(RequisitionSort.ARMOR, Direction.DESCENDING);
            assertEquals(byArmor, catalogue.asked.sort(), "the search is asked for the order");
            assertEquals(List.of("Atlas", "Archer", "Locust"), names(requisition));
            UiSortControl<RequisitionSort> control = requisition.sortControl();
            assertEquals(byArmor, control.sort(), "the control shows the header's order");
            assertNull(name.direction());
            assertEquals(Direction.DESCENDING, armor.direction());
            ui.click(armor);
            assertEquals(List.of("Locust", "Archer", "Atlas"), names(requisition), "a second click turns it round");

            ui.click(control.select());
            ui.click(control.select().popup().label(control.keys().indexOf(RequisitionSort.TONS)));
            assertEquals(new TableSort<>(RequisitionSort.TONS, Direction.DESCENDING), requisition.sort());
            assertEquals(List.of("Atlas", "Archer", "Locust"), names(requisition));
            assertNull(armor.direction(), "no column shows the tonnage, so no header has the arrow");

            UiSortHeader value = requisition.sortHeader(RequisitionSort.VALUE);
            ui.click(value);
            assertEquals(List.of("Atlas", "Archer", "Locust"), names(requisition), "by Battle Value");
            ui.click(requisition.valueToggle().option(1));
            assertEquals(new TableSort<>(RequisitionSort.VALUE, Direction.DESCENDING), requisition.sort(),
                  "the order keeps its key and direction");
            assertTrue(catalogue.asked.pv(), "the search is asked to sort by the value now shown");
            assertEquals(List.of("Archer", "Atlas", "Locust"), names(requisition), "by Point Value");
            String pv = Messages.getString("Lobby.requisition.pv");
            assertEquals(pv, control.select().getSelected(), "the control names the value shown");
            assertEquals(pv, value.text(), "and so does its header");
        });
    }

    @Test
    void theKeptFiltersComeBackAndResetClearsAllButTheWeights() {
        UiTestStage.run(ui -> {
            String heavy = Messages.getString(Weight.HEAVY.messageKey());
            Filters heavies = Filters.NONE.withWeights(Set.of(Weight.HEAVY));
            Catalogue catalogue = new Catalogue(ATLAS);
            LobbyRequisitionPanel requisition = open(ui, catalogue, LobbyRequisition.EMPTY);
            ui.click(chip(requisition, heavy));
            assertEquals(heavies.kept(Category.ALL), catalogue.kept, "a weight chip's click is kept");
            requisition.body().remove();

            catalogue.kept = heavies.withBases(Set.of(TechBase.CLAN)).kept(Category.ALL);
            LobbyRequisitionPanel again = open(ui, catalogue, LobbyRequisition.EMPTY);
            assertTrue(chip(again, heavy).isChecked(), "the kept weight is lit when the Requisition opens");
            assertNotNull(again.body().findActor("lobby-requisition-tags"), "the kept tech base shows as a tag");
            UiButton reset = again.resetButton();
            assertFalse(reset.isDisabled(), "Reset filters is on while the kept tech base is at work");
            ui.click(reset);
            assertEquals(heavies.kept(Category.ALL), catalogue.kept, "Reset clears the tech base, keeping the weight");
            assertTrue(reset.isDisabled(), "and is off once nothing is left to reset");
        });
    }

    @Test
    void advancedCriteriaFilterTheResultsShowAsTagsAndAreUndone() {
        UiTestStage.run(ui -> {
            Catalogue catalogue = new Catalogue(ARCHER, ATLAS, LOCUST);
            LobbyRequisitionPanel requisition = open(ui, catalogue, LobbyRequisition.EMPTY);
            ui.click(requisition.advancedToggle());
            assertTrue(requisition.advancedOpen() && requisition.advancedToggle().isChecked(),
                  "the strip's Advanced opens the advanced search and shows checked");
            LobbyAdvancedSearchView view = requisition.advancedView();

            UiRangeInput walk = (UiRangeInput) view.control(Field.WALK);
            ui.click(walk.minField());
            ui.stage.keyTyped('4');
            ui.draw();
            assertEquals(new Range(4, null), catalogue.criteria().values().get(Field.WALK));
            assertEquals(List.of("Archer", "Locust"), names(requisition), "a walk of at least 4 leaves two units");
            Label matches = view.actor().findActor("lobby-requisition-advanced-matches");
            assertEquals(Messages.getString("Lobby.requisition.advanced.matches", "2"), matches.getText().toString());
            assertTrue(walk.minField().hasKeyboardFocus(), "typing keeps the field's focus");

            UiPickList quirks = find(view.control(Field.QUIRKS), UiPickList.class, list -> true);
            view.reveal(quirks.select());
            ui.draw();
            ui.click(quirks.select());
            ui.click(quirks.select().popup().label(0));
            assertTrue(catalogue.criteria().values().containsKey(Field.QUIRKS), "a picked quirk reaches the search");

            ui.click(view.actor().findActor("lobby-requisition-advanced-done"));
            assertFalse(requisition.advancedOpen(), "Done shows the results again");
            assertTrue(requisition.advancedToggle().getText().toString().contains("2"),
                  "the Advanced count has both criteria: " + requisition.advancedToggle().getText());
            assertFalse(requisition.filtersToggle().getText().toString().contains("2"),
                  "the Filters count leaves them to Advanced: " + requisition.filtersToggle().getText());
            assertFalse(requisition.resetButton().isDisabled(), "Reset filters is on while criteria are at work");

            Group tags = requisition.body().findActor("lobby-requisition-tags");
            ui.click(button(tags, catalogue.criteria().describe(Field.WALK)));
            assertNull(catalogue.criteria().values().get(Field.WALK), "a tag removes its criterion");
            assertTrue(catalogue.criteria().values().containsKey(Field.QUIRKS), "and only that one");
            assertEquals(3, requisition.resultsList().items().size());

            ui.click(requisition.advancedToggle());
            ui.click(button(view.actor(), Messages.getString("Lobby.requisition.advanced.clear")));
            assertTrue(catalogue.criteria().isEmpty(), "Clear empties the tab's criteria");
            ui.click(requisition.advancedToggle());
            assertFalse(requisition.advancedOpen(), "a second click on Advanced shuts the view");
            ui.click(requisition.advancedToggle());
            assertTrue(requisition.back(), "Escape's step shuts it too");
            assertFalse(requisition.advancedOpen());
        });
    }

    @Test
    void searchesSaveLoadRenameAndDeleteFromTheSavedPopover(@TempDir Path folder) {
        Path searches = folder.resolve("searches");
        SavedAdvancedSearches store = new SavedAdvancedSearches(searches, folder.resolve("recent.json"));
        RequisitionAdvancedSearch walking = RequisitionAdvancedSearch.NONE.with(Field.WALK, new Range(4, null));
        UiTestStage.run(ui -> {
            RequisitionAdvancedSearch[] criteria = { walking };
            LobbyAdvancedSearchView view = new LobbyAdvancedSearchView(ui.kit, new LobbyAdvancedSearchView.Host() {
                @Override
                public RequisitionAdvancedSearch criteria() {
                    return criteria[0];
                }

                @Override
                public void criteria(RequisitionAdvancedSearch next) {
                    criteria[0] = next;
                }

                @Override
                public void done() {
                }
            }, store);
            ui.window.addActor(view.actor());
            view.actor().setBounds(20, 20, 1400, 900);
            ui.draw();
            LobbySavedSearches saved = view.savedSearches();

            ui.click(saved.button());
            assertNotNull(saved.popover(), "Saved opens its popover");
            assertTrue(saved.nameField().hasKeyboardFocus(), "whose name takes the keys");
            type(ui, "Fast");
            assertTrue(Files.exists(searches.resolve("Fast.json")), "Enter saves the search under its name");
            assertNull(saved.popover(), "and closes the popover");
            ui.click(saved.button());
            assertNotNull(button(saved.popover(), Messages.getString("Lobby.requisition.advanced.saved.replace")),
                  "the name of a saved search replaces it");

            criteria[0] = RequisitionAdvancedSearch.NONE;
            view.sync(criteria[0]);
            ui.click(saved.list().findActor("lobby-requisition-advanced-saved-Fast"));
            assertEquals(walking, criteria[0], "a saved search's row loads its criteria");
            assertNull(saved.popover(), "and closes the popover");

            ui.click(saved.button());
            ui.click(saved.list().findActor("lobby-requisition-advanced-saved-rename-Fast"));
            type(ui, "Quick");
            assertFalse(Files.exists(searches.resolve("Fast.json")));
            assertTrue(Files.exists(searches.resolve("Quick.json")), "Enter renames the search");
            assertNotNull(saved.popover(), "the popover stays open after a rename");

            ui.click(saved.list().findActor("lobby-requisition-advanced-saved-delete-Quick"));
            assertTrue(Files.exists(searches.resolve("Quick.json")), "a first press on delete only asks");
            ui.click(saved.list().findActor("lobby-requisition-advanced-saved-delete-Quick"));
            assertFalse(Files.exists(searches.resolve("Quick.json")), "the second deletes");

            assertTrue(view.back(), "Escape's step closes the popover");
            assertNull(saved.popover());
            ui.click(saved.button());
            ui.stage.keyDown(Keys.ESCAPE);
            ui.draw();
            assertNull(saved.popover(), "one Escape in the name closes the popover");
            ui.click(saved.button());
            view.actor().remove();
            assertNull(saved.popover(), "the popover goes when the view does");
        });
    }

    @Test
    void theDossiersTabsLoadWhatTheyShowAndStayFromUnitToUnit() throws Exception {
        Entity atlas = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
        UiTestStage.run(ui -> {
            Catalogue catalogue = new Catalogue(ATLAS, unit("Atlas", "AS7-K", 3, 100, 2175, 52, 304));
            catalogue.entity = atlas;
            LobbyRequisitionPanel requisition = open(ui, catalogue, LobbyRequisition.EMPTY);
            requisition.resultsList().select(0, true);
            run(ui, .05f);
            assertTrue(requisition.dossierOpen(), "the picked unit's dossier shows");
            assertEquals(RequisitionDossier.Tab.OVERVIEW, requisition.dossierTab());
            assertFalse(requisition.recordLoaded(), "the record waits for the pick to rest");
            run(ui, LobbyRequisitionPanel.LOAD_DELAY * 2);
            assertTrue(requisition.recordLoaded(), "then it loads");
            assertEquals(0, catalogue.factionsAsked, "the Factions tab is not built until it shows");

            ui.click(requisition.dossierTab("readout"));
            ui.click(requisition.readoutOption(true));
            assertTrue(requisition.readoutTro(), "the switch shows the TRO");
            assertTrue(catalogue.tro, "and keeps it as the preference");
            ui.click(requisition.dossierTab("factions"));
            assertEquals(1, catalogue.factionsAsked, "the Factions tab asks for the availability once it shows");

            ui.click(requisition.dossierTab("damage"));
            Group page = (Group) requisition.dossierBody();
            UiArcDiagram arcs = page.findActor("lobby-requisition-damage-arcs");
            float front = arcs.fill(0);
            UiOptionBar band = page.findActor("lobby-requisition-damage-arc-band");
            ui.click(band.option(2));
            assertTrue(arcs.fill(0) < front, "less of the Atlas's fire forward reaches the long band");

            requisition.resultsList().select(1, true);
            run(ui, .05f);
            assertEquals(RequisitionDossier.Tab.DAMAGE, requisition.dossierTab(), "the tab stays for the next unit");
            assertFalse(requisition.recordLoaded(), "whose record waits again");
            requisition.resultsList().select(0, true);
            requisition.resultsList().select(1, true);
            requisition.resultsList().select(0, true);
            run(ui, LobbyRequisitionPanel.LOAD_DELAY * 2);
            assertEquals(2, catalogue.loads, "running down the list loads only the unit it stops on");

            ui.stage.setKeyboardFocus(requisition.resultsList());
            ui.stage.keyDown(Keys.LEFT);
            ui.draw();
            assertFalse(requisition.dossierOpen(), "Left closes the dossier");
            ui.stage.keyDown(Keys.RIGHT);
            ui.draw();
            assertTrue(requisition.dossierOpen(), "Right opens it again");
            assertEquals(RequisitionDossier.Tab.DAMAGE, requisition.dossierTab());
        });
    }

    @Test
    void theAsCardKeepsTheKitsCardUntilMegaMeksIsDrawn() {
        UiTestStage.run(ui -> {
            Catalogue catalogue = new Catalogue(ATLAS, ARCHER);
            LobbyRequisitionPanel requisition = open(ui, catalogue, LobbyRequisition.EMPTY);
            requisition.resultsList().select(0, true);
            ui.draw();
            ui.click(requisition.dossierTab("ascard"));
            run(ui, .05f);
            assertEquals(1, catalogue.cardsAsked, "a card that cannot be drawn is asked for once");
            assertNull(picture(requisition), "and shows no picture");
            assertNotNull(label(requisition.dossierBody(), String.valueOf(ATLAS.getPointValue())),
                  "the kit's card stays with the Point Value");

            catalogue.card = new BufferedImage(70, 50, BufferedImage.TYPE_INT_ARGB);
            requisition.resultsList().select(1, true);
            run(ui, .05f);
            assertNotNull(picture(requisition), "the next unit's card shows MegaMek's drawing");
            run(ui, .05f);
            assertEquals(2, catalogue.cardsAsked, "which is not drawn again while its size holds");
            requisition.dispose();
        });
    }

    @Test
    void theMainMenusBrowserSearchesEveryUnitWithoutAnAddingStrip() {
        UiTestStage.run(ui -> {
            LobbyNativeDialogs dialogs = new LobbyNativeDialogs(ui.kit, ui.stage, false);
            RequisitionSearch.Query[] asked = new RequisitionSearch.Query[1];
            GpuUnitBrowser browser = new GpuUnitBrowser(Runnable::run) {
                @Override
                public void search(RequisitionSearch.Query query, Consumer<RequisitionSearch.Result> done) {
                    asked[0] = query;
                    done.accept(new RequisitionSearch.Result(query, List.of(RequisitionRow.of(ATLAS)), 1, List.of(),
                          0, 0));
                }

                @Override
                public void sprites(List<MekSummary> units) {
                }
            };
            browser.browse(dialogs);
            ui.draw();
            assertEquals(RequisitionCatalog.Rules.OPEN, asked[0].rules(), "no game's rules narrow the catalogue");
            assertNull(dialogs.requisitionView().body().findActor("lobby-requisition-strip"),
                  "without a game there is nothing to add units to");
            dialogs.cancel();
            assertTrue(browser.closed, "closing the card ends the browser");
            assertNull(dialogs.requisitionView());
        });
    }

    @Test
    void addSendsToWhoTheRosterOrThePickerChoseAndAChipTakesALobbyUnitBack() {
        UiTestStage.run(ui -> {
            Catalogue catalogue = new Catalogue(ATLAS);
            LobbyRequisitionPanel[] opened = new LobbyRequisitionPanel[1];
            LobbyPlayersPanel.Actions picks = mock(LobbyPlayersPanel.Actions.class);
            doAnswer(call -> {
                opened[0].recipient(call.getArgument(0));
                return null;
            }).when(picks).pick(anyInt());
            Table roster = players(ui, picks).panel();
            LobbyRequisition rules = recipients("red");
            LobbyRequisitionPanel requisition = open(ui, catalogue, rules);
            opened[0] = requisition;
            UiSelect owner = requisition.body().findActor("lobby-requisition-owner");
            assertEquals(ME, requisition.recipient(), "the units go to you first");

            ui.click(label(roster, "Princess"));
            assertEquals(MY_BOT, requisition.recipient(), "a click on your bot's card sends the units to it");
            assertEquals(1, owner.getSelectedIndex(), "the picker beside Add follows the roster");
            ui.click(label(roster, "Enemy"));
            verify(picks).pick(ENEMY);
            assertEquals(MY_BOT, requisition.recipient(), "an enemy's card cannot take your units");

            requisition.resultsList().select(0, true);
            ui.click(requisition.body().findActor("lobby-requisition-add"));
            assertEquals(List.of("1 Atlas AS7-D for " + MY_BOT), catalogue.added, "Add adds the picked unit");
            requisition.show(rules, forces(7));
            ui.draw();
            Group chips = requisition.body().findActor("lobby-requisition-added");
            assertEquals(1, chips.getChildren().size(), "the unit the lobby sends back shows as added");
            ui.click(chips.getChildren().getFirst());
            assertEquals(List.of(7), catalogue.removed, "its chip takes a lobby unit back");

            catalogue.undoable = false;
            requisition.show(rules, forces(8));
            ui.draw();
            assertFalse(chips.getChildren().getFirst() instanceof Button,
                  "a sent reinforcement is not taken back from its chip");

            ui.click(owner);
            ui.click(owner.popup().label(0));
            assertEquals(ME, requisition.recipient(), "the picker chooses the recipient too");
        });
    }

    @Test
    void bothPreviewsFollowTheRecipientsCamouflageDespiteCachedAndLateSprites() {
        UiTestStage.run(ui -> {
            Catalogue catalogue = new Catalogue(ATLAS);
            Drawable blue = ui.kit.skin.newDrawable("white", new Color(0, 0, 1, 1));
            Drawable red = ui.kit.skin.newDrawable("white", new Color(1, 0, 0, 1));
            Drawable green = ui.kit.skin.newDrawable("white", new Color(0, 1, 0, 1));
            String blueKey = LobbyRequisition.spriteKey(ATLAS.getName(), "blue");
            String redKey = LobbyRequisition.spriteKey(ATLAS.getName(), "red");
            String greenKey = LobbyRequisition.spriteKey(ATLAS.getName(), "green");
            catalogue.sprites.put(blueKey, blue);
            LobbyRequisitionPanel requisition = open(ui, catalogue, recipients("red"));
            requisition.resultsList().select(0, true);
            run(ui, .05f);
            assertPreviews(requisition, blue);
            assertEquals(0, catalogue.spritesAsked, "a sprite already drawn is not asked for");

            requisition.recipient(MY_BOT);
            run(ui, .05f);
            assertEquals(1, catalogue.spritesAsked, "the bot needs a preview of its own of the same unit");
            requisition.spriteArrived(blueKey);
            run(ui, .05f);
            assertFalse(shows(requisition.dossierBody(), blue), "a late image for the first player stays out");

            catalogue.sprites.put(redKey, red);
            requisition.spriteArrived(redKey);
            run(ui, .05f);
            assertPreviews(requisition, red);
            requisition.recipient(ME);
            run(ui, .05f);
            assertPreviews(requisition, blue);
            requisition.recipient(MY_BOT);
            run(ui, .05f);
            assertPreviews(requisition, red);
            assertEquals(1, catalogue.spritesAsked, "returning to cached camouflages needs no new drawing");

            requisition.show(recipients("green"), LobbyForces.EMPTY);
            run(ui, .05f);
            assertEquals(2, catalogue.spritesAsked, "editing the recipient's camo requests a fresh preview");
            requisition.spriteArrived(redKey);
            run(ui, .05f);
            assertFalse(shows(requisition.dossierBody(), red), "an earlier camo cannot replace the new one");
            catalogue.sprites.put(greenKey, green);
            requisition.spriteArrived(greenKey);
            run(ui, .05f);
            assertPreviews(requisition, green);
        });
    }

    @Test
    void theChatFoldsToItsHeaderAndItsBadgeCountsTheLinesFromOthers() {
        UiTestStage.run(ui -> {
            LobbyPlayersPanel.Actions client = mock(LobbyPlayersPanel.Actions.class);
            LobbyPlayersPanel players = players(ui, client);
            List<ChatLine> lines = new ArrayList<>(List.of(new ChatLine(ChatLine.Kind.NOTICE, "", "Welcome",
                  Relation.NONE)));
            players.show(snapshot(List.of(), lines, LobbyRequisition.EMPTY), null);
            ui.draw();
            Actor log = players.panel().findActor("lobby-chat-log");
            Actor fold = players.chatFoldButton();
            Rectangle foldAt = UiTestStage.bounds(fold);
            assertTrue(log.isVisible() && log.getHeight() > 0, "the chat starts open");

            ui.click(fold);
            verify(client).chatOpen(false);
            assertFalse(log.isVisible(), "a click folds the log away");
            assertEquals(0, log.getHeight(), .5f, "which gives its height up");
            assertEquals(foldAt.x, UiTestStage.bounds(fold).x, .5f, "the fold button stays put");
            assertEquals(foldAt.y, UiTestStage.bounds(fold).y, .5f);
            assertFalse(players.chatBadge().isVisible(), "no badge without unread lines");

            LobbySnapshot before = snapshot(List.of(), List.copyOf(lines), LobbyRequisition.EMPTY);
            lines.add(new ChatLine(ChatLine.Kind.PLAYER, "Me", "hello", Relation.OWN));
            lines.add(new ChatLine(ChatLine.Kind.PLAYER, "Bot", "contact", Relation.ENEMY));
            lines.add(new ChatLine(ChatLine.Kind.PLAYER, "Pal", "o7", Relation.ALLY));
            players.show(snapshot(List.of(), lines, LobbyRequisition.EMPTY), before);
            ui.draw();
            assertTrue(players.chatBadge().isVisible(), "the badge counts the lines from others");
            assertEquals(2, players.chatBadge().count());
            assertEquals(Messages.getString("Lobby.chat.line", "Pal", "o7"), players.chatLatest(),
                  "the folded header shows the latest line");

            ui.click(fold);
            verify(client).chatOpen(true);
            assertFalse(players.chatBadge().isVisible(), "opening reads the lines");
            assertTrue(log.isVisible() && log.getHeight() > 0);
            assertEquals(foldAt.y, UiTestStage.bounds(fold).y, .5f, "the fold button is where it was");
        });
    }

    /** The Requisition of {@code catalogue} under {@code rules}, opened beside the roster's column. */
    private static LobbyRequisitionPanel open(UiTestStage ui, Catalogue catalogue, LobbyRequisition rules) {
        LobbyRequisitionPanel requisition = new LobbyRequisitionPanel(ui.kit, catalogue, catalogue.sprites::get,
              false);
        ui.window.addActor(requisition.body());
        requisition.body().setBounds(400, 20, 1400, 900);
        requisition.show(rules, LobbyForces.EMPTY);
        requisition.opened(LobbyForces.EMPTY);
        ui.draw();
        return requisition;
    }

    /** The players' column with its roster of two teams, at the window's left. */
    private static LobbyPlayersPanel players(UiTestStage ui, LobbyPlayersPanel.Actions actions) {
        LobbyPlayersPanel players = new LobbyPlayersPanel(ui.kit, actions, true);
        players.attach(ui.stage.getRoot());
        ui.window.addActor(players.panel());
        players.panel().setBounds(20, 60, 360, 820);
        TeamGroup mine = new TeamGroup(1, "Team 1", List.of(row(ME, "Me", 1, false, true),
              row(MY_BOT, "Princess", 1, true, true)));
        TeamGroup theirs = new TeamGroup(2, "Team 2", List.of(row(ENEMY, "Enemy", 2, false, false)));
        players.show(snapshot(List.of(mine, theirs), List.of(), recipients("red")), null);
        ui.draw();
        return players;
    }

    private static PlayerRow row(int id, String name, int team, boolean bot, boolean local) {
        return new PlayerRow(id, name, team, bot, id == ME, local, false, false, false, false, false, 0, 0, 0, "Any",
              true, 0x3366AA, "");
    }

    private static LobbySnapshot snapshot(List<TeamGroup> teams, List<ChatLine> chat, LobbyRequisition requisition) {
        return new LobbySnapshot(ME, false, false, LobbyGameMaster.OFF, teams, chat, List.of(), "", "",
              LobbyForces.EMPTY, LobbyBattlefield.EMPTY, LobbyReadiness.EMPTY, requisition);
    }

    /** The local player and their bot, whose camouflage is {@code botCamo}, as who may be given units. */
    private static LobbyRequisition recipients(String botCamo) {
        return new LobbyRequisition(RequisitionCatalog.Rules.OPEN, List.of(new Recipient(ME, "Me", true, false,
              "blue"), new Recipient(MY_BOT, "Princess", false, true, botCamo)), false, List.of());
    }

    /** The lobby's forces with the bot's one Atlas, unit {@code id}. */
    private static LobbyForces forces(int id) {
        return new LobbyForces(List.of(new LobbyUnit(id, MY_BOT, ATLAS.getName(), "", "", 100, 1897, "", "", "",
              List.of(), 0, LobbyUnit.Link.NONE, false, null, Force.NO_FORCE, true, false, null)), List.of(),
              List.of(), List.of(), List.of(), -1);
    }

    private static MekSummary unit(String chassis, String model, int walk, double tons, int bv, int pv, int armor) {
        MekSummary unit = new MekSummary();
        unit.setChassis(chassis);
        unit.setClanChassisName("");
        unit.setModel(model);
        unit.setName(chassis + " " + model);
        unit.setUnitType(UnitType.getTypeName(UnitType.MEK));
        unit.setYear(3025);
        unit.setTons(tons);
        unit.setBV(bv);
        unit.setPointValue(pv);
        unit.setWalkMp(walk);
        unit.setRunMp(walk * 3 / 2);
        unit.setTotalArmor(armor);
        unit.setTotalInternal(armor / 2);
        unit.setTechBase("Inner Sphere");
        unit.setLevel("A");
        unit.setAsUnitType(ASUnitType.BM);
        unit.setSize(4);
        return unit;
    }

    private static List<String> names(LobbyRequisitionPanel requisition) {
        return requisition.resultsList().items().stream().map(row -> row.unit().getChassis()).toList();
    }

    /** Runs the stage for {@code seconds} in 60 Hz frames. */
    private static void run(UiTestStage ui, float seconds) {
        for (float time = 0; time < seconds; time += 1 / 60f) {
            ui.stage.act(1 / 60f);
            ui.draw();
        }
    }

    /** Types {@code text} into the field with the keyboard focus, then Enter. */
    private static void type(UiTestStage ui, String text) {
        for (char each : text.toCharArray()) {
            ui.stage.keyTyped(each);
        }
        ui.stage.keyDown(Keys.ENTER);
        ui.draw();
    }

    private static UiFilterChip chip(LobbyRequisitionPanel requisition, String text) {
        return find(requisition.body(), UiFilterChip.class, chip -> chip.text().equalsIgnoreCase(text));
    }

    private static Button button(Actor root, String text) {
        return find(root, Button.class, button -> text(button).trim().equalsIgnoreCase(text));
    }

    /** The label under {@code root} that reads {@code text}: a player's name on their roster card, say. */
    private static Label label(Actor root, String text) {
        return find(root, Label.class, label -> label.getText().toString().equals(text));
    }

    /** The dossier's Alpha Strike card as MegaMek draws it, or null while the kit's card stands in. */
    private static Image picture(LobbyRequisitionPanel requisition) {
        return find(requisition.dossierBody(), Image.class,
              image -> image.getDrawable() instanceof TextureRegionDrawable);
    }

    private static boolean shows(Actor root, Drawable sprite) {
        return find(root, Image.class, image -> image.getDrawable() == sprite) != null;
    }

    private static void assertPreviews(LobbyRequisitionPanel requisition, Drawable sprite) {
        assertTrue(shows(requisition.resultsList(), sprite), "the result row uses the recipient's sprite");
        assertTrue(shows(requisition.dossierBody(), sprite), "the dossier's preview uses the recipient's sprite");
    }

    /** The first actor of {@code type} at or under {@code root} that {@code wanted} accepts, or null. */
    private static <T extends Actor> T find(Actor root, Class<T> type, Predicate<T> wanted) {
        if (type.isInstance(root) && wanted.test(type.cast(root))) {
            return type.cast(root);
        }
        if (root instanceof Group group) {
            for (Actor child : group.getChildren()) {
                T found = find(child, type, wanted);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The text of every label at or under {@code actor}, a line each. */
    private static String text(Actor actor) {
        StringBuilder text = new StringBuilder();
        find(actor, Label.class, label -> {
            text.append(label.getText()).append('\n');
            return false;
        });
        return text.toString();
    }

    /**
     * A catalogue of a few units: answers each search at once with those its walk criterion lets through, in the
     * query's order, and keeps what the view asks of it.
     */
    private static final class Catalogue implements LobbyRequisitionPanel.Actions {
        final List<MekSummary> units;
        final Map<String, Drawable> sprites = new HashMap<>();
        final List<String> added = new ArrayList<>();
        final List<Integer> removed = new ArrayList<>();
        RequisitionSearch.Query asked;
        String kept = "";
        boolean undoable = true;
        boolean tro;
        /** The unit every record reads, or null to load none. */
        Entity entity;
        /** The Alpha Strike card's picture, or null when it cannot be drawn. */
        BufferedImage card;
        int loads;
        int factionsAsked;
        int cardsAsked;
        int spritesAsked;

        Catalogue(MekSummary... units) {
            this.units = List.of(units);
        }

        RequisitionAdvancedSearch criteria() {
            return asked.filters().advanced();
        }

        @Override
        public void search(RequisitionSearch.Query query, Consumer<RequisitionSearch.Result> done) {
            asked = query;
            List<RequisitionRow> rows = new ArrayList<>();
            for (MekSummary unit : units) {
                if (!(criteria().values().get(Field.WALK) instanceof Range walk) || (walk.min() == null)
                      || (unit.getWalkMp() >= walk.min())) {
                    rows.add(RequisitionRow.of(unit));
                }
            }
            List<RequisitionRow> sorted = RequisitionSort.sorted(rows, query.sort(), query.pv());
            done.accept(new RequisitionSearch.Result(query, sorted, sorted.size(), List.of(), 0, 0));
        }

        @Override
        public void load(MekSummary unit, Consumer<RequisitionRecord> done) {
            loads++;
            if (entity != null) {
                done.accept(RequisitionRecord.read(unit, summary -> entity));
            }
        }

        @Override
        public void factions(MekSummary unit, Consumer<RequisitionFactions> done) {
            factionsAsked++;
            done.accept(RequisitionFactions.EMPTY);
        }

        @Override
        public void asCardImage(MekSummary unit, int width, Consumer<BufferedImage> done) {
            cardsAsked++;
            done.accept(card);
        }

        @Override
        public boolean readoutTro() {
            return tro;
        }

        @Override
        public void readoutTro(boolean value) {
            tro = value;
        }

        @Override
        public String keptFilters() {
            return kept;
        }

        @Override
        public void keptFilters(String value) {
            kept = value;
        }

        @Override
        public void add(MekSummary unit, int quantity, int ownerId, RequisitionSkills skills) {
            added.add(quantity + " " + unit.getName() + " for " + ownerId);
        }

        @Override
        public void remove(int id) {
            removed.add(id);
        }

        @Override
        public boolean undoable() {
            return undoable;
        }

        @Override
        public void sprites(List<MekSummary> wanted) {
            spritesAsked++;
        }

        @Override
        public void source(LobbyForcesPanel.Command command) {
        }
    }
}
