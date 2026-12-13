/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static com.badlogic.gdx.graphics.Color.argb8888;
import static org.lwjgl.glfw.GLFW.*;

import java.awt.Font;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

import megamek.client.ui.Messages;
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
    private final BitSet enabledRows = new BitSet(), ticks = new BitSet(), subset = new BitSet();
    private final boolean multi;
    private final List<String> actions;
    private final int limit;
    private final VulkanTextField field;
    // The highlighted row is independent of its check mark. Tab moves focus from the list to the controls.
    private int control = -1;
    private Font font, body;
    private int width, height, selected = -1, first, visible;
    private float scale, x, y, room, step, buttonY, checkboxY, actionsY;
    private boolean dirty = true, reveal = true, checked, answered;
    private int lastRow = -1;
    private long lastClick;

    static boolean supports(DialogRequest request) {
        var kind = request.kind();
        return (kind == DialogKind.MESSAGE || kind == DialogKind.CHOICE || kind == DialogKind.MULTI
              || kind == DialogKind.INPUT && request.rows().isEmpty() && request.fields().isEmpty())
              && (request.image() == null || request.image().isEmpty())
              && request.rows().stream().noneMatch(row -> row.icon() != null);
    }

    VulkanPrompt(GpuBoardSource source, DialogRequest request) {
        this.source = source;
        this.request = request;
        checked = request.checkboxInitial();
        field = request.kind() == DialogKind.INPUT
              ? new VulkanTextField(request.initialText(), request.min(), request.max()) : null;
        for (int i = 0; i < request.rows().size(); i++) {
            if (request.rows().get(i).enabled()) { enabledRows.set(i); }
        }
        int count = enabledRows.cardinality();
        multi = request.kind() == DialogKind.MULTI;
        limit = multi && request.max() != null ? Math.clamp(request.max(), 0, count) : count;
        if (multi) {
            String all = Messages.getString("ChoiceDialog.SelectAll");
            String clear = Messages.getString("ChoiceDialog.ClearAll");
            var own = request.clearRows();
            actions = own == null ? List.of(all, clear) : List.of(all, clear, own.label());
            if (own != null) {
                for (int row : own.rows()) {
                    if (row >= 0 && enabledRows.get(row)) { subset.set(row); }
                }
            }
            int remaining = limit;
            for (int row : request.initiallySelected()) {
                if (remaining == 0) { break; }
                if (row >= 0 && enabledRows.get(row) && !ticks.get(row)) {
                    ticks.set(row);
                    remaining--;
                }
            }
        } else {
            actions = List.of();
            if (!request.initiallySelected().isEmpty()) {
                int row = request.initiallySelected().getFirst();
                if (enabled(row)) { selected = row; }
            }
        }
    }

    boolean answered() { return answered; }
    boolean editing() { return field != null; }
    void invalidate() { dirty = true; }

    private BitSet selectable() {
        return multi && ticks.cardinality() >= limit ? ticks : enabledRows;
    }

    private boolean enabled(int row) { return row >= 0 && selectable().get(row); }

    private boolean canPress(int button) {
        return button >= 0 && button < request.buttons().size() && (button != 0 || field == null || field.valid());
    }

    private void answer(int button) {
        if (answered || request != source.dialog()) { return; }
        answered = true;
        List<Integer> choice = List.of();
        if (button == 0) {
            if (multi) { choice = ticks.stream().boxed().toList(); }
            else if (selected >= 0) { choice = List.of(selected); }
        }
        String text = button == 0 && field != null && field.valid() ? field.text() : null;
        source.answer(request.id(), new DialogAnswer(button, choice, text, checked, List.of()));
    }

    void type(String text) {
        if (field == null || answered || request != source.dialog()) { return; }
        field.insert(text);
        dirty = true;
    }

    void key(int key) { key(key, 0, 0); }

    void key(int key, int mods, long window) {
        if (answered || request != source.dialog()) { return; }
        lastRow = -1;
        if (field != null && key != GLFW_KEY_ESCAPE && key != GLFW_KEY_ENTER && key != GLFW_KEY_KP_ENTER
              && key != GLFW_KEY_PAGE_UP && key != GLFW_KEY_PAGE_DOWN) {
            field.key(key, mods, window);
            dirty = true;
            return;
        }
        switch (key) {
            case GLFW_KEY_ESCAPE -> answer(request.cancelButton());
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> {
                int button = request.defaultButton();
                if (canPress(button)) { answer(button); }
            }
            case GLFW_KEY_SPACE -> {
                if (control >= 0) { activate(control); }
                else if (multi && selected >= 0) { tick(selected); }
                else { toggle(); }
            }
            case GLFW_KEY_TAB -> {
                if (multi) {
                    int count = actions.size() + (request.checkbox().isEmpty() ? 0 : 1);
                    do {
                        control = control + 1 < count ? control + 1 : -1;
                    } while (control >= 0 && !available(control));
                    dirty = true;
                }
            }
            case GLFW_KEY_PAGE_UP -> scroll(-visible);
            case GLFW_KEY_PAGE_DOWN -> scroll(visible);
            case GLFW_KEY_UP, GLFW_KEY_DOWN, GLFW_KEY_HOME, GLFW_KEY_END -> {
                int count = request.rows().size();
                int step = key == GLFW_KEY_DOWN || key == GLFW_KEY_HOME ? 1 : -1;
                if (count == 0) {
                    scroll(key == GLFW_KEY_HOME || key == GLFW_KEY_END ? step * -lines.size() : step);
                    return;
                }
                var rows = selectable();
                if (rows.isEmpty()) { return; }
                int next = -1;
                if (selected >= 0 && key == GLFW_KEY_DOWN) { next = rows.nextSetBit(selected + 1); }
                if (selected >= 0 && key == GLFW_KEY_UP) { next = rows.previousSetBit(selected - 1); }
                if (next < 0) { next = step > 0 ? rows.nextSetBit(0) : rows.previousSetBit(count - 1); }
                control = -1;
                selected = next;
                reveal = dirty = true;
            }
            default -> { }
        }
    }

    private void tick(int row) {
        if (!enabled(row)) { return; }
        ticks.flip(row);
        dirty = true;
    }

    private boolean available(int index) {
        if (index == actions.size()) { return !request.checkbox().isEmpty(); }
        return switch (index) {
            case 0 -> enabledRows.cardinality() <= limit;
            case 1 -> !ticks.isEmpty();
            case 2 -> ticks.intersects(subset);
            default -> false;
        };
    }

    private void activate(int index) {
        if (!available(index)) { return; }
        if (index == actions.size()) { toggle(); }
        else if (index == 0) { ticks.or(enabledRows); }
        else if (index == 1) { ticks.clear(); }
        else { ticks.andNot(subset); }
        dirty = true;
    }

    private void toggle() {
        if (!request.checkbox().isEmpty()) {
            checked = !checked;
            dirty = true;
        }
    }

    void scroll(int delta) {
        int next = Math.clamp((long) first + delta, 0, Math.max(0, lines.size() - visible));
        if (first != next) {
            first = next;
            reveal = false;
            dirty = true;
            lastRow = -1;
        }
    }

    void click(int px, int py) {
        if (answered || request != source.dialog() || px < x || px >= x + room) { return; }
        if (field != null && py >= actionsY && py < actionsY + 34 * scale) {
            field.click(px);
            dirty = true;
            return;
        }
        boolean action = multi && py >= actionsY && py < actionsY + step * 1.5f;
        if (action || py >= buttonY && py < buttonY + step * 1.5f) {
            int count = action ? actions.size() : request.buttons().size();
            int index = (int) ((px - x) * count / room);
            if (index >= count || px >= x + room * (index + 1) / count - 4 * scale) { return; }
            if (action) { activate(index); }
            else if (canPress(index)) { answer(index); }
        } else if (py >= checkboxY && py < buttonY) {
            toggle();
        } else if (py >= y && py < y + visible * step) {
            int row = lines.get(first + Math.min(visible - 1, (int) ((py - y) / step))).row();
            if (!enabled(row)) { return; }
            control = -1;
            selected = row;
            if (multi) {
                tick(row);
                return;
            }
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
            float padding = row >= 0 && multi ? 48 : 24;
            for (var line : GlyphAtlas.wrap(body, part, room - padding * scale)) {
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
            if (row.label().isEmpty() && row.detail().isEmpty()) { lines.add(new Line("", i, false)); }
            append(row.label(), i, false);
            append(row.detail(), i, true);
        }
        float check = request.checkbox().isEmpty() ? 0 : step * 1.5f;
        float extra = multi || field != null ? step * 1.9f : 0;
        float fixed = 130 * scale + check + extra;
        visible = Math.min(lines.size(), Math.max(1, (int) ((height - fixed - 24 * scale) / step)));
        y = (height - fixed - visible * step) * .5f + 55 * scale;
        actionsY = y + visible * step + 10 * scale;
        checkboxY = actionsY + extra;
        buttonY = checkboxY + check;
        first = Math.min(first, lines.size() - visible);
        reveal = dirty = true;
    }

    void draw(VulkanUi.Layer ui, GlyphAtlas atlas, Font regular, int w, int h, float factor) {
        float minimum = 177 + (multi || field != null ? 44 : 0) + (request.checkbox().isEmpty() ? 0 : 35);
        float adjusted = Math.min(factor, Math.min(w / 300f, h / minimum));
        if (width != w || height != h || scale != adjusted) { layout(regular, w, h, adjusted); }
        if (!dirty) { return; }
        if (reveal && selected >= 0 && control < 0) {
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).row() != selected) { continue; }
                if (i < first) { first = i; }
                else if (i >= first + visible) {
                    int end = i + 1;
                    while (end < lines.size() && lines.get(end).row() == selected) { end++; }
                    first = Math.min(i, end - visible);
                }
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
        float titleRoom = room;
        if (multi) {
            var count = atlas.layout(font, ticks.cardinality() + " / " + limit);
            titleRoom -= count.width() + 12 * scale;
            count.draw(x + room - count.width(), top + 34 * scale, 1, ACCENT, ui);
        }
        title.draw(x, top + 34 * scale, Math.clamp(titleRoom / Math.max(1, title.width()), 0, 1), TEXT, ui);
        for (int i = 0; i < visible; i++) {
            var line = lines.get(first + i);
            float at = y + i * step;
            int row = line.row();
            boolean focused = row >= 0 && row == selected && control < 0;
            if (focused) { ui.rectangle(x, at, room - 7 * scale, step, 0xff214842); }
            float left = x;
            if (row >= 0) {
                left += 8 * scale;
                if (multi) {
                    // Repeat the mark when scrolling into a wrapped row.
                    if (i == 0 || lines.get(first + i - 1).row() != row) {
                        box(ui, left, at, ticks.get(row), enabled(row));
                    }
                    left += 24 * scale;
                }
            }
            int color = line.detail() || row >= 0 && !enabled(row) ? MUTED : focused ? ACCENT : TEXT;
            atlas.layout(body, line.text()).draw(left, at + .75f * step, 1, color, ui);
        }
        if (visible < lines.size()) {
            float unit = step * visible / lines.size();
            ui.rectangle(x + room - 3 * scale, y + unit * first, 3 * scale, unit * visible, MUTED);
        }
        if (multi) { buttons(ui, atlas, actions, actionsY, true); }
        if (field != null) {
            boolean valid = field.valid();
            int error = 0xffff897a;
            float span = room;
            if (!field.range.isEmpty()) {
                var label = atlas.layout(font, field.range);
                float fit = Math.min(1, room * .45f / Math.max(1, label.width()));
                span -= fit * label.width();
                label.draw(x + span, actionsY + 22 * scale, fit, valid ? MUTED : error, ui);
                span -= 12 * scale;
            }
            field.draw(ui, atlas, body, x, actionsY, span, scale, TEXT, valid ? ACCENT : error);
        }
        if (!request.checkbox().isEmpty()) {
            if (control == actions.size()) { ui.rectangle(x, checkboxY, room, step, 0xff214842); }
            box(ui, x, checkboxY, checked, true);
            var label = atlas.layout(font, request.checkbox());
            label.draw(x + 24 * scale, checkboxY + 18 * scale,
                  Math.min(1, (room - 24 * scale) / Math.max(1, label.width())), TEXT, ui);
        }
        buttons(ui, atlas, request.buttons(), buttonY, false);
        dirty = false;
    }

    private void box(VulkanUi.Layer ui, float left, float top, boolean ticked, boolean active) {
        ui.rectangle(left, top + 4 * scale, 16 * scale, 16 * scale, ticked ? ACCENT : active ? MUTED : 0xff334043);
        ui.rectangle(left + 2 * scale, top + 6 * scale, 12 * scale, 12 * scale, INK);
        if (ticked) { ui.rectangle(left + 4 * scale, top + 8 * scale, 8 * scale, 8 * scale, ACCENT); }
    }

    private void buttons(VulkanUi.Layer ui, GlyphAtlas atlas, List<String> labels, float top, boolean actionsRow) {
        for (int i = 0; i < labels.size(); i++) {
            float slot = room / labels.size(), span = slot - 4 * scale;
            float left = x + i * slot;
            boolean active = actionsRow ? available(i) : canPress(i);
            boolean main = active && !actionsRow && i == request.defaultButton();
            ui.rectangle(left, top, span, 1.5f * step, main ? ACCENT : active ? 0xff334043 : 0xff222c2e);
            if (actionsRow && control == i) { ui.rectangle(left, top, span, 2 * scale, ACCENT); }
            var label = atlas.layout(font, labels.get(i));
            float fit = Math.clamp((span - 8 * scale) / Math.max(1, label.width()), 0, 1);
            int color = main ? INK : active ? TEXT : MUTED;
            label.draw(left + .5f * (span - fit * label.width()), top + step, fit, color, ui);
        }
    }
}
