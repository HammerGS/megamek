/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.awt.event.InputEvent;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.math.Matrix4;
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
    private static final Coords UNKNOWN = new Coords(4, 4), WOODS = new Coords(5, 5), FORT = new Coords(0, 3);
    private static final Coords BUILDING = new Coords(0, 0), PAD = new Coords(5, 2), OUTSIDE = new Coords(-3, 2);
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
            var building = new Hex(0, "building:2;bldg_elev:4;bldg_cf:40", "");
            var onRoof = BoardDecoration.Placement.surface("building", "roof", 0);
            building.setDecorations(List.of(new BoardDecoration("vent", "prop", CAR, null, -.2, 0, 0, false, 1, onRoof, 0),
                  new BoardDecoration("tank", "prop", CAR, null, .2, 0, 23, false, 1, onRoof, 0, false, 45, -31)));
            board.setHex(BUILDING, building);
            var woods = new Hex(0, "woods:1", "");
            woods.setDecorations(List.of(new BoardDecoration("shaded", "prop", CAR, null, 0, 0, 0, false, 1,
                  BoardDecoration.Placement.ground(), 0)));
            board.setHex(WOODS, woods);
            // The strongpoint stands out of the water.
            board.setHex(FORT, new Hex(0, "water:1;fortified:1", ""));
            board.getHex(PAD).setDecorations(List.of(new BoardDecoration("pad", "decal", "decal/emblems/red-cross", null,
                  0, 0, 0, false, 1, BoardDecoration.Placement.ground(), 0), new BoardDecoration("post", "prop",
                  "scenery/parks/pillar", null, 0, 0, 0, false, 1, BoardDecoration.Placement.ground(), 0)));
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
        return above(at, 0, 0);
    }

    private static Ray above(Coords at, float x, float y) {
        return new Ray(BoardGeometry.center(at, 20).add(x * BoardGeometry.width(), y * BoardGeometry.height(), 0),
              new Vector3(0, 0, -1));
    }

    /** A slanted ray through {@code point}: a plane at any other height puts its pick elsewhere. */
    private static Ray slanted(Vector3 point) {
        var direction = new Vector3(.4f, -.3f, -1).nor();
        return new Ray(new Vector3(direction).scl(-20 * BoardGeometry.width()).add(point), direction);
    }

    /** Top-left window pixels, as a box tests installed anchors. */
    private static Vector3 pixel(BoardCamera view, Vector3 world) {
        var p = new Vector3(world).prj(view.camera.combined);
        return p.set((1 + p.x) * .5f * WIDTH, (1 - p.y) * .5f * HEIGHT, p.z);
    }

    private static void expect(BoardEditorSession.Snapshot state, Coords at, String object, String component) {
        if (!List.of(new Selection(at, object)).equals(state.selection())
              || component != null && !component.equals(state.component())) {
            throw new AssertionError("Expected " + at + " '" + object + "' on " + component + ", got " + state.selection()
                  + " on " + state.component());
        }
    }

    private BoardEditorSession.Snapshot click(VulkanBoardSession view, Ray ray, int modifiers) throws IOException {
        VulkanInput.editGround(source, timeline.frame(), view.board(), ray, modifiers);
        publish();
        return source.editorState();
    }

    /** Clicks take the struck layer and an object before its hex; a press on a selected hex drags it on its plane. */
    private void clicks(VulkanBoardSession view) throws IOException {
        var picking = view.board().picking();
        expect(click(view, above(BUILDING, 0, .3f), 0), BUILDING, "", "building");
        expect(click(view, above(BRIDGE), 0), BRIDGE, "", "bridge");
        // Seen from twice the deck's height, the ground plane would double the drag and pass the next hex.
        var down = above(BRIDGE);
        var deck = down.getEndPoint(new Vector3(), (float) Math.sqrt(picking.hit(down).distance()));
        var eye = new Vector3(deck).add(0, 0, deck.z);
        var north = BRIDGE.translated(0);
        var reach = BoardGeometry.center(north, 0).sub(BoardGeometry.center(BRIDGE, 0)).add(deck).sub(eye);
        var drag = VulkanEditorStroke.begin(source, timeline.frame(), 0);
        drag.sample(picking, new Ray(eye, new Vector3(0, 0, -1)));
        drag.sample(picking, new Ray(eye, reach));
        publish();
        if (!List.of(north).equals(source.editorState().movePreview())) {
            throw new AssertionError("A raised hex must drag on its grabbed plane: " + source.editorState().movePreview());
        }
        drag.finish(false);
        publish();
        var moved = source.editorState();
        var elevation = moved.property("bridge_elev");
        if (!north.equals(moved.selected()) || elevation == null || elevation.value() != 2) {
            throw new AssertionError("Release must drop the bridge on the highlighted hex at its height: " + moved.selected());
        }
        source.editorCommand(new Command(Action.UNDO), timeline.frame().boardGeneration());
        if (BoardBridge.standing(publish().scene().tile(BRIDGE)) == null) { throw new AssertionError("Undo lost the bridge"); }
        expect(click(view, above(END), 0), END, "", "ground");
        woods(view);
        fort(view);
        // Open water takes its hex; the car on that selected bed takes the next click through the surface.
        var water = above(POOL, -.3f, 0);
        expect(click(view, water, 0), POOL, "", "water");
        expect(click(view, above(POOL), 0), POOL, "submerged", null);
        expect(click(view, water, 0), POOL, "", "water");
        // A selected decal never takes the click from a post standing on it.
        expect(click(view, above(PAD, .3f, 0), 0), PAD, "pad", null);
        expect(click(view, above(PAD), 0), PAD, "post", null);
        for (int modifiers : new int[] { InputEvent.SHIFT_DOWN_MASK, InputEvent.CTRL_DOWN_MASK }) {
            expect(click(view, above(OUTSIDE), modifiers), PAD, "post", null);
        }
        if (!click(view, above(OUTSIDE), 0).selection().isEmpty()) {
            throw new AssertionError("A plain click beside the board must clear the selection");
        }
    }

    /**
     * A tree of the woods takes Vegetation, on the board and in the side view; the ground between its trees stays Ground.
     * A crown hides the car parked under it.
     */
    private void woods(VulkanBoardSession view) throws IOException {
        var picking = view.board().picking();
        Ray tree = null, soil = null;
        float crown = 0;
        for (float dx = -.4f; dx <= .4f; dx += .05f) {
            for (float dy = -.4f; dy <= .4f; dy += .05f) {
                var ray = above(WOODS, dx, dy);
                var struck = new VulkanBuildingPick.Struck();
                var ground = picking.hit(ray, struck);
                var hit = picking.objects().plant(picking, ray, ground);
                if (hit == null || !WOODS.equals(hit.coords())) { continue; }
                float z = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance())).z;
                if (hit != ground) {
                    if (tree == null || z > crown) { tree = ray; crown = z; }
                } else if (struck.part == null) { soil = ray; }
            }
        }
        if (tree == null || soil == null || Float.isNaN(GpuHexHover.top(picking.scene(), WOODS, crown))) {
            throw new AssertionError("The woods must show a tall tree and ground between them");
        }
        // The press on the crown keeps the hover on the ground: no raised floor outline at crown height.
        var press = VulkanEditorStroke.begin(source, timeline.frame(), 0);
        press.sample(picking, tree);
        var hover = press.marquee().hover();
        press.finish(false);
        publish();
        if (!Float.isNaN(GpuHexHover.top(picking.scene(), WOODS, hover.floorZ()))) {
            throw new AssertionError("A press on a crown raised the hover to " + hover.floorZ());
        }
        expect(source.editorState(), WOODS, "", "vegetation");
        expect(click(view, soil, 0), WOODS, "", "ground");
        var side = picking.objects().sectionHit(picking, WOODS, tree, "");
        if (side == null || !"vegetation".equals(side.component())) {
            throw new AssertionError("The side view must take Vegetation from a tree: " + side);
        }
        var outline = picking.objects().get("shaded").geometry().outline();
        var centre = outline.getBounds().getCenter(new Vector3()).mul(outline.getTransform());
        Ray hidden = null, open = null;
        for (int azimuth = 0; azimuth < 360; azimuth += 15) {
            for (int elevation = 20; elevation <= 80; elevation += 10) {
                double a = Math.toRadians(azimuth), e = Math.toRadians(elevation);
                var direction = new Vector3((float) (Math.cos(e) * Math.cos(a)), (float) (Math.cos(e) * Math.sin(a)),
                      (float) -Math.sin(e));
                var ray = new Ray(new Vector3(direction).scl(-3 * BoardGeometry.width()).add(centre), direction);
                var struck = new VulkanBuildingPick.Struck();
                var hit = picking.hit(ray, struck);
                if (hit == null || struck.part == null || !WOODS.equals(struck.part.owner())) { continue; }
                var seen = picking.decoration(ray);
                if (picking.objects().plant(picking, ray, hit) != hit) { hidden = ray; }
                else if (seen != null && "shaded".equals(seen.object().id())) { open = ray; }
            }
        }
        if (hidden == null || open == null) {
            throw new AssertionError("The car in the woods must be picked in the open and stand behind a crown");
        }
        if (picking.decoration(hidden) != null) { throw new AssertionError("A crown in front must hide the car"); }
        expect(click(view, hidden, 0), WOODS, "", "vegetation");
    }

    /** Authored scenery belongs to no layer: a click on it takes its hex's Ground, the open water around it Water. */
    private void fort(VulkanBoardSession view) throws IOException {
        var picking = view.board().picking();
        Ray scenery = null, water = null;
        for (float dx = -.4f; dx <= .4f; dx += .05f) {
            for (float dy = -.4f; dy <= .4f; dy += .05f) {
                var ray = above(FORT, dx, dy);
                var struck = new VulkanBuildingPick.Struck();
                var hit = picking.hit(ray, struck);
                if (hit == null || !FORT.equals(hit.coords()) || picking.decoration(ray) != null) { continue; }
                if (struck.part != null) { scenery = ray; } else if (hit.face() == null) { water = ray; }
            }
        }
        if (scenery == null || water == null) { throw new AssertionError("The strongpoint must stand out of open water"); }
        expect(click(view, scenery, 0), FORT, "", "ground");
        expect(click(view, water, 0), FORT, "", "water");
    }

    private double tank() {
        return source.editorState().objects().stream().filter(o -> o.id().equals("tank")).findFirst().orElseThrow()
              .rotation();
    }

    /** The handle turns a tilted object by the pointer's sweep on the plane through its tip, in one undo step. */
    private void handle(VulkanBoardSession view) throws IOException {
        var board = view.board();
        var picking = board.picking();
        source.editorSelect(List.of(new Selection(BUILDING, "tank")), BoardEditorSession.SelectMode.REPLACE,
              timeline.frame().boardGeneration());
        publish();
        var outline = picking.objects().get("tank").geometry().outline();
        var pose = new Matrix4().rotate(Vector3.Z, 23).rotate(Vector3.Y, -31).rotate(Vector3.X, 45);
        var origin = outline.getCorner000(new Vector3());
        if (!outline.getCorner100(new Vector3()).sub(origin).nor().epsilonEquals(new Vector3(Vector3.X).rot(pose), .001f)
              || !outline.getCorner001(new Vector3()).sub(origin).nor().epsilonEquals(new Vector3(Vector3.Z).rot(pose), .001f)) {
            throw new AssertionError("The selection box must follow the object's full pose");
        }
        var handle = GpuEditorRotation.of(source.editorState(), picking.scene(), camera.camera, 1, picking.objects()::at);
        if (handle == null) { throw new AssertionError("A selected object must have a rotation handle"); }
        var turn = VulkanEditorStroke.begin(source, timeline.frame(), 0);
        turn.grab(handle, slanted(handle.tip()));
        for (int degrees : new int[] { 20, 52 }) {
            var tip = new Vector3(handle.tip()).sub(handle.pivot()).rotate(Vector3.Z, degrees).add(handle.pivot());
            turn.sample(picking, slanted(tip));
            publish();
            if (tank() != 23 + degrees) { throw new AssertionError("A " + degrees + " degree sweep turned to " + tank()); }
        }
        var held = turn.rotating();
        turn.finish(false);
        publish();
        view.ui().editor(board, timeline.scene());
        var released = GpuEditorRotation.of(source.editorState(), picking.scene(), camera.camera, 1, picking.objects()::at);
        if (released == null || released.tip().dst(held.tip()) > .001f * BoardGeometry.width()) {
            throw new AssertionError("The turned object must keep its handle under the pointer");
        }
        source.editorCommand(new Command(Action.UNDO), timeline.frame().boardGeneration());
        publish();
        if (tank() != 23) { throw new AssertionError("One undo must restore the whole turn: " + tank()); }
        view.ui().editor(board, board.scene());
    }

    private List<Selection> box(VulkanScene.Picking picking, BoardCamera view, Ray press, int x, int y, int toX, int toY)
          throws IOException {
        var stroke = VulkanEditorStroke.begin(source, timeline.frame(), 0);
        stroke.sample(picking, press);
        if (stroke.marquee() == null) { throw new AssertionError("The press must start a box"); }
        stroke.marquee().box(picking, view, WIDTH, HEIGHT, x, y, toX, toY);
        stroke.finish(false);
        publish();
        return source.editorState().selection();
    }

    /** A box takes objects by their installed anchors, also from a press beside the board, and skips hidden detail. */
    private void boxes(VulkanBoardSession view, String car) throws IOException {
        var picking = view.board().picking();
        var tilted = new BoardCamera();
        tilted.resize(WIDTH, HEIGHT);
        tilted.setPerspective(false);
        tilted.setIsometric(true);
        tilted.camera.zoom = BoardGeometry.width() / 160;
        tilted.center(BoardGeometry.center(BUILDING, 0));
        var shapes = picking.objects().at(BUILDING);
        float right = 0, bottom = 0;
        for (var shape : shapes) {
            var anchor = pixel(tilted, shape.anchor());
            if (shape.anchorLevel() < 3.5f || anchor.x < 0 || anchor.y < 0) {
                throw new AssertionError("Expected a visible object on the roof: " + shape);
            }
            right = Math.max(right, anchor.x);
            bottom = Math.max(bottom, anchor.y);
        }
        int x = Math.round(right) + 12, y = Math.round(bottom) + 12;
        for (var shape : shapes) {
            var ground = pixel(tilted, new Vector3(shape.anchor().x, shape.anchor().y, 0));
            if (ground.x <= x && ground.y <= y) { throw new AssertionError("Only the roof height may bring anchors into the box"); }
        }
        var press = VulkanCamera.ray(tilted, 0, 0, WIDTH, HEIGHT);
        if (picking.hit(press) != null) { throw new AssertionError("The box must start beside the board"); }
        var selected = box(picking, tilted, press, 0, 0, x, y);
        if (selected.size() != 2 || !Set.copyOf(selected).equals(Set.of(new Selection(BUILDING, "vent"),
              new Selection(BUILDING, "tank")))) {
            throw new AssertionError("The box missed the objects on the roof: " + selected);
        }
        // An 8 px hex hides the car: a box takes its hex. Pinned, it is drawn, picked and boxed again.
        camera.camera.zoom = BoardGeometry.width() / 8;
        camera.center(BoardGeometry.center(START, 0));
        for (boolean pinned : new boolean[] { false, true }) {
            source.editorCommand(new Command(Action.CLEAR_SELECTION), timeline.frame().boardGeneration());
            publish();
            picking.objects().pinned = pinned ? Set.of(car) : Set.of();
            depth(view);
            boolean shown = picking.decoration(above(START)) != null;
            var hits = box(picking, camera, above(START), WIDTH / 2 - 3, HEIGHT / 2 - 3, WIDTH / 2 + 3, HEIGHT / 2 + 3);
            if (shown != pinned || !hits.equals(List.of(new Selection(START, pinned ? car : "")))) {
                throw new AssertionError("Overview box with the car " + (pinned ? "pinned" : "hidden") + ": " + hits);
            }
        }
        picking.objects().pinned = Set.of();
        camera.camera.zoom = BoardGeometry.width() / 224;
        camera.center(BoardGeometry.center(START, 0));
        source.editorCommand(new Command(Action.CLEAR_SELECTION), timeline.frame().boardGeneration());
        publish();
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
                clicks(view);
                handle(view);
                boxes(view, id);
                System.out.println("Verified editor struck layers, click precedence, raised hex drag, tilted rotation handle"
                      + " and boxes by installed anchor and detail");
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
