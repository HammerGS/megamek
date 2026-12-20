/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static megamek.client.ui.toolkit.UiTestStage.bounds;
import static megamek.client.ui.toolkit.UiTestStage.contains;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.prefs.AbstractPreferences;

import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.ClickListener;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.TextField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * UiFileDialog on a stage, over real folders: it lists and validates on workers, so each step waits for the dialog to
 * take its keys again. FileDialogPathsTest has the rules for paths, filters and extensions.
 */
class UiFileDialogTest {
    @TempDir
    Path directory;

    @Test
    void anOpenDialogBlocksTheViewNavigatesValidatesAndRemembersItsFolderByPurpose() throws Exception {
        Path outer = Files.createDirectory(directory.resolve("Maps and scenarios"));
        Path folder = Files.createDirectory(outer.resolve("inner"));
        Path map = Files.writeString(folder.resolve("Árvíz 東京.BOARD2"), "board");
        Files.writeString(folder.resolve("readme.txt"), "not a board");
        Files.writeString(folder.resolve("other.board"), "board");
        UiTestStage.run(ui -> {
            Stage stage = ui.stage;
            MemoryPreferences preferences = new MemoryPreferences();
            AtomicReference<Path> result = new AtomicReference<>();
            AtomicInteger callbacks = new AtomicInteger();
            TextField previous = new TextField("previous focus", ui.kit.skin, "hud");
            stage.addActor(previous);
            stage.setKeyboardFocus(previous);
            try (UiFileDialog picker = new UiFileDialog(ui.kit, preferences)) {
                picker.show(stage, options(UiFileDialog.Mode.OPEN, "boards"), file -> {
                    result.set(file);
                    callbacks.incrementAndGet();
                });
                listed(stage);
                assertSame(UiModal.active(stage), stage.hit(2, 2, true), "the whole window blocks clicks on the view");
                ui.draw();

                // A click on a row and one on the blank space below it begin no double click; two double clicks
                // in a row enter two folders. Every click counts as one sequence, however slow the machine.
                UiVirtualList<?> rows = list(stage);
                for (var listener : rows.getListeners()) {
                    if (listener instanceof ClickListener clicks) {
                        clicks.setTapCountInterval(30);
                    }
                }
                clickFirstEntry(stage);
                click(stage, rows, 30, 1);
                doubleClickFirstEntry(stage);
                listed(stage);
                assertEquals(outer.toString(), location(stage).getText());
                ui.draw();
                doubleClickFirstEntry(stage);
                listed(stage);
                assertEquals(folder.toString(), location(stage).getText());
                assertEquals(folder.toString(), preferences.get("boards", ""), "the folder shown is remembered");
                assertEquals(2, rows.items().size(), "only the boards are listed");

                // Back, then the location typed.
                ui.click(button(stage, "file-back"));
                listed(stage);
                assertEquals(outer.toString(), location(stage).getText());
                location(stage).setText(folder.toString());
                stage.setKeyboardFocus(location(stage));
                key(stage, Keys.ENTER);
                listed(stage);
                assertEquals(2, rows.items().size());

                // A file that is not there keeps the dialog open and says so.
                name(stage).setText("missing.board2");
                stage.setKeyboardFocus(name(stage));
                key(stage, Keys.ENTER);
                listed(stage);
                assertTrue(picker.isOpen());
                Label status = stage.getRoot().findActor("file-status");
                assertTrue(status.getText().toString().contains("missing.board2"), status.getText().toString());
                assertEquals(0, callbacks.get());

                // The search narrows the list; Enter on a file returns it once and the focus goes back.
                ((TextField) stage.getRoot().findActor("file-search")).setText("東京");
                assertEquals(1, rows.items().size());
                stage.setKeyboardFocus(rows);
                rows.select(0, true);
                key(stage, Keys.ENTER);
                await(stage, () -> !picker.isOpen());
                assertEquals(map, result.get());
                assertEquals(1, callbacks.get());
                assertSame(previous, stage.getKeyboardFocus());

                // Opened again it starts in that folder, and Escape answers with no file.
                picker.show(stage, options(UiFileDialog.Mode.OPEN, "boards"), file -> {
                    result.set(file);
                    callbacks.incrementAndGet();
                });
                listed(stage);
                assertEquals(folder.toString(), location(stage).getText());
                key(stage, Keys.ESCAPE);
                assertFalse(picker.isOpen());
                assertNull(result.get());
                assertEquals(2, callbacks.get());
                // Another purpose does not inherit the boards' folder.
                picker.show(stage, options(UiFileDialog.Mode.OPEN, "panoramas"), file -> { });
                listed(stage);
                assertEquals(directory.toString(), location(stage).getText());
            }
            try (UiFileDialog reopened = new UiFileDialog(ui.kit, preferences)) {
                reopened.show(stage, options(UiFileDialog.Mode.OPEN, "boards"), file -> { });
                listed(stage);
                assertEquals(folder.toString(), location(stage).getText(), "a new dialog starts in the saved folder");
            }
            assertNull(UiModal.active(stage), "a closed dialog leaves the view its input");
        });
    }

