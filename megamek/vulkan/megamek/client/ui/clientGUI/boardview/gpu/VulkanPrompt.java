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
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogField;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogKind;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRequest;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.DialogRow;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardWindow.FieldKind;
import megamek.client.ui.gdx.UiDefaults;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.VulkanUi;

/** Render-thread state for one pending Swing prompt. Only the source can complete the nested event loop. */
final class VulkanPrompt {
    private static final int TEXT = argb8888(UiDefaults.TEXT), MUTED = argb8888(UiDefaults.MUTED);
    private static final int ACCENT = 0xff73dfca, INK = 0xff12181a;
    private record Line(String text, String second, int row, boolean detail) {
        Line(String text, int row, boolean detail) { this(text, null, row, detail); }
    }

    private static final class Field {
        final DialogField spec;
        final VulkanTextField editor;
        String value;

        Field(DialogField spec) {
            this.spec = spec;
            editor = switch (spec.kind()) {
                case INTEGER -> new VulkanTextField(spec.initial(), spec.min(), spec.max());
                case TEXT, PASSWORD -> new VulkanTextField(spec.initial(), null, null,
                      spec.kind() == FieldKind.PASSWORD);
                default -> null;
            };
            if (spec.kind() == FieldKind.CHECKBOX) {
                value = Boolean.toString(Boolean.parseBoolean(spec.initial()));
            } else if (spec.kind() == FieldKind.CHOICE) {
                value = spec.initial() != null && spec.choices().contains(spec.initial())
                      ? spec.initial() : spec.choices().getFirst();
            }
        }

        String value() { return editor == null ? value : editor.text(); }
        boolean valid() { return editor == null || editor.valid(); }
    }

    private final GpuBoardSource source;
    final DialogRequest request;
    private final List<Line> lines = new ArrayList<>();
    private final BitSet enabledRows = new BitSet(), ticks = new BitSet(), subset = new BitSet();
    private final boolean multi;
    private final List<String> actions;
    private final int limit;
    private final VulkanTextField field;
    private final List<Field> fields;
    private final VulkanPrompt parent;
    private VulkanPrompt menu;
    // The highlighted row is independent of its check mark. Tab moves focus from the list to the controls.
    private int control = -1;
    private Font font, body;
    private int width, height, selected = -1, first, visible;
    private float scale, x, y, room, step, rowHeight, buttonY, checkboxY, actionsY;
    private boolean dirty = true, reveal = true, checked, answered;
    private int lastRow = -1;
    private long lastClick;

    static boolean supports(DialogRequest request) {
        var kind = request.kind();
        if (request.image() != null && !request.image().isEmpty()) { return false; }
        if (kind == DialogKind.FORM) {
            return request.rows().isEmpty() && request.clearRows() == null && request.fields().stream()
                  .noneMatch(f -> f.kind() == FieldKind.CHOICE && f.choices().isEmpty());
        }
        return request.fields().isEmpty()
              && (kind == DialogKind.MESSAGE || kind == DialogKind.CHOICE || kind == DialogKind.MULTI
                    || kind == DialogKind.INPUT && request.rows().isEmpty())
              && request.rows().stream().noneMatch(row -> row.icon() != null);
    }

    VulkanPrompt(GpuBoardSource source, DialogRequest request) {
        this(source, request, null);
    }

