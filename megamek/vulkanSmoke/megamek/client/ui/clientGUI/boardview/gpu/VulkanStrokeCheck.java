/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.widgets.Vector2;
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
                try {
                    controls(view, frame);
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
                source.close();
                flush();
                step++;
            }
            default -> throw new AssertionError("Presented after close");
        }
    }

    private BoardSource.Frame publish() {
        flush();
        return source.takeFrame();
    }

    /** Use the same callbacks again with the native editor HUD attached. */
    private void controls(VulkanBoardSession view, BoardSource.Frame frame) throws IOException {
        var input = view.input();
        var window = view.window();
        input.standalone(false);
        VulkanClientCheck.key(view, GLFW_KEY_ESCAPE);
        input.pick(window, null, null, null);
        if (glfwWindowShouldClose(window.handle())) { throw new AssertionError("Escape closed a loading editor"); }

        var battle = view.ui().battle(view, source, new GpuPlaybackHistory(new UnitPlayback()), null);
        input.battle(battle);
        var size = window.metrics();
        var camera = battle.camera;
        camera.fit(frame.scene());
        battle.prepare(frame, view.units(), GpuBoardClicks.Pick.NONE, false, view.update(1), size.framebufferScale(1));
        if (!view.present(source, frame)) { throw new AssertionError("No editor frame"); }
        var at = new Coords(8, 8);
        var next = new Coords(8, 10);
        var start = point(view, at);
        battle.stage().setKeyboardFocus(battle.stage().getRoot());
        input.key(window, GLFW_KEY_LEFT_CONTROL, GLFW_PRESS, GLFW_MOD_CONTROL);
        for (int i = 0; i < 4; i++) { input.scroll(start.x, start.y, 0, .5); }
        input.key(window, GLFW_KEY_LEFT_CONTROL, GLFW_RELEASE, 0);
        if (battle.stage().getKeyboardFocus() != null) { throw new AssertionError("Wheel kept editor focus"); }
        frame = publish();
        line(frame.scene(), at, at, 2);
        source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
        frame = publish();
        line(frame.scene(), at, at, 0);

        // B belongs to the press, even if the player releases it before the mouse button.
        input.key(window, GLFW_KEY_B, GLFW_PRESS, 0);
        input.button(start.x, start.y, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 0);
        input.key(window, GLFW_KEY_B, GLFW_RELEASE, 0);
        VulkanClientCheck.endDrag(view, start);
        input.pick(window, view.board(), source, frame);
        frame = publish();
        if (!at.equals(source.editorState().activeBrush().sampledHex())) { throw new AssertionError("No brush sample"); }

        source.editorCommand(new Command(Action.TOOL, BoardEditorSession.Tool.SELECT.name()), frame.boardGeneration());
        frame = publish();
        input.pick(window, view.board(), source, frame);
        var selected = source.editorState().selection();
        var end = VulkanClientCheck.beginDrag(view, next, at);
        if (input.stroke() == null || input.stroke().marquee() == null) { throw new AssertionError("No box"); }
        VulkanClientCheck.key(view, GLFW_KEY_ESCAPE);
        VulkanClientCheck.endDrag(view, end);
        input.pick(window, view.board(), source, frame);
        frame = publish();
        if (!selected.equals(source.editorState().selection()) || battle.ui.isModal()) {
            throw new AssertionError("Escape applied a box selection or opened the menu");
        }

        source.editorCommand(new Command(Action.CHOOSE_BRUSH, "road", ""), frame.boardGeneration());
        frame = publish();
        input.pick(window, view.board(), source, frame);
        end = VulkanClientCheck.beginDrag(view, at, next);
        if (input.stroke() == null || !input.stroke().drawingRoute()) { throw new AssertionError("No route"); }
        VulkanClientCheck.key(view, GLFW_KEY_V);
        frame = publish();
        if (!source.editorState().drawsRoutes()) { throw new AssertionError("Erase replaced an unfinished road"); }
        var before = camera.camera.position.cpy();
        end.set((battle.ui.framingLeft() + battle.ui.framingWidth() - 8) / size.ratioX(), start.y);
        input.move(end.x, end.y);
        view.update(1);
        if (before.equals(camera.camera.position)) { throw new AssertionError("Road did not pan at the edge"); }
        VulkanClientCheck.key(view, GLFW_KEY_ESCAPE);
        VulkanClientCheck.endDrag(view, end);
        input.pick(window, view.board(), source, frame);
        frame = publish();
        if (frame.scene().tile(at).roadExits() != 0 || input.stroke() != null) {
            throw new AssertionError("Escape left a road on the board");
        }
        source.editorCommand(new Command(Action.CLEAR_SELECTION), frame.boardGeneration());
        frame = publish();
        battle.prepare(frame, view.units(), GpuBoardClicks.Pick.NONE, false, .05f, size.framebufferScale(1));
        view.present(source, frame);
        VulkanClientCheck.key(view, GLFW_KEY_ESCAPE);
        if (!battle.ui.isModal()) { throw new AssertionError("Menu did not open"); }
        camera.enter(frame.scene());
        float opacity = camera.entranceOpacity();
        view.update(1);
        if (camera.entranceOpacity() <= opacity) { throw new AssertionError("Camera stalled behind a modal"); }
        System.out.println("Verified wheel undo, brush picker, marquee cancel, route keys and pan, modal camera and loading Escape");
    }
}
