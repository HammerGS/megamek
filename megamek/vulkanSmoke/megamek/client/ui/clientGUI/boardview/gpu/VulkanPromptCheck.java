/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.CRC32C;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.ClearRows;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogAnswer;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogField;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogKind;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRequest;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRow;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.FieldKind;

/** Answer nested Swing requests over a settled unit. Each readback also verifies the underlying IDs and depth. */
record VulkanPromptCheck(VulkanUiCheck frames, GpuBoardSource source) {
    void verify(Path output, Runnable blockedPick) throws IOException {
        source.dialogSupport(VulkanPrompt::supports);
        var missing = new DialogField("Mode", FieldKind.CHOICE, List.of(), 0, 0, "");
        if (await(post(form(List.of(missing)))) != null || source.dialog() != null) {
            throw new AssertionError("Choice without options did not return to Swing");
        }
        input();
        forms();

        var choice = ask(new DialogRequest(0, DialogKind.CHOICE, "Deployment", "Choose a level", false,
              List.of("Select", "Cancel"), 0, 1, List.of(new DialogRow("Ground", "", null, true),
                    new DialogRow("First floor", "", null, false), new DialogRow("Roof", "", null, true)),
              List.of(0), "", false, null, null, null, List.of()));
        var outer = source.dialog();
        prompt();
        var first = frames.draw();
        if (frames.clean().equals(first)) { throw new AssertionError("Choice was invisible"); }
        VulkanBoardPreview.save(first, output);
        long original = color(first);
        blockedPick.run();

        var message = ask(new DialogRequest(0, DialogKind.MESSAGE, "Confirm", "End deployment?", false,
              List.of("Yes", "No"), -1, -1, List.of(), List.of(), "Remember my choice", false,
              null, null, null, List.of()));
        var inner = source.dialog();
        var modal = prompt();
        long unchecked = color(frames.draw());
        if (unchecked == original) { throw new AssertionError("Nested request did not replace the choice"); }
        modal.key(GLFW_KEY_ENTER);
        if (published() != inner) { throw new AssertionError("Enter accepted a prompt without a default"); }
        modal.key(GLFW_KEY_SPACE);
        modal = prompt();
        if (unchecked == color(frames.draw())) { throw new AssertionError("Checkbox did not change"); }
        modal.key(GLFW_KEY_ESCAPE);
        var closed = await(message);
        if (closed.button() != -1 || !closed.checked() || choice.isDone() || source.dialog() != outer) {
            throw new AssertionError("Escape lost the checkbox or the underlying request " + closed);
        }

        modal = prompt();
        if (color(frames.draw()) != original) { throw new AssertionError("Underlying choice was not restored"); }
        modal.key(GLFW_KEY_DOWN);
        prompt().key(GLFW_KEY_ENTER);
        var answer = await(choice);
        if (answer.button() != 0 || !answer.selected().equals(List.of(2))) {
            throw new AssertionError("Expected the next enabled choice " + answer);
        }
        // At high UI scale, click the rendered primary button, independent of the measured font or layout.
        var confirm = ask(new DialogRequest(0, DialogKind.MESSAGE, "Next phase", "Continue?", false,
              List.of("Continue", "Cancel"), 0, 1, List.of(), List.of(), "", false, null, null, null, List.of()));
        modal = frames.view().ui().prompt(source, 1.5f);
        var scaled = frames.draw();
        int width = frames.view().target().width(), height = frames.view().target().height();
        int x = width / 2 - 32;
        int y = height / 2;
        while (y < height) {
            int p = (y * width + x) * 4;
            if ((scaled.get(p + 1) & 255) > 200 && (scaled.get(p) & 255) < 150) { break; }
            y++;
        }
        if (y == height) { throw new AssertionError("Missing primary button"); }
        modal.click(x, y + 3);
        if (await(confirm).button() != 0) { throw new AssertionError("Wrong button at 1.5x"); }
        multi();
        if (frames.view().ui().prompt(source, 1) != null || !frames.clean().equals(frames.draw())) {
            throw new AssertionError("Prompt lingered over the settled unit");
        }
        System.out.println("Verified nested Swing prompts, checkbox, disabled row and exact board restoration");
    }

