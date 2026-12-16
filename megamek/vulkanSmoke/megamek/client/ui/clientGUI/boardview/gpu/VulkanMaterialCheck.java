/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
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
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** A single installation must keep lights independent of shared textures and update them as the sun sets. */
final class VulkanMaterialCheck {
    private static final int WIDTH = 960, HEIGHT = 640;
    private static final Coords HANGAR = new Coords(10, 6);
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
        board.setHex(8, 8, platform);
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
        board.getHex(1, 9).setDecorations(List.of(new BoardDecoration("greenhouse", "prop",
              "buildings/authored/frontier-hydroponics", null, 0, 0, 0, false, 1, BoardDecoration.Placement.ground(), 0)));
        board.getHex(9, 9).setDecorations(List.of(new BoardDecoration("flowers", "prop",
              "scenery/parks/garden-bed", null, 0, 0, 0, false, 1, BoardDecoration.Placement.ground(), 0)));
        BoardSceneryLayouts.convert(board);
        return GpuEditorTerrainPreviews.scene(board);
    }

    static void verify(String device, boolean offsets) throws IOException {
        var scene = scene();
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var revision = new VulkanScene.Load(scene, camera, DAY).build();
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
        }, false, offsets, null, view -> {
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                camera.camera.zoom = .27f;
                camera.center(BoardGeometry.center(new Coords(5, 8), 0));
                checkGrid(view, buffer);
                checkRoof(view.units(), scene.tile(HANGAR));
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
        System.out.println("Verified billboard lighting, elevator finishes, wet mud, beach sand and colony road lights");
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
    private static void checkGrid(VulkanBoardSession view, VulkanBuffer buffer) {
        var settings = TerrainSettings.current();
        var tuning = settings.geometry();
        float dark = 0;
        for (int shade = 0; shade <= 1; shade++) {
            var geometry = new BoardGeometry.Tuning(tuning.hexScale(), tuning.unitScale(), tuning.unitHeightScale(),
                  tuning.levelHeight(), shade, tuning.multiHexUnitScale(), tuning.transitions(), tuning.padding());
            try (var ignored = TerrainSettings.use(new TerrainSettings(geometry, settings.relief(), settings.revision(),
                  settings.terrainRevision(), settings.switches()))) {
                var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), buffer, 0);
                float brightness = mean(pixels, 0, 0, WIDTH, HEIGHT);
                if (shade == 0) { dark = brightness; }
                else if (brightness <= dark + .1f) {
                    throw new AssertionError("Board brightness with grid " + dark + ", without " + brightness);
                }
            }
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
