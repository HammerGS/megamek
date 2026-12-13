/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static com.badlogic.gdx.graphics.Color.argb8888;
import static org.lwjgl.glfw.GLFW.*;

import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogAnswer;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogKind;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRequest;
import megamek.client.ui.gdx.UiDefaults;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Render-thread state for one pending Swing prompt. Only the source can complete the nested event loop. */
final class VulkanPrompt {
    private static final int TEXT = argb8888(UiDefaults.TEXT), MUTED = argb8888(UiDefaults.MUTED);
    private static final int ACCENT = 0xff73dfca, INK = 0xff12181a;
    private record Line(String text, int row, boolean detail) { }

    private final GpuBoardSource source;
    final DialogRequest request;
    private final List<Line> lines = new ArrayList<>();
    private Font font, body;
    private int width, height, selected = -1, first, visible;
    private float scale, x, y, room, step, buttonY, checkboxY;
    private boolean dirty = true, reveal = true, checked, answered;
    private int lastRow = -1;
    private long lastClick;

    static boolean supports(DialogRequest request) {
        return (request.kind() == DialogKind.MESSAGE || request.kind() == DialogKind.CHOICE)
              && (request.image() == null || request.image().isEmpty())
              && request.rows().stream().noneMatch(row -> row.icon() != null);
    }

    VulkanPrompt(GpuBoardSource source, DialogRequest request) {
        this.source = source;
        this.request = request;
        checked = request.checkboxInitial();
        if (!request.initiallySelected().isEmpty()) {
            int row = request.initiallySelected().getFirst();
            if (enabled(row)) { selected = row; }
        }
    }

    boolean answered() { return answered; }
    void invalidate() { dirty = true; }

    private boolean enabled(int row) {
        return row >= 0 && row < request.rows().size() && request.rows().get(row).enabled();
    }

    private void answer(int button) {
        if (answered || request != source.dialog()) { return; }
        answered = true;
        List<Integer> choice = button == 0 && selected >= 0 ? List.of(selected) : List.of();
        source.answer(request.id(), new DialogAnswer(button, choice, null, checked, List.of()));
    }

