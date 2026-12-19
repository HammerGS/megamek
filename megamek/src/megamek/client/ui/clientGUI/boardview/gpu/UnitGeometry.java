/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.IdentityHashMap;
import java.util.function.Function;

/**
 * A rigid part's shared triangle data for picking, cutting and upload. Attribute offsets and the stride count floats.
 * A missing optional attribute has offset -1. Indices are unsigned shorts, or empty for unindexed cut faces.
 */
record UnitGeometry(float[] vertices, short[] indices, int stride, int position, int normal, int uv, int color) {
    /** Per-picker or per-cut snapshots of renderer-owned buffers. CPU model parts never need a copy. */
    static final class Readback {
        private IdentityHashMap<Object, UnitGeometry> copies;

        <T> UnitGeometry get(T buffer, Function<T, UnitGeometry> download) {
            if (copies == null) { copies = new IdentityHashMap<>(); }
            var geometry = copies.get(buffer);
            if (geometry == null) {
                geometry = download.apply(buffer);
                copies.put(buffer, geometry);
            }
            return geometry;
        }

        void clear() { copies = null; }
    }

    /** Unquantized linear tint for tokens and fragments, with the finish used by the rigid mesh pass. */
    record Finish(float red, float green, float blue, float alpha, int emission, float roughness, float metal, String board) {
        int rgb() { return rgb(red, green, blue); }

        static int rgb(float red, float green, float blue) {
            return (GpuColor.quantize(red, true) & 255) << 16 | (GpuColor.quantize(green, true) & 255) << 8
                  | (GpuColor.quantize(blue, true) & 255);
        }
    }

    /** Material ranges in one vertex stream use the same index order for picking, cuts and drawing. */
    static short[] pack(short[][] groups) {
        int count = 0;
        for (var group : groups) { count = Math.addExact(count, group.length); }
        var indices = new short[count];
        int first = 0;
        for (var group : groups) {
            System.arraycopy(group, 0, indices, first, group.length);
            first += group.length;
        }
        return indices;
    }

    int count() { return vertices.length / stride; }

    int index(int element) { return indices.length == 0 ? element : Short.toUnsignedInt(indices[element]); }

    int offset(int element) { return index(element) * stride; }
}
