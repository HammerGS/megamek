/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static com.badlogic.gdx.graphics.Color.argb8888;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanTurnStrip.ACCENT;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanTurnStrip.BACKGROUND;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanTurnStrip.BOARD;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanTurnStrip.INK;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import megamek.client.ui.Messages;
import megamek.client.ui.gdx.UiDefaults;
import megamek.client.ui.panels.phaseDisplay.DeploymentDisplay.DeployCommand;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Local phase controls. The client owns the placement, route, undo stack and completion actions. */
final class VulkanCommandDock {
    private record Button(String id, String label, boolean enabled, boolean selected, Runnable action) {
        boolean same(Button other) {
            return id.equals(other.id) && label.equals(other.label) && enabled == other.enabled && selected == other.selected;
        }
    }

    private final VulkanUi.Layer layer;
    private final List<Button> buttons = new ArrayList<>();
    private BoardSource.Frame shown;
    private int width, height, revision, columns;
    private float scale, left, top, pitch, row;
    private boolean changed;

    VulkanCommandDock(VulkanUi.Layer layer) { this.layer = layer; }

    void clear() {
        if (shown == null) { return; }
        shown = null;
        buttons.clear();
        layer.clear();
    }

    void update(GlyphAtlas atlas, Font face, BoardSource.Frame frame, GpuHudState hud, GpuBoardSource game,
          int w, int h, float factor) {
        var status = frame.status();
        boolean deploying = status.phase().isDeployment() && status.myTurn();
        if (hud.turnLocked(status) || frame.panels().los().open() || !deploying && !GpuBoardClicks.planning(frame)) {
            clear();
            return;
        }
        changed = width != w || height != h || scale != factor || shown == null;
        if (!changed && shown == frame) { return; }
        changed = changed || shown.boardGeneration() != frame.boardGeneration() || shown.status().phase() != status.phase()
              || shown.status().round() != status.round() || shown.status().turnIndex() != status.turnIndex()
              || shown.status().actorId() != status.actorId();
        var previous = shown;
        shown = frame;
        int next = deploying ? deployment(game, previous) : movement(game, hud, previous);
        if (next == 0) {
            clear();
            return;
        }
        if (next < buttons.size()) {
            buttons.subList(next, buttons.size()).clear();
            changed = true;
        }
        if (!changed) { return; }
        width = w;
        height = h;
        scale = factor;
        draw(atlas, face);
    }

    private int deployment(GpuBoardSource game, BoardSource.Frame previous) {
        int actor = shown.status().actorId();
        var unit = GpuHudState.unit(shown.status(), actor);
        if (unit == null) { return 0; }
        var before = previous == null ? null : GpuHudState.unit(previous.status(), actor);
        boolean placed = unit.position() != null && unit.boardId() == shown.scene().boardId();
        changed |= before == null || !Objects.equals(before.position(), unit.position())
              || before.boardId() != unit.boardId() || before.facing() != unit.facing();
        int next = 0;
        if (unit.turns()) {
            add(next++, new Button("left", label("turnLeft"), placed, false, () -> game.turnPlaced(actor, -1)));
            add(next++, new Button("right", label("turnRight"), placed, false, () -> game.turnPlaced(actor, 1)));
        }
        var clear = command(DeployCommand.DEPLOY_CLEAR_DEPLOY.getCmd());
        if (clear != null) {
            add(next++, new Button("clear", clear.label(), placed && clear.enabled(), false, clear.action()));
        }
        var done = command(shown.panels().phase().doneId());
        if (done != null) {
            add(next++, new Button("done", done.label(), placed && done.enabled(), true, done.action()));
        }
        return next;
    }

    private int movement(GpuBoardSource game, GpuHudState hud, BoardSource.Frame previous) {
        var frame = shown;
        var plan = frame.panels().move();
        var entry = game.walkOnEntry();
        if (plan.entityId() != frame.status().actorId() || plan.traits().entering()
              || entry.unitId() == plan.entityId() && entry.stage() == GpuBoardSource.EntryStage.SETTING_UP) {
            return 0;
        }
        changed |= previous == null || !previous.panels().move().route().equals(plan.route())
              || !previous.panels().move().pins().equals(plan.pins());
        var moves = game.moves();
        var unit = hud.presented(plan.entityId());
        var jump = command(MoveCommand.MOVE_JUMP.getCmd());
        var back = command(MoveCommand.MOVE_BACK_UP.getCmd());
        int next = gait(0, GpuMovePlan.Mode.WALK, moves, unit, jump, back);
        if (plan.traits().runs()) { next = gait(next, GpuMovePlan.Mode.RUN, moves, unit, jump, back); }
        if (jump != null && plan.traits().jumps()) { next = gait(next, GpuMovePlan.Mode.JUMP, moves, unit, jump, back); }
        if (back != null) { next = gait(next, GpuMovePlan.Mode.BACK, moves, unit, jump, back); }
        if (plan.facingMatters()) {
            add(next++, new Button("left", label("turnLeft"), true, false, () -> moves.turn(-1)));
            add(next++, new Button("right", label("turnRight"), true, false, () -> moves.turn(1)));
        }
        var context = GpuMoveContext.pick(frame.scene().commands());
        var stand = plan.traits().stand();
        if (stand != null) {
            add(next++, new Button("stand", Messages.getString(stand.rise() ? "GpuBoard.hud.stand.rise"
                  : "GpuBoard.hud.stand.standUp"), stand.able(), stand.planned(), moves::toggleStand));
        } else if (context != null) {
            add(next++, new Button(context.id(), GpuMoveContext.caption(context), context.enabled(), false, context.action()));
        }
        add(next++, new Button("pin", label("waypoint"), plan.canPin(), false, moves::pinDestination));
        add(next++, new Button("undo", Messages.getString("KeyBinds.cmdNames.undo"), plan.canUndo(), false, moves::undo));
        boolean route = !plan.route().isEmpty();
        add(next++, new Button("clear", label("clear"), route || plan.walkedOn(), false, moves::clearOrWithdraw));
        var phase = frame.panels().phase();
        boolean hold = !route && !plan.traits().converting();
        var action = command(hold ? phase.holdId(plan) : phase.doneId());
        String label = hold ? label("holdPosition") : Messages.getString("GpuBoard.hud.move.confirmPlan",
              plan.typeLabel(), plan.cost(), plan.budget());
        add(next++, new Button("done", label, action != null && action.enabled() && plan.holdingRemaining() == 0,
              true, action == null ? null : action.action()));
        return next;
    }

