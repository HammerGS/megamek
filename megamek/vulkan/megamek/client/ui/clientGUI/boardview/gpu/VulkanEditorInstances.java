/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.FloatArray;
import org.megamek.render.InstancePass;
import org.megamek.render.math.Matrix4;
import org.megamek.render.vulkan.VulkanIndexedBatch;

/** Only the installed editor board retains source records for pieces that can change before the next build. */
final class VulkanEditorInstances {
    private static final int STRIDE = InstancePass.INSTANCE_FLOATS;
    private static final float[] HIDDEN = new float[STRIDE];

    private static final class Entry {
        final int first;
        final float[] original;
        final boolean floor;
        boolean hidden;
        float[] preview;
        VulkanTrees.Placement tree;

        Entry(int first, float[] original, boolean floor) {
            this.first = first;
            this.original = original;
            this.floor = floor;
        }

        float[] shown() { return hidden ? HIDDEN : preview == null ? original : preview; }
    }

    private final FloatArray compact = new FloatArray(8);
    private final Map<Coords, List<Entry>> infrastructure = new HashMap<>();
    private final Map<String, List<Entry>> objects = new HashMap<>();
    private final Map<Integer, float[]> changes = new HashMap<>();
    private Set<Coords> replaced = Set.of();
    private VulkanFlags flags;

    /** Packing can reorder top draws. Read their owners after that permutation, before the upload. */
    void index(BoardScene scene, VulkanScene.Batch batch, List<String> names, VulkanTrees trees, VulkanFlags flags) {
        this.flags = flags;
        var data = batch.instances();
        for (int at = 0; at < data.length; at += STRIDE) {
            int name = (int) data[at + 8];
            boolean route = data[at + 9] != 0;
            if (name == 0 && !route) { continue; }
            boolean floor = data[at + 10] != 0;
            data[at + 8] = data[at + 9] = data[at + 10] = 0;
            var entry = new Entry(at / STRIDE, Arrays.copyOfRange(data, at, at + STRIDE), floor);
            if (route) {
                var owner = scene.tiles().get((int) data[at + 13] - 1).coords();
                infrastructure.computeIfAbsent(owner, ignored -> new ArrayList<>()).add(entry);
            }
            if (name > 0) { objects.computeIfAbsent(names.get(name - 1), ignored -> new ArrayList<>()).add(entry); }
        }
        if (!names.isEmpty()) { trees.editor(this, names); }
    }

    void tree(String name, VulkanTrees.Placement tree) { objects.get(name).getFirst().tree = tree; }

    boolean contains(String name) { return objects.containsKey(name); }

    void move(String name, Matrix4 delta, int owner) {
        for (var entry : objects.get(name)) {
            if (delta == null) { entry.preview = null; }
            else if (entry.floor) { entry.preview = HIDDEN; }
            else {
                var record = entry.original.clone();
                var pose = new Matrix4(delta).mul(VulkanPlacement.original(entry.original));
                if (entry.tree != null && GpuTreeInstances.instanceable(pose)) {
                    // Upright trees continue to sway and use their usual impostor at long range.
                    compact.clear();
                    GpuTreeInstances.append(compact, pose);
                    System.arraycopy(compact.items, 0, record, 0, 7);
                } else {
                    VulkanPlacement.place(record, 0, pose);
                }
                record[13] = owner;
                entry.preview = record;
            }
            if (entry.tree != null) { entry.tree.replace(entry.shown()); }
            if (flags != null && entry.first >= flags.firstInstance
                  && entry.first < flags.firstInstance + flags.flags.size()) {
                flags.moved.set(entry.first - flags.firstInstance, delta != null);
            }
            changes.put(entry.first, entry.shown());
        }
    }

    void routes(Set<Coords> next) {
        if (next == replaced) { return; }
        for (var at : replaced) {
            if (!next.contains(at)) { replace(at, false); }
        }
        for (var at : next) {
            if (!replaced.contains(at)) { replace(at, true); }
        }
        replaced = next;
    }

    private void replace(Coords at, boolean hide) {
        for (var entry : infrastructure.getOrDefault(at, List.of())) {
            entry.hidden = hide;
            changes.put(entry.first, entry.shown());
        }
    }

    boolean apply(VkCommandBuffer cmd, VulkanIndexedBatch batch) {
        if (changes.isEmpty()) { return false; }
        batch.beginUpdates(cmd);
        changes.forEach((first, record) -> batch.updateInstances(cmd, first, record));
        batch.endUpdates(cmd);
        changes.clear();
        return true;
    }
}