    @Test
    void savingOverAFileAsksFirstAndTheDialogFitsASmallWindow() throws Exception {
        Path existing = Files.writeString(directory.resolve("existing.board2"), "unchanged");
        UiTestStage.run(ui -> {
            Stage stage = ui.stage;
            AtomicReference<Path> result = new AtomicReference<>();
            try (UiFileDialog picker = new UiFileDialog(ui.kit, new MemoryPreferences())) {
                picker.show(stage, options(UiFileDialog.Mode.SAVE, "save"), result::set);
                listed(stage);
                name(stage).setText("existing");
                key(stage, Keys.ENTER);
                await(stage, () -> stage.getRoot().findActor("message-dialog") != null);
                // The window lost the keyboard focus and has it back: Tab stays among the question's answers.
                stage.setKeyboardFocus(null);
                UiModal.active(stage).focus();
                key(stage, Keys.TAB);
                assertTrue(stage.getKeyboardFocus().getName().startsWith("message-answer-"));
                key(stage, Keys.ESCAPE);
                assertTrue(picker.isOpen(), "Escape answers the question only");
                assertNull(result.get());

                // A window 720 units wide, as a small one or a large interface scale gives.
                stage.resize(ui.host.width, ui.host.height, 720f / ui.host.width);
                ui.draw();
                Actor card = stage.getRoot().findActor("file-dialog-card");
                Rectangle box = bounds(card);
                assertTrue(box.x >= 0 && box.y >= 0 && box.x + box.width <= stage.getWidth()
                      && box.y + box.height <= stage.getHeight(), "the dialog stays inside the window: " + box);
                assertTrue(contains(card, name(stage)) && contains(card, button(stage, "file-accept")),
                      "with its name field and buttons");
                assertTrue(name(stage).getWidth() > 100, "and room to type a name");

                stage.setKeyboardFocus(name(stage));
                key(stage, Keys.ENTER);
                await(stage, () -> stage.getRoot().findActor("message-dialog") != null);
                stage.setKeyboardFocus(stage.getRoot().findActor("message-answer-0"));
                key(stage, Keys.ENTER);
                assertEquals(existing, result.get());
                assertFalse(picker.isOpen());
            }
        });
    }

    @Test
    void tabTypesNothingAndASelectedFolderOrAnEditedNameIsTheOneTarget() throws Exception {
        Path folder = Files.createDirectory(directory.resolve("destination"));
        Files.writeString(directory.resolve("existing.board2"), "board");
        UiTestStage.run(ui -> {
            Stage stage = ui.stage;
            AtomicReference<Path> result = new AtomicReference<>();
            try (UiFileDialog picker = new UiFileDialog(ui.kit, new MemoryPreferences())) {
                picker.show(stage, options(UiFileDialog.Mode.OPEN, "open"), result::set);
                listed(stage);
                list(stage).select(1, true);
                assertEquals("existing.board2", name(stage).getText());
                stage.setKeyboardFocus(list(stage));
                list(stage).select(0, true);
                // From the list Tab goes to the name, Cancel and Open.
                tab(stage);
                assertSame(name(stage), stage.getKeyboardFocus());
                assertEquals("existing.board2", name(stage).getText(), "Tab types nothing into the field it reaches");
                tab(stage);
                tab(stage);
                assertSame(button(stage, "file-accept"), stage.getKeyboardFocus());
                key(stage, Keys.ENTER);
                await(stage, () -> !picker.isOpen() || !button(stage, "file-accept").isDisabled());
                assertTrue(picker.isOpen(), "Open enters the selected folder, not the file selected before it");
                assertNull(result.get());
                assertEquals(folder.toString(), location(stage).getText());
                key(stage, Keys.ESCAPE);

                picker.show(stage, options(UiFileDialog.Mode.SAVE, "save"), result::set);
                listed(stage);
                name(stage).setText("draft");
                list(stage).select(0, true);
                stage.setKeyboardFocus(button(stage, "file-accept"));
                key(stage, Keys.ENTER);
                listed(stage);
                assertEquals(folder.toString(), location(stage).getText());
                assertEquals("draft", name(stage).getText(), "entering a folder keeps the name to save as");
                ui.click(button(stage, "file-up"));
                listed(stage);
                list(stage).select(0, true);
                stage.setKeyboardFocus(name(stage));
                name(stage).selectAll();
                stage.keyTyped('n');
                assertNull(list(stage).selectedItem(), "a name typed replaces the folder selection");
                stage.setKeyboardFocus(button(stage, "file-accept"));
                key(stage, Keys.ENTER);
                await(stage, () -> !picker.isOpen());
                assertEquals(directory.resolve("n.board2"), result.get());
            }
        });
    }

