/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.utils.Align;

/**
 * A grid measured from its contents. Rows run from the top down, columns from the
 * left. Padding belongs to a cell. Adjacent spacing collapses to the larger gap.
 */
public class Table extends FramedGroup<Table> {
    private final Cell<Actor> defaults = new Cell<>(this);
    private final Map<Integer, Cell<Actor>> columnDefaults = new HashMap<>();
    private final List<Cell<?>> cells = new ArrayList<>();
    private final List<Cell<?>> view = Collections.unmodifiableList(cells);
    private final Tracks columns = new Tracks();
    private final Tracks rows = new Tracks();
    private boolean measured;
    private boolean round = true;
    private Skin skin;

    @Override Table self() { return this; }
    public Skin getSkin() { return skin; }
    protected void setSkin(Skin value) { skin = value; }
    public List<Cell<?>> getCells() { return view; }
    public Cell<Actor> defaults() { return defaults; }

    public Cell<Actor> columnDefaults(int column) {
        return columnDefaults.computeIfAbsent(column, index -> new Cell<>(defaults, null));
    }

    public Cell<Actor> add() {
        return add(null);
    }

    public <T extends Actor> Cell<T> add(T actor) {
        Cell<?> previous = cells.isEmpty() ? null : cells.getLast();
        int column = previous == null || previous.endRow ? 0 : previous.column + previous.span;
        var cell = new Cell<>(columnDefaults.getOrDefault(column, defaults), actor);
        cell.column = column;
        cells.add(cell);
        if (actor != null) {
            addActor(actor);
        } else {
            invalidateHierarchy();
        }
        return cell;
    }

    public void row() {
        if (!cells.isEmpty()) {
            cells.getLast().endRow = true;
        }
    }

    @SuppressWarnings("unchecked")
    public <T extends Actor> Cell<T> getCell(T actor) {
        for (Cell<?> cell : cells) {
            if (cell.getActor() == actor) {
                return (Cell<T>) cell;
            }
        }
        return null;
    }

    @Override
    protected boolean removeActor(Actor actor, boolean unfocus) {
        var cell = getCell(actor);
        if (cell != null) {
            cell.detach();
        }
        return super.removeActor(actor, unfocus);
    }

    @Override
    public void clearChildren() {
        cells.clear();
        super.clearChildren();
        invalidateHierarchy();
    }

    public void setRound(boolean value) {
        round = value;
        invalidateHierarchy();
    }

    @Override
    public void invalidate() {
        measured = false;
        super.invalidate();
    }

    public int getColumns() {
        measure();
        return columns.size.length;
    }

    @Override
    public float getMinWidth() {
        measure();
        return columns.minimum + getPadX();
    }

    @Override
    public float getMinHeight() {
        measure();
        return rows.minimum + getPadY();
    }

    @Override
    public float getPrefWidth() {
        measure();
        float art = getBackground() == null ? 0 : getBackground().getMinWidth();
        return Math.max(art, columns.preferred + getPadX());
    }

    @Override
    public float getPrefHeight() {
        measure();
        float art = getBackground() == null ? 0 : getBackground().getMinHeight();
        return Math.max(art, rows.preferred + getPadY());
    }

    private float units(float value) {
        return round ? (float) Math.ceil(value) : value;
    }

    private static float bounded(float size, float min, float max) {
        float result = Math.max(min, size);
        return max > 0 ? Math.min(result, max) : result;
    }

