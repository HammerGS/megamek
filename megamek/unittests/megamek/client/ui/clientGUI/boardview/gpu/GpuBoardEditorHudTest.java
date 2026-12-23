/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javax.swing.SwingUtilities;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.boardeditor.BoardEditorSession.Selection;
import megamek.client.ui.boardeditor.BoardEditorSession.Tool;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.toolkit.UiTree;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.TextButton;
import megamek.client.ui.widgets.TextField;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardEditorBlueprint;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.game.Game;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The map editor's HUD over a real editor session, in a window without a renderer: the Assets palette, the tool keys,
 * Esc's steps, the hex menu, Layers, the issues list and Edit's fields. Keys come through the board's key routing;
 * what the board itself would pick is sent to the session as the board's input sends it.
 */
class GpuBoardEditorHudTest {
    private static final BoardEditorBlueprint BLUEPRINT = BoardEditorBlueprint.get();
    private static final Supplier<Board> EMPTY = () -> Board.createEmptyBoard(9, 9);

    @Test
    void thePaletteOpensItsPagesSearchesEveryCategoryAndReopensWhereItWas() throws Exception {
        edit(1280, 800, EMPTY, editor -> {
            editor.startPage();
            assertEquals(0, editor.<ScrollPane>actor("editor-category-scroll").getMaxY(), .5f,
                  "The category tiles fit the smallest window without scrolling");

            // A tile opens its category, whose name lists the others; a subcategory and a gallery are pages of it.
            editor.click("editor-category-vegetation");
            assertNull(editor.actor("editor-section-vegetation/broadleaf"), "Behind the Trees card");
            editor.click("editor-subcategory-trees");
            assertNotNull(editor.actor("editor-section-vegetation/broadleaf"));
            editor.click("editor-back");
            editor.click("editor-gallery-Container yard");
            assertEquals(UiTheme.upper("Container yard"), editor.title());
            assertNull(editor.actor("editor-category"), "A gallery's header names it");
            editor.click("editor-back");
            editor.click("editor-category");
            editor.click("editor-category-item-buildings");
            assertNotNull(editor.actor("editor-section-buildings/looks"), "The list jumps to Buildings");

            // The search spans every category and reaches into a gallery; without its text the page is back.
            editor.search("trees");
            assertEquals(UiTheme.upper(UiKit.text("BoardEditor.searchResults")), editor.title());
            assertNotNull(editor.actor("editor-section-vegetation"));
            assertNotNull(editor.actor("editor-library-rough/felled-trees"), "A card of Ground & water");
            assertNull(editor.actor("editor-section-buildings/looks"));
            var design = BLUEPRINT.categories().stream().flatMap(category -> category.sections().stream())
                  .flatMap(section -> section.cards().stream()).filter(card -> card.label().equals("Container yard"))
                  .findFirst().orElseThrow().members().get(2);
            editor.search(design.label());
            assertNotNull(editor.actor("editor-library-" + design.key()), "The search reaches inside the gallery");
            editor.search("");
            assertNotNull(editor.actor("editor-section-buildings/looks"));
        });
        edit(1280, 800, EMPTY, editor -> {
            assertNotNull(editor.actor("editor-section-buildings/looks"),
                  "A new editor opens on the page the last one showed");
            editor.startPage();
        });
    }

    /** Esc takes one step a press. */
    @Test
    void escapeClearsTheSelectionThenStepsBackThroughThePaletteToTheMenu() throws Exception {
        edit(1280, 800, EMPTY, editor -> {
            editor.startPage();
            editor.click("editor-category-vegetation");
            editor.click("editor-gallery-Container yard");
            editor.search("yard");
            editor.send(Action.SELECT_AT, "4,4", "");
            assertTrue(editor.shows("editor-inspector"));

            editor.press(Keys.ESCAPE);
            assertNull(editor.state().selected(), "The first Esc clears the selection");
            assertTrue(editor.state().selection().isEmpty());
            assertFalse(editor.shows("editor-inspector"), "and with it the inspected hex");
            TextField search = editor.actor("editor-search");
            assertEquals("yard", search.getText());
            editor.press(Keys.ESCAPE);
            assertEquals("", search.getText(), "The next one clears the search");
            assertNull(editor.actor("editor-category"), "The gallery stays");
            editor.press(Keys.ESCAPE);
            assertNotNull(editor.actor("editor-category"), "From the gallery back to its category");
            editor.press(Keys.ESCAPE);
            assertNull(editor.actor("editor-back"), "From the category back to the start page");
            for (boolean open : List.of(true, false, true)) {
                editor.press(Keys.ESCAPE);
                assertEquals(open, editor.shows("menu-panel"), "With nothing left, Esc toggles the Menu");
            }
        });
    }

