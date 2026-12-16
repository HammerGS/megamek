/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.math.Vector2;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanWindow;

/** Drive real window input across a scene rebuild while the document is still receiving the same drag. */
final class VulkanStrokeCheck {
    private static final Coords A = new Coords(6, 5), B = new Coords(6, 8), C = new Coords(10, 8), D = new Coords(10, 5);
    private final GpuMapSource source;
    private long deadline;
    private int step, waiting;
    private VulkanEditorStroke stroke;

    private VulkanStrokeCheck(GpuMapSource source) { this.source = source; }

    static void verify(String filter, VulkanWindow window, boolean offsets) throws Exception {
        var opening = new FutureTask<>(() -> {
            var editor = new BoardEditorSession();
            editor.open(Board.createEmptyBoard(17, 17), null);
            editor.command(new Command(Action.TOOL, BoardEditorSession.Tool.SCULPT.name()), null);
            return new GpuMapSource(editor.game(), null, editor);
        });
        SwingUtilities.invokeAndWait(opening);
        var source = opening.get();
        try {
            var check = new VulkanStrokeCheck(source);
            var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
            loop.onPresented(check::presented);
            loop.run(filter, offsets, opening, null);
            if (check.step != 6 || check.waiting == 0) { throw new AssertionError("Incomplete editor drag"); }
            System.out.println("Verified continuous sculpt, turns, one undo, Ctrl-drag, interrupted release and "
                  + check.waiting + " frames with the previous terrain visible");
        } finally {
            SwingUtilities.invokeAndWait(source::close);
        }
    }

    private static Vector2 point(VulkanBoardSession view, Coords at) {
        var point = VulkanClientCheck.hexPoint(view, at, false);
        if (point == null) { throw new AssertionError("No visible editor hex at " + at); }
        var size = view.window().metrics();
        return point.set((point.x + .5f) / size.ratioX(), (point.y + .5f) / size.ratioY());
    }

    private void flush() {
        try {
            VulkanUiCheck.onSwing(source::refresh);
        } catch (IOException failed) {
            throw new UncheckedIOException(failed);
        }
    }

    private static void line(BoardScene scene, Coords from, Coords to, int level) {
        for (var at : Coords.intervening(from, to)) {
            if (scene.tile(at).elevation() != level) { throw new AssertionError("Wrong sculpt level at " + at); }
        }
    }

    private void presented(VulkanBoardSession view, BoardSource.Frame frame) {
        var input = view.input();
        var scene = view.board().picking().scene();
        if (frame.scene().tiles() != scene.tiles() || view.board().scene().tiles() != scene.tiles()) {
            throw new AssertionError("Presented input, picking and terrain disagree");
        }
        if (step != 0 && System.nanoTime() > deadline) { throw new AssertionError("Stalled at drag step " + step); }
        switch (step) {
            case 0 -> {
                deadline = System.nanoTime() + 30_000_000_000L;
                VulkanClientCheck.beginDrag(view, A, B);
                stroke = input.stroke();
                if (stroke == null) { throw new AssertionError("Press did not begin sculpting"); }
                flush();
                step++;
            }
            case 1 -> {
                // The first publication must permit another input sample before its replacement is installed.
                line(scene, A, B, 0);
                waiting++;
                var p = point(view, C);
                input.move(p.x, p.y);
                flush();
                step++;
            }
            case 2 -> {
                if (input.stroke() != stroke) { throw new AssertionError("Install broke the held drag"); }
                if (scene.tile(A).elevation() == 0) { waiting++; return; }
                line(scene, A, B, 1);
                // A release can be the only event containing the final cursor position.
                VulkanClientCheck.endDrag(view, point(view, D));
                if (input.stroke() != null) { throw new AssertionError("Release left a stroke active"); }
                flush();
                step++;
            }
            case 3 -> {
                if (scene.tile(D).elevation() == 0) { return; }
                line(scene, A, B, 1);
                line(scene, B, C, 1);
                line(scene, C, D, 1);
                source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
                flush();
                step++;
            }
            case 4 -> {
                if (scene.tile(A).elevation() != 0) { return; }
                line(scene, A, B, 0);
                line(scene, B, C, 0);
                line(scene, C, D, 0);
                var start = point(view, A);
                var end = point(view, B);
                input.button(start.x, start.y, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, GLFW_MOD_CONTROL);
                input.move(end.x, end.y);
                input.block(true);
                input.block(false);
                VulkanClientCheck.endDrag(view, end);
                if (input.stroke() != null) { throw new AssertionError("Interrupted drag still active"); }
                flush();
                step++;
            }
            case 5 -> {
                if (scene.tile(A).elevation() == 0) { return; }
                line(scene, A, B, -1);
                source.close();
                flush();
                step++;
            }
            default -> throw new AssertionError("Presented after close");
        }
    }
}