    private static String label(String key) { return Messages.getString("GpuBoard.hud.dock." + key); }

    private BoardScene.Command command(String id) {
        if (!id.isEmpty()) {
            for (var button : shown.scene().commands()) {
                if (button.id().equals(id)) { return button; }
            }
        }
        return null;
    }

    private int gait(int index, GpuMovePlan.Mode mode, GpuMovePlan moves, GpuBattleStatus.UnitStatus unit,
          BoardScene.Command jump, BoardScene.Command back) {
        var plan = shown.panels().move();
        add(index, new Button(mode.name().toLowerCase(Locale.ROOT), GpuMoveContext.modeName(mode, plan.traits().vehicle()),
              GpuMoveContext.modeEnabled(plan, mode, unit, jump, back), plan.explicit() && plan.mode() == mode,
              () -> moves.setMode(mode)));
        return index + 1;
    }

    /** Refresh the live actions even when the presentation and press targets are unchanged. */
    private void add(int index, Button button) {
        if (index == buttons.size()) {
            buttons.add(button);
            changed = true;
        } else if (!buttons.set(index, button).same(button)) {
            changed = true;
        }
    }

    private void draw(GlyphAtlas atlas, Font face) {
        revision = revision < Integer.MIN_VALUE + 64 ? -2 : revision - 32;
        layer.clear();
        int count = buttons.size();
        boolean wrap = width < (count + 1) * 77 * scale;
        columns = wrap ? (count + 2) / 2 : count + 1;
        float size = Math.min(scale, Math.min(width / (columns * 75f + 40), height / 300f));
        pitch = Math.min(94 * size, (width - 40 * size) / columns);
        row = 48 * size;
        left = (width - columns * pitch) / 2;
        top = height - 20 * size - row * (wrap ? 2 : 1);
        layer.rectangle(left - 4 * size, top - 4 * size, columns * pitch + 8 * size,
              height - top - 12 * size, INK);
        var font = face.deriveFont(Font.BOLD, 14 * size);
        for (int i = 0; i < buttons.size(); i++) {
            var button = buttons.get(i);
            float span = span(i), x = center(i), y = centerY(i);
            boolean active = button.enabled() && button.selected();
            layer.rectangle(x - span / 2 + 2 * size, y - row / 2 + 2 * size, span - 4 * size, row - 4 * size,
                  active ? ACCENT : button.enabled() ? 0xff2a393c : 0xff1c2629);
            var run = atlas.layout(font, button.label());
            float fit = Math.min(1, (span - 12 * size) / Math.max(1, run.width()));
            run.draw(x - run.width() * fit / 2, y + 5 * size * fit, fit,
                  active ? INK : argb8888(button.enabled() ? UiDefaults.TEXT : UiDefaults.MUTED), layer);
        }
    }

    private float span(int i) { return i == buttons.size() - 1 ? (columns - i % columns) * pitch : pitch; }
    private float center(int i) { return left + (i % columns) * pitch + span(i) / 2; }
    private float centerY(int i) { return top + (i / columns + .5f) * row; }

    int hit(int x, int y) {
        if (shown == null || x < left - row / 12 || x >= left + columns * pitch + row / 12
              || y < top - row / 12 || y >= height - row / 4) { return BOARD; }
        for (int i = 0; i < buttons.size(); i++) {
            if (buttons.get(i).enabled() && Math.abs(x - center(i)) < span(i) / 2 - row / 24
                  && Math.abs(y - centerY(i)) < row / 2 - row / 24) { return revision - i; }
        }
        return BACKGROUND;
    }

    void activate(int token) { buttons.get(revision - token).action().run(); }

    private int index(String id) {
        for (int i = 0; i < buttons.size(); i++) {
            if (buttons.get(i).enabled() && buttons.get(i).id().equals(id)) { return i; }
        }
        return -1;
    }

    boolean cancel() {
        int i = index("clear");
        if (i >= 0) { buttons.get(i).action().run(); }
        return i >= 0;
    }

    float buttonX(String id) { int i = index(id); return i < 0 ? -1 : center(i); }
    float buttonY(String id) { int i = index(id); return i < 0 ? -1 : centerY(i); }
}
