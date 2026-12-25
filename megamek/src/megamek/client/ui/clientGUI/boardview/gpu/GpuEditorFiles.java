/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.text;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import megamek.client.lobby.RandomMapForm;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.toolkit.UiFileDialog;
import megamek.common.Configuration;
import megamek.common.board.Board;
import megamek.common.board.BoardDimensions;
import megamek.common.board.BoardFile;
import megamek.common.loaders.MapSettings;

/** EDT-owned document interaction. A random map form is a separate draft until the view accepts it. */
final class GpuEditorFiles {
    record Prompt(UiFileDialog.Options file, String title, String message, List<String> answers, RandomMapForm random) { }

    private final BoardEditorSession editor;
    private volatile Prompt prompt;
    private Board promptedBoard;
    private Consumer<Path> fileAnswer;
    private IntConsumer questionAnswer;
    private MapSettings lastRandom;

    GpuEditorFiles(BoardEditorSession editor) { this.editor = editor; }

    Prompt prompt() { return prompt; }

    void openInitialBoard(Runnable cancelled) {
        if (prompt == null) { chooseOpen(cancelled); }
    }

    void closeEditor(Runnable confirmed) {
        if (prompt == null) { discard(confirmed); }
    }

    boolean command(Command command) {
        if (prompt != null) { return true; }
        if (command.action() != Action.NEW && command.action() != Action.OPEN && command.action() != Action.SAVE
              && command.action() != Action.SAVE_AS && command.action() != Action.SAVE_IMAGE) { return false; }
        editor.finishStroke();
        switch (command.action()) {
            case NEW -> {
                try {
                    BoardDimensions size = BoardEditorSession.newBoardSize(command.value());
                    discard(() -> {
                        if ("random".equals(command.target())) { randomBoard(size); }
                        else { editor.newBlank(size); }
                    });
                } catch (IllegalArgumentException failure) { failed(failure); }
            }
            case OPEN -> discard(() -> {
                if (command.value().isEmpty()) { chooseOpen(() -> { }); }
                else {
                    try { editor.openChosen(Path.of(command.value())); }
                    catch (IOException | RuntimeException failure) { failed(failure); }
                }
            });
            case SAVE, SAVE_AS -> save(command.action() == Action.SAVE_AS, () -> { });
            case SAVE_IMAGE -> {
                Path near = editor.suggestedPath();
                choose(UiFileDialog.Mode.SAVE, text("BoardEditor.saveAsImage"), "board-images", near,
                      near == null ? "" : BoardFile.withoutExtension(near.getFileName().toString()) + ".png",
                      new UiFileDialog.Filter(text("FileDialog.pngFilter"), "png"), file -> {
                          try { editor.saveImage(file); }
                          catch (IOException | RuntimeException failure) { failed(failure); }
                      });
            }
            default -> { }
        }
        return true;
    }

    private void discard(Runnable action) {
        if (!editor.dirty()) { action.run(); return; }
        question(text("BoardEditor.unsavedTitle"), text("BoardEditor.unsavedMessage"),
              List.of(text("FileDialog.save"), text("FileDialog.discard"), text("Cancel")), answer -> {
                  if (answer == 0) { save(false, action); }
                  else if (answer == 1) { action.run(); }
              });
    }

    private void chooseOpen(Runnable cancelled) {
        choose(UiFileDialog.Mode.OPEN, text("CommonMenuBar.fileBoardOpen"), "boards", null, "",
              new UiFileDialog.Filter(text("BoardEditor.openFilter"), "board", "board2"), file -> {
                  if (file == null) { cancelled.run(); return; }
                  try { editor.openChosen(file); }
                  catch (IOException | RuntimeException failure) {
                      question(text("FileDialog.errorTitle"), String.valueOf(failure.getMessage()),
                            List.of(text("Okay")), answer -> cancelled.run());
                  }
              });
    }

    private void randomBoard(BoardDimensions size) {
        var settings = lastRandom == null ? MapSettings.getInstance() : MapSettings.getInstance(lastRandom);
        settings.setBoardSize(size.width(), size.height());
        // Apply and Save applies the form before writing. Only commit the draft once the write succeeded.
        var submitted = new AtomicReference<MapSettings>();
        var form = new RandomMapForm(settings, submitted::set);
        form.advanced(GUIPreferences.getInstance().getBoolean(GUIPreferences.RND_MAP_ADVANCED));
        questionAnswer = answer -> {
            if (answer == 0 && submitted.get() != null) {
                try {
                    editor.newRandom(submitted.get());
                    lastRandom = submitted.get();
                } catch (RuntimeException failure) { failed(failure); }
            }
        };
        promptedBoard = editor.board();
        prompt = new Prompt(null, text("RandomMapDialog.title"), "", List.of(), form);
    }

    private void save(boolean saveAs, Runnable after) {
        List<String> errors = new ArrayList<>();
        Runnable write = () -> {
            if (!saveAs && editor.path() != null) { save(editor.path(), after); return; }
            Path near = editor.suggestedPath();
            choose(UiFileDialog.Mode.SAVE, text("BoardEditor.saveTitle"), "boards", near,
                  near == null ? text("BoardEditor.untitledFile") + BoardFile.EXTENSION : near.getFileName().toString(),
                  new UiFileDialog.Filter(text("BoardEditor.fileFilter"), "board2"), file -> save(file, after));
        };
        if (editor.board().isValid(errors)) { write.run(); }
        else {
            question(text("BoardEditor.invalidBoard.title"), text("BoardEditor.invalidBoard.report")
                  + String.join("\n", errors) + "\n\n" + text("BoardEditor.invalidBoard.saved"),
                  List.of(text("FileDialog.save"), text("Cancel")), answer -> { if (answer == 0) { write.run(); } });
        }
    }

    private void save(Path file, Runnable after) {
        try { editor.saveChosen(file); after.run(); }
        catch (IOException | RuntimeException failure) { failed(failure); }
    }

    private void choose(UiFileDialog.Mode mode, String title, String key, Path near, String name,
          UiFileDialog.Filter filter, Consumer<Path> selected) {
        fileAnswer = path -> {
            if (path != null || mode == UiFileDialog.Mode.OPEN) { selected.accept(path); }
        };
        questionAnswer = null;
        promptedBoard = editor.board();
        prompt = new Prompt(new UiFileDialog.Options(title, mode, key,
              near == null ? Configuration.boardsDir().toPath() : near.toAbsolutePath().getParent(), name, filter), "", "", List.of(), null);
    }

    private void question(String title, String message, List<String> answers, IntConsumer answered) {
        questionAnswer = answered;
        fileAnswer = null;
        promptedBoard = editor.board();
        prompt = new Prompt(null, title, message, answers, null);
    }

    /** A reply is valid only for this exact prompt and document. Cancellation has no document side effects. */
    void answer(Prompt expected, Path file, int answer) {
        if (expected != prompt) { return; }
        Consumer<Path> selected = fileAnswer;
        IntConsumer answered = questionAnswer;
        boolean valid = editor.board() == promptedBoard;
        clear();
        if (!valid) { return; }
        if (selected != null) { selected.accept(file); }
        else if (answered != null) { answered.accept(answer); }
    }

    void clear() { prompt = null; promptedBoard = null; fileAnswer = null; questionAnswer = null; }

    private void failed(Exception failure) {
        question(text("FileDialog.errorTitle"), String.valueOf(failure.getMessage()), List.of(text("Okay")), answer -> { });
    }

}
