/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.util.Map;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.RailRoute;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** The two rail heads should be visible on either side of an implicit maglev guideway, two levels above them. */
final class VulkanRailCheck {
    private static final Coords CENTER = new Coords(1, 1);
    private static final int SIZE = 512;

    private VulkanRailCheck() { }

    static void verify(String device, boolean offsets) throws Exception {
        var capture = new FutureTask<>(VulkanRailCheck::scene);
        SwingUtilities.invokeAndWait(capture);
        var scene = capture.get();
        var tile = scene.tile(CENTER);
        if (!BoardBridge.guideway(tile)) { throw new AssertionError("Missing implicit maglev"); }
        for (var feature : tile.features()) {
            if (BoardRail.route(feature)) { checkMesh(BoardRail.layout(scene, tile, feature)); }
        }
        var camera = new BoardCamera();
        camera.resize(SIZE, SIZE);
        camera.setIsometric(false);
        camera.setPerspective(false);
        camera.camera.zoom = BoardGeometry.hexScale() / 8;
        camera.center(BoardGeometry.center(CENTER, 1));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build(),
              false, offsets, null, view -> {
                  checkTracks(view);
                  return false;
              });
    }

    private static BoardScene scene() {
        var board = Board.createEmptyBoard(3, 3);
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                var hex = new Hex(1, x == 1 ? "rail:1:9;bridge:1:9;bridge_elev:2;bridge_cf:40;bridge_rail:2:9"
                      : "", "lunar");
                if (x == 1) { hex.setAppearance(Map.of("bridge", HexAppearance.IMPLICIT_BRIDGE)); }
                board.setHex(x, y, hex);
            }
        }
        var editor = new BoardEditorSession();
        editor.game().setBoard(board);
        try (var source = new GpuMapSource(editor.game(), null, editor)) { return source.takeFrame().scene(); }
    }

    private static void checkMesh(BoardRail.Layout layout) {
        var source = BoardRail.model(layout).meshes.first();
        var mesh = VulkanRails.model(layout).meshes.first();
        var color = new Color();
        for (int i = 0, j = 0; i < source.vertices.length; i += 7, j += RigidGlb.STRIDE) {
            Color.abgr8888ToColor(color, source.vertices[i + 6]);
            if (Math.abs(mesh.vertices[j + 6] - GpuColor.linear(color.r)) > 1e-6f
                  || Math.abs(mesh.vertices[j + 7] - GpuColor.linear(color.g)) > 1e-6f
                  || Math.abs(mesh.vertices[j + 8] - GpuColor.linear(color.b)) > 1e-6f
                  || mesh.vertices[j + 9] != color.a) {
                throw new AssertionError("Changed rail colour on " + layout.kind());
            }
        }
    }

    private static void checkTracks(VulkanBoardSession view) {
        var target = view.target();
        var board = view.board();
        int owner = VulkanScene.id(board.scene(), CENTER);
        try (var readback = new VulkanBuffer(view.gpu(), target.readbackBytes(),
              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var pixels = VulkanBoardPreview.render(board, target, view.commands(), readback, 0);
            var inverse = new Matrix4();
            VulkanCamera.pixelToWorld(inverse, board.projection(), SIZE, SIZE);
            float scale = BoardGeometry.hexScale();
            for (int side = -1; side <= 1; side++) {
                int x = SIZE / 2 + Math.round(side * BoardRail.GAUGE_HALF * 8);
                float z = side == 0 ? 3 * BoardGeometry.level() + 4 * scale
                      : BoardGeometry.level() + RailRoute.RAIL_TOP * scale;
                for (int y = SIZE / 4; y < 3 * SIZE / 4; y += 13) {
                    int i = y * SIZE + x;
                    float depth = pixels.getFloat((2 * SIZE * SIZE + i) * Float.BYTES);
                    float actual = new Vector3(x + .5f, y + .5f, depth).prj(inverse).z;
                    int id = pixels.getInt((SIZE * SIZE + i) * Integer.BYTES);
                    if (id != owner || !(Math.abs(z - actual) <= .08f * scale)) {
                        throw new AssertionError("Track " + side + " at row " + y + " expected owner " + owner
                              + " and z " + z + ", got " + id + " and " + actual);
                    }
                }
            }
        }
        System.out.println("Verified both rail heads, raised guideway, vertex colours and ownership");
    }
}
