/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.units.Terrains;
import org.megamek.render.InstancePass;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Check visible sheets, their support depth, and the decision to coat paved surfaces only once discovered. */
final class VulkanIceCheck {
    private static final int WIDTH = 840, HEIGHT = 420;

    private static final Coords THAW = new Coords(4, 3);

    private final VulkanScene.EditCache cache = new VulkanScene.EditCache();
    private boolean thawed;
    private long mapBytes;

    static void verify(String device, boolean offsets) throws IOException {
        new VulkanIceCheck().run(device, offsets);
        verifySnapshotRegions();
    }

    private static void verifySnapshotRegions() {
        var view = new BoardProjectionCamera();
        view.viewportWidth = view.viewportHeight = 100;
        view.position.set(0, 0, 10);
        var camera = new VulkanCamera();
        var regions = new VulkanWaterRegions();
        var lakes = new BoundingBox[] {
              new BoundingBox().inf().ext(-35, 0, 0), new BoundingBox().inf().ext(35, 0, 0)
        };
        var ice = new BoundingBox[] { new BoundingBox().inf().ext(-25, 0, 0).ext(25, 0, 0) };
        view.zoom = .5f;
        view.update();
        if (regions.include(lakes, camera, view, 100, 100, 40) || regions.pixels() != 0) {
            throw new AssertionError("Reflection padding pulled off-screen lakes into a dry view");
        }
        view.zoom = 1;
        view.update();
        if (!regions.include(lakes, camera, view, 100, 100, 12) || regions.count != 2
              || regions.pixels() >= regions.bounds.width * regions.bounds.height) {
            throw new AssertionError("Copied the dry gap between lakes");
        }
        if (!regions.include(ice, camera, view, 100, 100, 1) || regions.count != 1
              || !regions.copies[0].equals(regions.bounds)) {
            throw new AssertionError("Overlapping ice and water snapshot regions");
        }
        regions.reset();
        if (regions.pixels() != 0 || !regions.bounds.isEmpty()) {
            throw new AssertionError("Snapshot survived a camera change");
        }
        System.out.println("Verified dry views, separate lakes and overlapping water and ice snapshots");
    }

