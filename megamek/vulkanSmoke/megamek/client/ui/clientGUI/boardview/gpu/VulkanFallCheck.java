/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.common.Hex;
import megamek.common.NuclearDetonation;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Real editor publications through playback, worker preparation and the camera, depth and shadow passes. */
final class VulkanFallCheck {
    private static final int SIZE = 320;
    private static final Coords CENTER = new Coords(3, 3);
    private static final Coords OTHER = new Coords(5, 3);
    private static final Coords WOODS = new Coords(1, 3);
    private final BoardCamera camera = new BoardCamera();
    private final VulkanScene.EditCache cache = new VulkanScene.EditCache();
    private final VulkanPlayback timeline = new VulkanPlayback();
    private final BoardSource.Frame before, destroyed, after;
    private final int expectedSites;
    private int step;
    private float roof;
    private ByteBuffer settled;

    private VulkanFallCheck(BoardSource.Frame before, BoardSource.Frame destroyed, int expectedSites) {
        this.before = before;
        this.destroyed = destroyed;
        this.expectedSites = expectedSites;
        after = destroyed.withTimeline(List.of());
    }

    private static VulkanFallCheck setup(boolean district) {
        var editor = new BoardEditorSession();
        var cells = new Hex[49];
        var sites = new HashSet<Coords>();
        // Collapse the western block together, leaving the grove and the separate eastern building intact.
        for (int i = 0; i < cells.length; i++) {
            cells[i] = new Hex(0);
            var at = new Coords(i % 7, i / 7);
            if (district && at.getX() <= CENTER.getX() && !at.equals(WOODS)) { sites.add(at); }
        }
        sites.add(CENTER);
        for (var at : sites) {
            int exits = 0;
            for (int dir = 0; dir < 6; dir++) {
                if (sites.contains(at.translated(dir))) { exits |= 1 << dir; }
            }
            cells[at.getY() * 7 + at.getX()] = building(exits);
        }
        cells[OTHER.getY() * 7 + OTHER.getX()] = building(0);
        cells[WOODS.getY() * 7 + WOODS.getX()] = new Hex(0, "woods:2", "");
        var board = new Board();
        board.newData(7, 7, cells, null);
        editor.open(board, null);
        try (var source = new GpuMapSource(editor.game(), null, editor)) {
            long generation = source.takeFrame().boardGeneration();
            source.editorCommand(new Command(Action.SELECT_AT, "3,3", ""), generation);
            var initial = source.takeFrame();
            source.editorCommand(new Command(Action.DESTROYED, district ? "structure" : "", "true"), generation);
            return new VulkanFallCheck(initial, source.takeFrame(), sites.size());
        }
    }

    private static Hex building(int exits) {
        return new Hex(0, "building:2:" + exits + ";bldg_elev:4;bldg_cf:40;pavement:1", "");
    }

    static void verify(String device, boolean offsets) throws Exception {
        VulkanBridgeFallCheck.verify();
        verify(device, offsets, false);
        verify(device, offsets, true);
        System.out.println("Verified Vulkan bridge fragments, strike timing, single and mass collapse, pause and skip");
    }

