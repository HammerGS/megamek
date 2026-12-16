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
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanIndexedBatch;

/** Only the installed editor board retains source records for pieces that can change before the next build. */
final class VulkanEditorInstances {
    private static final int STRIDE = InstancePass.INSTANCE_FLOATS;
    private static final float[] HIDDEN = new float[STRIDE];

    private record Entry(int first, float[] original) { }

    private final Map<Coords, List<Entry>> infrastructure = new HashMap<>();
    private final Map<Integer, float[]> changes = new HashMap<>();
    private Set<Coords> replaced = Set.of();

    /** Packing can reorder top draws. Read their owners after that permutation, before the upload. */
    void index(BoardScene scene, VulkanScene.Batch batch) {
        var data = batch.instances();
        for (int at = 0; at < data.length; at += STRIDE) {
            if (data[at + 9] == 0) { continue; }
            data[at + 9] = 0;
            var record = Arrays.copyOfRange(data, at, at + STRIDE);
            record[8] = 0;
            var owner = scene.tiles().get((int) record[13] - 1).coords();
            infrastructure.computeIfAbsent(owner, ignored -> new ArrayList<>()).add(new Entry(at / STRIDE, record));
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
            changes.put(entry.first(), hide ? HIDDEN : entry.original());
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
