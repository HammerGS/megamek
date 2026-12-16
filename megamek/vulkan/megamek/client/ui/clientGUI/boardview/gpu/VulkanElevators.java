/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanIndexedBatch;

/** Retain the extended platform, its table and the pit. Only the first two move while a change plays. */
final class VulkanElevators {
    /** A rising platform uses the new terrain. A descending one keeps the previous machinery until it settles. */
    static final class Terrain {
        private BoardScene.TileTransition trip;
        private List<BoardScene.Tile> source, raised;
        private BoardGround ground;

        BoardScene present(BoardScene scene, BoardScene.TileTransition change, BoardScene.Landscape last) {
            if (change == null || change.changes().isEmpty()) {
                trip = null;
                source = raised = null;
                ground = null;
                return scene;
            }
            if (trip != change || source != scene.tiles()) {
                trip = change;
                source = scene.tiles();
                ArrayList<BoardScene.Tile> mixed = null;
                for (var platform : change.changes()) {
                    var at = platform.coords();
                    if (scene.tile(at) == platform.high()) { continue; }
                    if (mixed == null) { mixed = new ArrayList<>(source); }
                    mixed.set(VulkanScene.id(scene, at) - 1, platform.high());
                }
                if (mixed == null) {
                    raised = source;
                    ground = scene.ground();
                } else if (last != null && last.source().tiles().equals(mixed)) {
                    raised = last.source().tiles();
                    ground = last.source().ground();
                } else {
                    raised = List.copyOf(mixed);
                    ground = BoardGround.since(null, raised, null);
                }
            }
            return scene.withTerrain(raised, ground);
        }
    }

    private record Draw(int draw, int first, float[] pose, float[] sphere, float centre) {
        void move(VkCommandBuffer cmd, VulkanIndexedBatch batch, float scale, float z) {
            pose[2] = z;
            pose[6] = scale;
            sphere[2] = centre * scale + z;
            batch.updateInstances(cmd, first, pose);
            batch.updateBounds(cmd, draw, sphere);
        }
    }

    private static final class Lift {
        final float top, pit, ceiling;
        final List<Draw> platform = new ArrayList<>();
        Draw table;
        float shown, next;

        Lift(BoardScene.Tile tile, BoardElevator.Lift lift) {
            top = shown = next = BoardGeometry.surfaceZ(tile);
            pit = lift == null ? Float.NaN : lift.pit();
            ceiling = lift == null ? Float.NaN : lift.ceiling();
        }

        void move(VkCommandBuffer cmd, VulkanIndexedBatch batch) {
            shown = next;
            float offset = shown - top;
            for (var part : platform) { part.move(cmd, batch, 1, offset); }
            if (table == null) { return; }
            // The girders under the deck travel rigidly. The table closes around the fixed pit floor.
            float scale = Math.max(.001f, 1 + offset / (ceiling - pit));
            table.move(cmd, batch, scale, pit * (1 - scale));
        }
    }

    private final Map<Coords, Lift> lifts = new HashMap<>();
    private UnitPlayback playback;
    private BoardScene.TileTransition previous;
    private float progress;

    void emit(BoardScene.Tile tile, BoardElevator.Lift lift, VulkanGround.Sink sink) {
        var at = tile.coords();
        lifts.put(at, new Lift(tile, lift));
        for (var section : BoardElevator.Section.values()) {
            for (var entry : lift.parts().entrySet()) {
                var part = entry.getKey();
                var faces = entry.getValue();
                for (int i = 0; i < faces.size(); i++) {
                    if (lift.section(part, i) != section) { continue; }
                    var corners = TerrainPanels.liftPanel(lift, part, faces.get(i));
                    sink.textured(at, part.material, corners[0], corners[1], corners[2]);
                }
            }
            sink.endHex(0);
        }
    }

    /** After clustering, the ordered non-level runs of one hex are still its deck, table and fixed pit. */
    void index(VulkanScene.Revision revision) {
        var picking = revision.picking();
        if (picking.classic()) {
            // A tileset column travels whole, with its painted top and no separate machinery.
            for (var tile : picking.scene().tiles()) {
                if (BoardFeatures.shaft(tile)) { lifts.put(tile.coords(), new Lift(tile, null)); }
            }
        }
        if (lifts.isEmpty()) { return; }
        index(revision, 0, revision.firstRoad(), picking.classic());
        int paint = revision.trees().firstCaster() - revision.translucentDraws();
        index(revision, paint, paint + revision.paintDraws(), true);
    }

    private void index(VulkanScene.Revision revision, int from, int end, boolean rigid) {
        var mesh = revision.batch();
        for (int draw = from; draw < end; draw++) {
            int first = mesh.commands()[draw * InstancePass.COMMAND_WORDS + 4];
            int start = first * InstancePass.INSTANCE_FLOATS;
            int id = (int) mesh.instances()[start + 13];
            var tile = revision.picking().scene().tiles().get(id - 1);
            var lift = lifts.get(tile.coords());
            if (lift == null || !rigid && lift.table != null) { continue; }
            var pose = Arrays.copyOfRange(mesh.instances(), start, start + InstancePass.INSTANCE_FLOATS);
            var bounds = Arrays.copyOfRange(mesh.bounds(), 4 * draw, 4 * draw + 4);
            var part = new Draw(draw, first, pose, bounds, bounds[2]);
            if (rigid || lift.platform.isEmpty()) { lift.platform.add(part); }
            else if (Float.isFinite(lift.pit)) { lift.table = part; }
        }
    }

    void track(UnitPlayback current) { playback = current; }

    boolean apply(VkCommandBuffer cmd, VulkanIndexedBatch batch) {
        if (playback == null || lifts.isEmpty()) { return false; }
        var change = playback.transition();
        float phase = playback.transitionProgress();
        if (change == previous && phase == progress) { return false; }
        previous = change;
        progress = phase;
        for (var lift : lifts.values()) { lift.next = lift.top; }
        if (change != null) {
            for (var item : change.changes()) {
                var lift = lifts.get(item.coords());
                if (lift != null) { lift.next = item.height(phase); }
            }
        }
        boolean moved = false;
        for (var lift : lifts.values()) {
            if (lift.shown == lift.next) { continue; }
            if (!moved) { batch.beginUpdates(cmd); }
            lift.move(cmd, batch);
            moved = true;
        }
        if (moved) { batch.endUpdates(cmd); }
        return moved;
    }
}
