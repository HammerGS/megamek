/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.Hex;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** One editor tree between identical bushes on opposite sides of a chunk boundary. */
record VulkanPlacedWindCheck(VulkanBoardSession view, VulkanBuffer readback) {
    private static final int WIDTH = 960, HEIGHT = 720;
    private static final int BYTES = WIDTH * HEIGHT * Integer.BYTES;
    private static final Coords TREE = new Coords(TerrainLod.CHUNK_SIZE, 1);
    private static final Coords LEFT = new Coords(TREE.getX() - 1, 1), RIGHT = new Coords(TREE.getX() + 1, 1);

    static void verify(String device, boolean offsets) throws IOException {
        var scene = scene();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = 2 * BoardGeometry.width() / WIDTH;
        camera.center(BoardGeometry.center(TREE, 0).add(0, -.25f * BoardGeometry.height(), 0));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var revision = new VulkanScene.Load(scene, camera, wind(0, 0)).build();
            // The second bush must exercise the record component shared by its group index and its Y lean.
            float[] instances = revision.batch().instances();
            for (int i = 0; i < instances.length; i += InstancePass.INSTANCE_FLOATS) {
                if (instances[i + 13] == VulkanScene.id(scene, RIGHT) && instances[i + 12] > .5f
                      && instances[i + 15] > 0) { return revision; }
            }
            throw new AssertionError("Missing live bush in a nonzero LOD group");
        }, true, offsets, null, view -> {
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                new VulkanPlacedWindCheck(view, buffer).check();
            }
            return false;
        });
    }

    private static BoardScene scene() {
        var hex = new Hex(0, "", "");
        hex.setDecorations(List.of(new BoardDecoration("oak", "prop", "vegetation/tree", null, 0, 0, 17,
              false, 1, BoardDecoration.Placement.ground(), 0)));
        var tree = BoardFeatures.decorations(hex, TREE);
        var bush = new BoardScene.Feature("scatter-plant", 0, 0, 30, 1.2f, .2f, 0, BoardScene.FeatureKind.SCATTER);
        var tiles = new ArrayList<BoardScene.Tile>();
        var ground = BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.CONCRETE);
        int width = RIGHT.getX() + 1;
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < 3; y++) {
                var at = new Coords(x, y);
                List<BoardScene.Feature> features = at.equals(TREE) ? tree
                      : at.equals(LEFT) || at.equals(RIGHT) ? List.of(bush) : List.of();
                tiles.add(new BoardScene.Tile(at, ground, features, BoardScene.Cover.NONE, false, false,
                      List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        return new BoardScene(0, width, 3, tiles, List.of(), List.of(), -1, "", List.of());
    }

    private static BoardAtmosphere.Settings wind(float strength, float bearing) {
        return new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, strength, bearing));
    }

    private ByteBuffer geometry(float seconds) {
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, seconds, 0);
        return pixels.slice(BYTES, 2 * BYTES).order(pixels.order());
    }

    private void check() {
        var board = view.board();
        board.setGrass(false, 1);
        geometry(0);
        var calm = geometry(1);
        var reference = ByteBuffer.allocate(2 * BYTES).order(calm.order()).put(0, calm, 0, 2 * BYTES);
        float above = BoardGeometry.center(TREE, 0).add(0, 0, 2 * BoardGeometry.hexScale())
              .prj(new Matrix4().set(board.projection())).z;
        checkPlacement(reference, above);
        var trunk = new Ray(BoardGeometry.center(TREE, 8), new Vector3(0, 0, -1));
        var picked = board.picking().pointed(trunk);
        if (picked.surface() == null || picked.floor() == null || !TREE.equals(picked.surface().coords())
              || picked.surface().distance() >= picked.floor().distance()) {
            throw new AssertionError("Missing editor tree above its ground");
        }
        board.atmosphere(wind(0, 180));
        if (!reference.equals(geometry(5))) { throw new AssertionError("Calm vegetation moved"); }
        board.atmosphere(wind(1, 90));
        reference.put(0, geometry(6), 0, 2 * BYTES);
        if (!reference.equals(geometry(6))) { throw new AssertionError("Paused vegetation moved"); }
        int gust = motion(reference, geometry(8), above, RIGHT);
        board.atmosphere(wind(1, 270));
        var later = geometry(6);
        if (!picked.equals(board.picking().pointed(trunk))) { throw new AssertionError("Gust moved the tree pick"); }
        int tree = motion(reference, later, above, TREE), bush = motion(reference, later, above, RIGHT);
        if (tree < 32 || bush < 16 || gust < 16) {
            throw new AssertionError("Moving pixels for tree " + tree + ", bush " + bush + ", gust " + gust);
        }
        int flex = crownMotion(reference, above);
        System.out.printf("Verified editor tree and scatter gusts, %d and %d moving pixels, %d at equal trunk lean, "
              + "calm placement and pause%n", tree, bush, flex);
    }

    /** At a zero of the broad wave, a half turn preserves both the root sine and its second harmonic.
     * Hold the weather clock still so that only local branch motion can distinguish those poses. */
    private int crownMotion(ByteBuffer reference, float above) {
        var board = view.board();
        board.atmosphere(wind(1, 90));
        var saved = board.time();
        try {
            double phase = .13 * BoardGeometry.centerX(TREE) / BoardRelief.metres(1);
            board.resume(new VulkanBoardRenderer.Time(0, phase, 0, saved.ocean()));
            reference.put(0, geometry(0), 0, 2 * BYTES);
            // Bound the noise of small differences in shader and host trigonometry.
            board.resume(new VulkanBoardRenderer.Time(0, phase + .0001, 0, saved.ocean()));
            int noise = motion(reference, geometry(0), above, TREE);
            board.resume(new VulkanBoardRenderer.Time(0, phase + Math.PI, 0, saved.ocean()));
            int moved = motion(reference, geometry(0), above, TREE);
            if (moved <= noise) {
                throw new AssertionError("Crown moved as one piece, " + moved + " pixels vs " + noise + " noise");
            }
            return moved;
        } finally {
            board.resume(saved);
        }
    }

    /** The equal-height roots are 1.5 hex widths apart. A leaked group index shears the right bush north. */
    private void checkPlacement(ByteBuffer data, float above) {
        int left = VulkanScene.id(view.board().scene(), LEFT), right = VulkanScene.id(view.board().scene(), RIGHT);
        int total = 0, aligned = 0;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH / 4; x++) {
                int i = (y * WIDTH + x) * Integer.BYTES;
                if (data.getInt(i) != left || data.getFloat(BYTES + i) <= above) { continue; }
                total++;
                int j = i + 3 * WIDTH / 4 * Integer.BYTES;
                if (data.getInt(j) == right && data.getFloat(BYTES + j) > above) { aligned++; }
            }
        }
        if (total < 100 || aligned < .9f * total) {
            throw new AssertionError("Calm bush alignment " + aligned + "/" + total);
        }
    }

    private int motion(ByteBuffer before, ByteBuffer after, float above, Coords at) {
        int id = VulkanScene.id(view.board().scene(), at), moved = 0;
        for (int i = 0; i < BYTES; i += Integer.BYTES) {
            if (before.getInt(i) != id || after.getInt(i) != id) { continue; }
            float a = before.getFloat(BYTES + i), b = after.getFloat(BYTES + i);
            if (a > above && b > above && Math.abs(a - b) > 4 * Math.ulp(1f)) { moved++; }
        }
        return moved;
    }
}
