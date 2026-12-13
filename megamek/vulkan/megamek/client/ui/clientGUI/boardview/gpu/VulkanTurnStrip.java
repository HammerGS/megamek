/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static com.badlogic.gdx.graphics.Color.argb8888;

import java.awt.Font;
import java.util.List;

import megamek.client.ui.Messages;
import megamek.client.ui.gdx.UiDefaults;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Phase, actor and the phase display's Next pending command. Coordinates are top-left framebuffer pixels. */
final class VulkanTurnStrip {
    static final int INK = 0xff12181a, ACCENT = 0xff73dfca;
    static final int BOARD = 0, BACKGROUND = -1;
    private final VulkanUi.Layer layer;
    private final VulkanCommandDock dock;
    private final String label = Messages.getString("GpuBoard.hud.forces.nextPending");
    private List<GpuBattleStatus.UnitStatus> units;
    private GpuBattleStatus.Snapshot status;
    private GpuHudState state;
    private BoardScene.Command next;
    private String actor, phase;
    private int pending, width, revision;
    private float left, top, right, bottom, button, inset, scale;
    private long generation;
    private boolean enabled;

    VulkanTurnStrip(VulkanUi batch) {
        layer = batch.addLayer();
        dock = new VulkanCommandDock(batch.addLayer());
    }

    VulkanCommandDock dock() { return dock; }

    void clear() {
        dock.clear();
        clearNext();
    }

    private void clearNext() {
        if (next == null) { return; }
        layer.clear();
        next = null;
        units = null;
        status = null;
        state = null;
    }

    void update(GlyphAtlas atlas, Font face, BoardSource.Frame frame, GpuHudState hud, int w, int h, float factor) {
        var command = GpuBoardActions.nextCommand(frame.scene());
        if (command == null || hud.playbackBusy() || frame.panels().los().open()) {
            clearNext();
            return;
        }
        int before = pending;
        if (units != hud.presentedUnits()) {
            units = hud.presentedUnits();
            pending = GpuHudState.pending(units);
        }
        var current = frame.status();
        boolean active = command.enabled() && pending > 0;
        float adjusted = Math.min(factor, Math.min(w / 340f, h / 180f));
        // The action is replaced even when the drawing is unchanged. Never dispatch a cached button closure.
        boolean update = before != pending || next == null || !next.id().equals(command.id())
              || generation != frame.boardGeneration()
              || status.round() != current.round() || status.phase() != current.phase()
              || status.turnIndex() != current.turnIndex() || status.actorId() != current.actorId()
              || status.myTurn() != current.myTurn() || !frame.actorName().equals(actor)
              || !frame.scene().phase().equals(phase) || enabled != active || width != w || scale != adjusted;
        next = command;
        state = hud;
        status = current;
        if (!update) { return; }
        generation = frame.boardGeneration();
        enabled = active;
        actor = frame.actorName();
        phase = frame.scene().phase();
        width = w;
        scale = adjusted;
        revision = revision == Integer.MAX_VALUE ? 1 : revision + 1;
        layer.clear();
        left = top = 16 * scale;
        right = Math.min(w - left, left + 464 * scale);
        bottom = top + 60 * scale;
        inset = 8 * scale;
        button = right - Math.min(152 * scale, (right - left) * .42f);
        layer.rectangle(left, top, right - left, bottom - top, INK);
        layer.rectangle(left, top, 3 * scale, bottom - top, enabled ? ACCENT : argb8888(UiDefaults.LINE));
        layer.rectangle(button, top + inset, right - button - inset, bottom - top - inset * 2,
              enabled ? ACCENT : 0xff253034);
        int muted = argb8888(UiDefaults.MUTED);
        float x = left + 16 * scale, room = button - x - inset;
        var small = face.deriveFont(13 * scale);
        var strong = face.deriveFont(Font.BOLD, 15 * scale);
        String count = Messages.getString("GpuBoard.hud.forces.stripPending", pending);
        var header = atlas.layout(small, phase + "    " + count);
        header.draw(x, top + 22 * scale, fit(header, room), muted, layer);
        var name = atlas.layout(strong, actor.isBlank() ? command.label() : actor);
        name.draw(x, top + 44 * scale, fit(name, room), argb8888(UiDefaults.TEXT), layer);
        var action = atlas.layout(strong, label);
        float size = fit(action, right - button - 3 * inset);
        action.draw(buttonX() - action.width() * size * .5f, buttonY() + 5 * scale * size, size,
              enabled ? INK : muted, layer);
    }

    private static float fit(GlyphAtlas.Run run, float width) {
        return Math.min(1, width / Math.max(1, run.width()));
    }

    float buttonX() { return (button + right - inset) * .5f; }
    float buttonY() { return (top + bottom) * .5f; }

    /** A positive token identifies Next, negative tokens below BACKGROUND identify dock controls. */
    int hit(int x, int y) {
        if (next == null || x < left || x >= right || y < top || y >= bottom) { return dock.hit(x, y); }
        return enabled && x >= button && x < right - inset && y >= top + inset && y < bottom - inset
              ? revision : BACKGROUND;
    }

    boolean click(int pressed, int x, int y) {
        int released = hit(x, y);
        if (pressed == released) {
            if (pressed > 0) { state.runNext(next); }
            if (pressed < BACKGROUND) { dock.activate(pressed); }
        }
        return pressed != BOARD || released != BOARD;
    }
}
