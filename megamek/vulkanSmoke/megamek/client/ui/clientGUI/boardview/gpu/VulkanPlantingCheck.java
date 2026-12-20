/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.InstancePass;
import org.megamek.render.math.Vector3;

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

    /** Overpack one patch so a casualty would let previously rejected crystals take root. */
    static void colonies() {
        var at = new Coords(2, 2);
        var plants = new ArrayList<BoardScene.Feature>();
        for (int i = 0; i < 17; i++) {
            plants.add(new BoardScene.Feature("crystal/single-pointed", 0, 0, 17 * i, 1, 2, 0, BoardScene.FeatureKind.TREE));
        }
        var plain = GpuEditorTerrainPreviews.scene(Board.createEmptyBoard(5, 5));
        var tiles = new ArrayList<>(plain.tiles());
        int index = at.getX() * plain.height() + at.getY();
        tiles.set(index, tiles.get(index).withStanding(List.copyOf(plants)));
        var scene = plain.withTiles(List.copyOf(tiles));
        var camera = VulkanMapPreview.camera(scene, null, 1);
        var state = new GpuBoardState();
        var cache = new VulkanScene.EditCache();
        new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache);
        if (!state.planting().poses.isEmpty()) { throw new AssertionError("Uninstalled planting changed the board"); }
        var request = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS, state, false);
        request.build(cache);
        request.planting.install(state.planting());
        var saved = state.planting().poses(at);
        if (saved.size() != plants.size() || saved.values().stream().noneMatch(Optional::isEmpty)
              || saved.get(plants.getFirst()).isEmpty()) {
            throw new AssertionError("Missing accepted or rejected colony members");
        }
        plants.removeFirst();
        var expected = plants.stream().flatMap(feature -> saved.get(feature).stream())
              .map(pose -> pose.getTranslation(new Vector3())).toList();
        tiles.set(index, tiles.get(index).withStanding(List.copyOf(plants)));
        var changed = scene.withTiles(List.copyOf(tiles));
        var revision = new VulkanScene.Load(changed, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache);
        var actual = plants(revision, scene, at);
        if (expected.isEmpty() || !expected.equals(actual)) { throw new AssertionError("Colony moved after damage"); }
        raised();
    }

    /**
     * The editor has no planting history and keeps the unchanged slices of the previous build. Raising a planted hex
     * must lift its plants onto the new ground and leave the plants of a kept slice where they stood.
     */
    private static void raised() {
        var edited = new Coords(2, 2);
        var kept = new Coords(TerrainLod.CHUNK_SIZE + 1, 2);
        var tree = List.of(new BoardScene.Feature("vegetation/tree-broad", 3, 4, 30, 1, 2, 0,
              BoardScene.FeatureKind.TREE));
        var cache = new VulkanScene.EditCache();
        BoardCamera camera = null;
        List<Vector3> low = null, beside = null;
        for (int level : new int[] { 1, 3 }) {
            var board = Board.createEmptyBoard(TerrainLod.CHUNK_SIZE + 2, 5);
            board.setHex(edited, new Hex(level));
            var plain = GpuEditorTerrainPreviews.scene(board);
            var tiles = new ArrayList<>(plain.tiles());
            for (var at : List.of(edited, kept)) {
                int index = at.getX() * plain.height() + at.getY();
                tiles.set(index, tiles.get(index).withStanding(tree));
            }
            var scene = plain.withTiles(List.copyOf(tiles));
            if (camera == null) { camera = VulkanMapPreview.camera(scene, null, 1); }
            var revision = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build(cache);
            var raised = plants(revision, scene, edited);
            var still = plants(revision, scene, kept);
            if (low == null) {
                low = raised;
                beside = still;
                continue;
            }
            boolean lifted = !raised.isEmpty() && raised.size() == low.size();
            for (int i = 0; lifted && i < raised.size(); i++) {
                var from = low.get(i);
                var to = raised.get(i);
                lifted = from.x == to.x && from.y == to.y
                      && Math.abs(to.z - from.z - 2 * BoardGeometry.level()) < BoardGeometry.level() / 4;
            }
            if (cache.reused() == 0 || !lifted || beside.isEmpty() || !beside.equals(still)) {
                throw new AssertionError("Raising " + edited + " moved its plants from " + low + " to " + raised
                      + " and the kept slice's from " + beside + " to " + still);
            }
        }
        System.out.println("Verified editor-raised plants on their new ground and a kept slice's plants unmoved");
    }

    /** Caster runs contain one near instance per visible plant of a hex, independent of the current zoom. */
    private static List<Vector3> plants(VulkanScene.Revision revision, BoardScene scene, Coords at) {
        var result = new ArrayList<Vector3>();
        var batch = revision.batch();
        var data = batch.instances();
        int owner = VulkanScene.id(scene, at);
        for (int i = revision.trees().firstCaster() * InstancePass.JOB_WORDS; i < batch.jobs().length;
              i += InstancePass.JOB_WORDS) {
            for (int p = 0; p < batch.jobs()[i + 2]; p++) {
                int k = (batch.jobs()[i] + p) * InstancePass.INSTANCE_FLOATS;
                if (data[k + 13] == owner) {
                    result.add(new Vector3(data[k], data[k + 1], data[k + 2]));
                }
            }
        }
        return result;
    }

    private static BoardScene.Tile tile(int x) {
        return new BoardScene.Tile(new Coords(x, 0), BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.GRASS),
              List.of(), BoardScene.Cover.NONE, false, false, List.of(), null, null, BoardFireSmoke.NONE, false, null);
    }
}