    private void input() throws IOException {
        var number = ask(new DialogRequest(0, DialogKind.INPUT, "Elevation", "Enter a level", false,
              List.of("Select", "Cancel"), 0, 1, List.of(), List.of(), "", false, "2", -2, 3, List.of()));
        var shown = source.dialog();
        var modal = prompt();
        long original = color(frames.draw());
        modal.key(GLFW_KEY_RIGHT);
        modal.type("4");
        if (colorAfterUpdate() == original) { throw new AssertionError("Numeric edit was invisible"); }
        modal.key(GLFW_KEY_ENTER);
        var target = frames.view().target();
        modal.click(target.width() / 2 - 32, target.height() / 2 + 45);
        if (published() != shown) { throw new AssertionError("Accepted 24 above the maximum"); }
        for (String value : List.of("-", "-3", "2147483648")) {
            modal.key(GLFW_KEY_A, GLFW_MOD_CONTROL, 0);
            modal.type(value);
            modal.key(GLFW_KEY_KP_ENTER);
            if (published() != shown) { throw new AssertionError("Accepted invalid number " + value); }
        }
        modal.key(GLFW_KEY_A, GLFW_MOD_CONTROL, 0);
        modal.type("-x2");
        if (colorAfterUpdate() == original) { throw new AssertionError("Lost corrected number"); }
        modal.key(GLFW_KEY_ENTER);
        var answer = await(number);
        if (answer.button() != 0 || !"-2".equals(answer.text())) {
            throw new AssertionError("Expected the minimum legal level " + answer);
        }

        var name = ask(new DialogRequest(0, DialogKind.INPUT, "Name", "Edit the name", false,
              List.of("OK", "Cancel"), 0, 1, List.of(), List.of(), "", false, "Selected", null, null, List.of()));
        modal = prompt();
        // Paste replaces the initial selection. Navigate over a combined character and delete a full surrogate pair.
        modal.type("Ár\tvíz\n " + Character.toString(0x1f30d) + "e\u0301");
        modal.key(GLFW_KEY_LEFT);
        modal.key(GLFW_KEY_BACKSPACE);
        modal.key(GLFW_KEY_END);
        modal.key(GLFW_KEY_BACKSPACE);
        modal.type("東京!");
        modal.key(GLFW_KEY_LEFT, GLFW_MOD_SHIFT, 0);
        modal.key(GLFW_KEY_DELETE);
        colorAfterUpdate();
        modal.key(GLFW_KEY_ENTER);
        modal.type("stale");
        answer = await(name);
        if (!"Árvíz 東京".equals(answer.text())) { throw new AssertionError("Unicode edit lost text " + answer); }

        var cancel = ask(new DialogRequest(0, DialogKind.INPUT, "Note", "", false,
              List.of("OK", "Cancel"), 0, 1, List.of(), List.of(), "", false, null, null, null, List.of()));
        modal = prompt();
        modal.type("Long note ".repeat(100));
        long end = colorAfterUpdate();
        modal.key(GLFW_KEY_HOME);
        if (end == colorAfterUpdate()) { throw new AssertionError("Long input did not scroll with the caret"); }
        modal.key(GLFW_KEY_ESCAPE);
        answer = await(cancel);
        if (answer.button() != 1 || answer.text() != null) { throw new AssertionError("Escape submitted text"); }
        System.out.println("Verified Vulkan prompt text, bounded integers, Unicode editing and cancellation");
    }

    private static DialogRequest form(List<DialogField> fields) {
        return new DialogRequest(0, DialogKind.FORM, "Properties", "", false, List.of("Apply", "Cancel"), 0, 1,
              List.of(), List.of(), "", false, null, null, null, fields);
    }

