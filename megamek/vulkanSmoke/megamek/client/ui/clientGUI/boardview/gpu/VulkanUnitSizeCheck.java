/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import megamek.common.board.Board;
import megamek.common.board.Coords;

/** Check which settings applied to a live unit also change the installed terrain. */
final class VulkanUnitSizeCheck {
    private VulkanUnitSizeCheck() { }

    static void verify() {
        var plain = GpuEditorTerrainPreviews.scene(Board.createEmptyBoard(5, 5));
        var at = new Coords(2, 2);
        var other = new Coords(0, 0);
        var limb = new BoardScene.Feature("salvage/arm", 0, 0, 0, 1, 1, 0, BoardScene.FeatureKind.LIMB);
        var tiles = new ArrayList<>(plain.tiles());
        tiles.set(VulkanScene.id(plain, at) - 1, plain.tile(at).withStanding(List.of(limb)));
        var scene = plain.withTiles(List.copyOf(tiles));
        var camera = VulkanMapPreview.camera(scene, null, 1);
        var day = BoardAtmosphere.DEFAULTS;
        var state = new GpuBoardState();
        var cache = new VulkanScene.EditCache();
        var original = new VulkanScene.Load(scene, camera, day, state, false);
        var without = new VulkanScene.Load(plain, camera, day);
        var g = BoardGeometry.tuning();
        try {
            BoardGeometry.tune(new BoardGeometry.Tuning(g.hexScale(), g.unitScale() * .75f, g.unitHeightScale(),
                  g.levelHeight(), g.gridShade(), g.multiHexUnitScale(), g.transitions(), g.padding()));
            if (original.current(BoardSwitches.BASE) || !without.current(BoardSwitches.BASE)) {
                throw new AssertionError("Only the terrain with a limb needs a new build");
            }
            var first = original.build(cache);
            var resized = new VulkanScene.Load(scene, camera, day, state, false);
            var next = resized.build(cache);
            var arm = first.roofs().get(at);
            var changed = next.roofs().get(at);
            if (arm == null || changed == null || !next.picking().hasLimbs()
                  || Math.abs(changed.getWidth() - arm.getWidth() * .75f) > .01f
                  || Math.abs(changed.min.z - arm.min.z) > .01f) {
                throw new AssertionError("Expected a smaller limb at the original support " + arm + " -> " + changed);
            }
            var support = first.picking().surfaces().get(at);
            if (support == null || next.picking().surfaces().get(at) != support) {
                throw new AssertionError("Resizing a limb discarded the ground beneath it");
            }
            var surface = first.picking().surfaces().get(other);
            if (surface == null || next.picking().surfaces().get(other) != surface) {
                throw new AssertionError("Resizing a limb discarded an unrelated surface");
            }
            BoardGeometry.tune(new BoardGeometry.Tuning(g.hexScale(), g.unitScale() * .75f, g.unitHeightScale() * .8f,
                  g.levelHeight(), g.gridShade() * .8f, g.multiHexUnitScale() * .8f, g.transitions(), g.padding()));
            if (!resized.current(BoardSwitches.BASE)
                  || new VulkanScene.Load(scene, camera, day, state, false).build(cache)
                        .picking().surfaces().get(other) != surface) {
                throw new AssertionError("Unit height, multi-hex size or grid shade discarded terrain");
            }
            BoardGeometry.tune(new BoardGeometry.Tuning(g.hexScale(), g.unitScale(), g.unitHeightScale(),
                  g.levelHeight() + 1, g.gridShade(), g.multiHexUnitScale(), g.transitions(), g.padding()));
            if (without.current(BoardSwitches.BASE)
                  || new VulkanScene.Load(scene, camera, day, state, false).build(cache)
                        .picking().surfaces().get(other) == surface) {
                throw new AssertionError("Level height retained stale terrain");
            }
            var removed = new VulkanScene.Load(plain, camera, day, state, false).build(cache);
            if (removed.picking().hasLimbs() || removed.roofs().containsKey(at)) {
                throw new AssertionError("Clearing a limb left a cached model on the ground");
            }
        } finally {
            BoardGeometry.tune(g);
        }
    }
}