    private UiFileDialog.Options options(UiFileDialog.Mode mode, String key) {
        return new UiFileDialog.Options(mode == UiFileDialog.Mode.OPEN ? "Open board" : "Save board", mode, key,
              directory, "", new UiFileDialog.Filter("Boards (*.board, *.board2)", "board2", "board"));
    }

    private static TextField location(Stage stage) {
        return stage.getRoot().findActor("file-location");
    }

    private static TextField name(Stage stage) {
        return stage.getRoot().findActor("file-name");
    }

    private static UiButton button(Stage stage, String name) {
        return stage.getRoot().findActor(name);
    }

    private static UiVirtualList<?> list(Stage stage) {
        return stage.getRoot().findActor("file-entries");
    }

    private static void key(Stage stage, int key) {
        stage.keyDown(key);
        stage.keyUp(key);
    }

    /** Tab as a keyboard sends it: the key, and the character a field must not take. */
    private static void tab(Stage stage) {
        stage.keyDown(Keys.TAB);
        stage.keyTyped('\t');
        stage.keyUp(Keys.TAB);
    }

    private static void clickFirstEntry(Stage stage) {
        UiVirtualList<?> list = list(stage);
        click(stage, list, 30, list.getHeight() - list.rowHeight() / 2);
    }

    private static void doubleClickFirstEntry(Stage stage) {
        clickFirstEntry(stage);
        clickFirstEntry(stage);
    }

    private static void click(Stage stage, Actor actor, float x, float y) {
        Vector2 point = stage.stageToScreenCoordinates(actor.localToStageCoordinates(new Vector2(x, y)));
        assertTrue(stage.touchDown((int) point.x, (int) point.y, 0, Buttons.LEFT));
        stage.touchUp((int) point.x, (int) point.y, 0, Buttons.LEFT);
    }

    /** Waits until the dialog has listed its folder, or answered a file it was given, and takes Open again. */
    private static void listed(Stage stage) throws InterruptedException {
        await(stage, () -> !button(stage, "file-accept").isDisabled());
    }

    private static void await(Stage stage, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        do {
            stage.act(.016f);
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        fail("The dialog did not complete its filesystem operation");
    }

    /** The standard preference contract in memory, so the player's saved folders stay as they are. */
    private static final class MemoryPreferences extends AbstractPreferences {
        private final Map<String, String> values = new HashMap<>();

        MemoryPreferences() {
            super(null, "");
        }

        @Override protected void putSpi(String key, String value) { values.put(key, value); }
        @Override protected String getSpi(String key) { return values.get(key); }
        @Override protected void removeSpi(String key) { values.remove(key); }
        @Override protected void removeNodeSpi() { values.clear(); }
        @Override protected String[] keysSpi() { return values.keySet().toArray(String[]::new); }
        @Override protected String[] childrenNamesSpi() { return new String[0]; }
        @Override protected AbstractPreferences childSpi(String name) { throw new UnsupportedOperationException(); }
        @Override protected void syncSpi() { }
        @Override protected void flushSpi() { }
    }
}