    private void forms() throws IOException {
        // Victory hex properties mix numbers, text and switches. Invalid numbers block only confirmation.
        var score = new DialogField("Score", FieldKind.INTEGER, List.of(), -3, 10, "0");
        var note = new DialogField("Note", FieldKind.TEXT, List.of(), 0, 0, "Old");
        var mode = new DialogField("Mode", FieldKind.CHOICE, List.of("Any", "All"), 0, 0, "missing");
        var shared = new DialogField("Shared", FieldKind.CHECKBOX, List.of(), 0, 0, "true");
        var properties = ask(form(List.of(mode, score, note, shared)));
        var dialog = source.dialog();
        var modal = prompt();
        modal.type("11");
        modal.key(GLFW_KEY_TAB);
        modal.type("Flank 東");
        modal.key(GLFW_KEY_ENTER);
        if (published() != dialog) { throw new AssertionError("Confirmed an invalid unfocused field"); }
        modal.key(GLFW_KEY_TAB, GLFW_MOD_SHIFT, 0);
        modal.type("-3");
        modal.key(GLFW_KEY_UP);
        long original = colorAfterUpdate();
        modal.key(GLFW_KEY_SPACE);
        modal.key(GLFW_KEY_DOWN);
        if (colorAfterUpdate() == original) { throw new AssertionError("Choice menu was invisible"); }
        modal.key(GLFW_KEY_ESCAPE);
        if (published() != dialog || colorAfterUpdate() != original) {
            throw new AssertionError("Escape did not restore the form");
        }
        modal.key(GLFW_KEY_UP);
        modal.key(GLFW_KEY_SPACE);
        modal.key(GLFW_KEY_KP_ENTER);
        var answer = await(properties);
        if (answer.button() != 0 || !answer.selected().isEmpty() || answer.text() != null
              || !answer.values().equals(List.of("Any", "-3", "Flank 東", "false"))) {
            throw new AssertionError("Incorrect ordered form values " + answer);
        }

        // A live checkbox returns even an unfinished number to the caller for its next form.
        var toggle = new DialogField("Enabled", FieldKind.CHECKBOX, List.of(), 0, 0, "false", true);
        var live = ask(form(List.of(score, toggle)));
        modal = prompt();
        modal.type("-");
        modal.key(GLFW_KEY_TAB);
        modal.key(GLFW_KEY_SPACE);
        answer = await(live);
        if (answer.button() != DialogAnswer.CHANGED || !answer.values().equals(List.of("-", "true"))) {
            throw new AssertionError("Lost a partial edit on live change " + answer);
        }

        // Infantry declarations rebuild on an actual crew change. Select the second option by mouse.
        var crew = new DialogField("Crew", FieldKind.CHOICE, List.of("1", "2"), 0, 0, "1", true);
        live = ask(form(List.of(shared, crew)));
        dialog = source.dialog();
        var view = frames.view();
        int x = view.target().width() / 2, y = view.target().height() / 2;
        float scale = Math.min(1, Math.min(x / 330f, y / 135f));
        modal = view.ui().prompt(source, scale);
        modal.click(x, y - Math.round(31 * scale));
        modal.click(x, y + Math.round(11 * scale));
        modal.key(GLFW_KEY_ENTER);
        if (published() != dialog) { throw new AssertionError("Rebuilt on an unchanged choice"); }
        modal.key(GLFW_KEY_SPACE);
        view.ui().prompt(source, scale);
        modal.click(x, y + Math.round(13 * scale));
        answer = await(live);
        if (answer.button() != DialogAnswer.CHANGED || !answer.values().equals(List.of("false", "2"))) {
            throw new AssertionError("Live selection failed " + answer);
        }

        var password = new DialogField("Password", FieldKind.PASSWORD, List.of(), 0, 0, "abcd");
        var command = ask(form(List.of(password)));
        modal = prompt();
        modal.key(GLFW_KEY_RIGHT);
        long masked = colorAfterUpdate();
        modal.key(GLFW_KEY_A, GLFW_MOD_CONTROL, 0);
        modal.type("W東XY");
        if (masked != colorAfterUpdate()) { throw new AssertionError("Password displayed raw characters"); }
        modal.key(GLFW_KEY_ENTER);
        if (!await(command).values().equals(List.of("W東XY"))) { throw new AssertionError("Lost password edit"); }

        var many = new ArrayList<DialogField>();
        for (int i = 0; i < 128; i++) {
            many.add(new DialogField("Unit " + i, FieldKind.CHECKBOX, List.of(), 0, 0, "false"));
        }
        var units = ask(form(many));
        modal = prompt();
        long top = color(frames.draw());
        modal.key(GLFW_KEY_TAB, GLFW_MOD_SHIFT, 0);
        modal.key(GLFW_KEY_SPACE);
        long bottom = colorAfterUpdate();
        modal.scroll(Integer.MAX_VALUE);
        if (top == bottom || bottom != colorAfterUpdate()) { throw new AssertionError("Lost last field focus"); }
        modal.scroll(Integer.MIN_VALUE);
        if (bottom == colorAfterUpdate()) { throw new AssertionError("Could not scroll back through a form"); }
        modal.key(GLFW_KEY_ESCAPE);
        answer = await(units);
        if (answer.button() != 1 || !answer.values().isEmpty()) { throw new AssertionError("Cancel returned values"); }
        System.out.println("Verified Vulkan forms, live changes, masking, focus, scrolling and cancellation");
    }