    @Test
    void aCardArmsItsBrushWithItsOptionsAndStaysMarked() throws Exception {
        edit(1280, 800, EMPTY, editor -> {
            editor.startPage();
            editor.click("editor-category-theme");
            editor.click("editor-library-theme/volcano");
            assertEquals("theme/volcano", editor.state().activeBrush().key());
            assertTrue(editor.pressed("editor-library-theme/volcano"), "The armed card stays highlighted");
            assertTrue(editor.actor("editor-category-mark-theme").isVisible(), "Its category's tile is marked");
            Group brush = editor.actor("editor-brush");
            assertNotNull(brush.findActor("editor-brush-elevation"), "Level");
            assertNull(brush.findActor("editor-brush-theme"), "A Theme card is its theme: no Theme row");

            // The search finds a card by its key as by its label: "magma" the Lava card beside the Hazards' Magma.
            editor.search("magma");
            assertNotNull(editor.actor("editor-library-hazards/magma-crust"));
            editor.click("editor-library-water/magma");
            assertEquals("water/magma", editor.state().activeBrush().key());
            assertNotNull(brush.findActor("editor-brush-terrain:water"), "Depth");
            assertNull(brush.findActor("editor-brush-terrain:rapids"), "Lava has no current");
            editor.search("shallow");
            editor.click("editor-library-water/shallow");
            assertNotNull(brush.findActor("editor-brush-terrain:rapids"), "Water offers its current");

            // A picker family's card arms its first member and Type another; the card stays highlighted.
            String first = "scenery/roofs/landing-beacon-hex", other = "scenery/roofs/landing-beacon-round";
            editor.search(BLUEPRINT.entry(first).label());
            editor.click("editor-library-" + first);
            assertEquals(first, editor.state().activeBrush().key());
            editor.click("editor-choice-" + UiKit.text("BoardEditor.familyType"));
            editor.click(option(editor.hud.stage().getRoot(), BLUEPRINT.entry(other).label()));
            assertEquals(other, editor.state().activeBrush().key(), "Type arms the member");
            assertTrue(editor.pressed("editor-library-" + first));
        });
    }

    @Test
    void toolKeysSwitchToolsInTheEditorOnlyAndNotWhileTyping() throws Exception {
        edit(1280, 800, EMPTY, editor -> {
            Rectangle toolbar = UiTestStage.bounds(editor.actor("editor-toolbar"));
            Rectangle utilities = UiTestStage.bounds(editor.actor("map-utilities"));
            assertTrue(toolbar.x + toolbar.width < utilities.x && toolbar.y + toolbar.height > utilities.y,
                  "The toolbar shares the utilities' row in the smallest window: " + toolbar + ", " + utilities);

            float zoom = editor.camera.camera.zoom;
            Map<Integer, Tool> keys = Map.of(Keys.X, Tool.SCULPT, Keys.C, Tool.PAINT, Keys.V, Tool.ERASE, Keys.Z,
                  Tool.SELECT);
            for (int key : List.of(Keys.X, Keys.C, Keys.V, Keys.Z)) {
                editor.press(key);
                assertEquals(keys.get(key), editor.state().tool(), Keys.letter(key));
            }
            assertEquals(zoom, editor.camera.camera.zoom, "Z selects in the editor instead of toggling the overview");

            TextField search = editor.actor("editor-search");
            editor.hud.stage().setKeyboardFocus(search);
            editor.keys.down(Keys.X, 0, editor.source, editor.shown.scene(), editor.hud, false, false);
            editor.hud.keyTyped('x');
            editor.keys.up(Keys.X, editor.source, editor.hud);
            editor.frame();
            assertEquals("x", search.getText());
            assertEquals(Tool.SELECT, editor.state().tool(), "A letter typed into a field switches no tool");
        });
        run(1280, 800, () -> {
            Game game = new Game();
            game.setBoard(EMPTY.get());
            return new GpuMapSource(game, null, null);
        }, preview -> {
            preview.camera.zoom(.5f);
            float zoom = preview.camera.camera.zoom;
            preview.press(Keys.Z);
            assertNotEquals(zoom, preview.camera.camera.zoom, "Z toggles a map preview's overview");
            preview.press(Keys.Z);
            assertEquals(zoom, preview.camera.camera.zoom, .0001f);
        });
    }

