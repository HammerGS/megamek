/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.toolkit.UiHexSides;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.SplitPane;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.math.Vector2;
import org.megamek.render.vulkan.VulkanWindow;

/** Drive real window input across a scene rebuild while the document is still receiving the same drag. */
final class VulkanStrokeCheck {
    private static final Coords A = new Coords(6, 5), B = new Coords(6, 8), C = new Coords(10, 8), D = new Coords(10, 5);
    private static final Coords HOUSE = new Coords(8, 8);
    private final GpuMapSource source;
    private long deadline;
    private int step, waiting;
    private VulkanEditorStroke stroke;
    private VulkanScene.Picking original;
    private String building;
    private int moves;

    private VulkanStrokeCheck(GpuMapSource source) { this.source = source; }

    static void verify(String filter, VulkanWindow window, boolean offsets) throws Exception {
        var opening = new FutureTask<>(() -> {
            var editor = new BoardEditorSession();
            editor.open(Board.createEmptyBoard(17, 17), null);
            editor.command(new Command(Action.ASSET, "buildings/debug/debug-authored"), null);
            editor.pointer(HOUSE, 0, 0, false);
            editor.finishStroke();
            var id = editor.board().getHex(HOUSE).getDecorations().getFirst().id();
            editor.command(new Command(Action.SELECT_AT, HOUSE.getX() + "," + HOUSE.getY(), id), null);
            return new GpuMapSource(editor.game(), null, editor);
        });
        SwingUtilities.invokeAndWait(opening);
        var source = opening.get();
        try {
            var check = new VulkanStrokeCheck(source);
            var loop = new VulkanBoardLoop(window, -1, System.nanoTime());
            loop.onPresented(check::presented);
            loop.run(filter, offsets, opening, null);
            if (check.step != 8 || check.waiting == 0) { throw new AssertionError("Incomplete editor drag"); }
            System.out.println("Verified authored building drag and release, continuous sculpt, turns, one undo, "
                  + "Ctrl-drag, interrupted release and " + check.waiting + " frames with the previous terrain visible");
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
        if (deadline == 0) { deadline = System.nanoTime() + 30_000_000_000L; }
        if (System.nanoTime() > deadline) { throw new AssertionError("Stalled at drag step " + step); }
        switch (step) {
            case 0 -> {
                var picking = view.board().picking();
                if (original == null) {
                    original = picking;
                    building = source.editorState().object();
                    source.editorPointer(HOUSE, 0, 0, false, building, frame.boardGeneration());
                } else {
                    if (original != picking) { throw new AssertionError("Rebuilt the terrain during an authored drag"); }
                    checkPose(picking, true);
                }
                if (moves < 20) {
                    source.editorPointer(HOUSE, ++moves / 100.0, 0, true, building, frame.boardGeneration());
                } else {
                    // No new position on release. The last preview still needs a real terrain installation.
                    source.endEditorStroke();
                    step++;
                }
                flush();
            }
            case 1 -> {
                if (original == view.board().picking()) { return; }
                checkPose(view.board().picking(), false);
                original = null;
                source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
                source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
                source.editorCommand(new Command(Action.TOOL, BoardEditorSession.Tool.SCULPT.name()),
                      frame.boardGeneration());
                flush();
                step++;
            }
            case 2 -> {
                if (view.board().picking().objects().get(building) != null) { return; }
                VulkanClientCheck.beginDrag(view, A, B);
                stroke = input.stroke();
                if (stroke == null) { throw new AssertionError("Press did not begin sculpting"); }
                flush();
                step++;
            }
            case 3 -> {
                // The first publication must permit another input sample before its replacement is installed.
                line(scene, A, B, 0);
                waiting++;
                var p = point(view, C);
                input.move(p.x, p.y);
                flush();
                step++;
            }
            case 4 -> {
                if (input.stroke() != stroke) { throw new AssertionError("Install broke the held drag"); }
                if (scene.tile(A).elevation() == 0) { waiting++; return; }
                line(scene, A, B, 1);
                // A release can be the only event containing the final cursor position.
                VulkanClientCheck.endDrag(view, point(view, D));
                if (input.stroke() != null) { throw new AssertionError("Release left a stroke active"); }
                flush();
                step++;
            }
            case 5 -> {
                if (scene.tile(D).elevation() == 0) { return; }
                line(scene, A, B, 1);
                line(scene, B, C, 1);
                line(scene, C, D, 1);
                source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
                flush();
                step++;
            }
            case 6 -> {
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
            case 7 -> {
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

    private void checkPose(VulkanScene.Picking picking, boolean held) {
        var item = picking.objects().get(building);
        if (held != source.editorAuthoredGesture() || item == null || Math.abs(item.object().x() - moves / 100.0) > 1e-6) {
            throw new AssertionError("Wrong authored pose at drag sample " + moves + ", held=" + held);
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
        show(view, battle, frame);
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
        if (!at.equals(source.editorState().activeBrush().sampledHex())
              || source.editorState().tool() != BoardEditorSession.Tool.PAINT) {
            throw new AssertionError("No brush sample");
        }
        frame = pickerAndRuler(view, battle, frame, at, next);
        frame = edges(view, battle, frame, at);
        wheel(view, battle, start);
        flight(view, start);
        show(view, battle, frame);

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
        System.out.println("Verified wheel undo, brush picker and B drag, ruler without paint, six cliff edges, board and"
              + " panel wheel, free flight keys, focus and drags, marquee cancel, route keys and pan, modal camera and"
              + " loading Escape");
    }

    /** Let the HUD and the input see the same publication, as a presented frame does. */
    private void show(VulkanBoardSession view, VulkanBattleHud battle, BoardSource.Frame frame) {
        battle.prepare(frame, view.units(), GpuBoardClicks.Pick.NONE, false, view.update(1),
              view.window().metrics().framebufferScale(1));
        if (!view.present(source, frame)) { throw new AssertionError("No editor frame"); }
    }

    /** A press with these modifiers, released after letting go of them. */
    private static void click(VulkanBoardSession view, Vector2 at, int modifiers) {
        view.input().button(at.x, at.y, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, modifiers);
        view.input().button(at.x, at.y, GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE, 0);
    }

    private static boolean woods(BoardScene scene, Coords from, Coords to) {
        for (var at : Coords.intervening(from, to)) {
            if (scene.tile(at).cover().woods() > 0) { return true; }
        }
        return false;
    }

    /**
     * A drag begun with B held neither samples nor paints. Alt measures without painting, even when released first,
     * and so does the ruler's second click. The next plain click paints again.
     */
    private BoardSource.Frame pickerAndRuler(VulkanBoardSession view, VulkanBattleHud battle, BoardSource.Frame frame,
          Coords at, Coords next) {
        var input = view.input();
        var window = view.window();
        source.editorCommand(new Command(Action.CHOOSE_BRUSH, "vegetation", "woods-1"), frame.boardGeneration());
        frame = publish();
        var brush = source.editorState().activeBrush();
        input.key(window, GLFW_KEY_B, GLFW_PRESS, 0);
        var end = VulkanClientCheck.beginDrag(view, at, next);
        input.key(window, GLFW_KEY_B, GLFW_RELEASE, 0);
        VulkanClientCheck.endDrag(view, end);
        input.pick(window, view.board(), source, frame);
        frame = publish();
        if (!brush.equals(source.editorState().activeBrush()) || woods(frame.scene(), at, next)) {
            throw new AssertionError("A drag with B held sampled or painted");
        }
        click(view, point(view, at), GLFW_MOD_ALT);
        input.pick(window, view.board(), source, frame);
        frame = publish();
        show(view, battle, frame);
        click(view, point(view, next), 0);
        input.pick(window, view.board(), source, frame);
        frame = publish();
        var ruler = frame.panels().los();
        if (ruler.start() == null || ruler.end() == null || !at.equals(ruler.start().coords())
              || !next.equals(ruler.end().coords()) || woods(frame.scene(), at, next)) {
            throw new AssertionError("Measuring painted or lost an endpoint");
        }
        show(view, battle, frame);
        click(view, point(view, next), 0);
        input.pick(window, view.board(), source, frame);
        frame = publish();
        if (frame.scene().tile(next).cover().woods() == 0) { throw new AssertionError("No paint after measuring"); }
        source.changeRuler(frame.boardGeneration(), RulerModel::clear);
        return publish();
    }

    /** Each side of the inspector's cliff edge control, clicked in turn, marks that side and keeps the others. */
    private BoardSource.Frame edges(VulkanBoardSession view, VulkanBattleHud battle, BoardSource.Frame frame, Coords at) {
        source.editorCommand(new Command(Action.SELECT_AT, at.getX() + "," + at.getY(), ""), frame.boardGeneration());
        source.editorCommand(new Command(Action.ELEVATION, "1"), frame.boardGeneration());
        source.editorCommand(new Command(Action.COMPONENT, "ground"), frame.boardGeneration());
        frame = publish();
        var stage = battle.stage();
        var size = view.window().metrics();
        for (int side = 0; side < 6; side++) {
            show(view, battle, frame);
            UiHexSides sides = stage.getRoot().findActor("editor-edges-cliff_top");
            ScrollPane scroll = stage.getRoot().findActor("editor-inspector-scroll");
            if (sides == null || scroll == null) { throw new AssertionError("No cliff edge control"); }
            var shown = sides.localToAscendantCoordinates(scroll.getActor(), new Vector2());
            scroll.scrollTo(shown.x, shown.y, sides.getWidth(), sides.getHeight(), false, true);
            scroll.updateVisualScroll();
            // Aim at the middle of the visible side. A corner shared by two sides can round to either one
            // at fractional UI scales. Use the same framebuffer pixel for the visibility check and the click.
            double angle = Math.toRadians(side * 60);
            float reach = Math.min(sides.getWidth(), sides.getHeight()) / 3;
            var pixel = sides.localToScreenCoordinates(new Vector2(
                  sides.getWidth() / 2 + reach * (float) Math.sin(angle),
                  sides.getHeight() / 2 + reach * (float) Math.cos(angle)));
            int x = Math.round(pixel.x), y = Math.round(pixel.y);
            var point = stage.screenToStageCoordinates(new Vector2(x, y));
            if (stage.hit(point.x, point.y, true) != sides) {
                throw new AssertionError("Cliff edge " + side + " is not exposed");
            }
            click(view, new Vector2((x + .5f) / size.ratioX(), (y + .5f) / size.ratioY()), 0);
            frame = publish();
            var edge = source.editorState().property("cliff_top");
            if (edge == null || edge.exits() != (2 << side) - 1) {
                throw new AssertionError("Clicking cliff edge " + side + " marked " + (edge == null ? 0 : edge.exits()));
            }
        }
        show(view, battle, frame);
        return frame;
    }

    /** The wheel zooms over the board even while a panel holds the scroll focus, and scrolls a panel under it. */
    private static void wheel(VulkanBoardSession view, VulkanBattleHud battle, Vector2 board) {
        var input = view.input();
        var camera = battle.camera.camera;
        var stage = battle.stage();
        ScrollPane panel = stage.getRoot().findActor("editor-inspector-scroll");
        SplitPane split = stage.getRoot().findActor("editor-split");
        // As if the divider were dragged down: the edit pane keeps less room than its contents need.
        float divider = split.getSplitAmount();
        split.setSplitAmount(split.getMaxSplitAmount());
        split.validate();
        panel.validate();
        if (panel.getMaxY() <= 0) { throw new AssertionError("No scrolling inspector"); }
        panel.setScrollY(0);
        stage.setScrollFocus(panel);
        var pose = camera.combined.val.clone();
        input.scroll(board.x, board.y, 0, -1);
        view.update(1);
        if (Arrays.equals(pose, camera.combined.val)) { throw new AssertionError("The wheel did not zoom the board"); }
        var size = view.window().metrics();
        var centre = stage.stageToScreenCoordinates(panel.localToStageCoordinates(
              new Vector2(panel.getWidth() / 2, panel.getHeight() / 2)));
        pose = camera.combined.val.clone();
        input.scroll((centre.x + .5f) / size.ratioX(), (centre.y + .5f) / size.ratioY(), 0, -1);
        view.update(1);
        if (panel.getScrollY() <= 0 || !Arrays.equals(pose, camera.combined.val)) {
            throw new AssertionError("The wheel over the inspector zoomed or did not scroll it");
        }
        split.setSplitAmount(divider);
    }

    /**
     * In Free Flight a held W flies along the gaze until the window loses the focus. A right drag moves the eye and,
     * begun with Shift, turns it in place, whatever Shift does before the release. The Tactical View ends the flight.
     */
    private static void flight(VulkanBoardSession view, Vector2 from) throws IOException {
        var input = view.input();
        var window = view.window();
        var camera = input.battle().camera;
        camera.setFirstPerson(true);
        var eye = camera.camera.position.cpy();
        input.key(window, GLFW_KEY_W, GLFW_PRESS, 0);
        later(view);
        var flown = camera.camera.position.cpy().sub(eye);
        if (flown.isZero() || flown.nor().dot(camera.camera.direction) < .99f) {
            throw new AssertionError("W did not fly along the gaze");
        }
        input.block(true);
        input.block(false);
        eye.set(camera.camera.position);
        later(view);
        input.key(window, GLFW_KEY_W, GLFW_RELEASE, 0);
        if (!eye.equals(camera.camera.position)) { throw new AssertionError("Held flight outlived the window focus"); }
        for (int modifiers : new int[] { 0, GLFW_MOD_SHIFT }) {
            eye.set(camera.camera.position);
            var gaze = camera.camera.direction.cpy();
            input.button(from.x, from.y, GLFW_MOUSE_BUTTON_RIGHT, GLFW_PRESS, modifiers);
            input.move(from.x + 60, from.y + 20);
            input.button(from.x + 60, from.y + 20, GLFW_MOUSE_BUTTON_RIGHT, GLFW_RELEASE, modifiers ^ GLFW_MOD_SHIFT);
            view.update(1);
            boolean moved = !eye.equals(camera.camera.position);
            boolean turned = !gaze.epsilonEquals(camera.camera.direction, 1e-4f);
            if (moved == (modifiers != 0) || turned != (modifiers != 0)) {
                throw new AssertionError("Right drag with modifiers " + modifiers + " moved " + moved + ", turned " + turned);
            }
        }
        VulkanClientCheck.key(view, GLFW_KEY_T);
        if (camera.firstPerson() || !camera.tactical()) { throw new AssertionError("The Tactical View kept Free Flight"); }
        VulkanClientCheck.key(view, GLFW_KEY_T);
    }

    /** Apply the input a frame's time later, so a held key has time to move the camera. */
    private static void later(VulkanBoardSession view) throws IOException {
        try {
            Thread.sleep(20);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
        view.update(1);
    }
}
