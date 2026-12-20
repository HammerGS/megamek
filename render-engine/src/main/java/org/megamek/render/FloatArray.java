/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import java.util.Arrays;
import java.util.Objects;

/**
 * Growable vertex data. Only the first {@link #size} values are live. Callers can fill or upload those
 * values directly, but must reacquire the array after growing it.
 */
public final class FloatArray {
    public float[] items;
    public int size;

    public FloatArray() {
        this(16);
    }

    public FloatArray(int capacity) {
        items = new float[capacity];
    }

    public FloatArray(float[] source) {
        items = source.clone();
        size = items.length;
    }

    public boolean isEmpty() { return size == 0; }
    public void clear() { size = 0; }
    public void truncate(int count) { size = Math.min(size, count); }

    public float get(int at) {
        return items[Objects.checkIndex(at, size)];
    }

    public float peek() { return get(size - 1); }

    public void set(int at, float value) {
        items[Objects.checkIndex(at, size)] = value;
    }

    /** Reserves space for the next count floats without publishing them. */
    public float[] ensureCapacity(int count) {
        int end = Math.addExact(size, count);
        if (end > items.length) {
            items = Arrays.copyOf(items, Math.max(end, Math.max(16, items.length + (items.length >>> 1))));
        }
        return items;
    }

    /** Unwritten slots may contain data from a previous frame. */
    public float[] setSize(int count) {
        ensureCapacity(count - size);
        size = count;
        return items;
    }

    public void add(float x) {
        ensureCapacity(1);
        items[size++] = x;
    }

    public void add(float x, float y) {
        float[] target = ensureCapacity(2);
        target[size++] = x;
        target[size++] = y;
    }

    public void add(float x, float y, float z) {
        float[] target = ensureCapacity(3);
        target[size++] = x;
        target[size++] = y;
        target[size++] = z;
    }

    public void add(float x, float y, float z, float w) {
        float[] target = ensureCapacity(4);
        target[size++] = x;
        target[size++] = y;
        target[size++] = z;
        target[size++] = w;
    }

    public void addAll(FloatArray data) { addAll(data.items, 0, data.size); }
    public void addAll(float... data) { addAll(data, 0, data.length); }

    public void addAll(float[] data, int offset, int count) {
        System.arraycopy(data, offset, ensureCapacity(count), size, count);
        size += count;
    }

    public float[] toArray() { return Arrays.copyOf(items, size); }

    /** Discards excess capacity before a completed mesh is retained. */
    public float[] shrink() {
        if (items.length != size) { items = toArray(); }
        return items;
    }
}