    @Test
    void theHexMenuGroupsOnlyASelectionOfSeveralObjects() throws Exception {
        Coords owner = new Coords(4, 4);
        edit(1280, 800, () -> {
            Board board = EMPTY.get();
            board.getHex(owner).setDecorations(List.of(car("left", -.25, 0), car("right", .25, 0)));
            return board;
        }, editor -> {
            editor.menu(owner);
            assertTrue(editor.<Button>actor("editor-context-group").isDisabled(), "Nothing selected to group");
            editor.press(Keys.ESCAPE);
            assertFalse(editor.shows("map-context-menu"), "Esc closes the hex menu");
            assertFalse(editor.shows("menu-panel"));

            editor.source.editorSelect(List.of(new Selection(owner, "left"), new Selection(owner, "right")),
                  BoardEditorSession.SelectMode.REPLACE, editor.shown.boardGeneration());
            editor.frame();
            editor.menu(owner);
            editor.click("editor-context-group");
            assertFalse(editor.shows("map-context-menu"));
            String group = editor.state().group();
            assertFalse(group.isEmpty(), "Group makes the selection one group");
            assertEquals(List.of("left", "right"), editor.objects());
            assertTrue(editor.<UiTree>actor("editor-contents").shown().containsAll(List.of("editor-group-" + group,
                  "editor-content-left", "editor-content-right")), "Layers list the group");
            assertTrue(UiTestStage.texts(editor.actor("editor-inspector"))
                  .contains(UiTheme.upper(UiKit.text("BoardEditor.groupTransform"))), "Edit turns to the group");
        });
    }

    /**
     * A selected group's row is highlighted with every member listed under it; a member picked on the board is
     * highlighted among its siblings and scrolled into view; a group collapsed with its chevron stays collapsed while
     * the hex is worked on, until a member is selected again; another hex starts expanded.
     */
    @Test
    void layersKeepEveryMemberOfASelectedGroupListed() throws Exception {
        Coords lot = new Coords(4, 4);
        List<String> members = IntStream.rangeClosed(1, 13).mapToObj(i -> "editor-content-car-" + i).toList();
        // Layers at their natural height, whatever divider the developer's settings keep.
        GUIPreferences preferences = GUIPreferences.getInstance();
        float split = preferences.getBoardEditorLayersSplit();
        preferences.setBoardEditorLayersSplit(-1);
        try {
            edit(1280, 800, () -> {
                Board board = EMPTY.get();
                List<BoardDecoration> cars = new ArrayList<>();
                for (int i = 0; i < 13; i++) {
                    cars.add(car("car-" + (i + 1), -.32 + i % 5 * .16, -.26 + i / 5 * .26).withGroup("lot"));
                }
                board.getHex(lot).setDecorations(cars);
                return board;
            }, editor -> {
                UiTree layers = editor.actor("editor-contents");
                editor.send(Action.SELECT_AT, "4,4", "");
                editor.click("editor-group-lot");
                assertEquals("lot", editor.state().group());
                assertTrue(layers.shown().containsAll(members), "A selected group keeps its members listed");
                assertTrue(editor.pressed("editor-group-lot") && members.stream().noneMatch(editor::pressed));
                assertEquals(13, editor.hud.editorPinnedObjects().size(), "The board draws them at any zoom");

                // With its group selected, one click on a member drills in.
                editor.pick(lot, "car-13");
                assertEquals(List.of("car-13"), editor.objects());
                assertTrue(layers.shown().containsAll(members), "Every sibling stays listed");
                assertTrue(editor.pressed("editor-content-car-13") && !editor.pressed("editor-group-lot"));
                assertTrue(editor.<ScrollPane>actor("editor-layers-scroll").getMaxY() > 0, "Layers overflow");
                assertTrue(editor.inView("editor-content-car-13"), "The selected row is scrolled into view");

                // The chevron collapses the group; the selection stays, and so does the collapse on the same hex.
                editor.click("editor-group-lot-chevron");
                assertTrue(members.stream().noneMatch(layers.shown()::contains));
                assertEquals(List.of("car-13"), editor.objects(), "Collapsing selects nothing");
                editor.click("editor-component-ground");
                assertEquals("ground", editor.state().component());
                editor.pick(lot, "car-7");
                assertEquals("lot", editor.state().group());
                assertTrue(editor.pressed("editor-group-lot"));
                assertFalse(layers.expanded("editor-group-lot"), "Selecting the group itself does not expand it");
                editor.pick(lot, "car-7");
                assertTrue(layers.expanded("editor-group-lot"), "Selecting a member expands its group");
                assertTrue(editor.pressed("editor-content-car-7") && editor.inView("editor-content-car-7"));

                editor.click("editor-group-lot-chevron");
                editor.send(Action.SELECT_AT, "2,2", "");
                editor.send(Action.SELECT_AT, "4,4", "");
                assertTrue(layers.expanded("editor-group-lot"), "Another hex starts expanded");

                // After a click on a row, Layers take the arrow keys.
                editor.click("editor-group-lot");
                editor.press(Keys.DOWN);
                editor.press(Keys.ENTER);
                assertEquals(List.of("car-1"), editor.objects(), "Down and Enter select the first member");
            });
        } finally {
            preferences.setBoardEditorLayersSplit(split);
        }
    }

