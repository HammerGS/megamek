/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardBillboard;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardSceneryLayouts;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** A single installation must keep lights independent of shared textures and update them as the sun sets. */
final class VulkanMaterialCheck {
    private static final int WIDTH = 960, HEIGHT = 640;
    private static final Coords PLATFORM = new Coords(8, 8);
    private static final Coords HANGAR = new Coords(10, 6);
    private static final Coords GREENHOUSE = new Coords(1, 9);
    private static final BoardAtmosphere.Settings DAY = new BoardAtmosphere.Settings(11, 0, 0, 2, 0, 0);
    private static final BoardAtmosphere.Settings NIGHT = new BoardAtmosphere.Settings(23, 0, 0, 2, 0, 0);

    private VulkanMaterialCheck() { }

    private static BoardScene scene() {
        var board = Board.createEmptyBoard(11, 11);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                boolean road = x == 6 && y >= 6;
                boolean mud = x >= 3 && x <= 4 && y >= 7 && y <= 9;
                var hex = new Hex(0, y < 5 ? "water:1" : road ? "road:1:9" : mud ? "mud:1" : "", "grass");
                if (road) {
                    hex.setAppearance(Map.of("road", new HexAppearance(null, null, "colony-slabs", null)));
                }
                board.setHex(x, y, hex);
            }
        }
        var platform = new Hex(2, "", "grass");
        platform.addTerrain(new Terrain(Terrains.SOLARIS_ELEVATOR, 0, true, 1));
        board.setHex(PLATFORM, platform);
        var hangar = new Hex(0, "building:2:0;bldg_elev:2;bldg_cf:40", "grass");
        hangar.setAppearance(Map.of("building", new HexAppearance(null, "buildings/standard/hangar-medium", null, null)));
        board.setHex(HANGAR, hangar);
        for (int x : new int[] { 1, 3 }) {
            var sign = BoardBillboard.DEFAULT.with("decal0", "decal/billboards/3_1/test-card")
                  .with("lights", Boolean.toString(x == 1));
            var placement = BoardDecoration.Placement.surface("ground", "top", 1);
            board.getHex(x, 5).setDecorations(List.of(new BoardDecoration("sign" + x, "prop", BoardBillboard.ASSET,
                  null, 0, 0, 0, false, 1, placement, 0).withBillboard(sign)));
        }
        board.getHex(GREENHOUSE).setDecorations(List.of(new BoardDecoration("greenhouse", "prop",
              "buildings/authored/frontier-hydroponics", null, 0, 0, 0, false, 1, BoardDecoration.Placement.ground(), 0)));
        board.getHex(9, 9).setDecorations(List.of(new BoardDecoration("flowers", "prop",
              "scenery/parks/garden-bed", null, 0, 0, 0, false, 1, BoardDecoration.Placement.ground(), 0)));
        BoardSceneryLayouts.convert(board);
        return GpuEditorTerrainPreviews.scene(board);
    }

    private static void concreteDrop(BoardCamera camera) {
        var board = Board.createEmptyBoard(5, 5);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                board.setHex(x, y, new Hex(x < 3 ? 2 : 0, "pavement:1", ""));
            }
        }
        // A natural hex adds terrain profiles to the entire board, including the concrete wall.
        for (boolean profile : new boolean[] { false, true }) {
            if (profile) { board.setHex(4, 4, new Hex(0, "", "grass")); }
            var scene = GpuEditorTerrainPreviews.scene(board);
            var revision = new VulkanScene.Load(scene, camera, DAY).build();
            if (revision.planting().needsProfile() != profile || revision.projectedOnly()) {
                throw new AssertionError("Cast retaining walls need panel coordinates with terrain profile " + profile);
            }
        }
    }

    private static void checkModelOffsets() {
        var textures = VulkanTextures.pack();
        var tint = new float[] { 1, .25f, .5f, 1 };
        var first = new VulkanModel.Material("first", tint, .7f, 0, 0, null, null, null, null, 0, false, true);
        var second = new VulkanModel.Material("second", tint.clone(), .7f, 0, 0, null, null, null, null, 0, false, true);
        var plain = new VulkanModel.Material("plain", tint, .7f, 0, 0, null, null, null, null, 0, false, false);
        float offset = textures.modelSurface(first);
        int words = textures.surfaceData().length;
        if (textures.modelSurface(plain) == offset || textures.modelSurface(second) != offset
              || textures.surfaceData().length != words + 16) {
            throw new AssertionError("Share identical model parameters across meshes and keep paint masks distinct");
        }
    }

    static void verify(String device, boolean offsets) throws IOException {
        checkModelOffsets();
        var scene = scene();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        concreteDrop(camera);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var revision = new VulkanScene.Load(scene, camera, DAY).build();
            if (revision.projectedOnly()) {
                throw new AssertionError("Elevator panels must retain their explicit texture coordinates");
            }
            for (var part : BoardElevator.Part.values()) {
                revision.textures().layer(VulkanScene.boardMaterial(part.material));
            }
            if (revision.translucentDraws() <= revision.paintDraws()) {
                throw new AssertionError("Hydroponics glass missing from the pane pass");
            }
            var textures = revision.textures();
            int mulch = textures.layer(VulkanScene.boardMaterial("terrain/surfaces/concrete-mulch"));
            var relief = textures.surfaceData();
            if (relief.length <= 4 * mulch || (relief[4 * mulch] == 0 && relief[4 * mulch + 1] == 0)) {
                throw new AssertionError("Garden bed lost its height map");
            }
            var flower = VulkanScene.boardMaterial("vegetation/cactus-flower-cutout");
            if (revision.fading().isEmpty() || flower.scatter() <= 0
                  || !VulkanTextures.hasChannelMap(textures.coordinate(flower))) {
                throw new AssertionError("Missing flower cutout edges or scattering map");
            }
            return revision;
        }, true, offsets, null, view -> {
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                camera.camera.zoom = .27f;
                checkPanes(view, buffer, camera);
                camera.center(BoardGeometry.center(PLATFORM, 0));
                checkElevator(view, buffer, scene);
                checkRoof(view.units(), scene.tile(HANGAR));
                camera.center(BoardGeometry.center(new Coords(5, 8), 0));
                checkGrid(view, buffer, camera);
                var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                // The mud patch has a dark wet finish. Exposed dry soil is much brighter.
                float mud = mean(pixels, 60, 180, 200, 200);
                if (mud > 105 || mud < 45) { throw new AssertionError("Mud brightness " + mud); }
                camera.center(BoardGeometry.center(new Coords(5, 5), 0));
                pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                float beach = mean(pixels, 410, 180, 140, 42);
                if (beach < 130) { throw new AssertionError("Missing sandy shore " + beach); }
                view.board().atmosphere(NIGHT);
                camera.center(BoardGeometry.center(new Coords(6, 8), 0));
                pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                int studs = 0;
                for (int y = 0; y < HEIGHT; y++) {
                    for (int x = WIDTH / 2 - 60; x < WIDTH / 2 + 60; x++) {
                        if ((pixels.get(4 * (y * WIDTH + x)) & 255) > 225) { studs++; }
                    }
                }
                if (studs < 20) { throw new AssertionError("Missing colony slab lights " + studs); }
                camera.setIsometric(true);
                camera.orbit(-45, 25);
                camera.camera.zoom = .24f;
                camera.center(BoardGeometry.center(new Coords(2, 5), 0).add(0, 0, 24));
                for (var sky : List.of(NIGHT, DAY)) {
                    view.board().atmosphere(sky);
                    pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                    float on = mean(pixels, 160, 330, 120, 36);
                    float off = mean(pixels, 680, 330, 120, 36);
                    if (sky == NIGHT ? on < off + 40 : Math.abs(on - off) > 12) {
                        throw new AssertionError("Billboards at " + sky + " lit " + on + ", unlit " + off);
                    }
                }
            }
            return false;
        });
        checkDeckMud(device, offsets);
        System.out.println("Verified EID greenhouse panes, billboards, elevator finishes, mud, sand and road lights");
    }

    /** Between the roof beams, the first glass panel's diagonal crosses its centre at (6, 37, 26). */
    private static void checkPanes(VulkanBoardSession view, VulkanBuffer buffer, BoardCamera camera) {
        var board = view.board();
        int owner = VulkanScene.id(board.scene(), GREENHOUSE);
        float scale = BoardGeometry.hexScale();
        camera.center(BoardGeometry.center(GREENHOUSE, 0).add(6 * scale, 37 * scale, 26 * scale));
        for (boolean eid : new boolean[] { true, false }) {
            board.eid(eid);
            var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), buffer, 0);
            var inverse = new Matrix4();
            VulkanCamera.pixelToWorld(inverse, board.projection(), WIDTH, HEIGHT);
            var point = new Vector3();
            int edges = 0, interior = 0;
            for (int y = HEIGHT / 2 - 8; y < HEIGHT / 2 + 8; y++) {
                for (int x = WIDTH / 2 - 8; x < WIDTH / 2 + 8; x++) {
                    int at = 4 * (y * WIDTH + x);
                    float depth = pixels.getFloat(8 * WIDTH * HEIGHT + at);
                    float z = point.set(x + .5f, y + .5f, depth).prj(inverse).z / scale;
                    if (depth > 0 && z < 25) { interior++; }
                    if (Math.abs(z - 26) > .05f) { continue; }
                    if (!eid || pixels.getInt(4 * WIDTH * HEIGHT + at) != owner) {
                        throw new AssertionError("Unexpected greenhouse depth or owner");
                    }
                    if ((pixels.get(at + 1) & 255) > (pixels.get(at) & 255) + 32) { edges++; }
                }
            }
            if ((eid && edges < 8) || interior < 180) {
                throw new AssertionError("Hydroponics roof EID " + eid + ", edges " + edges + ", interior " + interior);
            }
        }
    }

    /** The bridge's mud darkens the walking surface without tinting nearby ground. */
    private static void checkDeckMud(String device, boolean offsets) throws IOException {
        record Light(float deck, float field) { }
        var shots = new ArrayList<Light>(2);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = .2f;
        var deck = BoardGeometry.center(new Coords(3, 3), 2);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            camera.center(deck);
            var span = VulkanBridgeFallCheck.span(HexAppearance.NATURAL_BRIDGE, !shots.isEmpty());
            return new VulkanScene.Load(span, camera, DAY).build();
        }, false, offsets, null, view -> {
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                float top = centerLight(view, buffer);
                camera.center(BoardGeometry.center(new Coords(5, 5), 0));
                shots.add(new Light(top, centerLight(view, buffer)));
                return shots.size() < 2;
            }
        });
        var dry = shots.getFirst();
        var mud = shots.getLast();
        if (mud.deck() >= dry.deck() - 5 || Math.abs(mud.field() - dry.field()) > 2) {
            throw new AssertionError("Bridge lighting dry " + dry + ", muddy " + mud);
        }
    }

    private static float centerLight(VulkanBoardSession view, VulkanBuffer buffer) {
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
        return mean(pixels, WIDTH / 2 - 20, HEIGHT / 2 - 20, 40, 40);
    }

    /** The same installed records travel in both directions, including a held frame and the return to rest. */
    private static void checkElevator(VulkanBoardSession view, VulkanBuffer buffer, BoardScene high) {
        int id = VulkanScene.id(high, PLATFORM);
        var tiles = new ArrayList<>(high.tiles());
        var top = high.tile(PLATFORM);
        var ground = BoardScene.Tile.Ground.plain(0, -1, top.surface());
        tiles.set(id - 1, new BoardScene.Tile(PLATFORM, ground, top.features(), top.cover(), false, false,
              top.text(), null, null, top.fireSmoke(), false, top.minimap()));
        var low = high.withTiles(List.copyOf(tiles));
        var landscape = BoardScene.Landscape.of(high, DAY, null);
        var terrain = new VulkanElevators.Terrain();
        var distances = new float[5];
        for (var destination : List.of(high, low)) {
            var playback = new UnitPlayback();
            var trip = BoardScene.TileTransition.of(destination == low ? high : low, destination);
            playback.accept(List.of(trip), destination, ignored -> false);
            for (int sample = 0; sample <= 4; sample++) {
                playback.advance(sample == 0 ? 0 : trip.seconds() / 4 / UnitMotion.Speed.NORMAL.rate,
                      UnitMotion.Speed.NORMAL);
                var posed = terrain.present(destination, playback.transition(), landscape);
                if (posed.tiles() != high.tiles() || !view.board().units(posed, playback)) {
                    throw new AssertionError("Replaced the terrain or its passengers during a lift");
                }
                float depth = platformDepth(view, buffer, id);
                if (platformDepth(view, buffer, id) != depth) { throw new AssertionError("Paused lift moved"); }
                int step = destination == low ? 4 - sample : sample;
                if (destination == high) { distances[step] = depth; }
                else if (Math.abs(depth - distances[step]) > 1e-5f) { throw new AssertionError("Lift did not return"); }
                float z = BoardGeometry.surfaceZ(destination.tile(PLATFORM)) + playback.liftOffset(PLATFORM);
                float fraction = step / 4f;
                float expected = fraction * fraction * (3 - 2 * fraction) * BoardGeometry.surfaceZ(top);
                if (Math.abs(z - expected) > .001f) { throw new AssertionError("Passenger left the platform"); }
            }
        }
        float span = distances[4] - distances[0];
        if (Math.abs(span) < 1e-5f || Math.abs((distances[1] - distances[0]) / span - .15625f) > .01f
              || Math.abs((distances[2] - distances[0]) / span - .5f) > .01f) {
            throw new AssertionError("Incorrect elevator depth curve " + java.util.Arrays.toString(distances));
        }
        view.board().units(high, new UnitPlayback());
        if (platformDepth(view, buffer, id) != distances[4]) { throw new AssertionError("Stale elevator transform"); }
        System.out.println("Verified double lift trip at depth samples " + java.util.Arrays.toString(distances));
    }

    private static float platformDepth(VulkanBoardSession view, VulkanBuffer buffer, int id) {
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
        int centre = (HEIGHT / 2) * WIDTH + WIDTH / 2;
        if (pixels.getInt((WIDTH * HEIGHT + centre) * 4) != id) { throw new AssertionError("Lost lift ID"); }
        return pixels.getFloat((2 * WIDTH * HEIGHT + centre) * 4);
    }

    /** The crest carries the unit, not any of the shell's fittings. Leave the game height alone. */
    private static void checkRoof(VulkanUnits units, BoardScene.Tile tile) {
        var position = BoardGeometry.center(HANGAR, tile.elevation() + tile.cover().height());
        float level = BoardGeometry.level();
        float seated = UnitPlacement.roofLift(tile, position, units::roofDeck);
        position.z += .125f * level;
        float stepping = UnitPlacement.roofLift(tile, position, units::roofDeck);
        position.z += .125f * level;
        if (seated <= 0 || seated > .5f * level || Math.abs(stepping - seated * .5f) > .001f
              || UnitPlacement.roofLift(tile, position, units::roofDeck) > .001f) {
            throw new AssertionError("Hangar deck height " + seated + " while leaving " + stepping);
        }
    }

    /** The live grid setting must reach the installed board without replacing its textures. */
    private static void checkGrid(VulkanBoardSession view, VulkanBuffer buffer, BoardCamera camera) throws IOException {
        // Offscreen boards leave the grid to the caller. Use the window's ink pass and the live shade slider.
        var check = new VulkanInkCheck(view, camera, buffer);
        var tuning = BoardGeometry.tuning().withGridShade(BoardGeometry.gridShade());
        try (var grid = new VulkanHexInk(view.gpu(), view.filters().cache(), view.target(), true)) {
            BoardGeometry.tune(tuning.withGridShade(0));
            float dark = mean(check.grid(grid), 0, 0, WIDTH, HEIGHT);
            BoardGeometry.tune(tuning.withGridShade(1));
            float brightness = mean(check.grid(grid), 0, 0, WIDTH, HEIGHT);
            if (brightness <= dark + .1f) {
                throw new AssertionError("Board brightness with grid " + dark + ", without " + brightness);
            }
        } finally {
            BoardGeometry.tune(tuning);
        }
    }

    private static float mean(ByteBuffer pixels, int left, int top, int width, int height) {
        long total = 0;
        for (int y = top; y < top + height; y++) {
            for (int x = left; x < left + width; x++) {
                int at = 4 * (y * WIDTH + x);
                total += (pixels.get(at) & 255) + (pixels.get(at + 1) & 255) + (pixels.get(at + 2) & 255);
            }
        }
        return (float) total / (width * height * 3);
    }
}