    void key(int key) {
        if (answered || request != source.dialog()) { return; }
        lastRow = -1;
        switch (key) {
            case GLFW_KEY_ESCAPE -> answer(request.cancelButton());
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                int button = request.defaultButton();
                if (button >= 0 && button < request.buttons().size()) { answer(button); }
            }
            case GLFW_KEY_SPACE -> toggle();
            case GLFW_KEY_PAGE_UP -> scroll(-visible);
            case GLFW_KEY_PAGE_DOWN -> scroll(visible);
            case GLFW_KEY_UP, GLFW_KEY_DOWN, GLFW_KEY_HOME, GLFW_KEY_END -> {
                int count = request.rows().size();
                int step = key == GLFW_KEY_DOWN || key == GLFW_KEY_HOME ? 1 : -1;
                if (count == 0) {
                    scroll(key == GLFW_KEY_HOME || key == GLFW_KEY_END ? step * -lines.size() : step);
                    return;
                }
                int start = key == GLFW_KEY_HOME || key == GLFW_KEY_END || selected < 0
                      ? step > 0 ? 0 : count - 1 : selected + step;
                for (int i = start; i >= 0 && i < count; i += step) {
                    if (enabled(i)) {
                        selected = i;
                        reveal = dirty = true;
                        break;
                    }
                }
            }
            default -> { }
        }
    }

    private void toggle() {
        if (!request.checkbox().isEmpty()) {
            checked = !checked;
            dirty = true;
        }
    }

    void scroll(int delta) {
        int next = Math.clamp(first + delta, 0, Math.max(0, lines.size() - visible));
        if (first != next) {
            first = next;
            dirty = true;
            lastRow = -1;
        }
    }

    void click(int px, int py) {
        if (answered || request != source.dialog() || px < x || px >= x + room) { return; }
        if (py >= buttonY && py < buttonY + step * 1.5f) {
            int count = request.buttons().size();
            int index = (int) ((px - x) * count / room);
            if (index < count && px < x + room * (index + 1) / count - 4 * scale) { answer(index); }
        } else if (py >= checkboxY && py < buttonY) {
            toggle();
        } else if (py >= y && py < y + visible * step) {
            int row = lines.get(first + Math.min(visible - 1, (int) ((py - y) / step))).row();
            if (!enabled(row)) { return; }
            selected = row;
            dirty = true;
            long now = System.nanoTime();
            if (row == lastRow && now - lastClick <= TimeUnit.MILLISECONDS.toNanos(GpuBoardClicks.DOUBLE_CLICK_MILLIS)
                  && !request.buttons().isEmpty()) {
                answer(0);
            }
            lastClick = now;
            lastRow = row;
        }
    }

    private void append(String text, int row, boolean detail) {
        if (text.isEmpty()) { return; }
        for (var part : text.replace("\t", "    ").split("\\R", -1)) {
            for (var line : GlyphAtlas.wrap(body, part, room - 24 * scale)) {
                lines.add(new Line(line, row, detail));
            }
        }
    }

    private void layout(Font regular, int w, int h, float adjusted) {
        width = w;
        height = h;
        scale = adjusted;
        font = regular.deriveFont(15 * scale);
        body = request.monospace() ? new Font(Font.MONOSPACED, Font.PLAIN, 1).deriveFont(14 * scale) : font;
        step = 23 * scale;
        room = Math.min(520 * scale, width - 64 * scale);
        x = (width - room) * .5f;
        lines.clear();
        append(request.message(), -1, false);
        for (int i = 0; i < request.rows().size(); i++) {
            var row = request.rows().get(i);
            append(row.label(), i, false);
            append(row.detail(), i, true);
        }
        float check = request.checkbox().isEmpty() ? 0 : step * 1.5f;
        float fixed = 130 * scale + check;
        visible = Math.min(lines.size(), Math.max(1, (int) ((height - fixed - 24 * scale) / step)));
        y = (height - fixed - visible * step) * .5f + 55 * scale;
        checkboxY = y + visible * step + 10 * scale;
        buttonY = checkboxY + check;
        first = Math.min(first, lines.size() - visible);
        reveal = dirty = true;
    }

    void draw(VulkanUi.Layer ui, GlyphAtlas atlas, Font regular, int w, int h, float factor) {
        float adjusted = Math.min(factor, Math.min(w / 300f, h / 176f));
        if (width != w || height != h || scale != adjusted) { layout(regular, w, h, adjusted); }
        if (!dirty) { return; }
        if (reveal && selected >= 0) {
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).row() != selected) { continue; }
                if (i < first || i >= first + visible) { first = Math.min(i, lines.size() - visible); }
                break;
            }
        }
        reveal = false;
        ui.clear();
        float pad = 20 * scale, top = y - 55 * scale;
        ui.rectangle(0, 0, w, h, 0x99000000);
        ui.rectangle(x - pad, top, room + 2 * pad, h - 2 * top, INK);
        ui.rectangle(x - pad, top, room + 2 * pad, 2 * scale, ACCENT);
        var title = atlas.layout(regular.deriveFont(Font.BOLD, 18 * scale), request.title());
        title.draw(x, top + 34 * scale, Math.min(1, room / Math.max(1, title.width())), TEXT, ui);
        for (int i = 0; i < visible; i++) {
            var line = lines.get(first + i);
            float at = y + i * step;
            boolean chosen = line.row() >= 0 && line.row() == selected;
            if (chosen) { ui.rectangle(x, at, room - 7 * scale, step, 0xff214842); }
            int color = line.detail() || line.row() >= 0 && !enabled(line.row()) ? MUTED : chosen ? ACCENT : TEXT;
            atlas.layout(body, line.text()).draw(x + (line.row() < 0 ? 0 : 8 * scale), at + .75f * step, 1, color, ui);
        }
        if (visible < lines.size()) {
            float unit = step * visible / lines.size();
            ui.rectangle(x + room - 3 * scale, y + unit * first, 3 * scale, unit * visible, MUTED);
        }
        if (!request.checkbox().isEmpty()) {
            ui.rectangle(x, checkboxY + 4 * scale, 16 * scale, 16 * scale, checked ? ACCENT : MUTED);
            ui.rectangle(x + 2 * scale, checkboxY + 6 * scale, 12 * scale, 12 * scale, INK);
            if (checked) { ui.rectangle(x + 4 * scale, checkboxY + 8 * scale, 8 * scale, 8 * scale, ACCENT); }
            var label = atlas.layout(font, request.checkbox());
            label.draw(x + 24 * scale, checkboxY + 18 * scale,
                  Math.min(1, (room - 24 * scale) / Math.max(1, label.width())), TEXT, ui);
        }
        for (int i = 0; i < request.buttons().size(); i++) {
            float slot = room / request.buttons().size(), span = slot - 4 * scale;
            float left = x + i * slot;
            boolean main = i == request.defaultButton();
            ui.rectangle(left, buttonY, span, 1.5f * step, main ? ACCENT : 0xff334043);
            var label = atlas.layout(font, request.buttons().get(i));
            float fit = Math.clamp((span - 8 * scale) / Math.max(1, label.width()), 0, 1);
            label.draw(left + .5f * (span - fit * label.width()), buttonY + step, fit, main ? INK : TEXT, ui);
        }
        dirty = false;
    }
}
