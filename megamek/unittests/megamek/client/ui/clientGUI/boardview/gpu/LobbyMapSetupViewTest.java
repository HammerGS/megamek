/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import megamek.client.lobby.MapSetupForm;
import megamek.client.lobby.MapSetupForm.Entry;
import megamek.client.lobby.RandomMapForm;
import megamek.client.lobby.RandomMapForm.Feature;
import megamek.client.lobby.RandomMapForm.Level;
import megamek.client.lobby.RandomMapForm.Param;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiPopover;
import megamek.client.ui.toolkit.UiSelect;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextField;
import megamek.common.board.BoardDimensions;
import megamek.common.loaders.MapSettings;
import megamek.common.loaders.MapSetup;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector2;

/**
 * The map setup clicked through the stage: its war table, board browser, filters and board inspection, the random map
 * settings, and the centre view it shows in. The map is two 16 x 17 boards, a fixed one and a generated one.
 */
class LobbyMapSetupViewTest {
    private static final String LAKE = "16x17/Lake Shore.board2";

    private final List<String> calls = new ArrayList<>();
    private MapSettings server;

    @Test
    void anUnchangedRefreshKeepsWhatIsOpenAndChangedThemesRebuildTheSelector() {
        UiTestStage.run(ui -> {
            Fixture fixture = new Fixture(ui);
            UiSelect theme = fixture.body.findActor("map-theme-1");
            int snow = fixture.form.themes(-1).stream().map(MapSetupForm.Theme::theme).toList().indexOf("snow");
            ui.click(theme);
            // A lobby refresh with the same setup, then the generated slot's thumbnail
            fixture.show();
            fixture.view.picture(LobbyMapSetupController.pictureKey(fixture.view.shown().slots().get(1),
                  fixture.view.shown()), new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB));
            ui.move(theme.popup().label(snow));
            assertTrue(theme.isOpen(), "neither dismisses the theme list");
            assertSame(theme, fixture.body.findActor("map-theme-1"));
            assertNull(fixture.form.settings().getBoardTheme(1), "hovering makes no choice");
            ui.click(theme.popup().label(snow));
            assertFalse(theme.isOpen());
            assertEquals("snow", fixture.form.settings().getBoardTheme(1));
            assertNull(fixture.form.settings().getBoardTheme(0), "the theme is that slot's alone");

            // Themes that did change rebuild the selector, which then offers the new one
            theme = fixture.body.findActor("map-theme-0");
            ui.click(theme);
            List<MapSetupForm.Theme> themes = new ArrayList<>(fixture.form.themes(-1));
            themes.add(new MapSetupForm.Theme("test-theme", "Test theme"));
            fixture.view.show(fixture.form.picture(), themes);
            ui.draw();
            assertFalse(theme.isOpen(), "changed options dismiss the obsolete list");
            ui.click(fixture.body.findActor("map-theme-0"));
            ui.stage.keyDown(Keys.END);
            ui.stage.keyDown(Keys.ENTER);
            assertEquals("test-theme", fixture.form.settings().getBoardTheme(0));
            fixture.close();
        });
    }

    @Test
    void theWarTableControlsChangeTheFormAndAskTheWindow() {
        UiTestStage.run(ui -> {
            Fixture fixture = new Fixture(ui);
            Table body = fixture.body;
            ui.click(body.findActor("map-generate"));
            assertTrue(calls.contains("generate"));
            ui.click(body.findActor("map-preview-3d"));
            assertNotNull(fixture.previewPosition, "Preview asks the window for the whole map");

            ui.click(body.findActor("map-slot-1"));
            assertEquals(List.of(1), fixture.view.pickedSlots(), "a click on a tile picks its slot");
            ui.click(body.findActor("map-slot-rotate-0"));
            assertTrue(fixture.view.shown().slots().get(0).rotated());
            assertFalse(fixture.view.shown().slots().get(1).rotated());
            ui.click(body.findActor("map-level-offset-1-up"));
            assertEquals(1, fixture.form.settings().getBoardLevelOffset(1));
            assertEquals(0, fixture.form.settings().getBoardLevelOffset(0));
            assertEquals(List.of(1), fixture.view.pickedSlots(), "a slot's own controls leave the picked slots alone");

            // The generated slot shows the picture painted for it until that is taken back
            String key = LobbyMapSetupController.pictureKey(fixture.view.shown().slots().get(1), fixture.view.shown());
            Image image = body.findActor("map-slot-picture-1");
            fixture.view.picture(key, new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB));
            assertNotNull(image.getDrawable());
            fixture.view.picture(key, null);
            assertNull(image.getDrawable(), "an invalidated generated board stops showing its old terrain");

            List<Entry> boards = fixture.view.shown().boards();
            int lake = boards.indexOf(boards.stream().filter(entry -> entry.name().equals(LAKE)).findFirst()
                  .orElseThrow());
            ui.click(body.findActor("map-board-" + lake));
            assertTrue(calls.contains("preview " + LAKE), "the visible board has a preview requested");
            ui.click(body.findActor("map-place"));
            assertEquals(LAKE, fixture.form.settings().getBoardsSelectedVector().get(1), "Place puts it on the slot");
            assertNull(body.findActor("map-generate"), "fixed maps have nothing to regenerate");

            ui.click(body.findActor("map-width-up"));
            assertEquals(3, fixture.form.settings().getMapWidth(), "the stepper grows the map");
            assertNotNull(body.findActor("map-slot-2"), "a new tile shows");
            ui.click(body.findActor("map-height-up"));
            assertEquals(6, fixture.view.shown().slots().size());

            UiSelect size = body.findActor("map-board-size");
            ui.click(size);
            ui.click(size.popup().label(size.count() - 1));
            assertTrue(fixture.view.shown().customSize(), "the size list ends with a size of the player's own");

            ui.click(body.findActor("map-load"));
            ui.click(body.findActor("map-random-settings"));
            ui.click(body.findActor("map-board-editor"));
            assertTrue(calls.containsAll(List.of("run LOAD", "run RANDOM_MAP", "run BOARD_EDITOR")), calls.toString());

            ui.click(body.findActor("map-medium-space"));
            assertEquals(MapSettings.MEDIUM_SPACE, fixture.form.settings().getMedium());
            assertFalse(body.findActor("map-drawer-scroll").isVisible(), "space has no boards to pick");
            fixture.close();
        });
    }

    @Test
    void theStackControlsAddRollHideSelectAndRemoveBoards() {
        UiTestStage.run(ui -> {
            Fixture fixture = new Fixture(ui);
            Table body = fixture.body;
            Group root = ui.stage.getRoot();
            List<Entry> boards = fixture.view.shown().boards();
            fixture.view.pick(boards.get(1), false);
            fixture.view.pick(boards.get(2), true);
            body.validate();
            assertNull(body.findActor("map-stack-0"), "a single map has no stack controls");
            ui.click(body.findActor("map-add-to-stack"));
            assertEquals(2, fixture.form.settings().getBoardStack(0).size());
            assertTrue(body.<UiButton>findActor("map-add-to-stack").isDisabled(), "both boards are in the stack");
            ui.click(body.findActor("map-stack-roll-0"));
            assertEquals(boards.get(2).name(), fixture.form.settings().getBoardsSelectedVector().getFirst());
            ui.click(body.findActor("map-stack-surprise-0"));
            assertEquals(MapSetupForm.Kind.SURPRISE, fixture.view.shown().slots().get(0).kind());
            assertNull(body.<Image>findActor("map-slot-picture-0").getDrawable(), "a surprise shows no board");
            fixture.view.pick(boards.get(3), false);
            ui.click(body.findActor("map-add-to-stack"));
            assertEquals("3", body.<UiButton>findActor("map-stack-0").getText().toString());

            // The stack's menu: a member's row selects it and closes the menu, its cross removes it and stays
            ui.click(body.findActor("map-stack-0"));
            assertTrue(root.findActor("map-stack-menu").isVisible());
            for (int index = 0; index < 3; index++) {
                assertFalse(root.<UiButton>findActor("map-stack-select-0-" + index).isChecked(),
                      "a surprise has no currently selected map to highlight");
            }
            ui.click(root.findActor("map-stack-select-0-2"));
            assertEquals(boards.get(3).name(), fixture.form.picture().slots().getFirst().file());
            assertFalse(root.findActor("map-stack-menu").isVisible(), "selecting a map closes the menu");
            ui.click(body.findActor("map-stack-0"));
            assertTrue(root.<UiButton>findActor("map-stack-select-0-2").isChecked());
            ui.click(root.findActor("map-stack-remove-0-1"));
            assertEquals(List.of(boards.get(1).name(), boards.get(3).name()), fixture.form.settings().getBoardStack(0));
            assertEquals(boards.get(3).name(), fixture.form.picture().slots().getFirst().file(),
                  "the remove action must not select the map it removes");
            ui.click(root.findActor("map-stack-remove-0-0"));
            assertTrue(root.findActor("map-stack-menu").isVisible(), "removing keeps the menu open, even at one map");
            assertNull(body.findActor("map-stack-0"), "the last map has no stack controls");
            root.<UiPopover>findActor("map-stack-menu").cancel();

            // On a narrow table the controls wrap above the board's image and stay in their tile
            fixture.view.pick(boards.get(1), false);
            ui.click(body.findActor("map-add-to-stack"));
            body.setSize(1050, 800);
            ui.draw();
            for (int index = 0; index < 2; index++) {
                Actor slot = body.findActor("map-slot-" + index);
                Actor picture = body.findActor("map-slot-picture-" + index);
                float previewTop = picture.localToAscendantCoordinates(slot, new Vector2(0, picture.getHeight())).y;
                for (String name : List.of("map-stack-", "map-stack-roll-", "map-stack-surprise-", "map-theme-",
                      "map-slot-rotate-", "map-level-offset-reset-")) {
                    Actor control = body.findActor(name + index);
                    if (name.startsWith("map-stack-") && index == 1) {
                        assertNull(control, "single maps do not reserve space for stack controls");
                        continue;
                    }
                    assertNotNull(control, name);
                    Vector2 at = control.localToAscendantCoordinates(slot, new Vector2());
                    assertTrue(at.y >= previewTop, name + " must stay above the board image when controls wrap");
                    assertTrue(at.x >= 0 && at.x + control.getWidth() <= slot.getWidth() + .5f, name);
                }
            }
            fixture.close();
        });
    }

    @Test
    void aDoubleClickPlacesABoardOrGeneratesInBothBrowserViews() {
        UiTestStage.run(ui -> {
            Fixture fixture = new Fixture(ui);
            Table body = fixture.body;
            Entry board = fixture.view.shown().boards().get(2);
            for (int mode = 0; mode < 2; mode++) {
                ui.click(body.findActor("map-slot-0"));
                calls.clear();
                UiTestStage.click(ui.stage, body.findActor("map-board-0"), Buttons.LEFT);
                assertFalse(calls.contains("generate"), "a single click only selects Generated");
                ui.click(body.findActor("map-board-0"));
                assertEquals(List.of("board 0 " + MapSettings.BOARD_GENERATED, "generate"),
                      calls.stream().filter(call -> !call.startsWith("preview ")).toList(),
                      "the server receives the board assignment before generation, once per double-click");

                ui.click(body.findActor("map-slot-1"));
                UiTestStage.click(ui.stage, body.findActor("map-board-2"), Buttons.LEFT);
                fixture.view.picture(LobbyMapSetupController.pictureKey(board.name(), false, 16, 17, null, 0),
                      new BufferedImage(32, 34, BufferedImage.TYPE_INT_ARGB));
                ui.click(body.findActor("map-board-2"));
                assertEquals(board.name(), fixture.form.settings().getBoardsSelectedVector().get(1),
                      "a preview arriving between clicks must not break double-click placement");

                ui.click(body.findActor("map-board-view"));
                UiButton row = body.findActor("map-board-2");
                assertTrue(row.isChecked(), "switching views keeps the picked board");
                assertNotNull(row.<Image>findActor("map-board-picture").getDrawable(),
                      "both browser views use the loaded preview");
            }
            fixture.close();
        });
    }

    @Test
    void inspectionTakesTheWarTablesPlaceAndADoubleClickThenInspectsInBothBrowserViews() {
        UiTestStage.run(ui -> {
            Fixture fixture = new Fixture(ui);
            Table body = fixture.body;
            List<Entry> boards = fixture.view.shown().boards();
            ui.click(body.findActor("map-slot-1"));
            for (int mode = 0; mode < 2; mode++) {
                assertNull(body.findActor("map-board-inspect-0"), "Generated cannot be inspected");
                List<String> placed = List.copyOf(fixture.form.settings().getBoardsSelectedVector());
                ui.click(body.findActor("map-search-field"));
                ui.click(body.findActor("map-board-inspect-1"));
                assertSame(body.findActor("map-inspection-image"), ui.stage.getKeyboardFocus(),
                      "opening a preview transfers focus from the search field to its camera");
                assertFalse(body.findActor("map-layout-panel").isVisible());
                assertTrue(body.findActor("map-inspection-panel").isVisible());
                Consumer<BoardSource> previous = fixture.inspections.getLast();

                calls.clear();
                doubleClick(ui, body.findActor("map-board-2"));
                assertEquals(List.of("inspect " + boards.get(2).name()),
                      calls.stream().filter(call -> !call.startsWith("preview ")).toList());
                assertEquals(placed, fixture.form.settings().getBoardsSelectedVector(),
                      "double-clicking while inspecting must never assign a board");
                assertEquals(List.of(1), fixture.view.pickedSlots());
                BoardSource stale = mock(BoardSource.class);
                previous.accept(stale);
                verify(stale).close();
                assertEquals(boards.get(2).label(), body.<Label>findActor("map-inspection-title").getText().toString());
                assertTrue(body.findActor("board-loading-panel").isVisible(),
                      "a previous inspection's late result must not replace the current loading screen");

                calls.clear();
                doubleClick(ui, body.findActor("map-board-0"));
                assertTrue(calls.stream().allMatch(call -> call.startsWith("preview ")),
                      "Generated has no saved board to inspect and must not be assigned by a double-click here");

                fixture.view.pick(boards.get(2), false);
                ui.click(body.findActor("map-place"));
                assertEquals(boards.get(2).name(), fixture.form.settings().getBoardsSelectedVector().get(1),
                      "Place still explicitly assigns a board while inspecting");
                ui.click(body.findActor("map-inspection-close"));
                assertTrue(body.findActor("map-layout-panel").isVisible());
                assertFalse(body.findActor("map-inspection-panel").isVisible());
                doubleClick(ui, body.findActor("map-board-3"));
                assertEquals(boards.get(3).name(), fixture.form.settings().getBoardsSelectedVector().get(1),
                      "returning to the layout restores double-click placement");
                ui.click(body.findActor("map-board-view"));
            }
            fixture.close();
        });
    }

    @Test
    void filtersNarrowByTagAndFolderAndAnySizeMakesAPlacedBoardTheWholeMap() {
        UiTestStage.run(ui -> {
            Fixture fixture = new Fixture(ui);
            Table body = fixture.body;
            Group root = ui.stage.getRoot();
            ui.click(body.findActor("map-filter-tags"));
            assertEquals(MapSetupForm.Library.READING, fixture.form.libraryState(),
                  "opening the tags asks for the library");
            assertTrue(body.<Button>findActor("map-filter-scope-any").isDisabled(),
                  "a map of two boards cannot browse any size");

            fixture.form.library(List.of(
                  new MapSetupForm.LibraryBoard("16x17/Desert 1.board2", 16, 17, List.of("Desert")),
                  new MapSetupForm.LibraryBoard("16x17/City Hills.board2", 16, 17, List.of("Urban")),
                  new MapSetupForm.LibraryBoard(LAKE, 16, 17, List.of("Water")),
                  new MapSetupForm.LibraryBoard("32x34/Big City.board2", 32, 34, List.of("Urban"))));
            fixture.show();
            ui.draw();
            assertTrue(root.<UiPopover>findActor("map-filter-tag-popover").isVisible(),
                  "the checklist stays open as the library arrives");
            ui.click(root.findActor("map-filter-tag-Urban"));
            assertEquals(List.of("16x17/City Hills.board2"),
                  fixture.view.shown().boards().stream().map(Entry::name).toList(),
                  "a tag keeps the boards of this size that have it, without Generated");
            assertEquals("Tags \u00b7 1", body.<UiButton>findActor("map-filter-tags").getText().toString(),
                  "the face counts its checked tags");
            ui.click(body.findActor("map-filter-tags"));
            assertFalse(root.<UiPopover>findActor("map-filter-tag-popover").isVisible(), "the face closes it again");
            ui.click(body.findActor("map-filter-chip-tag-Urban"));
            assertEquals(MapSetupForm.Filter.NONE, fixture.form.filter(), "an active tag's chip removes its filter");
            ui.draw();
            assertNull(body.findActor("map-filter-chips"), "the chips row leaves with the last filter");

            ui.click(body.findActor("map-filter-folders"));
            ui.click(root.findActor("map-filter-folder-16x17"));
            assertEquals(3, fixture.view.shown().boards().size(), "the folder keeps its three boards");
            ui.draw();
            ui.click(body.findActor("map-filter-clear"));
            assertEquals(MapSetupForm.Filter.NONE, fixture.form.filter(), "Clear drops every filter");
            assertFalse(root.<Button>findActor("map-filter-folder-16x17").isChecked(),
                  "the checklist follows the cleared filter");
            root.<UiPopover>findActor("map-filter-folder-popover").cancel();

            fixture.form.mapWidth(1);
            fixture.show();
            ui.draw();
            ui.click(body.findActor("map-filter-scope-any"));
            assertTrue(fixture.view.shown().anySize(), "a one-board map browses any size");
            assertNotNull(body.findActor("map-filter-width"), "any size shows the size ranges");
            List<Entry> boards = fixture.view.shown().boards();
            int big = boards.indexOf(boards.stream().filter(entry -> entry.name().startsWith("32x34"))
                  .findFirst().orElseThrow());
            ui.click(body.findActor("map-board-" + big));
            assertTrue(body.<UiButton>findActor("map-add-to-stack").isDisabled(),
                  "a board of another size cannot join the slot's stack");
            ui.click(body.findActor("map-place"));
            assertTrue(calls.contains("single 32x34/Big City.board2 32x34"), calls.toString());
            fixture.close();
        });
    }

    @Test
    void onlyTheVisibleThumbnailsAreRequestedAndTheMapPreviewReturnsToThemInBothBrowserViews() {
        UiTestStage.run(ui -> {
            Fixture fixture = new Fixture(ui);
            List<String> boards = new ArrayList<>();
            for (int index = 0; index < 100; index++) {
                boards.add(String.format("16x17/Scroll board %03d.board2", index));
            }
            server.setBoardsAvailableVector(boards);
            fixture.form.reload();
            fixture.show();
            ui.draw();
            for (int mode = 0; mode < 2; mode++) {
                if (mode == 1) {
                    ui.click(fixture.body.findActor("map-board-view"));
                    fixture.act(form -> form.search("Scroll"));
                }
                ScrollPane list = fixture.body.findActor("map-board-list");
                List<String> top = requestedAt(ui, fixture, list, 0);
                assertTrue(top.contains(boards.getFirst()));
                assertTrue(top.size() < 25, "unseen rows aren't requested at the top");
                List<String> bottom = requestedAt(ui, fixture, list, 1);
                assertTrue(bottom.contains(boards.getLast()), "the current frame's viewport is sent immediately");
                assertTrue(bottom.size() < 25 && bottom.stream().noneMatch(top::contains),
                      "only the visible rows are requested at the bottom");

                // The whole map's preview replaces the lobby; a new view then stands where this one was
                List<String> visible = requestedAt(ui, fixture, list, .63f);
                float offset = list.getVisualScrollY();
                assertTrue(offset > 0);
                ui.click(fixture.body.findActor("map-preview-3d"));
                fixture.close();
                fixture = new Fixture(ui, fixture);
                ScrollPane restored = fixture.body.findActor("map-board-list");
                assertEquals(offset, restored.getVisualScrollY(), .1f);
                assertEquals(visible, fixture.previewRequests.getFirst());
                restored.setScrollY(0);
                restored.updateVisualScroll();
                fixture.act(form -> form.search("Scroll board"));
                ui.draw();
                assertEquals(0, restored.getVisualScrollY(), "later refreshes respect subsequent scrolling");
            }
            fixture.close();
        });
    }

    /** The boards whose thumbnails the browser asks for with its list scrolled to {@code percent} of its way down. */
    private static List<String> requestedAt(UiTestStage ui, Fixture fixture, ScrollPane list, float percent) {
        list.setScrollPercentY(percent);
        list.updateVisualScroll();
        ui.draw();
        return fixture.previewRequests.getLast();
    }

    @Test
    void theRandomMapSettingsKeepTheirSizeAcrossTheTabsAndSendWhatWasClicked() {
        UiTestStage.run(ui -> {
            server();
            List<MapSettings> sent = new ArrayList<>();
            RandomMapForm form = new RandomMapForm(server, sent::add);
            LobbyNativeDialogs dialogs = new LobbyNativeDialogs(ui.kit, ui.stage, false);
            LobbyRandomMapView view = dialogs.randomMap(form, List.of("", "snow"), new LobbyRandomMapView.Host() {
                @Override
                public void advanced(boolean advanced) {
                }

                @Override
                public void load(RandomMapForm loaded, Runnable then) {
                }

                @Override
                public void save(RandomMapForm saved, Consumer<Boolean> then) {
                }

                @Override
                public void edt(Runnable work, Runnable then) {
                    work.run();
                    then.run();
                }
            });
            for (String mode : List.of("random-advanced", "random-normal")) {
                ui.click(view.control(mode));
                Actor card = view.control("random-tabs");
                while (!"dialog".equals(card.getName())) {
                    card = card.getParent();
                }
                float width = card.getWidth();
                float height = card.getHeight();
                Actor theme = view.control("random-theme");
                assertTrue(theme.localToActorCoordinates(card, new Vector2(theme.getWidth(), 0)).x <= width,
                      mode + " keeps the theme inside the dialog");
                for (String tab : List.of("civilization", "elevation", "natural", "effects", "water")) {
                    ui.click(view.control("random-tab-" + tab));
                    assertEquals(width, card.getWidth(), .5f, mode + " " + tab + " keeps the dialog's width");
                    assertEquals(height, card.getHeight(), .5f, mode + " " + tab + " keeps the dialog's height");
                }
            }

            ui.click(view.control("random-lakes-high"));
            assertEquals(Level.HIGH, form.level(Feature.LAKES), "the level bar sets the feature");
            ui.click(view.control("random-advanced"));
            int lakes = form.value(Param.LAKES_MAX);
            ui.click(view.control("random-lakes-max-up"));
            assertEquals(lakes + 1, form.value(Param.LAKES_MAX), "the advanced stepper sets the field");
            ui.click(view.control("random-ok"));
            assertEquals(1, sent.size(), "OK sends the settings");
            assertEquals(lakes + 1, sent.get(0).getMaxWaterSpots());
            assertFalse(dialogs.isOpen(), "OK closes the dialog");
        });
    }

    @Test
    void mapSetupUsesTheBattlefieldSpaceAndBackRestoresTheColumnOrRail() {
        UiTestStage.run(ui -> {
            Table players = new Table();
            Table battlefield = new Table();
            Actor rail = new Actor();
            LobbyCentre centre = new LobbyCentre(ui.kit, new Table(), false);
            LobbyColumns columns = new LobbyColumns(players, centre, battlefield, rail, 12);
            centre.onChange(key -> columns.expandCentre(LobbyMapSetupView.KEY.equals(key)));
            ui.window.addActor(columns);
            columns.setBounds(20, 20, 1600, 1000);
            ui.draw();
            float normalWidth = centre.getWidth();
            for (boolean folded : List.of(false, true)) {
                columns.fold(folded);
                centre.show(LobbyMapSetupView.KEY, "Map setup", new Table());
                ui.draw();
                assertTrue(players.isVisible());
                assertFalse(battlefield.isVisible());
                assertFalse(rail.isVisible());
                assertEquals(columns.getWidth(), centre.getX() + centre.getWidth(), .1f);
                assertTrue(centre.getWidth() > normalWidth);
                centre.back();
                ui.draw();
                assertEquals(!folded, battlefield.isVisible());
                assertEquals(folded, rail.isVisible());
            }
        });
    }

    @Test
    void anEmptyFieldInACentreViewLetsEscapeGoBack() {
        UiTestStage.run(ui -> {
            TextField outside = ui.kit.input("", true);
            LobbyCentre centre = new LobbyCentre(ui.kit, new Table(), false);
            assertFalse(centre.passesEscape(outside), "with the forces showing, Escape only leaves a field");
            TextField search = ui.kit.input("", true);
            Table view = new Table();
            view.add(search);
            centre.show("requisition", "Requisition", view);
            assertTrue(centre.passesEscape(search), "an empty search the view focused does not hold the Escape");
            search.setText("Atlas");
            assertFalse(centre.passesEscape(search), "a search with text keeps the first Escape");
            assertFalse(centre.passesEscape(outside), "a field outside the view keeps it too");

            // The focused field takes every key it is sent; the lobby's keys still get its Escape, and only that
            List<Boolean> reached = new ArrayList<>();
            ui.window.addActor(centre);
            ui.stage.addListener(new InputListener() {
                @Override
                public boolean keyDown(InputEvent event, int keycode) {
                    reached.add(GpuLobbyScreen.reachesLobby(event, keycode));
                    return false;
                }
            });
            ui.stage.setKeyboardFocus(search);
            ui.stage.keyDown(Keys.LEFT);
            ui.stage.keyDown(Keys.ESCAPE);
            assertEquals(List.of(false, true), reached, "the field keeps the arrow and lets Escape through");
        });
    }

    /** Two clicks within one frame, so that a slow frame cannot part them. */
    private static void doubleClick(UiTestStage ui, Actor actor) {
        UiTestStage.click(ui.stage, actor, Buttons.LEFT);
        ui.click(actor);
    }

    private void server() {
        server = MapSettings.getInstance();
        server.setBoardSize(16, 17);
        server.setMapSize(2, 1);
        server.setBoardsSelectedVector(List.of("16x17/Desert 1.board2", MapSettings.BOARD_GENERATED));
        server.setBoardsAvailableVector(List.of("16x17/Desert 1.board2", "16x17/City Hills.board2", LAKE));
    }

    /** The view over a form of the test's map, as the window hosts it: each action runs at once and shows anew. */
    private final class Fixture implements LobbyMapSetupView.Host {
        final MapSetupForm form;
        final LobbyMapSetupView view;
        final Table body;
        final List<Consumer<BoardSource>> inspections = new ArrayList<>();
        final List<List<String>> previewRequests = new ArrayList<>();
        LobbyMapSetupView.BrowserPosition previewPosition;

        Fixture(UiTestStage ui) {
            this(ui, null);
        }

        /** A new view of {@code previous}'s form with the browser where its preview left it, or of a new form. */
        Fixture(UiTestStage ui, Fixture previous) {
            if (previous == null) {
                server();
                form = new MapSetupForm(() -> server, () -> Set.of(new BoardDimensions(16, 17)), new Commands(),
                      board -> "", () -> List.of("", "snow"));
            } else {
                form = previous.form;
            }
            view = new LobbyMapSetupView(ui.kit, this);
            if (previous != null) {
                view.restoreBrowser(previous.previewPosition);
            }
            body = view.body();
            ui.window.addActor(body);
            body.setBounds(20, 20, 1500, 1000);
            show();
            ui.draw();
        }

        void show() {
            view.show(form.picture(), form.themes(-1));
            body.validate();
        }

        void close() {
            view.dispose();
            body.remove();
        }

        @Override
        public void act(Consumer<MapSetupForm> action) {
            action.accept(form);
            show();
        }

        @Override
        public void mapWidth(int width) {
            form.mapWidth(width);
            show();
        }

        @Override
        public void boardWidth(int width) {
            form.boardWidth(width);
            show();
        }

        @Override
        public void previews(List<String> boards) {
            previewRequests.add(boards);
            boards.forEach(board -> calls.add("preview " + board));
        }

        @Override
        public void inspect(String board, Consumer<BoardSource> ready) {
            calls.add("inspect " + board);
            inspections.add(ready);
        }

        @Override
        public void preview(LobbyMapSetupView.BrowserPosition position) {
            previewPosition = position;
        }

        @Override
        public void run(LobbyMapSetupView.Action action) {
            calls.add("run " + action);
        }
    }

    /** Does to the settings what the lobby's commands do, without a client. */
    private final class Commands implements MapSetupForm.Commands {
        @Override
        public void medium(MapSettings settings, int medium) {
            settings.setMedium(medium);
        }

        @Override
        public void resizeMap(MapSettings settings, int width, int height) {
            settings.setMapSize(width, height);
        }

        @Override
        public void resizeBoards(MapSettings settings, int width, int height) {
            settings.setBoardSize(width, height);
        }

        @Override
        public void changeBoard(MapSettings settings, int slot, String board) {
            calls.add("board " + slot + " " + board);
            settings.getBoardsSelectedVector().set(slot, board.contains("\n")
                  && !board.startsWith(MapSettings.BOARD_SURPRISE) ? MapSettings.BOARD_SURPRISE + board : board);
        }

        @Override
        public void selectSingleBoard(MapSettings settings, String board, BoardDimensions size) {
            calls.add("single " + board + " " + size.width() + "x" + size.height());
            settings.setMapSize(1, 1);
            settings.setBoardSize(size.width(), size.height());
            settings.setBoardsSelectedVector(new ArrayList<>(List.of(board)));
        }

        @Override
        public void theme(MapSettings settings, int slot, String theme) {
            settings.setBoardTheme(slot, theme);
        }

        @Override
        public void levelOffset(MapSettings settings, int slot, int offset) {
            settings.setBoardLevelOffset(slot, offset);
        }

        @Override
        public void applySetup(MapSettings settings, MapSetup setup) {
        }

        @Override
        public void generate() {
            calls.add("generate");
        }
    }
}
