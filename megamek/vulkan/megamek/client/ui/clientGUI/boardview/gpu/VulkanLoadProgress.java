/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import megamek.client.ui.clientGUI.boardview.gpu.TerrainLoadProgress.SectionState;
import megamek.client.ui.clientGUI.boardview.gpu.TerrainLoadProgress.Sections;
import megamek.client.ui.clientGUI.boardview.gpu.TerrainLoadProgress.Status;

/** One revision's column-major build queue. Only the loader adds jobs and retires them, in submission order. */
final class VulkanLoadProgress {
    record Snapshot(int percent, Sections sections, List<Status> details, TerrainLoadProgress.Step task) { }

    final TerrainLoadProgress task = new TerrainLoadProgress();
    private final int columns, rows;
    private final ArrayDeque<TerrainLoadProgress> active = new ArrayDeque<>();
    private int ready;
    private Sections sections;

    VulkanLoadProgress(int width, int height) {
        columns = Math.ceilDiv(width, GpuTerrain.CHUNK_SIZE);
        rows = Math.ceilDiv(height, GpuTerrain.CHUNK_SIZE);
    }

    int count() { return columns * rows; }

    synchronized int percent() { return 100 * ready / Math.max(1, count()); }

    synchronized TerrainLoadProgress start() {
        var job = new TerrainLoadProgress();
        active.addLast(job);
        sections = null;
        return job;
    }

    synchronized TerrainLoadProgress packing() { return active.getFirst(); }

    synchronized void finish() {
        active.removeFirst();
        ready++;
        task.advance();
        sections = null;
    }

    /** Cache the grid until ownership changes. Workers publish their own steps without locking this queue. */
    synchronized Snapshot snapshot() {
        if (sections == null) {
            var states = new ArrayList<SectionState>(count());
            for (int i = 0; i < count(); i++) {
                states.add(i < ready ? SectionState.READY
                      : i < ready + active.size() ? SectionState.LOADING : SectionState.WAITING);
            }
            sections = new Sections(columns, rows, states, Sections.Order.MAP_COLUMNS);
        }
        var step = task.snapshot();
        var details = new ArrayList<Status>(active.size() + 1);
        int index = ready;
        for (var job : active) {
            details.add(new Status(sections.number(index++), count(), job.snapshot()));
        }
        if (details.isEmpty()) { details.add(new Status(0, 0, step)); }
        return new Snapshot(percent(), sections, List.copyOf(details), step);
    }
}
