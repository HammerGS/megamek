/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render;

import java.util.Arrays;
import java.util.Objects;

/** One byte of metadata per vertex or light. */
public final class ByteArray {
    public byte[] items = new byte[32];
    public int size;

    public void add(byte value) {
        if (size == items.length) { items = Arrays.copyOf(items, size + (size >>> 1)); }
        items[size++] = value;
    }

    public byte get(int at) { return items[Objects.checkIndex(at, size)]; }
    public byte[] toArray() { return Arrays.copyOf(items, size); }
}
