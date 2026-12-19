/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import megamek.common.NuclearDetonation;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** A single live crown casts a morning shadow onto the empty concrete hex southwest of its trunk. */
record VulkanTreeShadowCheck(VulkanBoardSession view, VulkanBuffer readback) {
    private static final int WIDTH = 960, HEIGHT = 720;
    private static final int BYTES = WIDTH * HEIGHT * Integer.BYTES;
    private static final Coords SHRUB = new Coords(2, 2);
    private static final Coords ROOT = new Coords(4, 4);
    private static final Coords RECEIVER = ROOT.translated(4), CONTROL = ROOT.translated(5);

    static void verify(String device, boolean offsets) throws IOException {
        var scene = scene();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        // A 9x9 board at this magnification fully engages the near shadow map even at standard shadow quality.
        camera.camera.zoom = 1.65f * BoardGeometry.width() / WIDTH;
        camera.center(BoardGeometry.center(ROOT, 0).lerp(BoardGeometry.center(RECEIVER, 0), .6f));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, wind(0, 0)).build(), true, offsets, UnitDisplayMode.DEFAULT,
              view -> {
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      new VulkanTreeShadowCheck(view, buffer).check(camera);
                  }
                  return false;
              });
    }

    private static BoardScene scene() {
        var tree = new BoardScene.Feature("vegetation/tree", 0, 0, 0, 1, 2.3f, 0, BoardScene.FeatureKind.TREE);
        var shrub = new BoardScene.Feature("scatter-plant", 0, 0, 54, 1, .16f, 0,
              BoardScene.FeatureKind.SCATTER);
        var sand = BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.DESERT);
        var tiles = new ArrayList<BoardScene.Tile>();
        var ground = BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.CONCRETE);
        for (int x = 0; x < 9; x++) {
            for (int y = 0; y < 9; y++) {
                var at = new Coords(x, y);
                List<BoardScene.Feature> plants = at.equals(ROOT) ? List.of(tree)
                      : at.equals(SHRUB) ? List.of(shrub) : List.of();
                tiles.add(new BoardScene.Tile(at, at.equals(SHRUB) ? sand : ground, plants,
                      BoardScene.Cover.NONE, false, false, List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        return new BoardScene(0, 9, 9, tiles, List.of(), List.of(), -1, "", List.of());
    }

    private static BoardAtmosphere.Settings wind(float strength, float bearing) {
        return new BoardAtmosphere.Settings(8, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, strength, bearing));
    }

    private ByteBuffer frame(float seconds) {
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, seconds, 0);
        return pixels.slice(0, 3 * BYTES).order(pixels.order());
    }

    private void check(BoardCamera camera) throws IOException {
        var board = view.board();
        var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
        Files.createDirectories(path);
        board.setGrass(false, 1);
        var warm = frame(0);
        var reference = ByteBuffer.allocate(3 * BYTES).order(warm.order());
        reference.put(0, frame(1), 0, 3 * BYTES);
        board.atmosphere(wind(0, 180));
        if (!reference.equals(frame(6))) { throw new AssertionError("Calm tree or shadow moved"); }
        front(camera, reference);

        var calm = ByteBuffer.allocate(3 * BYTES).put(0, reference, 0, 3 * BYTES);
        board.atmosphere(wind(1, 0));
        reference.put(0, frame(1), 0, 3 * BYTES);
        VulkanBoardPreview.save(reference, path.resolve("tree-shadow-north.png"), WIDTH, HEIGHT);
        if (!reference.equals(frame(1))) { throw new AssertionError("Paused tree or shadow moved"); }
        // Sample two points of the same travelling gust so a local turning point cannot mask the motion.
        int gust = Math.max(compare(reference, frame(2)), compare(reference, frame(3)));
        board.atmosphere(wind(1, 180));
        var south = frame(1);
        int reversed = compare(reference, south);
        VulkanBoardPreview.save(south, path.resolve("tree-shadow-south.png"), WIDTH, HEIGHT);
        if (gust < 24 || reversed < 100) {
            throw new AssertionError("Missing tree shadow motion, gust " + gust + ", reversal " + reversed);
        }
        board.atmosphere(wind(1, 0));
        if (!reference.equals(frame(1))) { throw new AssertionError("Tree shadow replay diverged"); }
        float zoom = camera.camera.zoom;
        camera.camera.zoom = zoom * 12;
        camera.update();
        frame(2);
        camera.camera.zoom = zoom;
        camera.update();
        if (!reference.equals(frame(1))) { throw new AssertionError("Shadow changed after zoom round trip"); }
        board.atmosphere(wind(0, 0));
        if (!calm.equals(frame(1))) { throw new AssertionError("Tree shadow persisted after wind stopped"); }
        board.atmosphere(wind(1, 0));
        if (!reference.equals(frame(1))) { throw new AssertionError("Tree shadow failed to resume"); }
        board.eid(true);
        reference.put(0, frame(1), 0, 3 * BYTES);
        if (!reference.equals(frame(6))) { throw new AssertionError("Wind moved EID geometry"); }
        System.out.printf("Verified %d gust and %d reversed tree shadow pixels, fixed ground, calm, pause, replay and EID%n",
              gust, reversed);
        shrub(camera);
    }

    /** The same plant and its shadow must respond even in calm air, then return exactly to the rest pose. */
    private void front(BoardCamera camera, ByteBuffer calm) {
        var board = view.board();
        var combat = board.combat();
        float near = camera.camera.zoom;
        float far = BoardGeometry.width() / 24;
        camera.camera.zoom = far;
        camera.update();
        var distant = ByteBuffer.allocate(BYTES).put(0, frame(0), 2 * BYTES, BYTES);
        if (!board.drawsImpostors()) { throw new AssertionError("Missing distant tree"); }
        camera.camera.zoom = near;
        camera.update();
        var event = NuclearDetonation.explosion(new UUID(1, 39), board.scene().boardId(), ROOT.translated(1), 0, 20, 5);
        combat.showVolumes = false;
        try {
            combat.advance(0, true, List.of(new BoardScene.Detonation(event)), false, board.damage());
            if (!calm.slice(BYTES, 2 * BYTES).equals(frame(0).slice(BYTES, 2 * BYTES))) {
                throw new AssertionError("Tree moved before the front arrived");
            }
            combat.advance(.32f, false, List.of(), false, board.damage());
            int changed = compare(calm, frame(1));
            if (changed < 100) { throw new AssertionError("No tree and shadow motion at the front"); }
            camera.camera.zoom = far;
            camera.update();
            if (distant.equals(frame(0).slice(2 * BYTES, BYTES))) {
                throw new AssertionError("A distant crown stayed still at the front");
            }
            camera.camera.zoom = near;
            camera.update();
            combat.advance(12, false, List.of(), false, board.damage());
            if (!calm.equals(frame(0))) { throw new AssertionError("The tree or its shadow stayed bent"); }
            System.out.printf("Verified tree and impostor motion, %d moving shadow pixels and exact recovery%n", changed);
        } finally {
            combat.showVolumes = true;
            combat.advance(0, true, List.of(), false, board.damage());
        }
    }

    // A quarter turn about the root gives an exact pixel correspondence on the ground. Ignore
    // the plant itself and any pixel that crossed its silhouette. A sparse screen-space contact
    // ray used to darken thousands of new pixels even with the sun and all branches stationary.
    private void shrub(BoardCamera camera) {
        var board = view.board();
        board.eid(false);
        board.atmosphere(BoardAtmosphere.DEFAULTS);
        board.fixedSun(false);
        var root = BoardGeometry.center(SHRUB, 0);
        camera.camera.zoom = BoardGeometry.width() / 1420;
        camera.center(root);
        var first = frame(1);
        var reference = ByteBuffer.allocate(3 * BYTES).order(first.order()).put(0, first, 0, 3 * BYTES);
        camera.orbit(90, 0);
        camera.center(root);
        var rotated = frame(1);
        int middle = HEIGHT / 2 * WIDTH + WIDTH / 2;
        float ground = reference.getFloat(2 * BYTES + 4 * (middle + 150));
        int count = 0, flashes = 0;
        for (int y = -100; y < 100; y++) {
            for (int x = -100; x < 100; x++) {
                int a = 4 * (middle + y * WIDTH + x);
                int b = 4 * (middle + x * WIDTH - 1 - y);
                if (Math.abs(reference.getFloat(2 * BYTES + a) - ground) > 1e-5f
                      || Math.abs(rotated.getFloat(2 * BYTES + b) - ground) > 1e-5f) { continue; }
                if (Math.abs(Byte.toUnsignedInt(reference.get(a + 1)) - Byte.toUnsignedInt(rotated.get(b + 1))) > 12) {
                    flashes++;
                }
                count++;
            }
        }
        if (ground <= 0 || count < 30_000 || count > 39_500 || flashes > count / 100) {
            throw new AssertionError("Stationary scrub on a quarter turn: " + flashes
                  + " flashes over " + count + " pixels");
        }
        System.out.printf("Verified stationary scrub through a quarter turn, %d/%d ground pixels changed by >12%n",
              flashes, count);
    }

    private int compare(ByteBuffer first, ByteBuffer second) {
        var scene = view.board().scene();
        int root = VulkanScene.id(scene, ROOT), receiver = VulkanScene.id(scene, RECEIVER);
        int control = VulkanScene.id(scene, CONTROL);
        int crown = 0, shaded = 0, lit = 0, untouched = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            int owner = first.getInt(BYTES + i);
            int depth = 2 * BYTES + i;
            if (owner == root) {
                if (first.getInt(depth) != second.getInt(depth)) { crown++; }
                continue;
            }
            if (owner != receiver && owner != control) { continue; }
            if (owner != second.getInt(BYTES + i) || first.getInt(depth) != second.getInt(depth)
                  || first.getFloat(depth) <= 0) {
                throw new AssertionError("Wind changed ground depth or ownership at pixel " + i / Integer.BYTES);
            }
            int delta = (second.get(i + 1) & 255) - (first.get(i + 1) & 255);
            if (owner == control) {
                // Keep the control strip well clear of the shadow's penumbra along the shared hex edge.
                if (i >= BYTES / 8) { continue; }
                if (Math.abs(delta) > 2) { throw new AssertionError("Wind changed sunlit concrete"); }
                untouched++;
            } else if (delta > 8) { lit++; }
            else if (delta < -8) { shaded++; }
        }
        if (untouched < 1024) { throw new AssertionError("Missing sunlit ground control"); }
        // A displaced shadow both darkens and exposes concrete. A global lighting change cannot pass this check.
        return crown >= 32 ? 2 * Math.min(lit, shaded) : 0;
    }
}
