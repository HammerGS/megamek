/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.Set;

import megamek.common.Hex;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.TilesetScenery;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;

class BoardBuildingDesignTest {
    @Test void mixedFacadeAtlasesProtectWindowsAndRoofs() throws Exception {
        var root = java.nio.file.Path.of("data/models/board/textures/structures");
        var wall = GpuMaterialMaps.board("structures/lunar/habitat-wall");
        var habitat = GpuMaterialMaps.packPixels(wall, GpuMaterialMaps.Layout.COLOR);
        var windows = javax.imageio.ImageIO.read(GpuMaterialMaps.emission(wall).map());
        assertEquals(habitat.width(), windows.getWidth());
        assertEquals(habitat.height(), windows.getHeight());
        for (int offset : new int[] { 0, habitat.height() / 2 }) {
            int row = offset + habitat.height() / 8;
            assertEquals(0, habitat.value(row * habitat.width() + 40, 3), "Window stays unpainted");
            assertNotEquals(0, windows.getRGB(40, row) & 0xFFFFFF, "Window lights at night");
            assertEquals(255, habitat.value((row + habitat.height() / 8) * habitat.width() + 40, 3),
                  "Wall panel receives tint");
            assertEquals(0, windows.getRGB(40, row + habitat.height() / 8) & 0xFFFFFF, "Wall stays dark");
        }
        // The standard kits' far atlases (tools/buildings/far_levels.py): what glows there (a lit window without a pane of
        // its own) stays unpainted, their walls take the tint.
        java.util.List<java.nio.file.Path> atlases;
        try (var files = java.nio.file.Files.list(root.resolve("buildings"))) {
            atlases = files.filter(file -> file.getFileName().toString().matches("building-.*-far_albedo\\.png")).toList();
        }
        assertFalse(atlases.isEmpty());
        for (var file : atlases) {
            var albedo = javax.imageio.ImageIO.read(file.toFile());
            var emission = javax.imageio.ImageIO.read(file.resolveSibling(file.getFileName().toString().replace("_albedo", "_emission")).toFile());
            double litPaint = 0, lit = 0, painted = 0;
            for (int y = 0; y < albedo.getHeight(); y++) {
                for (int x = 0; x < albedo.getWidth(); x++) {
                    double share = (albedo.getRGB(x, y) >>> 24) / 255.0;
                    int glow = emission.getRGB(x, y);
                    if (share > .98) { painted++; }
                    if ((glow >> 16 & 255) + (glow >> 8 & 255) + (glow & 255) > 60) { lit++; litPaint += share; }
                }
            }
            assertTrue(lit == 0 || litPaint / lit < .25, file + ": lit windows stay unpainted at far LOD");
            assertTrue(painted / (albedo.getWidth() * albedo.getHeight()) > .05, file + ": walls receive tint at far LOD");
        }
        for (var lod : GpuBuilding.kit("buildings/lunar_habitat/lunar_habitat").lods()) {
            var data = (RigidGlb.Data) lod;
            assertTrue(data.buildingPaint.contains("structures/lunar/habitat-wall"));
            assertTrue(data.paintMasks.contains("structures/lunar/habitat-wall"));
        }
    }

    @Test void paintMaskedMipsKeepTheUnpaintedColourAndThePaintedShareOfTheLight() {
        // A painted white wall beside unpainted dark glass, as a building's far atlas holds them (alpha: the paint mask).
        byte[] pixels = { -1, -1, -1, -1, 32, 32, 32, 0 };
        byte[] mip = ColorMipmaps.levels(pixels, 2, 1, ColorMipmaps.Kind.PAINT)[1];
        double glass = GpuColor.linear(0x20 / 255f), mean = (1 + glass) / 2;
        assertEquals(GpuColor.display((float) mean) * 255, mip[0] & 255, 1, "The glass keeps its share of the colour");
        assertEquals(255 / (1 + glass), mip[3] & 255, 1, "The paint tints its share of the light");
    }

    @Test void buildingFeaturesCarryTintAndOnlyIsolatedBuildingsRotate() {
        Coords at = new Coords(2, 2);
        Hex hex = new Hex(0, "building:1:0;bldg_elev:2;bldg_cf:15", "");
        var colours = BoardDecoration.Colours.of("#72949b");
        hex.setAppearance(Map.of("building", new HexAppearance(null, null, null, null, colours, 45)));
        var models = TilesetScenery.structureModels(hex);
        var feature = BoardFeatures.capture(hex, at, models).stream().filter(f -> f.kind() == BoardScene.FeatureKind.BUILDING).findFirst().orElseThrow();
        assertEquals(-45, feature.rotation()); assertEquals(colours, feature.colours());
        Hex incoming = new Hex(0, "building:1:8;bldg_elev:2;bldg_cf:15", "");
        feature = BoardFeatures.capture(hex, at, models, cell -> cell.equals(at.translated(0)) ? incoming : null)
              .stream().filter(f -> f.kind() == BoardScene.FeatureKind.BUILDING).findFirst().orElseThrow();
        assertEquals(0, feature.rotation()); assertEquals(colours, feature.colours());
        hex.addTerrain(new Terrain(Terrains.BUILDING, 1, true, 8));
        assertEquals(0, BoardFeatures.capture(hex, at, models).stream()
              .filter(f -> f.kind() == BoardScene.FeatureKind.BUILDING).findFirst().orElseThrow().rotation());
    }

    @Test void placeholderKitsUseConnectedPiecesAndTheAuthoredDemoUsesVolumes() {
        for (int weight = 1; weight <= 4; weight++) {
            for (int buildingClass = 0; buildingClass <= 3; buildingClass++) {
                Hex hex = new Hex(0, "building:" + weight + ":0;bldg_class:" + buildingClass + ";bldg_elev:2", "");
                String asset = TilesetScenery.genericBuilding(hex);
                for (var footprint : HexAppearance.Footprint.values()) {
                    var kit = GpuBuilding.kit(TilesetScenery.footprint(asset, footprint));
                    assertNotNull(kit, asset);
                    assertTrue(kit.roles().keySet().stream().anyMatch(role -> role.startsWith("base")));
                    assertTrue(kit.roles().keySet().stream().anyMatch(role -> role.startsWith("floor")));
                    for (var lod : kit.lods()) {
                        var data = (RigidGlb.Data) lod;
                        assertFalse(data.buildingPaint.isEmpty(), asset + " retains paint regions through kit generation");
                        assertTrue(data.buildingPaint.stream().noneMatch(id -> id.contains("glass") || id.contains("roof")),
                              asset + " excludes glazing and roof finishes");
                    }
                    assertTrue(kit.roles().keySet().stream().anyMatch(role -> role.startsWith("roof")));
                }
            }
        }
        String authored = "buildings/debug/debug-authored";
        assertFalse(TilesetScenery.singleHexBuilding(authored));
        assertTrue(megamek.common.board.BuildingVolumes.of(authored).present());
        var data = (RigidGlb.Data) GpuAuthoredBuilding.load(authored).getFirst();
        assertEquals(Set.of("structures/buildings/debug-panels#paint"), data.buildingPaint,
              "The demo paints its walls while preserving the neutral roofs, labels and storey bands");
        assertFalse(TilesetScenery.singleHexBuilding("buildings/lunar_habitat/lunar_habitat"));
        assertFalse(TilesetScenery.singleHexBuilding("buildings/fuel_tanks/fuel_tank_light"));
    }
}