    private void run(String device, boolean offsets) throws IOException {
        var board = Board.createEmptyBoard(11, 7);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                String terrain = switch (x) {
                    case 1, 9 -> "road:1:9;black_ice:1";
                    case 2, 3 -> "water:2";
                    case 4, 5 -> "water:2;ice:1";
                    case 6, 7 -> "ice:1";
                    default -> "";
                };
                // Reverse the lunar step halfway along the ice edge, as on Alice Classic.
                int elevation = (x == 7 && y < 3 || x == 8 && y >= 3) ? 1 : 0;
                var hex = new Hex(elevation, terrain, x == 7 || x == 8 ? "lunar" : "grass");
                if (x == 9) { hex.getTerrain(Terrains.BLACK_ICE).detectBlackIce(); }
                board.setHex(x, y, hex);
            }
        }
        var scene = GpuEditorTerrainPreviews.scene(board);
        board.setHex(THAW, new Hex(0, "water:2", "grass"));
        var edited = GpuEditorTerrainPreviews.scene(board);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        var center = BoardGeometry.center(new Coords(5, 3), 0);
        var light = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, empty -> {
            camera.camera.zoom = BoardGeometry.width() / 94;
            camera.center(center);
            var load = new VulkanScene.Load(thawed ? edited : scene, camera, light);
            load.palette = empty.assets().palette;
            var revision = load.build(cache);
            verifyCoats(revision);
            var maps = revision.ice().maps();
            if (!thawed) {
                mapBytes = (long) maps.color().remaining() + maps.data().remaining();
            } else if (!maps.resident() || maps.palette() != load.palette.ice()) {
                throw new AssertionError("Thawing one hex repacked the installed ice maps");
            }
            return revision;
        }, false, offsets, null, view -> {
            // On this small edit the entire incremental upload fits within one copy of the ice textures.
            if (thawed && view.board().uploadBytes() >= mapBytes) {
                throw new AssertionError("Ice textures re-uploaded after thawing one hex");
            }
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                for (int width : new int[] { 94, 44 }) {
                    camera.camera.zoom = BoardGeometry.width() / width;
                    camera.center(center);
                    var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                    verifyPixels(thawed ? edited : scene, pixels, width, camera);
                }
            }
            if (thawed) { return false; }
            thawed = true;
            return true;
        });
        System.out.println("Verified land and lake ice, sloping edges, open leads, road glaze, support depth and editor thaw");
    }

    private static void verifyCoats(VulkanScene.Revision revision) {
        if (!revision.projectedOnly()) {
            throw new AssertionError("Road coats and ice should not require explicit UVs in the ground pass");
        }
        var plan = revision.ice();
        if (plan == null || plan.firstSheet() >= revision.opaqueDraws()) {
            throw new AssertionError("Missing frozen lake");
        }
        var batch = revision.batch();
        int[] ranges = plan.coats();
        int known = 0, hidden = 0;
        for (int pair = 0; pair < ranges.length; pair += 2) {
            for (int draw = ranges[pair]; draw < ranges[pair + 1]; draw++) {
                int slot = batch.commands()[draw * InstancePass.COMMAND_WORDS + 4] * InstancePass.INSTANCE_FLOATS;
                int column = ((int) batch.instances()[slot + 13] - 1) / revision.picking().scene().height();
                if (column == 1) { hidden++; }
                if (column == 9 && batch.instances()[slot + 15] == 2 && draw >= revision.firstRoad()) { known++; }
            }
        }
        if (hidden != 0 || known == 0) { throw new AssertionError("Road glaze must follow black ice discovery"); }
    }

    private void verifyPixels(BoardScene scene, ByteBuffer pixels, int width, BoardCamera camera) {
        int[] count = new int[scene.width()], bright = new int[scene.width()];
        int[] foot = new int[scene.width()], icyFoot = new int[scene.width()];
        double[] depth = new double[scene.width()];
        int idAtEdit = VulkanScene.id(scene, THAW), editPixels = 0, editBright = 0;
        double editDepth = 0;
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            int id = pixels.getInt(4 * (WIDTH * HEIGHT + i));
            if (id <= 0 || id > scene.width() * scene.height()) { continue; }
            var owner = scene.tiles().get(id - 1);
            int x = owner.coords().getX();
            count[x]++;
            depth[x] += pixels.getFloat(4 * (2 * WIDTH * HEIGHT + i));
            int red = pixels.get(i * 4) & 255;
            int b = pixels.get(i * 4 + 2) & 255;
            boolean ice = b >= 145 && red >= 110 && b + 5 >= red;
            if (ice) { bright[x]++; }
            // The picking ID belongs to the uphill mesh even inside the downhill hex's footprint.
            if (owner.elevation() > 0) {
                var below = BoardGeometry.tile(scene,
                      camera.focus.x + (i % WIDTH + .5f - WIDTH / 2) * camera.camera.zoom,
                      camera.focus.y - (i / WIDTH + .5f - HEIGHT / 2) * camera.camera.zoom);
                if (below != null && below.elevation() == 0 && below.frozen() != owner.frozen()) {
                    foot[x]++;
                    if (ice) { icyFoot[x]++; }
                }
            }
            if (id == idAtEdit) {
                editPixels++;
                if (ice) { editBright++; }
                editDepth += pixels.getFloat(4 * (2 * WIDTH * HEIGHT + i));
            }
        }
        for (int x = 3; x <= 7; x++) {
            if (count[x] < 1000 || (x == 3 ? bright[x] > count[x] / 4 : bright[x] < count[x] / 2)) {
                throw new AssertionError("Open water, lake or land ice at " + width + " px, column " + x
                      + ", bright pixels " + bright[x] + " of " + count[x]);
            }
        }
        // The high ice ends before the dry foot. Low ice breaks up on the foot of the dry hill.
        if (foot[7] < 100 || icyFoot[7] > foot[7] / 20
              || foot[8] < 100 || icyFoot[8] < foot[8] / 6 || icyFoot[8] > foot[8] * 4 / 5) {
            throw new AssertionError("Slope ice at " + width + " px, dry foot " + icyFoot[7] + "/" + foot[7]
                  + ", frozen foot " + icyFoot[8] + "/" + foot[8]);
        }
        // In reversed depth the continuous frozen surface is above the water and level with the adjacent land.
        double lake = depth[5] / count[5], land = depth[6] / count[6], water = depth[3] / count[3];
        if (editPixels < 500 || (editBright > editPixels / 2) == thawed
              || Math.abs(editDepth / editPixels - (thawed ? water : lake)) > (lake - water) * .25) {
            throw new AssertionError("Wrong colour or depth at thawed=" + thawed + ", width=" + width
                  + ", pixels=" + editBright + "/" + editPixels + ", delta="
                  + (editDepth / editPixels - water) / (lake - water));
        }
        if (lake <= water || Math.abs(lake - land) > (lake - water) * .25) {
            throw new AssertionError("Wrong support depth for lake ice at " + width + " px");
        }
    }
}