    private void multi() throws IOException {
        var rows = new ArrayList<>(List.of(new DialogRow("Alpha", "", null, true),
              new DialogRow("Beta", "", null, false), new DialogRow("Gamma", "", null, true),
              new DialogRow("Delta", "", null, true)));
        var clear = new ClearRows("Clear Alpha", "", List.of(-1, 0, 9));
        var choice = ask(new DialogRequest(0, DialogKind.MULTI, "Launch", "", false,
              List.of("Launch", "Cancel"), 0, 1, rows, List.of(3, 1, 3), "", false, null, null, 2, List.of(), null,
              clear));
        var view = frames.view();
        int x = view.target().width() / 2, y = view.target().height() / 2;
        // Keep all four single-line rows on screen, even in the small comparison target.
        float scale = Math.min(1, Math.min(x / 300f, y / 160f));
        var modal = view.ui().prompt(source, scale);
        modal.key(GLFW_KEY_HOME);
        modal.key(GLFW_KEY_SPACE);
        view.ui().prompt(source, scale);
        long full = color(frames.draw());
        int thirdRow = y - Math.round(20 * scale), actions = y + Math.round(40 * scale);
        modal.click(x, thirdRow);
        modal.click(x - Math.round(170 * scale), actions);
        view.ui().prompt(source, scale);
        if (full != color(frames.draw())) { throw new AssertionError("Selection limit allowed an extra row"); }
        modal.click(x + Math.round(170 * scale), actions);
        modal.click(x, thirdRow);
        modal.key(GLFW_KEY_ENTER);
        var answer = await(choice);
        if (answer.button() != 0 || !answer.selected().equals(List.of(2, 3))) {
            throw new AssertionError("Expected Delta plus Gamma after clearing Alpha " + answer);
        }

        var cancel = ask(new DialogRequest(0, DialogKind.MULTI, "Ejection", "", false,
              List.of("Apply", "Cancel"), 0, 1, rows, List.of(), "Remember", false, null, null, null, List.of()));
        modal = prompt();
        modal.key(GLFW_KEY_SPACE);
        modal.key(GLFW_KEY_TAB);
        modal.key(GLFW_KEY_SPACE);
        modal.key(GLFW_KEY_ESCAPE);
        answer = await(cancel);
        if (answer.button() != 1 || !answer.selected().isEmpty() || !answer.checked()) {
            throw new AssertionError("Cancel retained selected rows or lost the checkbox " + answer);
        }

        for (int i = rows.size(); i < 128; i++) { rows.add(new DialogRow("Unit " + i, "Details", null, true)); }
        var pods = ask(new DialogRequest(0, DialogKind.MULTI, "Pods", "Choose any", false,
              List.of("OK"), 0, 0, rows, List.of(), "", false, null, null, null, List.of()));
        modal = prompt();
        modal.key(GLFW_KEY_TAB);
        modal.key(GLFW_KEY_SPACE);
        modal.key(GLFW_KEY_TAB);
        modal.key(GLFW_KEY_SPACE);
        modal.key(GLFW_KEY_HOME);
        modal.key(GLFW_KEY_DOWN);
        modal.key(GLFW_KEY_SPACE);
        long start = colorAfterUpdate();
        modal.key(GLFW_KEY_END);
        modal.key(GLFW_KEY_SPACE);
        long end = colorAfterUpdate();
        modal.scroll(Integer.MAX_VALUE);
        if (start == end || end != colorAfterUpdate()) {
            throw new AssertionError("Long list did not stop at its end");
        }
        modal.scroll(Integer.MIN_VALUE);
        if (end == colorAfterUpdate()) { throw new AssertionError("Could not scroll back to the first row"); }
        // A pod dialog has just OK. Escape also confirms its ticks.
        modal.key(GLFW_KEY_ESCAPE);
        answer = await(pods);
        if (answer.button() != 0 || !answer.selected().equals(List.of(2, 127))) {
            throw new AssertionError("Lost multi-selection across pages " + answer);
        }
        System.out.println("Verified Vulkan multi-select limits, clear controls, scrolling and cancellation");
    }

    private long colorAfterUpdate() throws IOException {
        prompt();
        return color(frames.draw());
    }

    private VulkanPrompt prompt() throws IOException {
        var active = frames.view().ui().prompt(source, 1);
        if (active == null) { throw new AssertionError("Pending request has no prompt"); }
        return active;
    }

    private long color(ByteBuffer pixels) {
        var hash = new CRC32C();
        hash.update(pixels.slice(0, frames.view().target().width() * frames.view().target().height() * 4));
        return hash.getValue();
    }

    private FutureTask<DialogAnswer> post(DialogRequest request) {
        var task = new FutureTask<>(() -> source.ask(request));
        SwingUtilities.invokeLater(task);
        return task;
    }

    private FutureTask<DialogAnswer> ask(DialogRequest request) throws IOException {
        var task = post(request);
        var shown = published();
        if (shown == null || shown.kind() != request.kind()) { throw new AssertionError("Missing " + request.kind()); }
        return task;
    }

    /** A queued read runs inside the pending ask's secondary loop, after all earlier input events. */
    private DialogRequest published() throws IOException {
        var read = new FutureTask<>(source::dialog);
        SwingUtilities.invokeLater(read);
        return await(read);
    }

    private static <T> T await(FutureTask<T> task) throws IOException {
        try {
            return task.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IOException("Swing prompt did not complete", failure);
        }
    }
}
