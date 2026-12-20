/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import java.util.Arrays;
import java.util.Objects;

/** Contiguous indices, ranges and instance identifiers. The first {@link #size} entries are live. */
public final class IntArray {
    public int[] items;
    public int size;

    public IntArray() { this(16); }
    public IntArray(int capacity) { items = new int[capacity]; }

    public boolean isEmpty() { return size == 0; }
    public void clear() { size = 0; }
    public void truncate(int count) { size = Math.min(size, count); }
    public int get(int at) { return items[Objects.checkIndex(at, size)]; }
    public int peek() { return get(size - 1); }
    public void set(int at, int value) { items[Objects.checkIndex(at, size)] = value; }

    public int[] ensureCapacity(int count) {
        int end = Math.addExact(size, count);
        if (end > items.length) {
            items = Arrays.copyOf(items, Math.max(end, Math.max(16, items.length + (items.length >>> 1))));
        }
        return items;
    }

    public void add(int index) {
        ensureCapacity(1);
        items[size++] = index;
    }

    public void add(int a, int b) {
        int[] target = ensureCapacity(2);
        target[size++] = a;
        target[size++] = b;
    }

    public void add(int a, int b, int c) {
        int[] target = ensureCapacity(3);
        target[size++] = a;
        target[size++] = b;
        target[size++] = c;
    }

    public void add(int a, int b, int c, int d) {
        int[] target = ensureCapacity(4);
        target[size++] = a;
        target[size++] = b;
        target[size++] = c;
        target[size++] = d;
    }

    public void addAll(IntArray data) { addAll(data.items, 0, data.size); }
    public void addAll(int... data) { addAll(data, 0, data.length); }

    public void addAll(int[] data, int offset, int count) {
        System.arraycopy(data, offset, ensureCapacity(count), size, count);
        size += count;
    }

    public int[] toArray() { return Arrays.copyOf(items, size); }

    public int[] shrink() {
        if (items.length != size) { items = toArray(); }
        return items;
    }
}
