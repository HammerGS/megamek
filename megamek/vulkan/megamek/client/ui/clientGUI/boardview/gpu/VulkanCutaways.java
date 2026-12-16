/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.BuildingInteriors;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanIndexedBatch;

/** Tactical view hides the whole occupied shell before either light or camera culls its instances. */
final class VulkanCutaways {
    private static final int STRIDE = InstancePass.INSTANCE_FLOATS;
    private static final float[] HIDDEN = new float[STRIDE];
    private final float[] restore = new float[STRIDE];
    private final Map<Coords, Building> buildings = new HashMap<>();
    private int hidden;

    private static final class Building {
        final BoundingBox bounds = new BoundingBox().inf();
        final IntArray slots = new IntArray();
        final FloatArray poses = new FloatArray();
        boolean occupied, hidden;
    }

    void include(BoardScene.Tile tile, BoundingBox bounds) {
        if (tile.cover().interiors() != BuildingInteriors.NO && bounds.isValid()) {
            buildings.computeIfAbsent(tile.coords(), ignored -> new Building()).bounds.ext(bounds);
        }
    }

    boolean present() { return !buildings.isEmpty(); }

    /** Consume the temporary building tag in the packed copy. A frame and its panes share source poses. */
    void index(BoardScene scene, FloatArray instances, int first) {
        for (int at = first; at < instances.size; at += STRIDE) {
            if (instances.items[at + 11] == 0) { continue; }
            instances.items[at + 11] = 0;
            var owner = scene.tiles().get((int) instances.items[at + 13] - 1).coords();
            var building = buildings.get(owner);
            if (building != null) {
                building.slots.add(at / STRIDE);
                building.poses.addAll(instances.items, at, STRIDE);
            }
        }
    }

    /** Only changes of occupancy touch the instance buffer or invalidate the cached shadows. */
    boolean apply(VkCommandBuffer cmd, VulkanIndexedBatch batch, VulkanScene.Picking picking, List<BoundingBox> units) {
        if (buildings.isEmpty() || units.isEmpty() && hidden == 0) { return false; }
        for (var unit : units) {
            for (var tile : picking.nearby(unit)) {
                var building = buildings.get(tile.coords());
                if (building != null && building.bounds.intersects(unit)) { building.occupied = true; }
            }
        }
        boolean changed = false;
        for (var building : buildings.values()) {
            if (building.hidden != building.occupied) {
                if (!changed) { batch.beginUpdates(cmd); }
                changed = true;
                building.hidden = building.occupied;
                hidden += building.hidden ? 1 : -1;
                for (int i = 0; i < building.slots.size; i++) {
                    if (!building.hidden) { System.arraycopy(building.poses.items, i * STRIDE, restore, 0, STRIDE); }
                    batch.updateInstances(cmd, building.slots.items[i], building.hidden ? HIDDEN : restore);
                }
            }
            building.occupied = false;
        }
        if (changed) { batch.endUpdates(cmd); }
        return changed;
    }
}
