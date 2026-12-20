/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static megamek.client.ui.toolkit.UiTestStage.place;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import megamek.client.ui.toolkit.UiTree.Node;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextField;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector2;

/**
 * UiTree through the stage's own input, on a model of three levels in a short scroll pane under the tree's tool row:
 * chevrons, Expand all and Collapse all, a silent select that expands the ancestors and scrolls the row into view, the
 * keys, hover and actions; then a new model keeping the state and the unchanged rows, and the search field's filter.
 */
class UiTreeTest {
    private static final List<String> ALL = Stream.concat(
          Stream.of("a", "a1", "a1x", "a1y", "a2", "b", "b1", "b2", "c"),
          IntStream.rangeClosed(1, 12).mapToObj(i -> "c" + i)).toList();

    @Test
    void rowsExpandCollapseSelectAndFollowTheKeys() {
        UiTestStage.run(ui -> {
            Stage stage = ui.stage;
            UiTree tree = new UiTree(ui.kit);
            List<String> selections = new ArrayList<>(), hovers = new ArrayList<>(), actions = new ArrayList<>();
            tree.onSelect(selections::add);
            tree.onHover(hovers::add);
            tree.onAction((id, action) -> actions.add(id + ":" + action));
            tree.reorderable("Drag", (id, target, before) -> { });
            Table panel = panel(ui, tree);
            ScrollPane scroll = (ScrollPane) tree.getParent();
            assertEquals(ALL, tree.shown());
            assertTrue(tree.findActor("b1-grip") != null && tree.findActor("c1-grip") == null,
                  "only the rows of one stack drag by a grip");

            // A chevron collapses its row and the rows below follow; the tool row's buttons do it for every row.
            ui.click(tree.findActor("a-chevron"));
            assertFalse(tree.expanded("a"));
            assertEquals(ALL.subList(5, ALL.size()), tree.shown().subList(1, tree.shown().size()));
            ui.click(panel.findActor("tree-expand-all"));
            assertEquals(ALL, tree.shown());
            ui.click(panel.findActor("tree-collapse-all"));
            assertEquals(List.of("a", "b", "c"), tree.shown());

            // A silent select expands every ancestor and scrolls the row into view.
            tree.select("c12");
            ui.draw();
            assertTrue(selections.isEmpty(), "the view's own select is silent");
            assertTrue(tree.expanded("c") && checked(tree, "c12"));
            assertTrue(scroll.getScrollY() > 0, "the pane scrolled");
            assertHit(stage, tree.findActor("c12"));
            tree.select("a1y");
            ui.draw();
            assertTrue(tree.expanded("a") && tree.expanded("a1"), "both ancestors expand");
            assertFalse(checked(tree, "c12"), "one selection");
            assertHit(stage, tree.findActor("a1y"));

            // The keys, while the tree holds the keyboard focus.
            stage.setKeyboardFocus(tree);
            key(stage, Keys.UP);
            assertEquals("a1x", tree.cursor());
            key(stage, Keys.LEFT);
            assertEquals("a1", tree.cursor(), "Left on a leaf goes to its parent");
            key(stage, Keys.LEFT);
            assertFalse(tree.expanded("a1"), "Left on an expanded row collapses it");
            key(stage, Keys.RIGHT);
            assertTrue(tree.expanded("a1"), "Right expands");
            key(stage, Keys.RIGHT);
            assertEquals("a1x", tree.cursor(), "Right on an expanded row goes to its first child");
            key(stage, Keys.DOWN);
            key(stage, Keys.DOWN);
            assertEquals("a2", tree.cursor());
            assertTrue(selections.isEmpty(), "moving the keyboard's row selects nothing");
            key(stage, Keys.ENTER);
            assertEquals(List.of("a2"), selections, "Enter selects as a click does");
            assertEquals("a2", tree.selected());
            key(stage, Keys.END);
            ui.draw();
            assertEquals("c12", tree.cursor());
            assertHit(stage, tree.findActor("c12"));
            key(stage, Keys.HOME);
            assertEquals("a", tree.cursor());
            assertFalse(stage.keyDown(Keys.Z), "other keys stay with the view");

            // A click selects its row, takes the keys and is heard; an action is heard and selects nothing.
            stage.setKeyboardFocus(null);
            tree.expand("b", true);
            ui.draw();
            ui.click(tree.findActor("b"));
            assertEquals(List.of("a2", "b"), selections);
            assertSame(tree, stage.getKeyboardFocus());
            ui.click(tree.findActor("b1-remove"));
            assertEquals(List.of("b1:b1-remove"), actions);
            assertEquals("b", tree.selected(), "the action selects nothing");

            // Hover: entering a row and leaving the rows.
            ui.move(tree.findActor("b2"));
            assertEquals("b2", hovers.getLast());
            stage.mouseMoved(5, 5);
            stage.act(0);
            assertEquals("", hovers.getLast());
        });
    }

