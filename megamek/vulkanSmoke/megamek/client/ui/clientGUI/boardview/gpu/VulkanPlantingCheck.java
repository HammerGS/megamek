/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import megamek.common.board.Coords;

/** Exercise window-thread load capture without allocating GPU resources or loading a second map. */
final class VulkanPlantingCheck {
    private VulkanPlantingCheck() { }

    static void verify() {
        var tree = new BoardScene.Feature("tree-oak", 3, 4, 30, 1, 2, 0, BoardScene.FeatureKind.TREE);
        var bush = new BoardScene.Feature("scatter-plant", 2, 3, 0, 1, 1, 0, BoardScene.FeatureKind.SCATTER);
        var woods = tile(0).withFeatures(List.of(tree, bush));
        var field = tile(1);
        var scene = new BoardScene(0, 2, 1, List.of(woods, field), List.of(), List.of(), -1, "", List.of());
        var burned = scene.withTiles(List.of(woods.withoutGroundCover(false), field.withoutGroundCover(false)));
        var cleared = scene.withTiles(List.of(woods.withStanding(List.of()), field.withoutGroundCover(false)));
        var camera = VulkanMapPreview.camera(scene, null, 1);
        var state = new GpuBoardState();
        var day = BoardAtmosphere.DEFAULTS;
        var vacuum = AtmospherePreset.LUNAR.settings(.5);
        var initial = new VulkanScene.Load(scene, camera, day, state, false);
        var lunar = new VulkanScene.Load(scene, camera, vacuum, state, false);
        if (lunar.roots != null || !lunar.scene.tile(0, 0).features().isEmpty()) {
            throw new AssertionError("Airless terrain inherited the game's plants");
        }
        var unseen = field.withFeatures(List.of(tree, bush));
        var past = new VulkanScene.Load(scene.withTiles(List.of(woods, unseen)), camera, day, state, true);
        if (!past.planting.features(unseen).isEmpty()) {
            throw new AssertionError("An unvisited replay hex grew plants absent from the original board");
        }
        new VulkanScene.Load(cleared, camera, day, state, true);
        var live = new VulkanScene.Load(scene, camera, day, state, false);
        if (!live.planting.field(field) || !live.planting.features(woods).equals(woods.features())) {
            throw new AssertionError("A preview or replay cleared the live board");
        }
        new VulkanScene.Load(burned, camera, vacuum, state, false);
        var review = new VulkanScene.Load(scene, camera, day, state, true);
        if (review.planting.field(field) || !review.planting.features(woods).equals(List.of(tree))) {
            throw new AssertionError("A scorch must spare standing trees and permanently clear scatter");
        }
        new VulkanScene.Load(cleared, camera, day, state, false);
        var rebuilt = new VulkanScene.Load(scene, camera, day, state, false);
        if (rebuilt.scene.tiles() != scene.tiles() || !rebuilt.planting.features(woods).isEmpty()
              || rebuilt.planting.field(field) || rebuilt.planting.field(woods)) {
            throw new AssertionError("Rebuilding from an old capture restored cleared planting or changed tile identity");
        }
        var editor = new VulkanScene.Load(scene, camera, day);
        for (var load : List.of(initial, editor)) {
            if (!load.planting.features(woods).equals(woods.features()) || !load.planting.field(field)) {
                throw new AssertionError("A later revision changed another terrain job's planting");
            }
        }
    }

    private static BoardScene.Tile tile(int x) {
        return new BoardScene.Tile(new Coords(x, 0), BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.GRASS),
              List.of(), BoardScene.Cover.NONE, false, false, List.of(), null, null, BoardFireSmoke.NONE, false, null);
    }
}