    private void measure() {
        if (measured) {
            return;
        }
        measured = true;
        int count = 0;
        int row = 0;
        int column = 0;
        for (Cell<?> cell : cells) {
            cell.column = column;
            cell.row = row;
            column += cell.span;
            count = Math.max(count, column);
            if (cell.isEndRow()) {
                row++;
                column = 0;
            }
        }
        columns.reset(count);
        rows.reset(row);
        float[] above = new float[count];
        float previous = 0;
        for (Cell<?> cell : cells) {
            int col = cell.column;
            int end = col + cell.span;
            cell.left = cell.getPadLeft() + (col == 0 ? 0 : Math.max(0, cell.space - previous));
            cell.right = cell.getPadRight() + (end == count ? 0 : cell.space);
            cell.top = cell.getPadTop() + (cell.row == 0 ? 0 : Math.max(0, cell.space - above[col]));
            cell.bottom = cell.getPadBottom() + (cell.row == row - 1 ? 0 : cell.space);
            previous = cell.space;
            Arrays.fill(above, col, end, cell.space);
            if (cell.span == 1) {
                float w = cell.getMinWidth();
                float pref = bounded(cell.getPrefWidth(), w, cell.maxWidth());
                columns.include(col, units(w), units(pref), cell.left + cell.right, cell.expandX);
            }
            float h = cell.getMinHeight();
            float pref = bounded(cell.getPrefHeight(), h, cell.maxHeight());
            rows.include(cell.row, units(h), units(pref), cell.top + cell.bottom, cell.expandY);
        }
        for (Cell<?> cell : cells) {
            if (cell.span > 1 && cell.expandX != 0) {
                columns.expandSpan(cell.column, cell.span, cell.expandX);
            }
            if (cell.uniformX && cell.span == 1) {
                columns.includeUniform(cell.column, cell.left + cell.right);
            }
            if (cell.uniformY) {
                rows.includeUniform(cell.row, cell.top + cell.bottom);
            }
        }
        for (Cell<?> cell : cells) {
            if (cell.uniformX && cell.span == 1) {
                columns.setUniform(cell.column, cell.left + cell.right);
            }
            if (cell.uniformY) {
                rows.setUniform(cell.row, cell.top + cell.bottom);
            }
        }
        // Satisfy a spanning caption only after its individual columns have been measured.
        for (Cell<?> cell : cells) {
            if (cell.span > 1) {
                float w = cell.getMinWidth();
                float pad = cell.left + cell.right;
                float pref = bounded(cell.getPrefWidth(), w, cell.maxWidth());
                columns.span(cell.column, cell.span, units(w) + pad, units(pref) + pad);
            }
        }
        columns.total();
        rows.total();
    }

    @Override
    public void layout() {
        measure();
        float roomWidth = getWidth() - getPadX();
        float roomHeight = getHeight() - getPadY();
        columns.allocate(roomWidth);
        rows.allocate(roomHeight);
        for (Cell<?> cell : cells) {
            if (cell.span > 1) {
                columns.shareSpan(cell.column, cell.span, cell.left + cell.right);
            }
        }
        float extraX = getWidth() - columns.padded(getPadX());
        float extraY = getHeight() - rows.padded(getPadY());
        float start = getPadLeft() + (Align.isLeft(align) ? 0 : extraX * (Align.isRight(align) ? 1 : .5f));
        float top = getPadTop() + (Align.isTop(align) ? 0 : extraY * (Align.isBottom(align) ? 1 : .5f));
        float left = start;
        for (Cell<?> cell : cells) {
            float width = columns.sum(columns.size, cell.column, cell.span);
            float height = rows.size[cell.row];
            float roomX = width - cell.left - cell.right;
            float roomY = height - cell.top - cell.bottom;
            float content = columns.sum(columns.natural, cell.column, cell.span) - cell.left - cell.right;
            float w = cell.fillX > 0 ? roomX * cell.fillX : Math.min(content, cell.getPrefWidth());
            float h = cell.fillY > 0 ? roomY * cell.fillY : Math.min(roomY, cell.getPrefHeight());
            w = bounded(w, cell.getMinWidth(), cell.maxWidth());
            h = bounded(h, cell.getMinHeight(), cell.maxHeight());
            float x = left + cell.left;
            if (!Align.isLeft(cell.align)) {
                x = Align.isRight(cell.align) ? x + roomX - w : x + (roomX - w) / 2;
            }
            // Anchor to the aligned edge before pixel rounding. Fractional row shares can put
            // equivalent offsets on opposite sides of an integer when measured from the other edge.
            float y = getHeight() - top;
            if (Align.isTop(cell.align)) {
                y -= cell.top + h;
            } else if (Align.isBottom(cell.align)) {
                y -= height - h - cell.bottom;
                y -= h;
            } else {
                y = y - height + cell.bottom + (roomY - h) / 2;
            }
            cell.x = round ? (float) Math.floor(x) : x;
            cell.y = round ? (float) Math.floor(y) : y;
            cell.width = units(w);
            cell.height = units(h);
            if (cell.hasActor()) {
                cell.getActor().setBounds(cell.x, cell.y, cell.width, cell.height);
            }
            if (cell.isEndRow()) {
                left = start;
                top += height;
            } else {
                left += width;
            }
        }
        for (Actor child : getChildren()) {
            if (child instanceof Layout layout) {
                layout.validate();
            }
        }
    }