    @Test
    void aNewModelKeepsTheStateAndUnchangedRowsAndTheSearchShowsMatchesUnderTheirParents() {
        UiTestStage.run(ui -> {
            UiTree tree = new UiTree(ui.kit);
            tree.empty("Nothing matches");
            Table panel = panel(ui, tree);
            ui.click(tree.findActor("b"));
            tree.expand("a1", false);

            // An equal model changes nothing; a new one keeps the state by id and every row whose node is unchanged.
            Actor b2 = tree.findActor("b2"), b1 = tree.findActor("b1");
            tree.nodes(model("B"));
            assertSame(b2, tree.findActor("b2"));
            tree.nodes(model("Bee"));
            assertNotSame(b1, tree.findActor("b1"), "a changed node gets a new row");
            assertSame(b2, tree.findActor("b2"), "an unchanged row is kept");
            assertFalse(tree.expanded("a1"), "expansion is kept by id");
            assertTrue(tree.selected().equals("b") && checked(tree, "b"), "so is the selection");

            // The search field: the matches with their ancestors, expanded; clearing it restores the expansion.
            TextField search = panel.findActor("tree-search");
            search.setText("x");
            assertEquals(List.of("a", "a1", "a1x"), tree.shown());
            search.setText("HOVER");
            assertEquals(List.of("b", "b2"), tree.shown(), "a node matches by its keywords too");
            search.setText("zzz");
            assertTrue(tree.shown().isEmpty());
            assertNotNull(tree.findActor("tree-empty"), "the empty line shows");
            search.setText("");
            assertFalse(tree.expanded("a1"), "clearing the filter restores the expansion");
            assertEquals(ALL.size() - 2, tree.shown().size());
        });
    }

    /**
     * a > a1 > (a1x, a1y), a2; b > b1, b2 (one stack, b1 with a remove action, b2 with a keyword); c > c1 ... c12.
     */
    private static List<Node> model(String bee) {
        return List.of(
              new Node("a", "Alpha").icon("hex").children(List.of(
                    new Node("a1", "Alpha one").detail("First").children(List.of(new Node("a1x", "Alpha one x"),
                          new Node("a1y", "Alpha one y"))),
                    new Node("a2", "Alpha two"))),
              new Node("b", bee).icon("stack").children(List.of(
                    new Node("b1", bee + " one").icon("car").stack("deck")
                          .action(new UiTree.Action("b1-remove", "close", null, true)),
                    new Node("b2", "Bee two").icon("car").stack("deck").keywords(List.of("Hover")))),
              new Node("c", "Charlie").children(IntStream.rangeClosed(1, 12)
                    .mapToObj(i -> new Node("c" + i, "Charlie " + i)).toList()));
    }

    /** Shows the model in the tree, in a short scroll pane under the tree's tool row. */
    private static Table panel(UiTestStage ui, UiTree tree) {
        tree.nodes(model("B"));
        Table panel = ui.kit.panel();
        panel.add(tree.controls("Search")).growX().row();
        panel.add(ui.kit.scrollList(tree)).width(280).height(300);
        place(ui.window, panel, 100, 100);
        ui.draw();
        return panel;
    }

    private static boolean checked(UiTree tree, String id) {
        return ((UiButton) tree.findActor(id)).isChecked();
    }

    private static void assertHit(Stage stage, Actor row) {
        Vector2 centre = row.localToStageCoordinates(new Vector2(row.getWidth() / 2, row.getHeight() / 2));
        Actor hit = stage.hit(centre.x, centre.y, true);
        assertTrue(hit != null && (hit == row || hit.isDescendantOf(row)), row.getName() + " is in view, hit " + hit);
    }

    private static void key(Stage stage, int key) {
        assertTrue(stage.keyDown(key), "The tree takes key " + key);
        stage.keyUp(key);
    }
}
