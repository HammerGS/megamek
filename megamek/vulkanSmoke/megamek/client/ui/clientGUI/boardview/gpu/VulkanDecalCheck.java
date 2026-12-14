/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardDecoration.Placement;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Paint changes colour and editor picking, never the game's receiver, object ID or depth. */
final class VulkanDecalCheck {
    private static final Coords MARK = new Coords(2, 2), BRIDGE = new Coords(4, 2), POOL = new Coords(2, 4);
    private static final Coords ROOF = new Coords(4, 4), ICE = new Coords(0, 4), PARK = new Coords(0, 0);
    private static final String ART = "decal/emblems/red-cross";
    private static final int WIDTH = 512, HEIGHT = 384;
    private final BoardCamera camera = new BoardCamera();
    private final VulkanScene.EditCache cache = new VulkanScene.EditCache();
    private int step;
    private ByteBuffer bare;
    private int red;

    private VulkanDecalCheck() {
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / 138;
        camera.center(BoardGeometry.center(MARK, 0));
    }

    static void verify(String device, boolean offsets) throws IOException {
        var test = new VulkanDecalCheck();
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, test.camera, ignored -> test.next(),
              true, offsets, null, test::check);
        System.out.println("Verified Vulkan decal layers, grass, bridge and submerged picking, depth and IDs");
    }

    private static BoardDecoration stamp(String id, Placement receiver, int order) {
        return new BoardDecoration(id, "decal", ART, null, 0, 0, 0, false, 1, receiver, order, false);
    }

    private VulkanScene.Revision next() {
        var board = Board.createEmptyBoard(6, 6);
        // Pavement keeps loose stones out of the reference and painted captures.
        board.setHex(MARK, new Hex(0, "pavement:1", ""));
        var bridge = new Hex(0, "bridge:1:09;bridge_cf:40;bridge_elev:2;bridge_road:1:09", "");
        var pool = new Hex(0, "water:2", "");
        var building = new Hex(0, "pavement:1;building:2;bldg_elev:3;bldg_cf:90", "");
        var ice = new Hex(0, "water:2;ice:1", "");
        var lot = new Hex(0, "pavement:1", "");
        if (step > 0 && step < 4) {
            var dark = new BoardDecoration("dark", "decal", ART, null, 0, 0, 25, true, .38,
                  Placement.ground(), step == 2 ? 2 : -1, true).withColours(BoardDecoration.Colours.of("#080808"));
            board.getHex(MARK).setDecorations(List.of(dark, stamp("red", Placement.ground(), 0)));
            bridge.setDecorations(List.of(stamp("deck", Placement.on("bridge", 0), 0)));
            pool.setDecorations(List.of(stamp("bed", Placement.ground(), 0)));
            building.setDecorations(List.of(stamp("roof", Placement.on("building", 0), 0)));
            ice.setDecorations(List.of(stamp("ice", Placement.on("ice", 0), 0)));
            lot.setDecorations(List.of(new BoardDecoration("parking", "decal", "decal/car-park/straight-4",
                  null, 0, 0, 30, true, 1, Placement.ground(), 0, true)));
        }
        board.setHex(BRIDGE, bridge);
        board.setHex(POOL, pool);
        board.setHex(ROOF, building);
        board.setHex(ICE, ice);
        board.setHex(PARK, lot);
        var scene = GpuEditorTerrainPreviews.scene(board);
        var load = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS);
        return step == 3 ? load.build() : load.build(cache);
    }

    private static void expect(VulkanScene.Picking picking, Coords at, float offset, String id) {
        var ray = new Ray(BoardGeometry.center(at, 20).add(offset * BoardGeometry.width(), 0, 0), new Vector3(0, 0, -1));
        var item = picking.decoration(ray);
        if (item == null || !id.equals(item.object().id()) || !at.equals(item.owner()) || !item.geometry().decal()) {
            throw new AssertionError("Expected " + id + " at " + at + ", got " + item);
        }
    }

    private void grass(VulkanBoardSession view, VulkanBuffer buffer) throws IOException {
        // The north arm of the cross spans the unpaved hex above it. Sample both sides of its alpha edge.
        var board = view.board();
        camera.camera.zoom = .06f * BoardGeometry.hexScale();
        camera.center(BoardGeometry.center(MARK, 0).add(
              18 * BoardGeometry.hexScale(), .68f * BoardGeometry.height(), 0));
        int bytes = WIDTH * HEIGHT * 4;
        var off = VulkanBoardPreview.render(board, view.target(), view.commands(), buffer, 0);
        var depths = ByteBuffer.allocate(bytes).order(off.order()).put(0, off, 2 * bytes, bytes);
        board.setGrass(true, 1);
        var on = VulkanBoardPreview.render(board, view.target(), view.commands(), buffer, 0);
        int ink = 0, clear = 0;
        for (int y = HEIGHT / 2 - 54; y < HEIGHT / 2 + 54; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int p = 4 * (y * WIDTH + x);
                if (on.getFloat(2 * bytes + p) <= depths.getFloat(p) + 4 * Math.ulp(1f)) { continue; }
                if (x < WIDTH / 3) { ink++; }
                if (x > WIDTH * 2 / 3) { clear++; }
            }
        }
        if (clear == 0 || (step == 0 ? ink == 0 : ink != 0)) {
            throw new AssertionError("Grass under artwork at step " + step + ": " + ink + " printed, " + clear + " clear");
        }
        board.setGrass(false, 1);
        camera.camera.zoom = BoardGeometry.width() / 138;
        camera.center(BoardGeometry.center(MARK, 0));
    }

    private boolean check(VulkanBoardSession view) throws IOException {
        var board = view.board();
        board.setGrass(false, 1);
        var picking = board.picking();
        if (step == 1 || step == 2) {
            expect(picking, MARK, 0, step == 2 ? "dark" : "red");
            expect(picking, MARK, .65f, "red");
            expect(picking, BRIDGE, 0, "deck");
            expect(picking, POOL, 0, "bed");
            expect(picking, ICE, 0, "ice");
            expect(picking, ROOF, 0, "roof");
            expect(picking, PARK, 0, "parking");
            if (picking.objects().get("roof").geometry().anchorLevel() < 2.9f
                  || picking.objects().get("bed").geometry().anchorLevel() > -1.9f) {
                throw new AssertionError("Decals must lie on the actual roof and lakebed");
            }
        }
        try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            int bytes = WIDTH * HEIGHT * 4;
            int center = (HEIGHT / 2 * WIDTH + WIDTH / 2) * 4;
            if (step == 0) { bare = ByteBuffer.allocate(3 * bytes).order(pixels.order()).put(0, pixels, 0, 3 * bytes); }
            for (int i = bytes; i < 3 * bytes; i += 4) {
                if (bare.getInt(i) != pixels.getInt(i)) { throw new AssertionError("Paint changed ID/depth at " + i); }
            }
            int value = pixels.get(center) & 255;
            if (step == 1) {
                red = value;
                if (red < (pixels.get(center + 1) & 255) + 45 || pixels.getInt(center) == bare.getInt(center)) {
                    throw new AssertionError("Missing red paint at the centre");
                }
            } else if (step == 2 && value >= red - 30) {
                throw new AssertionError("Paint order or tint ignored");
            } else if (step == 3 && value != red) {
                throw new AssertionError("Fresh and edited board paint disagree");
            } else if (step == 4 && pixels.getInt(center) != bare.getInt(center)) {
                throw new AssertionError("Removed decal survived a revision");
            }
            if (step <= 1) { grass(view, readback); }
        }
        return ++step < 5;
    }
}
