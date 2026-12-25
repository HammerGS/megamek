/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import java.util.Arrays;
import java.util.Objects;

/** Unsigned 16-bit mesh indices. A triangle can be appended without boxing or allocating a temporary array. */
public final class ShortArray {
    public short[] items = new short[24];
    public int size;

    public short get(int at) { return items[Objects.checkIndex(at, size)]; }
    public boolean isEmpty() { return size == 0; }

    private void reserve(int count) {
        if (size + count > items.length) {
            items = Arrays.copyOf(items, Math.max(size + count, items.length + (items.length >>> 1)));
        }
    }

    public void add(short index) {
        reserve(1);
        items[size++] = index;
    }

    public void add(short a, short b, short c) {
        reserve(3);
        items[size++] = a;
        items[size++] = b;
        items[size++] = c;
    }

    public short[] toArray() { return Arrays.copyOf(items, size); }
}
