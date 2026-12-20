/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.clientGUI.RecentBoardList;
import megamek.client.ui.toolkit.UiFileDialog;
import megamek.common.board.Board;
import megamek.common.board.BoardFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GpuEditorFilesTest {
    @TempDir Path directory;

    @Test void openSavesDirtyBoardBeforeChoosingAnotherAndRecordsSuccessfulFiles() throws Exception {
        edt(() -> {
            try (var recent = mockStatic(RecentBoardList.class)) {
                var session = new BoardEditorSession();
                session.board().addTag("unsaved change");
                var files = new GpuEditorFiles(session);
                assertTrue(files.command(new Command(Action.OPEN)));
                assertNull(files.prompt().file());
                assertEquals(3, files.prompt().answers().size());
                files.answer(files.prompt(), null, 0); // Save first.
                assertEquals(UiFileDialog.Mode.SAVE, files.prompt().file().mode());
                Path saved = directory.resolve("saved.board2");
                files.answer(files.prompt(), saved, -1);
                assertTrue(Files.exists(saved));
                assertTrue(BoardFile.read(saved).getTags().contains("unsaved change"));
                assertFalse(session.dirty());
                assertEquals(UiFileDialog.Mode.OPEN, files.prompt().file().mode());
                Path opened = directory.resolve("opened.board2");
                BoardFile.save(Board.createEmptyBoard(3, 4), opened);
                files.answer(files.prompt(), opened, -1);
                assertNull(files.prompt());
                assertEquals(opened, session.path());
                assertEquals(3, session.board().getWidth());
                recent.verify(() -> RecentBoardList.addBoard(saved.toAbsolutePath().normalize().toString()));
                recent.verify(() -> RecentBoardList.addBoard(opened.toAbsolutePath().normalize().toString()));
            }
        });
    }

    @Test void cancelAtEitherPromptPreservesDirtyDocumentAndFailedSaveDoesNotOpen() throws Exception {
        edt(() -> {
            try (var recent = mockStatic(RecentBoardList.class)) {
                var session = new BoardEditorSession();
                session.board().addTag("keep me");
                var original = session.board();
                var files = new GpuEditorFiles(session);
                files.command(new Command(Action.OPEN));
                files.answer(files.prompt(), null, -1);
                assertNull(files.prompt());
                assertTrue(session.dirty());
                files.command(new Command(Action.OPEN));
                files.answer(files.prompt(), null, 0);
                files.answer(files.prompt(), null, -1); // Cancel Save As.
                assertNull(files.prompt());
                files.command(new Command(Action.OPEN));
                files.answer(files.prompt(), null, 0);
                files.answer(files.prompt(), directory.resolve("missing/failure.board2"), -1);
                assertNotNull(files.prompt());
                assertNull(files.prompt().file(), "A save failure is an in-scene error, never an Open picker");
                assertSame(original, session.board());
                assertTrue(session.dirty());
                assertNull(session.path());
                recent.verifyNoInteractions();
            }
        });
    }

    @Test void unreadableOpenAndStaleRepliesCannotReplaceTheDocument() throws Exception {
        edt(() -> {
            try (var recent = mockStatic(RecentBoardList.class)) {
                var session = new BoardEditorSession();
                var files = new GpuEditorFiles(session);
                var original = session.board();
                files.command(new Command(Action.OPEN));
                var stale = files.prompt();
                files.answer(stale, directory.resolve("missing.board2"), -1);
                assertSame(original, session.board());
                assertNull(files.prompt().file());
                files.answer(files.prompt(), null, 0);
                files.command(new Command(Action.OPEN));
                var current = files.prompt();
                files.answer(stale, directory.resolve("missing.board2"), -1);
                assertSame(current, files.prompt());
                session.open(Board.createEmptyBoard(2, 2), null);
                files.answer(current, directory.resolve("missing.board2"), -1);
                assertNull(files.prompt());
                assertEquals(2, session.board().getWidth());
                recent.verifyNoInteractions();
            }
        });
    }

    @Test void startScreenOpenReturnsOnlyOnCancelOrDismissedError() throws Exception {
        edt(() -> {
            try (var recent = mockStatic(RecentBoardList.class)) {
                var editor = new BoardEditorSession();
                var files = new GpuEditorFiles(editor);
                int[] returns = { 0 };
                files.openInitialBoard(() -> returns[0]++);
                assertEquals(UiFileDialog.Mode.OPEN, files.prompt().file().mode());
                files.answer(files.prompt(), null, -1);
                assertEquals(1, returns[0]);
                files.openInitialBoard(() -> returns[0]++);
                files.answer(files.prompt(), directory.resolve("missing.board2"), -1);
                assertEquals(1, returns[0]);
                assertEquals(1, files.prompt().answers().size());
                files.answer(files.prompt(), null, 0);
                assertEquals(2, returns[0]);
                Path selected = directory.resolve("opened.board2");
                BoardFile.save(Board.createEmptyBoard(4, 5), selected);
                files.openInitialBoard(() -> returns[0]++);
                files.answer(files.prompt(), selected, -1);
                assertNull(files.prompt());
                assertEquals(2, returns[0]);
                assertEquals(selected, editor.path());
                recent.verify(() -> RecentBoardList.addBoard(selected.toAbsolutePath().normalize().toString()));
            }
        });
    }

    @Test void closeWaitsForSuccessfulSaveAndIgnoresDuplicateRequests() throws Exception {
        edt(() -> {
            try (var recent = mockStatic(RecentBoardList.class)) {
                var editor = new BoardEditorSession();
                var files = new GpuEditorFiles(editor);
                editor.board().addTag("retain through failed save");
                int[] closed = { 0 };
                Runnable close = () -> closed[0]++;
                files.closeEditor(close);
                files.answer(files.prompt(), null, -1);
                assertNull(files.prompt());
                files.closeEditor(close);
                files.answer(files.prompt(), null, 0);
                var picker = files.prompt();
                files.closeEditor(close);
                assertSame(picker, files.prompt());
                files.answer(picker, null, -1);
                assertNull(files.prompt());
                files.closeEditor(close);
                files.answer(files.prompt(), null, 0);
                files.answer(files.prompt(), directory.resolve("missing/failed.board2"), -1);
                assertEquals(1, files.prompt().answers().size());
                files.answer(files.prompt(), null, 0);
                assertEquals(0, closed[0]);
                assertTrue(editor.dirty());
                recent.verifyNoInteractions();
                files.closeEditor(close);
                files.answer(files.prompt(), null, 0);
                Path saved = directory.resolve("close.board2");
                files.answer(files.prompt(), saved, -1);
                assertTrue(BoardFile.read(saved).getTags().contains("retain through failed save"));
                assertEquals(1, closed[0]);
                assertNull(files.prompt());
            }
        });
    }

    @Test void newAndRandomKeepTheDocumentUntilConfirmed() throws Exception {
        edt(() -> {
            var editor = new BoardEditorSession();
            var files = new GpuEditorFiles(editor);
            var original = editor.board();
            original.addTag("keep");
            var blank = new Command(Action.NEW, "4x5");
            var random = new Command(Action.NEW, "random", "12x14");
            assertTrue(files.command(blank));
            files.answer(files.prompt(), null, -1);
            assertSame(original, editor.board());
            assertTrue(files.command(random));
            files.answer(files.prompt(), null, 1); // Discard, then cancel the random settings.
            assertEquals(12, files.prompt().random().boardWidth());
            assertEquals(14, files.prompt().random().boardHeight());
            assertThrows(java.io.IOException.class, () -> files.prompt().random().applyAndSave(directory.toFile()));
            files.answer(files.prompt(), null, -1);
            assertSame(original, editor.board());
            assertTrue(editor.dirty());
            files.command(blank);
            files.answer(files.prompt(), null, 1);
            assertEquals(4, editor.board().getWidth());
            assertEquals(5, editor.board().getHeight());
            assertFalse(editor.dirty());
            files.command(random);
            assertTrue(files.prompt().random().apply());
            files.answer(files.prompt(), null, 0);
            assertNull(files.prompt());
            assertEquals(12, editor.board().getWidth());
            assertEquals(14, editor.board().getHeight());
            assertFalse(editor.dirty());
        });
    }

    /**
     * Save asks where for a document that has no file and then writes that file without asking; Save As always asks,
     * starting from the current file, and cancelling it keeps the document's file. Ctrl+S saves the current file.
     */
    @Test void saveNamesANewDocumentOnceAndSaveAsAndCtrlSFollowTheCurrentFile() throws Exception {
        edt(() -> {
            try (var recent = mockStatic(RecentBoardList.class)) {
                var editor = new BoardEditorSession();
                editor.board().addTag("first save");
                try (var source = new GpuMapSource(editor.game(), null, editor)) {
                    long generation = source.takeFrame().boardGeneration();
                    source.editorCommand(new Command(Action.SAVE), generation);
                    assertEquals(UiFileDialog.Mode.SAVE, source.editorFilePrompt().file().mode());
                    Path saved = directory.resolve("first.board2");
                    source.answerEditorFile(source.editorFilePrompt(), saved, -1);
                    assertEquals(saved, editor.path());
                    assertFalse(editor.dirty());
                    assertTrue(BoardFile.read(saved).getTags().contains("first save"));

                    editor.board().addTag("saved again");
                    source.editorCommand(new Command(Action.SAVE), generation);
                    assertNull(source.editorFilePrompt(), "A document with a file saves without a picker");
                    assertFalse(editor.dirty());
                    assertTrue(BoardFile.read(saved).getTags().contains("saved again"));

                    source.editorCommand(new Command(Action.SAVE_AS), generation);
                    var saveAs = source.editorFilePrompt().file();
                    assertEquals(List.of(UiFileDialog.Mode.SAVE, directory.toAbsolutePath(), "first.board2"),
                          List.of(saveAs.mode(), saveAs.directory(), saveAs.fileName()), "Save As starts at the file");
                    source.answerEditorFile(source.editorFilePrompt(), null, -1);
                    assertNull(source.editorFilePrompt());
                    assertEquals(saved, editor.path(), "Cancel keeps the document's file");
                    source.editorCommand(new Command(Action.SAVE_AS), generation);
                    Path copy = directory.resolve("copy.board2");
                    source.answerEditorFile(source.editorFilePrompt(), copy, -1);
                    assertEquals(copy, editor.path());

                    editor.board().addTag("keyboard save");
                    source.key(KeyEvent.VK_S, true, InputEvent.CTRL_DOWN_MASK);
                    assertNull(source.editorFilePrompt());
                    assertFalse(editor.dirty());
                    assertTrue(BoardFile.read(copy).getTags().contains("keyboard save"));
                    assertFalse(BoardFile.read(saved).getTags().contains("keyboard save"));
                }
            }
        });
    }

    private static void edt(Checked action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> { action.run(); return null; });
        SwingUtilities.invokeAndWait(task);
        task.get();
    }
    @FunctionalInterface private interface Checked { void run() throws Exception; }
}
