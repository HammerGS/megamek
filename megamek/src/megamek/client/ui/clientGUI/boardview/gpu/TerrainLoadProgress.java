/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import megamek.client.ui.Messages;

/** Job-owned diagnostic progress; workers publish immutable snapshots for the loading screen. */
final class TerrainLoadProgress {
    enum SectionState { WAITING, LOADING, READY }

    /** States always follow the map's column-major chunk indices. Number the cells in the loader's build order. */
    record Sections(int columns, int rows, List<SectionState> states, Order order) {
        enum Order { SCREEN_ROWS, MAP_COLUMNS }

        static final Sections EMPTY = new Sections(0, 0, List.of());

        Sections { states = List.copyOf(states); }

        Sections(int columns, int rows, List<SectionState> states) {
            this(columns, rows, states, Order.SCREEN_ROWS);
        }

        int number(int index) {
            return 1 + (order == Order.MAP_COLUMNS ? index : displayIndex(index, columns, rows));
        }

        Legend legend() {
            int queued = 0, loading = 0;
            for (var state : states) {
                if (state == SectionState.WAITING) { queued++; }
                if (state == SectionState.LOADING) { loading++; }
            }
            int total = states.size();
            return new Legend(Messages.getString("GpuBoard.loadingLegend.waiting", queued),
                  Messages.getString("GpuBoard.loadingLegend.active", loading),
                  Messages.getString("GpuBoard.loadingLegend.ready", total - queued - loading, total));
        }
    }

    record Legend(String waiting, String active, String ready) { }

    /** The shader programs a load has linked, of those it needs so far (GpuTerrain.shaderProgress). */
    record Shaders(int linked, int total) { }

    /** Read the landscape overview across each row, then down, while retaining the terrain's chunk indices. */
    static int displayIndex(int section, int columns, int rows) {
        return rows > columns ? section : section % rows * columns + section / rows;
    }

    record Step(String task, int completed, int total, long started) {
        int percent() { return total == 0 ? 100 : (int) (100L * completed / total); }

        String text() {
            long seconds = Math.max(0, (System.nanoTime() - started) / 1_000_000_000L);
            return Messages.getString("GpuBoard.loadingTask", Messages.getString("GpuBoard.loading." + task),
                  percent(), completed, total, seconds);
        }
    }

    record Status(int section, int sections, Step step) {
        String text() {
            return section == 0 ? step.text()
                  : Messages.getString("GpuBoard.loadingSection", section, sections, step.text());
        }
    }

    private record Task(String name, int total, long started, AtomicInteger completed) { }
    private volatile Task task = new Task("queued", 1, System.nanoTime(), new AtomicInteger());

    void begin(String name, int total) {
        task = new Task(name, total, System.nanoTime(), new AtomicInteger());
    }

    /** Parallel tile completions share this counter; stage changes happen after their join. */
    void advance() { task.completed().incrementAndGet(); }

    Step snapshot() {
        Task current = task;
        return new Step(current.name(), current.completed().get(), current.total(), current.started());
    }
}
