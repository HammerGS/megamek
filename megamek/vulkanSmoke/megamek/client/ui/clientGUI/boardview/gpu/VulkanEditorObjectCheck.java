/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.awt.event.InputEvent;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.boardeditor.BoardEditorSession.Selection;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Paint through the real editor session, select the installed mesh, move it, then undo the complete drag. */
final class VulkanEditorObjectCheck {
    private static final Coords START = new Coords(2, 2), END = new Coords(2, 3), POOL = new Coords(4, 1);
    private static final Coords BRIDGE = new Coords(1, 4);
    private static final Coords UNKNOWN = new Coords(4, 4);
    private static final String MISSING = "scenery/missing-editor-fixture";
    private static final String CAR = "scenery/vehicles/car";
    private static final int WIDTH = 480, HEIGHT = 360;
    private final BoardCamera camera = new BoardCamera();
    private final VulkanScene.EditCache edits = new VulkanScene.EditCache();
    private final VulkanPlayback timeline = new VulkanPlayback();
    private final GpuMapSource source;
    private int step;
    private String id;
    private float ground, roof;

    private VulkanEditorObjectCheck(GpuMapSource source) {
        this.source = source;
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / 224;
        camera.center(BoardGeometry.center(START, 0));
    }

    static void verify(String device, boolean offsets) throws Exception {
        var setup = new FutureTask<>(() -> {
            var editor = new BoardEditorSession();
            var board = Board.createEmptyBoard(6, 6);
            var pool = new Hex(0, "water:2", "");
            pool.setDecorations(List.of(new BoardDecoration("submerged", "prop", CAR, null, 0, 0, 27,
                  true, 1, BoardDecoration.Placement.absolute(-1), 0)));
            board.setHex(POOL, pool);
            var bridge = new Hex(0, "bridge:1:09;bridge_cf:40;bridge_elev:2;bridge_road:1:09", "");
            bridge.setDecorations(List.of(new BoardDecoration("hidden", "prop", CAR, null, 0, 0, 0,
                  false, 1, BoardDecoration.Placement.absolute(0), 0)));
            board.setHex(BRIDGE, bridge);
            board.getHex(UNKNOWN).setDecorations(List.of(new BoardDecoration("marker", "prop", MISSING, null,
                  0, 0, 0, false, 1, BoardDecoration.Placement.absolute(1), 0)));
            editor.open(board, null);
            editor.command(new Command(Action.ASSET, CAR), null);
            return new GpuMapSource(editor.game(), null, editor);
        });
        SwingUtilities.invokeAndWait(setup);
        var source = setup.get();
        try {
            var test = new VulkanEditorObjectCheck(source);
            VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, test.camera, ignored -> test.next(),
                  true, offsets, null, test::check);
            System.out.println("Verified editor object paint, receiver, selection underwater, drag, undo, scorch and depth");
        } finally {
            SwingUtilities.invokeAndWait(source::close);
        }
    }

    private BoardSource.Frame publish() throws IOException {
        VulkanUiCheck.onSwing(source::refresh);
        timeline.take(source, 0);
        return timeline.frame();
    }

    private VulkanScene.Revision next() throws IOException {
        publish();
        return new VulkanScene.Load(timeline.scene(), camera, timeline.atmosphere()).build(edits);
    }

    private static Ray above(Coords at) {
        return new Ray(BoardGeometry.center(at, 20), new Vector3(0, 0, -1));
    }

    private float depth(VulkanBoardSession view) {
        return depth(view, START);
    }

    private float depth(VulkanBoardSession view, Coords at) {
        try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var image = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
            int count = WIDTH * HEIGHT, pixel = count / 2 + WIDTH / 2;
            if (image.getInt(4 * (count + pixel)) != VulkanScene.id(view.board().scene(), at)) {
                throw new AssertionError("Object changed the ground owner");
            }
            return image.getFloat(4 * (2 * count + pixel));
        }
    }

    /** Erase replaces the deck, leaving its ground and the object underneath intact. */
    private void bridge(VulkanBoardSession view) {
        var instances = view.board().picking().objects().instances;
        camera.center(BoardGeometry.center(BRIDGE, 0));
        float installed = depth(view, BRIDGE);
        instances.routes(Set.of(BRIDGE));
        float preview = depth(view, BRIDGE);
        instances.routes(Set.of());
        if (!(installed > preview && preview > ground) || installed != depth(view, BRIDGE)) {
            throw new AssertionError("Bridge erase preview lost its ground object or left the old deck in place");
        }
        camera.center(BoardGeometry.center(START, 0));
    }

    private boolean check(VulkanBoardSession view) throws IOException {
        var board = view.board();
        board.setGrass(false, 1);
        var picking = board.picking();
        var frame = timeline.frame();
        var start = above(START);
        var placed = picking.decoration(start);
        var marker = picking.decoration(above(UNKNOWN));
        if (!picking.missing().containsKey(MISSING) || marker == null || !MISSING.equals(marker.object().asset())) {
            throw new AssertionError("An unknown model must stay visible, reported and selectable after each edit");
        }
        float z = depth(view);
        switch (step++) {
            case 0 -> {
                ground = z;
                VulkanInkCheck.verify(view, camera, START);
                bridge(view);
                var deck = picking.placement(above(BRIDGE));
                if (deck == null || !"bridge".equals(deck.receiver()) || picking.decoration(above(BRIDGE)) != null) {
                    throw new AssertionError("A bridge must support the brush and hide objects beneath it: " + deck);
                }
                var submerged = picking.decoration(above(POOL));
                if (submerged == null || !submerged.object().id().equals("submerged")
                      || submerged.geometry().anchorLevel() != -1) {
                    throw new AssertionError("A mirrored car under clear water must remain selectable: " + submerged);
                }
                if (placed != null || source.editorState().activeBrush().object() == null) {
                    throw new AssertionError("Expected a car brush over empty ground");
                }
                VulkanInput.editGround(source, frame, board, start, 0);
                source.editorCommand(new Command(Action.TOOL, "SELECT"), frame.boardGeneration());
                source.editorCommand(new Command(Action.CLEAR_SELECTION), frame.boardGeneration());
            }
            case 1 -> {
                if (placed == null || !CAR.equals(placed.object().asset()) || !(z > ground)) {
                    throw new AssertionError("Missing painted car " + placed + " at " + z + " above " + ground);
                }
                id = placed.object().id();
                roof = z;
                var box = VulkanEditorStroke.begin(source, frame, 0);
                box.sample(picking, start);
                box.marquee().box(picking, camera, WIDTH, HEIGHT, WIDTH / 2 + 6, HEIGHT / 2 + 6,
                      WIDTH / 2 - 6, HEIGHT / 2 - 6);
                box.finish(false);
                frame = publish();
                var selected = source.editorState().selection();
                // The document gives objects precedence over hexes in the same box.
                if (!selected.equals(List.of(new Selection(START, id)))) {
                    throw new AssertionError("Box missed the installed anchor or selected neighbors: " + selected);
                }
                source.editorSelect(List.of(new Selection(START, "")), BoardEditorSession.SelectMode.REPLACE,
                      frame.boardGeneration());
                frame = publish();
                var hex = source.editorState();
                source.editorSelect(List.of(new Selection(UNKNOWN, "marker")), BoardEditorSession.SelectMode.REPLACE,
                      frame.boardGeneration());
                frame = publish();
                VulkanInkCheck.selection(view, camera, hex, source.editorState());
                source.editorCommand(new Command(Action.CLEAR_SELECTION), frame.boardGeneration());
                frame = publish();
                var support = picking.placement(start);
                if (support == null || support.face() == null || support.distance() <= picking.hit(start).distance()) {
                    throw new AssertionError("A parked vehicle must not support the next vehicle");
                }
                VulkanInput.editGround(source, frame, board, start, 0);
                frame = publish();
                var selection = List.of(new Selection(START, id));
                if (!selection.equals(source.editorState().selection())) {
                    throw new AssertionError("Wrong object selection " + source.editorState().selection());
                }
                VulkanInput.editGround(source, frame, board, start, InputEvent.CTRL_DOWN_MASK);
                frame = publish();
                if (!source.editorState().selection().isEmpty()) { throw new AssertionError("Ctrl-click left selection"); }
                VulkanInput.editGround(source, frame, board, start, 0);
                frame = publish();
                var move = VulkanEditorStroke.begin(source, frame, 0);
                move.sample(picking, start);
                var half = above(END);
                half.origin.lerp(start.origin, .5f);
                move.sample(picking, half);
                move.sample(picking, above(END));
                publish();
                view.ui().editor(board, timeline.scene());
                var held = picking.decoration(above(END));
                if (held == null || !id.equals(held.object().id()) || picking.decoration(start) != null
                      || depth(view) != ground) {
                    throw new AssertionError("A held drag left its mesh or pick proxy at the installed position");
                }
                move.finish(false);
            }
            case 2 -> {
                var moved = picking.decoration(above(END));
                if (z != ground || placed != null || moved == null || !id.equals(moved.object().id())
                      || !END.equals(moved.owner())) {
                    throw new AssertionError("Drag left a stale object or picked the wrong owner");
                }
                source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
            }
            case 3 -> {
                if (placed == null || !id.equals(placed.object().id()) || picking.decoration(above(END)) != null
                      || roof != z) {
                    throw new AssertionError("One undo must restore the object and the exact rendered depth");
                }
                source.editorSelect(List.of(new Selection(START, id)), BoardEditorSession.SelectMode.REPLACE,
                      frame.boardGeneration());
                frame = publish();
                for (var edit : List.of(new Command(Action.OBJECT_VALUE, "level", "2"),
                      new Command(Action.OBJECT_VALUE, "rotationX", "27"),
                      new Command(Action.OBJECT_VALUE, "rotationY", "17"),
                      new Command(Action.OBJECT_VALUE, "rotation", "41"),
                      new Command(Action.OBJECT_VALUE, "stretchY", "1.6"))) {
                    source.editorCommand(edit, frame.boardGeneration());
                }
                publish();
                view.ui().editor(board, timeline.scene());
                var edited = picking.decoration(start);
                if (edited == null || edited.object().rotationX() != 27 || edited.object().rotationY() != 17
                      || edited.object().stretch().y() != 1.6 || edited.geometry().anchorLevel() != 2
                      || depth(view) <= roof) {
                    throw new AssertionError("A placement edit waited for the installed board to change: " + edited);
                }
                view.ui().editor(board, board.scene());
                if (roof != depth(view) || picking.decoration(start) != placed) {
                    throw new AssertionError("Restoring a preview must give back the exact installed object");
                }
                if (!timeline.apply(board, true)) { throw new AssertionError("Unexpected unit reload"); }
                board.damage().scorch(new GpuGroundDamage.Scorch(BoardGeometry.center(START, 0),
                      BoardGeometry.width() * .7f, 0));
            }
            default -> {
                if (placed != null || z != ground || !picking.scene().tile(START).barren()
                      || frame.scene().tile(START).features().isEmpty()) {
                    throw new AssertionError("Scorch must remove the car from depth and picking only in the presentation");
                }
                return false;
            }
        }
        return true;
    }
}