    /** The red triangle shows only with issues; its list selects an issue's hex and frames it between the panels. */
    @Test
    void theIssuesTriangleListsIssuesAndFramesTheChosenHex() throws Exception {
        Coords broken = new Coords(17, 13);
        edit(1600, 1000, () -> Board.createEmptyBoard(20, 16), editor -> {
            // The issue's hex starts far from the middle; without a frame clock the framing completes at once.
            editor.camera.camera.zoom = BoardGeometry.width() / 96;
            editor.camera.center(BoardGeometry.center(new Coords(3, 3), 0));
            editor.camera.animateOnSelectionChange = false;
            assertFalse(editor.shows("editor-issues"), "No issues, no triangle");

            // An incomplete bridge; the list is opened from another tool than Select.
            editor.send(Action.SELECT_AT, "17,13", "");
            editor.send(Action.TERRAIN, "bridge", "1");
            editor.send(Action.TOOL, "", Tool.PAINT.name());
            editor.click("editor-issues");
            assertTrue(UiTestStage.texts(editor.actor("editor-issue-list")).stream()
                  .anyMatch(text -> text.startsWith(broken.getBoardNum() + " ")), "Each issue names its hex");
            editor.click("editor-issue-" + broken.getBoardNum());
            assertFalse(editor.shows("editor-issue-list"), "Choosing an issue closes the list");
            assertEquals(List.of(new Selection(broken, "")), editor.state().selection());
            assertEquals(Tool.SELECT, editor.state().tool());

            // Between the side columns, and between the toolbar and the corner panels as Select leaves them.
            Rectangle library = UiTestStage.bounds(editor.actor("editor-library"));
            Rectangle inspector = UiTestStage.bounds(editor.actor("editor-inspector"));
            Rectangle side = UiTestStage.bounds(editor.actor("editor-side-view"));
            Vector2 middle = editor.hud.stage().stageToScreenCoordinates(new Vector2((library.x + library.width
                  + inspector.x) / 2, (side.y + side.height + library.y + library.height) / 2));
            var framed = BoardCamera.project(editor.camera.camera, BoardGeometry.center(broken, 0));
            assertEquals(middle.x, framed.x, 20, "The hex is framed in the free board area");
            assertEquals(middle.y, editor.camera.camera.viewportHeight - framed.y, 20, "above the corner panels");

            editor.send(Action.UNDO, "", "");
            assertFalse(editor.shows("editor-issues"), "Without its last issue the triangle goes");
        });
    }