    /** One axis of the grid, kept in logical units until the final child placement. */
    private static final class Tracks {
        float[] min;
        float[] pref;
        float[] size;
        float[] natural;
        boolean[] single;
        int[] weights;
        float uniformMin;
        float uniformPref;
        float minimum;
        float preferred;
        int totalWeight;

        void reset(int count) {
            if (size == null || size.length != count) {
                min = new float[count];
                pref = new float[count];
                size = new float[count];
                natural = new float[count];
                single = new boolean[count];
                weights = new int[count];
            } else {
                Arrays.fill(min, 0);
                Arrays.fill(pref, 0);
                Arrays.fill(weights, 0);
                Arrays.fill(single, false);
            }
            uniformMin = uniformPref = 0;
        }

        void include(int index, float smallest, float natural, float padding, int weight) {
            single[index] = true;
            min[index] = Math.max(min[index], smallest + padding);
            pref[index] = Math.max(pref[index], natural + padding);
            if (weights[index] == 0) {
                weights[index] = weight;
            }
        }

        void includeUniform(int index, float pad) {
            uniformMin = Math.max(uniformMin, min[index] - pad);
            uniformPref = Math.max(uniformPref, pref[index] - pad);
        }

        void setUniform(int index, float pad) {
            min[index] = uniformMin + pad;
            pref[index] = uniformPref + pad;
        }

        float sum(float[] values, int first, int count) {
            float value = 0;
            for (int i = first; i < first + count; i++) {
                value += values[i];
            }
            return value;
        }

        void expandSpan(int first, int count, int weight) {
            for (int i = first; i < first + count; i++) {
                if (weights[i] != 0) {
                    return;
                }
            }
            Arrays.fill(weights, first, first + count, weight);
        }

        void span(int first, int count, float smallest, float natural) {
            int weight = 0;
            for (int i = first; i < first + count; i++) {
                weight += weights[i];
            }
            float addMin = Math.max(0, smallest - sum(min, first, count));
            float addPref = Math.max(0, natural - sum(pref, first, count));
            for (int i = first; i < first + count; i++) {
                float share = weight == 0 ? 1f / count : (float) weights[i] / weight;
                min[i] += share * addMin;
                pref[i] += share * addPref;
            }
        }

        void total() {
            minimum = preferred = 0;
            totalWeight = 0;
            for (int i = 0; i < size.length; i++) {
                minimum += min[i];
                preferred += pref[i];
                totalWeight += weights[i];
            }
            preferred = Math.max(minimum, preferred);
        }

        /** Shrink toward the minima proportionally. Extra space goes to expandable tracks only. */
        void allocate(float available) {
            float range = preferred - minimum;
            float grow = Math.clamp(available - minimum, 0, range);
            for (int i = 0; i < size.length; i++) {
                natural[i] = range == 0 ? min[i] : min[i] + grow * ((pref[i] - min[i]) / range);
                size[i] = single[i] ? natural[i] : 0;
            }
            if (totalWeight > 0) {
                float extra = available;
                for (float extent : size) {
                    extra -= extent;
                }
                if (extra <= 0) {
                    return;
                }
                float distributed = 0;
                int last = -1;
                for (int i = 0; i < size.length; i++) {
                    if (weights[i] > 0) {
                        float share = extra * weights[i] / totalWeight;
                        size[i] += share;
                        distributed += share;
                        last = i;
                    }
                }
                size[last] += extra - distributed;
            }
        }

        float padded(float padding) {
            float total = padding;
            for (float extent : size) {
                total += extent;
            }
            return total;
        }

        /** An otherwise empty column may have received space through expansion.
         * Share only the content width still missing from a spanning cell. */
        void shareSpan(int first, int count, float pad) {
            float deficit = sum(natural, first, count) - sum(size, first, count) - pad;
            if (deficit > 0) {
                for (int i = first; i < first + count; i++) {
                    size[i] += deficit / count;
                }
            }
        }
    }
}
