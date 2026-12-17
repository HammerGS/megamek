/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.board.Coords;
import megamek.common.planetaryConditions.PlanetaryConditions;
import org.megamek.render.vulkan.VulkanBuffer;

/** Same authored example, poses and assets as the OpenGL references in GpuAuthoredBuildingSmokeTest. */
final class VulkanAuthoredCheck {
    private static final Coords HPG = new Coords(13, 10);
    private static final Coords ARENA = new Coords(28, 10);
    private static final Coords CHURCH = new Coords(28, 17);

    private VulkanAuthoredCheck() { }

    static boolean collapse() { return "collapse".equals(System.getProperty("checkAuthored")); }
    static boolean enabled() { return collapse() || Boolean.getBoolean("checkAuthored"); }

    static GpuMapSource collapsed(File input) {
        var board = GpuBoardWindow.loadPreview(input);
        board.collapseBuilding(HPG);
        return new GpuMapSource(GpuBoardWindow.previewGame(board, new PlanetaryConditions()), null, null);
    }

    static void verify(VulkanScene.Picking picking) {
        var scene = picking.scene();
        if (collapse()) {
            var lost = scene.tile(HPG);
            if (lost.cover().height() != 0 || lost.cover().collapsedHeight() <= 0) {
                throw new AssertionError("Collapsed share lost its original height or kept live cover");
            }
        }
        var field = new Ray(BoardGeometry.center(ARENA, 32), new Vector3(0, 0, -1));
        var open = picking.pointed(field).floor();
        if (open == null || !ARENA.equals(open.coords()) || !"ground".equals(open.receiver())) {
            throw new AssertionError("Arena field lost its open center " + open);
        }
        int supported = 0, above = 0, floors = 0;
        for (var tile : scene.tiles()) {
            if (tile.cover().reference() == null || tile.cover().height() == 0) { continue; }
            var ray = new Ray(BoardGeometry.center(tile.coords(), 64), new Vector3(0, 0, -1));
            var point = picking.pointed(ray);
            var floor = point.floor();
            if (floor == null || !tile.coords().equals(floor.coords()) || !"building".equals(floor.receiver())) {
                continue;
            }
            float z = ray.origin.z - (float) Math.sqrt(floor.distance());
            if (GpuLosResult.pointedLevel(z) != tile.elevation() + tile.cover().height()) {
                throw new AssertionError("Unexpected standing height " + z + " on " + tile.coords());
            }
            supported++;
            if (tile.cover().height() > 1) {
                var inside = new Ray(BoardGeometry.center(tile.coords(), tile.elevation() + 1.5f), ray.direction);
                var slab = picking.pointed(inside).floor();
                if (slab != null && "building".equals(slab.receiver())) {
                    float height = inside.origin.z - (float) Math.sqrt(slab.distance());
                    if (GpuLosResult.pointedLevel(height) == tile.elevation() + 1) { floors++; }
                }
            }
            if (point.surface() != null && ray.origin.z - Math.sqrt(point.surface().distance()) > z + BoardGeometry.level()) {
                above++;
            }
        }
        if (supported < 10 || above == 0) {
            throw new AssertionError("Expected support below the dish, got " + supported + " roofs and " + above + " details");
        }
        if (collapse() != (floors > 0)) {
            throw new AssertionError("Exposed " + floors + " floors, collapsed " + collapse());
        }
        System.out.printf("Verified %d authored roofs, %d with raised details, %d exposed floors and an open field%n",
              supported, above, floors);
    }

    static void capture(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path) throws IOException {
        var board = view.board();
        var scene = board.scene();
        int w = view.target().width(), h = view.target().height();
        for (var focus : List.of(HPG, ARENA, CHURCH)) {
            camera.setIsometric(true);
            camera.camera.zoom = focus.equals(HPG) ? 1.15f : focus.equals(ARENA) ? .27f : .19f;
            var target = BoardGeometry.center(focus, 1);
            if (focus.equals(HPG)) {
                camera.orbit(-90, 0);
                target.add(-65, 0, 180);
            }
            if (focus.equals(CHURCH)) { target.add(0, 36, 18); }
            camera.center(target);
            var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            String name = focus.equals(HPG) ? "hpg" : focus.equals(ARENA) ? "arena" : "church";
            VulkanBoardPreview.save(pixels, path.resolve("authored-" + name + ".png"));
            int matches = 0;
            for (int y = h / 16; y < h; y += Math.max(1, h / 19)) {
                for (int x = w / 16; x < w; x += Math.max(1, w / 24)) {
                    var hit = board.pick(x, y, w, h);
                    if (hit == null || !"building".equals(hit.receiver())) { continue; }
                    int p = y * w + x;
                    if (pixels.getInt(4 * (w * h + p)) != VulkanScene.id(scene, hit.coords())) { continue; }
                    var ray = VulkanCamera.ray(camera, x, y, w, h);
                    var at = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance()));
                    float depth = (1 - at.prj(camera.camera.combined).z) * .5f;
                    if (Math.abs(pixels.getFloat(4 * (2 * w * h + p)) - depth) < 1e-5f) { matches++; }
                }
            }
            if (matches < 8) { throw new AssertionError(name + " only matched " + matches + " building samples"); }
            System.out.printf("Verified %s with %d matching shell depths and cell IDs%n", name, matches);
            if (focus.equals(ARENA)) { arena(view, readback, pixels); }
        }
    }

    private static void arena(VulkanBoardSession view, VulkanBuffer readback, ByteBuffer pixels) {
        int w = view.target().width(), h = view.target().height();
        if (w < 640 || h < 480) { return; }
        // Follow the arc of the sunlit roof. A vertical strip crosses its inner edge into the stands.
        int changes = 0;
        for (int row = 0; row < 36; row++) {
            int y = h / 2 - 82 + row;
            int left = w / 2 - 247 - row / 2;
            for (int x = left; x < left + 19; x++) {
                int p = (y * w + x) * 4;
                changes += Math.abs(Byte.toUnsignedInt(pixels.get(p)) - Byte.toUnsignedInt(pixels.get(p + 4)));
            }
        }
        if (changes > 4 * 19 * 36) { throw new AssertionError("Striped arena roof " + changes); }
        int bytes = w * h * 4;
        var before = ByteBuffer.allocate(bytes).order(pixels.order()).put(0, pixels, 0, bytes);
        var board = view.board();
        board.setGrass(false, 1);
        var bare = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
        board.setGrass(true, 1);
        int meadow = 0;
        for (int p = 0; p < w * h; p++) {
            if (before.getInt(p * 4) == bare.getInt(p * 4)) { continue; }
            if (Math.abs(p % w - w / 2) < 38 && Math.abs(p / w - h / 2 - 24) < 14) {
                throw new AssertionError("Grass penetrated the pitch at " + p % w + ", " + p / w);
            }
            meadow++;
        }
        if (meadow < 100) { throw new AssertionError("Missing meadow around arena"); }
        System.out.printf("Verified sunlit roof, clear field and %d grass pixels around the arena%n", meadow);
    }
}
