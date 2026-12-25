/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.stream.Collectors;

import megamek.client.ui.Messages;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Align;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Skin;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Touchable;
import megamek.client.ui.widgets.Value;

/** Terrain progress in the embedded Vulkan map preview. */
final class GpuLoadingPanel extends Table {
    private final Label message;
    private final Label details;
    private final GpuLoadingGrid grid;
    private final Label waiting, active, ready;
    private final UiKit.Progress meter;
    private TerrainLoadProgress.Sections shown;
    private int percent = -1;

    GpuLoadingPanel(Skin skin, String text) {
        setName("board-loading-panel");
        setTouchable(Touchable.disabled);
        Value edge = Value.percentHeight(.06f, this);
        pad(edge, Value.ZERO, edge, Value.ZERO);
        message = new Label(text, skin, "hud-phase");
        message.setName("board-loading-message");
        message.setWrap(true);
        message.setAlignment(Align.center);
        details = new Label("", skin, "hud-title");
        details.setName("board-loading-details");
        details.setWrap(true);
        details.setAlignment(Align.top | Align.center);
        grid = new GpuLoadingGrid(skin);
        Table legend = new Table();
        waiting = new Label("", skin, "hud-body");
        active = new Label("", skin, "hud-body");
        ready = new Label("", skin, "hud-body");
        waiting.setName("board-loading-waiting");
        active.setName("board-loading-active");
        ready.setName("board-loading-ready");
        waiting.setColor(UiTheme.MUTED);
        active.setColor(GpuLoadingGrid.LOADING);
        ready.setColor(GpuLoadingGrid.READY);
        for (Label entry : List.of(waiting, active, ready)) {
            legend.add(entry).padLeft(12).padRight(12);
        }
        // Reserve the row even when the current step has no measurable progress.
        meter = new UiKit(skin).progress(Messages.getString("GpuBoard.loading.queued"));
        meter.setName("board-loading-task");
        meter.setVisible(false);
        add(new Label("MEGAMEK", skin, "hud-small")).padBottom(12).row();
        add(message).width(Value.percentWidth(.9f, this)).maxWidth(900)
              .height(message.getStyle().font.getLineHeight() * 2).row();
        add(grid).width(Value.percentWidth(.9f, this)).growY().padTop(14).row();
        add(legend).padTop(10).row();
        add(meter).width(Value.percentWidth(.9f, this)).maxWidth(420).padTop(14).row();
        add(details).width(Value.percentWidth(.9f, this)).maxWidth(900)
              .height(details.getStyle().font.getLineHeight() * TerrainSettings.BUILD_JOBS).padTop(14);
    }

    void message(String text) { message.setText(text); }

    void reset(String text) {
        message(text);
        shown = null;
        percent = -1;
        details.setText("");
        grid.update(TerrainLoadProgress.Sections.EMPTY);
        waiting.setText("");
        active.setText("");
        ready.setText("");
        meter.setVisible(false);
    }

    void update(int built, TerrainLoadProgress.Sections sections, List<TerrainLoadProgress.Status> tasks) {
        int next = built < 0 ? 100 : built;
        if (percent != next) {
            percent = next;
            message(Messages.getString("GpuBoard.loadingOverall", percent));
        }
        if (!sections.equals(shown)) {
            shown = sections;
            grid.update(sections);
            var legend = sections.legend();
            waiting.setText(legend.waiting());
            active.setText(legend.active());
            ready.setText(legend.ready());
        }
        details.setText(tasks.stream().map(TerrainLoadProgress.Status::text).collect(Collectors.joining("\n")));
    }

    /** The active worker reports a count only when it can measure progress. */
    void task(TerrainLoadProgress.Step step) {
        meter.setVisible(step.total() > 1);
        if (meter.isVisible()) {
            meter.caption(Messages.getString("GpuBoard.loading." + step.task())).set((float) step.completed() / step.total());
        }
    }
}