    private VulkanPrompt(GpuBoardSource source, DialogRequest request, VulkanPrompt parent) {
        this.parent = parent;
        this.source = source;
        this.request = request;
        checked = request.checkboxInitial();
        field = request.kind() == DialogKind.INPUT
              ? new VulkanTextField(request.initialText(), request.min(), request.max()) : null;
        fields = request.fields().isEmpty() ? List.of() : request.fields().stream().map(Field::new).toList();
        if (!fields.isEmpty()) {
            selected = 0;
            for (int i = 0; i < fields.size(); i++) {
                if (fields.get(i).editor != null) { selected = i; break; }
            }
        }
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
            if (fields.isEmpty() && !request.initiallySelected().isEmpty()) {
                int row = request.initiallySelected().getFirst();
                if (enabled(row)) { selected = row; }
            }
        }
    }

    boolean answered() { return answered; }
    // Text events may be queued in the same poll as Tab. Resolve the editor when events are consumed.
    boolean editing() { return field != null || !fields.isEmpty(); }

    void invalidate() {
        dirty = true;
        if (menu != null) { menu.invalidate(); }
    }

    private boolean active() {
        return !answered && source.dialog() == (parent == null ? request : parent.request);
    }

    private VulkanTextField editor() { return fields.isEmpty() ? field : fields.get(selected).editor; }

    private void focus(int index) {
        selected = Math.floorMod(index, fields.size());
        var next = editor();
        if (next != null) { next.selectAll(); }
        reveal = dirty = true;
    }

    /** Choices use the same scrollable list as a standalone request. Only the form talks to the game. */
    private void activateField() {
        var current = fields.get(selected);
        if (current.spec.kind() == FieldKind.CHECKBOX) {
            change(Boolean.toString(!Boolean.parseBoolean(current.value)));
        } else if (current.spec.kind() == FieldKind.CHOICE) {
            var options = current.spec.choices();
            var rows = options.stream().map(s -> new DialogRow(s, "", null, true)).toList();
            var popup = new DialogRequest(0, DialogKind.CHOICE, request.title(), current.spec.label(), false,
                  List.of(Messages.getString("Ok.text"), Messages.getString("Cancel.text")), 0, 1,
                  rows, List.of(options.indexOf(current.value)), "", false, null, null, null, List.of());
            menu = new VulkanPrompt(source, popup, this);
        }
        reveal = dirty = true;
    }

    private void change(String value) {
        var current = fields.get(selected);
        if (!value.equals(current.value)) {
            current.value = value;
            if (current.spec.live()) { answer(DialogAnswer.CHANGED); }
        }
    }

    private BitSet selectable() {
        return multi && ticks.cardinality() >= limit ? ticks : enabledRows;
    }

    private boolean enabled(int row) { return row >= 0 && selectable().get(row); }

    private boolean canPress(int button) {
        if (button < 0 || button >= request.buttons().size()) { return false; }
        if (button != 0) { return true; }
        if (field != null) { return field.valid(); }
        for (var entry : fields) { if (!entry.valid()) { return false; } }
        return true;
    }

    private void answer(int button) {
        if (!active()) { return; }
        answered = true;
        if (parent != null) {
            parent.menu = null;
            if (button == 0) { parent.change(request.rows().get(selected).label()); }
            parent.reveal = parent.dirty = true;
            return;
        }
        List<Integer> choice = List.of();
        if (button == 0) {
            if (multi) { choice = ticks.stream().boxed().toList(); }
            else if (fields.isEmpty() && selected >= 0) { choice = List.of(selected); }
        }
        String text = button == 0 && field != null && field.valid() ? field.text() : null;
        List<String> values = !fields.isEmpty() && (button == 0 || button == DialogAnswer.CHANGED)
              ? fields.stream().map(Field::value).toList() : List.of();
        source.answer(request.id(), new DialogAnswer(button, choice, text, checked, values));
    }

    void type(String text) {
        if (!active() || menu != null || editor() == null) { return; }
        editor().insert(text);
        reveal = dirty = true;
    }

    void key(int key) { key(key, 0, 0); }

    void key(int key, int mods, long window) {
        if (!active()) { return; }
        lastRow = -1;
        if (menu != null) { menu.key(key, mods, window); return; }
        if (!fields.isEmpty()) {
            if (key == GLFW_KEY_TAB || key == GLFW_KEY_UP || key == GLFW_KEY_DOWN) {
                boolean previous = key == GLFW_KEY_UP || key == GLFW_KEY_TAB && (mods & GLFW_MOD_SHIFT) != 0;
                focus(selected + (previous ? -1 : 1));
                return;
            }
            if (editor() == null && key == GLFW_KEY_SPACE) { activateField(); return; }
        }
        if (editor() != null && key != GLFW_KEY_ESCAPE && key != GLFW_KEY_ENTER && key != GLFW_KEY_KP_ENTER
              && key != GLFW_KEY_PAGE_UP && key != GLFW_KEY_PAGE_DOWN) {
            editor().key(key, mods, window);
            reveal = dirty = true;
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
        if (menu != null) { menu.scroll(delta); return; }
        int next = Math.clamp((long) first + delta, 0, Math.max(0, lines.size() - visible));
        if (first != next) {
            first = next;
            reveal = false;
            dirty = true;
            lastRow = -1;
        }
    }

    void click(int px, int py) {
        if (!active()) { return; }
        if (menu != null) { menu.click(px, py); return; }
        if (px < x || px >= x + room) { return; }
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
        } else if (py >= y && py < y + visible * rowHeight) {
            int row = lines.get(first + Math.min(visible - 1, (int) ((py - y) / rowHeight))).row();
            if (!fields.isEmpty() && row >= 0) {
                focus(row);
                if (editor() != null) { editor().click(px); }
                else { activateField(); }
                return;
            }
            if (!enabled(row)) { return; }
            control = -1;
            selected = row;
            if (parent != null) { answer(0); return; }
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

    // A form row fits one 34-pixel control or two lines of text. Long labels continue below the control.
    private void formLines(String text, int row, float span) {
        var wrapped = new ArrayList<String>();
        for (String part : text.replace("\t", "    ").split("\\R", -1)) {
            wrapped.addAll(GlyphAtlas.wrap(body, part, span));
        }
        for (int i = 0; i < wrapped.size(); i += 2) {
            String next = i + 1 < wrapped.size() ? wrapped.get(i + 1) : null;
            lines.add(new Line(wrapped.get(i), next, row, i != 0));
        }
    }

    private void layout(Font regular, int w, int h, float adjusted) {
        width = w;
        height = h;
        scale = adjusted;
        font = regular.deriveFont(15 * scale);
        body = request.monospace() ? new Font(Font.MONOSPACED, Font.PLAIN, 1).deriveFont(14 * scale) : font;
        step = 23 * scale;
        rowHeight = fields.isEmpty() ? step : 42 * scale;
        room = Math.min((fields.isEmpty() ? 520 : 640) * scale, width - 64 * scale);
        x = (width - room) * .5f;
        lines.clear();
        if (fields.isEmpty()) {
            append(request.message(), -1, false);
        } else {
            if (!request.message().isEmpty()) { formLines(request.message(), -1, room - 24 * scale); }
            for (int i = 0; i < fields.size(); i++) {
                var spec = fields.get(i).spec;
                float span = spec.kind() == FieldKind.CHECKBOX ? room - 44 * scale : room * .45f - 16 * scale;
                formLines(spec.label(), i, span);
            }
        }
        for (int i = 0; i < request.rows().size(); i++) {
            var row = request.rows().get(i);
            if (row.label().isEmpty() && row.detail().isEmpty()) { lines.add(new Line("", i, false)); }
            append(row.label(), i, false);
            append(row.detail(), i, true);
        }
        float check = request.checkbox().isEmpty() ? 0 : step * 1.5f;
        float extra = multi || field != null ? step * 1.9f : 0;
        float fixed = 130 * scale + check + extra;
        visible = Math.min(lines.size(), Math.max(1, (int) ((height - fixed - 24 * scale) / rowHeight)));
        y = (height - fixed - visible * rowHeight) * .5f + 55 * scale;
        actionsY = y + visible * rowHeight + 10 * scale;
        checkboxY = actionsY + extra;
        buttonY = checkboxY + check;
        first = Math.min(first, lines.size() - visible);
        reveal = dirty = true;
    }

    void draw(VulkanUi.Layer ui, GlyphAtlas atlas, Font regular, int w, int h, float factor) {
        if (menu != null) { menu.draw(ui, atlas, regular, w, h, factor); return; }
        float minimum = (fields.isEmpty() ? 177 : 196) + (multi || field != null ? 44 : 0)
              + (request.checkbox().isEmpty() ? 0 : 35);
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
            float at = y + i * rowHeight;
            int row = line.row();
            boolean focused = row >= 0 && row == selected && control < 0;
            if (focused) { ui.rectangle(x, at, room - 7 * scale, rowHeight, 0xff214842); }
            if (!fields.isEmpty()) {
                formRow(ui, atlas, line, at, focused);
                continue;
            }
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
            float unit = rowHeight * visible / lines.size();
            ui.rectangle(x + room - 3 * scale, y + unit * first, 3 * scale, unit * visible, MUTED);
        }
        if (multi) { buttons(ui, atlas, actions, actionsY, true); }
        if (field != null) { drawEditor(ui, atlas, field, x, actionsY, room, true); }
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

    private void formRow(VulkanUi.Layer ui, GlyphAtlas atlas, Line line, float at, boolean focused) {
        Field current = line.row() < 0 ? null : fields.get(line.row());
        boolean check = current != null && current.spec.kind() == FieldKind.CHECKBOX;
        float left = x + (check ? 32 : 8) * scale;
        int color = focused ? ACCENT : TEXT;
        atlas.layout(body, line.text()).draw(left, at + (line.second() == null ? 26 : 16) * scale, 1, color, ui);
        if (line.second() != null) {
            atlas.layout(body, line.second()).draw(left, at + 35 * scale, 1, color, ui);
        }
        if (current == null || line.detail()) { return; }
        float start = x + .45f * room, span = .55f * room - 12 * scale;
        if (check) {
            box(ui, x + 8 * scale, at + 9 * scale, Boolean.parseBoolean(current.value), true);
        } else if (current.editor != null) {
            drawEditor(ui, atlas, current.editor, start, at + 4 * scale, span, focused);
        } else {
            ui.rectangle(start, at + 4 * scale, span, 34 * scale, 0xff334043);
            var label = atlas.layout(font, current.value);
            float fit = Math.min(1, (span - 36 * scale) / Math.max(1, label.width()));
            label.draw(start + 8 * scale, at + 26 * scale, fit, TEXT, ui);
            atlas.layout(font, "\u25be").draw(start + span - 20 * scale, at + 26 * scale, 1, ACCENT, ui);
        }
    }

    private void drawEditor(VulkanUi.Layer ui, GlyphAtlas atlas, VulkanTextField editor, float left, float top,
          float span, boolean focused) {
        boolean valid = editor.valid();
        int error = 0xffff897a;
        if (!editor.range.isEmpty()) {
            var label = atlas.layout(font, editor.range);
            float fit = Math.min(1, span * .45f / Math.max(1, label.width()));
            span -= fit * label.width();
            label.draw(left + span, top + 22 * scale, fit, valid ? MUTED : error, ui);
            span -= 12 * scale;
        }
        editor.draw(ui, atlas, body, left, top, span, scale, TEXT, valid ? focused ? ACCENT : MUTED : error, focused);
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