    private static void verify(String device, boolean offsets, boolean district) throws Exception {
        var task = new FutureTask<>(() -> setup(district));
        SwingUtilities.invokeAndWait(task);
        var check = task.get();
        check.front();
        var camera = check.camera;
        camera.resize(SIZE, SIZE);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / (district ? 38 : 150);
        camera.center(BoardGeometry.center(CENTER, 0));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> check.load(),
              false, offsets, null, check::sample);
    }

    private VulkanScene.Revision load() {
        timeline.accept(switch (step) {
            case 0 -> before;
            case 1 -> destroyed;
            default -> after;
        }, 0, true);
        var request = new VulkanScene.Load(timeline.landscape(), camera, timeline.atmosphere(), null, false,
              BoardSwitches.BASE, false);
        if (timeline.collapsing()) { request.fallSource = timeline.fallSource(); }
        return request.build(cache);
    }

    private boolean sample(VulkanBoardSession view) throws IOException {
        var board = view.board();
        timeline.installed(view);
        if (!timeline.apply(board, true)) { throw new AssertionError("Editor revision could not be installed"); }
        int count = SIZE * SIZE, pixel = (count + SIZE) / 2;
        int depth = Float.BYTES * (2 * count + pixel);
        try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            if (step == 1 && board.wideShadowPasses() != 0) {
                throw new AssertionError("Cast a board shadow before placing the falling pieces");
            }
            var initial = render(view, buffer);
            if (step == 1 && board.wideShadowPasses() != 1) {
                throw new AssertionError("Expected one board shadow on the first collapse frame");
            }
            if (initial.getInt(Integer.BYTES * (count + pixel)) != VulkanScene.id(board.scene(), CENTER)) {
                throw new AssertionError("Wrong owner at collapse step " + step);
            }
            if (step == 0) {
                roof = initial.getFloat(depth);
                grove(board.falls().source(board.picking().bridges()));
            } else if (step == 1) {
                if (!timeline.collapsing() || board.falls().pieces() < 2
                      || Math.abs(initial.getFloat(depth) - roof) > 1e-4f) {
                    throw new AssertionError("Destroyed skipped the original structure");
                }
                if (expectedSites > 1) { shockPlayback(view, buffer); }
                tick(board, .32);
                var falling = copy(render(view, buffer));
                int active = board.falls().source(board.picking().bridges()).moving().size();
                if (active != expectedSites) {
                    throw new AssertionError("Expected " + expectedSites + " sites in motion, got " + active);
                }
                if (board.combatDraws() == 0 || board.falls().clouds().isEmpty()) {
                    throw new AssertionError("Missing collapse dust");
                }
                timeline.history.togglePaused();
                tick(board, .5);
                if (!falling.equals(render(view, buffer))) { throw new AssertionError("Paused collapse advanced"); }
                timeline.history.skip();
                tick(board, .1);
                settled = copy(render(view, buffer));
                if (settled.getFloat(depth) >= roof || !board.falls().clouds().isEmpty()) {
                    throw new AssertionError("Skip did not reveal the settled pile");
                }
            } else if (board.falls().present() || !settled.equals(initial)) {
                throw new AssertionError("Collapse left colour, ID or depth after skip");
            }
        }
        return ++step < 3;
    }

    /** Skipping over the front must give the same poses, owners and shadows as watching it cross the district. */
    private void shockPlayback(VulkanBoardSession view, VulkanBuffer buffer) {
        var scene = before.scene();
        var strike = new NuclearDetonation(new UUID(3, 4), scene.boardId(), OTHER, 0, 100, 10, 5, 2);
        var loss = BoardScene.TileTransition.of(scene, after.scene(), at -> BoardScene.TileTransition.blast(strike, at));
        var event = new BoardScene.Detonation(strike, loss.collapses());
        var falls = view.board().falls();
        var clock = new VulkanFallClock();
        clock.strike(event);
        clock.present(after.scene());
        falls.track(clock, 1);
        var standing = copy(render(view, buffer));
        for (int i = 0; i < 8; i++) {
            clock.advance(.03125, null, 0);
            render(view, buffer);
        }
        var moving = copy(render(view, buffer));
        if (standing.equals(moving)) { throw new AssertionError("Blast did not reach the district"); }
        clock.clear();
        clock.strike(event);
        clock.present(after.scene());
        clock.advance(.25, null, 0);
        if (!moving.equals(render(view, buffer))) { throw new AssertionError("Throw depended on intervening frames"); }
    }

    /** Equivalent editor captures can enumerate the same grove in a different hash order in another JVM. */
    private static void grove(VulkanFalls.Source source) {
        var trees = new LinkedHashMap<>(source.standing());
        trees.keySet().removeIf(k -> k.tree() == null);
        if (trees.size() < 2) { throw new AssertionError("Expected overlapping tree models"); }
        var forward = new VulkanFalls.Source(source.scene(), source.bridges(), trees, source.moving());
        var reverse = new VulkanFalls.Source(source.scene(), source.bridges(), trees.reversed(), source.moving());
        var a = fallen(forward);
        var b = fallen(reverse);
        if (a.size() != b.size() || a.size() < 2) { throw new AssertionError("Missing falling tree models"); }
        for (int i = 0; i < a.size(); i++) {
            if (!Arrays.equals(a.get(i).vertices(), b.get(i).vertices())
                  || !Arrays.equals(a.get(i).indices(), b.get(i).indices())) {
                throw new AssertionError("Foliage draw order depends on capture map iteration");
            }
        }
    }

    private static List<VulkanModel> fallen(VulkanFalls.Source source) {
        var falls = new VulkanFalls();
        falls.capture(source.scene());
        var meshes = new ArrayList<VulkanModel>();
        falls.prepare(source, source.bridges(), new GpuAssets(), (mesh, ignored) -> meshes.add(mesh));
        return meshes;
    }

    private static ByteBuffer copy(ByteBuffer source) {
        return ByteBuffer.allocate(source.remaining()).order(source.order()).put(source.duplicate()).flip();
    }

    private static ByteBuffer render(VulkanBoardSession view, VulkanBuffer buffer) {
        return VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
    }

    private void tick(VulkanBoardRenderer board, double seconds) {
        timeline.accept(after, seconds, true);
        if (!timeline.apply(board, false)) { throw new AssertionError("Editor poses reloaded the board"); }
    }

    /** The game may keep a doomed building until phase end. Its visual failure travels with the front. */
    private void front() {
        var scene = before.scene();
        var strike = new NuclearDetonation(new UUID(1, 2), scene.boardId(), CENTER, 0, 100, 10, 5, 2);
        var losses = List.of(CENTER, OTHER).stream().map(at -> BoardScene.TileTransition.collapse(scene,
              scene.tile(at), BoardScene.TileTransition.blast(strike, at))).toList();
        var trees = scene.tile(WOODS).features().stream().filter(BoardFeatures::cover).toList();
        var grove = new BoardScene.Detonation.Felled(WOODS, trees);
        var event = new BoardScene.Detonation(strike, losses, List.of(grove), null);
        var clock = new VulkanFallClock();
        clock.strike(event);
        var zero = new VulkanFallClock.Key(CENTER, null);
        var far = new VulkanFallClock.Key(OTHER, null);
        var tree = new VulkanFallClock.Key(WOODS, trees.getFirst());
        if (clock.get(far).time() <= clock.get(zero).time() || clock.get(tree).time() != clock.get(far).time()
              || clock.get(tree).burst()) { throw new AssertionError("Front did not reach the outer ring together"); }
        var hidden = clock.present(scene);
        if (!hidden.tile(CENTER).footing().equals(scene.tile(CENTER).footing())
              || hidden.tile(OTHER).features().stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.BUILDING)) {
            throw new AssertionError("Delayed collapse changed the footing or showed a doomed shell");
        }
        var original = clock.get(zero);
        clock.advance(.5, null, 0);
        clock.strike(event);
        if (clock.get(zero) != original) { throw new AssertionError("Duplicate strike restarted a collapse"); }
        clock.advance(30, null, 0);
        if (clock.get(zero) != original || Double.isFinite(original.cleared())) {
            throw new AssertionError("Debris disappeared before the rules supplied the ruin");
        }
        clock.present(after.scene());
        if (clock.get(zero).cleared() != clock.seconds() || Double.isFinite(clock.get(far).cleared())) {
            throw new AssertionError("The checkpoint must release only the pile it replaced");
        }
        clock.clear();
        clock.broken(new BoardScene.SceneUpdate(after.scene(), List.of(grove),
              new BoardScene.TileTransition.Hit(1, new BoardScene.Waypoint(CENTER, 0, 0))));
        if (!clock.get(tree).burst() || clock.get(tree).time() != 0 || clock.get(zero) != null) {
            throw new AssertionError("The ordinary hit should break only its marked trees on contact");
        }
    }
}