    @Test
    void editsOfTheInspectedHexReachTheDocumentInOrder() throws Exception {
        Coords at = new Coords(4, 4);
        edit(1280, 800, EMPTY, editor -> {
            editor.send(Action.SELECT_AT, "4,4", "");
            editor.click("editor-choice-" + UiKit.text("BoardEditor.hexTheme"));
            assertTrue(editor.shows("editor-theme-gallery"));
            editor.click("editor-theme-lunar");
            assertFalse(editor.shows("editor-theme-gallery"), "A theme's card closes the gallery");
            assertEquals("lunar", editor.state().theme());

            // A level still being typed is committed as the board takes the pointer, ahead of the wheel's own notch.
            TextField level = editor.actor("editor-" + UiKit.text("BoardEditor.groundLevelLabel"));
            editor.hud.stage().setKeyboardFocus(level);
            level.setText("2");
            editor.hud.boardPress();
            GpuEditorGestures wheel = new GpuEditorGestures();
            wheel.elevate(editor.source, at, 1, editor.shown.boardGeneration());
            wheel.finishElevation(editor.source);
            editor.frame();
            assertEquals(3, editor.state().elevation(), "The typed level, then the wheel's notch");
        });
    }

    /** A bridge's buttons set its stored type and design, and those it has are pressed. */
    @Test
    void theBridgeButtonsSetItsTypeAndDesign() throws Exception {
        edit(1280, 800, () -> {
            Board board = EMPTY.get();
            Hex hex = new Hex(0, "bridge:1:9;bridge_cf:40;bridge_elev:2", "");
            hex.setAppearance(Map.of("bridge", HexAppearance.BUILT_BRIDGE));
            board.setHex(new Coords(4, 4), hex);
            return board;
        }, editor -> {
            editor.send(Action.SELECT_AT, "4,4", "");
            editor.send(Action.COMPONENT, "", "bridge");
            assertTrue(editor.pressed("editor-bridge-built"));
            var designs = Map.of("truss", HexAppearance.TRUSS, "military", HexAppearance.MILITARY,
                  "standard", HexAppearance.BUILT_BRIDGE);
            for (String design : List.of("truss", "military", "standard")) {
                editor.click("editor-bridge-" + design);
                assertEquals(designs.get(design), editor.state().appearance().get("bridge"));
                assertEquals(List.of(design), designs.keySet().stream()
                      .filter(name -> editor.pressed("editor-bridge-" + name)).toList());
            }
            editor.click("editor-bridge-natural");
            assertEquals(HexAppearance.NATURAL_BRIDGE, editor.state().appearance().get("bridge"));
            assertNull(editor.actor("editor-bridge-military"), "A rock arch has no design to choose");
        });
    }

    private static BoardDecoration car(String id, double x, double y) {
        return new BoardDecoration(id, "prop", "scenery/vehicles/car", null, x, y, 0, false, .5,
              BoardDecoration.Placement.ground(), 0);
    }

    /** The shown button labelled {@code text} at or below {@code actor}, as an open choice list's option is. */
    private static Actor option(Actor actor, String text) {
        if (!actor.isVisible()) { return null; }
        if (actor instanceof TextButton button && button.getText().toString().equals(text)) { return actor; }
        return actor instanceof Group group ? group.getChildren().stream().map(child -> option(child, text))
              .filter(Objects::nonNull).findFirst().orElse(null) : null;
    }

    private interface Body {
        void run(View view) throws Exception;
    }

    /** Runs {@code body} with the editor's HUD over a new session that edits the board {@code board} makes. */
    private static void edit(int width, int height, Supplier<Board> board, Body body) throws Exception {
        run(width, height, () -> {
            BoardEditorSession session = new BoardEditorSession();
            session.game().setBoard(board.get());
            return new GpuMapSource(session.game(), null, session);
        }, body);
    }

    /** Runs {@code body} with the map HUD of a window of that size over the source {@code open} makes on the EDT. */
    private static void run(int width, int height, Callable<GpuMapSource> open, Body body) throws Exception {
        var opening = new FutureTask<>(open);
        SwingUtilities.invokeAndWait(opening);
        GpuMapSource source = opening.get();
        try {
            GpuHudTestStage.run(harness -> {
                harness.host.resize(width, height);
                View view = new View(source, harness, width, height);
                try {
                    view.frame();
                    body.run(view);
                } finally {
                    view.hud.dispose();
                }
            });
        } finally {
            SwingUtilities.invokeAndWait(source::close);
        }
    }

