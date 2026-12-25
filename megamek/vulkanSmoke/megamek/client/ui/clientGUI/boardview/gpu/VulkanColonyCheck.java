/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Rigid stands share tree batching, but their mineral bodies and thick stems do not bend in the wind. */
final class VulkanColonyCheck {
    private static final int WIDTH = 768, HEIGHT = 400, BYTES = WIDTH * HEIGHT * Integer.BYTES;

    private static BoardScene scene() {
        var board = Board.createEmptyBoard(6, 5);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) { board.setHex(x, y, new Hex(0, "pavement:1", "")); }
        }
        var crystal = new Hex(0, "woods:2;foliage_elev:2", "");
        crystal.setAppearance(Map.of("vegetation", new HexAppearance("woods/crystal", null, null, null)));
        board.setHex(1, 2, new Hex(0, "woods:2;foliage_elev:2", "mars"));
        board.setHex(2, 2, crystal);
        board.setHex(3, 2, new Hex(0, "woods:2;foliage_elev:2", "fungus"));
        board.setHex(4, 2, new Hex(0, "woods:2;foliage_elev:2", "desert"));
        var scene = GpuEditorTerrainPreviews.scene(board);
        // Desert woods also contain flexible palm fronds. Keep only the four rigid families in this comparison.
        return scene.withTiles(scene.tiles().stream().map(tile -> tile.withFeatures(tile.features().stream()
              .filter(f -> f.kind() == BoardScene.FeatureKind.TREE && BoardFeatures.rigid(f.asset())).toList())).toList());
    }

    static void verify(String device, boolean offsets) throws IOException {
        var scene = scene();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        var center = BoardGeometry.center(new Coords(1, 2), 1).lerp(BoardGeometry.center(new Coords(4, 2), 1), .5f);
        camera.camera.zoom = BoardGeometry.width() / 200;
        camera.center(center);
        var wind = new BoardAtmosphere.Settings(10, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, 1, 60));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var revision = new VulkanScene.Load(scene, camera, wind).build();
            if (revision.trees().sways() || revision.trees().casterCount() < 4) {
                throw new AssertionError("Incorrect wind or shadow assignment on a solid plant");
            }
            return revision;
        }, false, offsets, null, view -> {
            view.board().setGrass(false, 1);
            var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
            Files.createDirectories(path);
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                for (int width : new int[] { 200, 80, 42 }) {
                    camera.camera.zoom = BoardGeometry.width() / width;
                    camera.center(center);
                    var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                    check(view.board(), pixels, width);
                    if (width == 200) {
                        var reference = ByteBuffer.allocate(2 * BYTES).put(0, pixels, BYTES, 2 * BYTES);
                        var later = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 3);
                        if (!reference.equals(later.slice(BYTES, 2 * BYTES))) {
                            throw new AssertionError("Rigid foliage moved with the wind");
                        }
                        VulkanBoardPreview.save(later, path.resolve("colonies.png"), WIDTH, HEIGHT);
                    }
                }
            }
            return false;
        });
        System.out.println("Verified stationary cactus, crystal, fungus and coral geometry, shadows and IDs");
    }

    private static void check(VulkanBoardRenderer board, ByteBuffer pixels, int width) {
        int[] cover = new int[board.scene().tiles().size() + 1];
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, board.projection(), WIDTH, HEIGHT);
        var point = new Vector3();
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            float depth = pixels.getFloat(2 * BYTES + i * Float.BYTES);
            if (point.set(i % WIDTH + .5f, i / WIDTH + .5f, depth).prj(inverse).z > BoardGeometry.level() * .45f) {
                cover[pixels.getInt(BYTES + i * Integer.BYTES)]++;
            }
        }
        for (int x = 1; x <= 4; x++) {
            var at = new Coords(x, 2);
            int count = cover[VulkanScene.id(board.scene(), at)];
            if (count < width * width / 100) {
                throw new AssertionError("Missing solid cover at " + at + ", " + width + " px hexes, " + count + " pixels");
            }
        }
    }
}
