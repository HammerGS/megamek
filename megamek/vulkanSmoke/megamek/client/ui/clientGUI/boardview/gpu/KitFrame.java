/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.Configuration;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;

/** Fixed reference layouts and assets for Vulkan/OpenGL comparison. */
final class KitFrame {
    private KitFrame() { }

    private static void prepare() {
        GdxNativesLoader.load();
        String data = System.getProperty("megamek.vulkan.data");
        if (data != null) { Configuration.setDataDir(new File(data)); }
    }

    static VulkanModel load(boolean industrial, int lod) {
        prepare();
        var builder = new VulkanModel.Builder();
        if (industrial) {
            // The connected pair in GpuIndustrialSmokeTest. Keep its coordinates for the same placement seeds.
            var a = new Coords(2, 2);
            var b = new Coords(3, 2);
            var tiles = new ArrayList<BoardScene.Tile>();
            for (int x = 0; x < 6; x++) {
                for (int y = 0; y < 5; y++) {
                    var at = new Coords(x, y);
                    List<BoardScene.Feature> features = List.of();
                    if (a.equals(at) || b.equals(at)) {
                        Hex hex = new Hex(0);
                        hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, a.equals(at) ? 4 : 5));
                        String asset = "buildings/saxarba/misc/heavy_industrial_" + (a.equals(at) ? "a" : "b");
                        features = BoardFeatures.capture(hex, at, Map.of(Terrains.INDUSTRIAL, asset));
                    }
                    tiles.add(tile(at, features));
                }
            }
            var scene = new BoardScene(0, 6, 5, tiles, List.of(), List.of(), -1, "", List.of());
            for (Coords at : List.of(a, b)) {
                var layout = BoardIndustrial.layout(scene, scene.tile(at));
                var offset = BoardGeometry.center(at, 0).sub(BoardGeometry.center(a, 0)).scl(1 / BoardGeometry.hexScale());
                builder.add(BoardIndustrial.model(layout, lod), offset);
            }
        } else {
            var feature = new BoardScene.Feature("buildings/standard/building-heavy", 0, 0, 0, 1, 4, 0,
                  BoardScene.FeatureKind.BUILDING);
            var at = tile(new Coords(5, 2), List.of(feature));
            var kit = GpuBuilding.kit(feature.asset(), feature.footprintScale());
            // GpuTerrain holds the last authored mesh when a building has fewer levels than the prop rule.
            int level = Math.min(lod, kit.lods().size() - 1);
            builder.add(ConnectedKit.model(kit, level, 4, new int[6], 0, GpuBuilding.seed(at, feature), "heavy"),
                  Vector3.Zero);
        }
        return builder.build();
    }

    private static BoardScene.Tile tile(Coords coords, List<BoardScene.Feature> features) {
        var ground = BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.CONCRETE);
        return new BoardScene.Tile(coords, ground, features, BoardScene.Cover.NONE, false, false, List.of(), null,
              null, BoardFireSmoke.NONE, false, null);
    }

    static List<VulkanModel> trees(int count) {
        prepare();
        var root = new File(Configuration.dataDir(), "models/board");
        var source = RigidGlb.source(root, "vegetation/tree");
        var data = RigidGlb.loadLods(source, root.toPath());
        return data.subList(0, count).stream().map(model -> VulkanModel.from((RigidGlb.Data) model)).toList();
    }

}