    /** A map HUD with what feeds it: its source, the camera, the board's keys and the frame it shows. */
    private static final class View {
        final GpuMapSource source;
        final BoardCamera camera = new BoardCamera();
        final GpuBoardKeys keys = new GpuBoardKeys(camera);
        final GpuMapHud hud;
        BoardSource.Frame shown;

        View(GpuMapSource source, GpuHudTestStage harness, int width, int height) {
            this.source = source;
            camera.resize(width, height);
            camera.setPerspective(false);
            camera.setIsometric(false);
            hud = new GpuMapHud(source, harness.theme.skin, new TestBatch(harness.host), camera,
                  new GpuBoardTuning(harness.theme.skin, source, camera, "1.1", "test", new GpuFrameRate()),
                  new GpuPlaybackHistory(new UnitPlayback()));
            hud.resize(width, height, 1);
        }

        /** The session applies what was sent to it, and the HUD shows the result. */
        void frame() throws Exception {
            SwingUtilities.invokeAndWait(source::refresh);
            shown = source.takeFrame();
            // A card grid and a tree make the rows that a first pass brought into view.
            for (int pass = 0; pass < 2; pass++) {
                hud.update(shown, GpuHud.HudView.EMPTY, null, source.uiPreferences());
                hud.draw();
            }
            UiTestStage.assertTexts(hud.stage().getRoot());
        }

        <T extends Actor> T actor(String name) { return hud.stage().getRoot().findActor(name); }

        boolean shows(String name) { return UiTestStage.shown(actor(name)); }

        boolean pressed(String name) { return this.<UiButton>actor(name).isChecked(); }

        BoardEditorSession.Snapshot state() { return source.editorState(); }

        /** The selected objects' ids, "" for a hex. */
        List<String> objects() { return state().selection().stream().map(Selection::object).sorted().toList(); }

        /** The Assets panel's page title. */
        String title() { return this.<Label>actor("editor-library-title").getText().toString(); }

        void click(String name) throws Exception {
            assertTrue(shows(name), name + " shows");
            click(this.<Actor>actor(name));
        }

        void click(Actor actor) throws Exception {
            if (UiTestStage.scrollIntoView(actor)) { hud.draw(); }
            UiTestStage.click(hud.stage(), actor, Buttons.LEFT);
            frame();
        }

        /** A key pressed and released, through the board's key routing. */
        void press(int key) throws Exception {
            keys.down(key, 0, source, shown.scene(), hud, false, false);
            keys.up(key, source, hud);
            frame();
        }

        void send(Action action, String target, String value) throws Exception {
            source.editorCommand(new Command(action, target, value), shown.boardGeneration());
            frame();
        }

        /** A click on the board that picked {@code object} of the hex, as the board's input sends it. */
        void pick(Coords at, String object) throws Exception {
            source.editorPointer(at, 0, 0, false, object, shown.boardGeneration());
            source.endEditorStroke();
            frame();
        }

        /** A right click on the hex, as the board's input reports it, in the middle of the window. */
        void menu(Coords at) throws Exception {
            hud.boardMenu(at, Float.NaN, hud.stage().screenWidth() / 2, hud.stage().screenHeight() / 2);
            frame();
            assertTrue(shows("map-context-menu"));
        }

        /** Back to the Assets panel's start page: the panel opens on the page the last editor showed. */
        void startPage() throws Exception {
            while (actor("editor-back") != null) { click("editor-back"); }
        }

        void search(String text) throws Exception {
            this.<TextField>actor("editor-search").setText(text);
            frame();
        }

        /** Whether the row's centre hits the row: it lies inside its scrolling region's view. */
        boolean inView(String name) {
            Actor row = actor(name);
            Vector2 centre = row.localToStageCoordinates(new Vector2(row.getWidth() / 2, row.getHeight() / 2));
            Actor hit = hud.stage().hit(centre.x, centre.y, true);
            return hit != null && (hit == row || hit.isDescendantOf(row));
        }
    }
}
