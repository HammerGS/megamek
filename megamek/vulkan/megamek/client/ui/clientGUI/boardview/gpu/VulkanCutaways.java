/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    private Set<Building> hidden = new HashSet<>();
    private Set<Building> occupied = new HashSet<>();

    private static final class Building {
        final List<BoundingBox> footprints = new ArrayList<>(1);
        final IntArray slots = new IntArray(3);
        final FloatArray poses = new FloatArray(3 * STRIDE);
    }

    void include(BoardScene.Tile tile, BoundingBox bounds) {
        if (tile.cover().interiors() != BuildingInteriors.NO && bounds.isValid()) {
            buildings.computeIfAbsent(tile.coords(), ignored -> new Building()).footprints.add(new BoundingBox(bounds));
        }
    }

    boolean present() { return !buildings.isEmpty(); }

    /** Consume the temporary building tag in the packed copy. A frame and its panes share source poses. */
    void index(BoardScene scene, FloatArray instances, int first, BitSet unpowered) {
        for (int at = first; at < instances.size; at += STRIDE) {
            if (instances.items[at + 11] == 0) { continue; }
            int index = (int) instances.items[at + 13] - 1;
            // A static building never uses the wind lane. Keep its outage in the pose restored after a cutaway.
            instances.items[at + 11] = unpowered.get(index) ? -1 : 0;
            var owner = scene.tiles().get(index).coords();
            var building = buildings.get(owner);
            if (building != null) {
                building.slots.add(at / STRIDE);
                building.poses.addAll(instances.items, at, STRIDE);
            }
        }
    }

    /** Only changes of occupancy touch the instance buffer or invalidate the cached shadows. */
    boolean apply(VkCommandBuffer cmd, VulkanIndexedBatch batch, VulkanScene.Picking picking, List<BoundingBox> units) {
        if (buildings.isEmpty() || units.isEmpty() && hidden.isEmpty()) { return false; }
        occupied.clear();
        for (var unit : units) {
            for (var tile : picking.nearby(unit)) {
                var building = buildings.get(tile.coords());
                if (building == null || occupied.contains(building)) { continue; }
                for (var box : building.footprints) {
                    if (box.intersects(unit)) {
                        occupied.add(building);
                        break;
                    }
                }
            }
        }
        if (occupied.equals(hidden)) { return false; }
        batch.beginUpdates(cmd);
        for (var building : hidden) {
            if (!occupied.contains(building)) { show(cmd, batch, building, true); }
        }
        for (var building : occupied) {
            if (!hidden.contains(building)) { show(cmd, batch, building, false); }
        }
        batch.endUpdates(cmd);
        var previous = hidden;
        hidden = occupied;
        occupied = previous;
        return true;
    }

    private void show(VkCommandBuffer cmd, VulkanIndexedBatch batch, Building building, boolean show) {
        for (int i = 0; i < building.slots.size; i++) {
            if (show) { System.arraycopy(building.poses.items, i * STRIDE, restore, 0, STRIDE); }
            batch.updateInstances(cmd, building.slots.items[i], show ? restore : HIDDEN);
        }
    }
}
