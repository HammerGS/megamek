/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.utils.Align;

/** Wrapped text editor. Each line refers to a range of the original text, excluding its newline. */
public class TextArea extends TextField {
    private record Line(int start, int end, float bearing) {
    }

    private final List<Line> lines = new ArrayList<>();
    private float rows = 1;
    private float wrapWidth = -1;
    private String wrapped;
    private float desiredX = -1;
    private int row;
    private int first;
    private int visibleRows;
    private int preferredRow = -1;

    public TextArea(String value, Skin skin, String name) {
        super(value, skin.get(name, TextFieldStyle.class), true);
    }

    public void setPrefRows(float rows) {
        this.rows = rows;
        invalidateHierarchy();
    }

    @Override
    public float getPrefHeight() {
        return preferredHeight(getStyle().font.getLineHeight() * rows);
    }

    @Override
    public void setStyle(TextFieldStyle style) {
        super.setStyle(style);
        wrapped = null;
    }

    @Override
    float textY(Drawable bg) {
        return getTop() - (bg == null ? 0 : bg.getTopHeight());
    }

    private float bearingAt(int start) {
        var data = getStyle().font.getData();
        var glyph = data.getGlyph(display.charAt(start));
        if (glyph == null) {
            glyph = data.missingGlyph;
        }
        return glyph == null || glyph.fixedWidth ? 0 : -glyph.xoffset * data.scaleX - data.padLeft;
    }

    private void wrap(float width) {
        wrapped = display;
        wrapWidth = width;
        lines.clear();
        var boundaries = edit.boundaries();
        var data = getStyle().font.getData();
        int start = 0;
        while (start < display.length()) {
            int end = start;
            int space = start;
            float offset = display.charAt(start) == '\n' ? 0 : bearingAt(start);
            while (end < display.length() && display.charAt(end) != '\n') {
                int next = boundaries.following(end);
                var glyph = data.getGlyph(display.charAt(next - 1));
                float extent = positions[next] - positions[start] + offset;
                if (glyph != null && !glyph.fixedWidth) {
                    extent = positions[next - 1] - positions[start] + offset
                          + (glyph.xoffset + glyph.width) * data.scaleX - data.padRight;
                }
                if (end > start && extent > width) {
                    if (space > start) {
                        end = space;
                    }
                    break;
                }
                if (!Character.isLetterOrDigit(display.codePointAt(end))) {
                    space = next;
                }
                end = next;
            }
            lines.add(new Line(start, end, offset));
            start = end < display.length() && display.charAt(end) == '\n' ? end + 1 : end;
        }
        if (display.isEmpty() || display.endsWith("\n")) {
            lines.add(new Line(display.length(), display.length(), 0));
        }
    }

    @Override
    void layoutText(float width) {
        if (wrapped != display || wrapWidth != width) {
            wrap(width);
        }
        var bg = getBackgroundDrawable();
        float height = getHeight() - (bg == null ? 0 : bg.getTopHeight() + bg.getBottomHeight());
        visibleRows = Math.max(1, (int) (height / getStyle().font.getLineHeight()));
        row = 0;
        while (row < lines.size() - 1 && edit.cursor() > lines.get(row).end) {
            row++;
        }
        // A soft break is both the end of one row and the beginning of the next.
        if (preferredRow == row + 1 && preferredRow < lines.size()
              && lines.get(preferredRow).start == edit.cursor()) {
            row = preferredRow;
        }
        first = Math.clamp(first, Math.max(0, row - visibleRows + 1),
              Math.min(row, Math.max(0, lines.size() - visibleRows)));
    }

    @Override
    void select(TextEdit next) {
        super.select(next);
        desiredX = -1;
        preferredRow = -1;
    }

    private float xAt(Line line, int index) {
        return line.bearing + positions[index] - positions[line.start];
    }

    private int column(Line line, float x) {
        return closest(x + positions[line.start] - line.bearing, line.start, line.end);
    }

    @Override
    void selectAt(float x, float y, boolean extend) {
        validate();
        var bg = getBackgroundDrawable();
        int at = first + (int) Math.floor((textY(bg) - getY() - y) / getStyle().font.getLineHeight());
        at = Math.clamp(at, 0, lines.size() - 1);
        int index = column(lines.get(at), x - (bg == null ? 0 : bg.getLeftWidth()));
        select(edit.moveTo(index, extend));
        preferredRow = at;
    }

    @Override
    boolean navigate(int key, boolean extend, boolean word) {
        if (word || (key != Keys.UP && key != Keys.DOWN && key != Keys.HOME && key != Keys.END)) {
            return super.navigate(key, extend, word);
        }
        validate();
        Line line = lines.get(row);
        if (key == Keys.HOME || key == Keys.END) {
            select(edit.moveTo(key == Keys.HOME ? line.start : line.end, extend));
            preferredRow = row;
        } else {
            float x = desiredX < 0 ? xAt(line, edit.cursor()) : desiredX;
            int next = row + (key == Keys.UP ? -1 : 1);
            int position = next < 0 ? 0 : next >= lines.size() ? display.length() : column(lines.get(next), x);
            select(edit.moveTo(position, extend));
            desiredX = x;
            preferredRow = next;
        }
        return true;
    }

    @Override
    void drawText(Batch batch, float x, float y) {
        var style = getStyle();
        float height = style.font.getLineHeight();
        int end = Math.min(lines.size(), first + visibleRows);
        if (hasKeyboardFocus() && edit.selected() && style.selection != null) {
            for (int i = first; i < end; i++) {
                Line line = lines.get(i);
                if (edit.start() < line.end && edit.end() > line.start) {
                    float left = Math.max(0, xAt(line, Math.max(edit.start(), line.start)));
                    float right = Math.max(0, xAt(line, Math.min(edit.end(), line.end)));
                    style.selection.draw(batch, x + left, y - (i - first + 1) * height, right - left, height);
                }
            }
        }
        float top = y + style.font.getDescent() / 2;
        for (int i = first; i < end; i++) {
            Line line = lines.get(i);
            if (line.start < display.length()) {
                style.font.draw(batch, display, x, top - (i - first) * height, line.start, line.end,
                      0, Align.left, false);
            }
        }
        drawCaret(batch, x + xAt(lines.get(row), edit.cursor()), y - (row - first + 1) * height, height);
    }
}
