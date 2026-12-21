/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.BitSet;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Vector3;

/**
 * A rigid part's shared triangle data for picking, cutting and upload. Attribute offsets and the stride count floats.
 * A missing optional attribute has offset -1. Indices are unsigned shorts, or empty for unindexed cut faces.
 */
record UnitGeometry(float[] vertices, short[] indices, int stride, int position, int normal, int uv, int color) {
    /** A material range and its local bounds, computed once at decode and shared by every instance. */
    static final class Range {
        final UnitGeometry geometry;
        final int first;
        final int count;
        final Vector3 center = new Vector3();
        final Vector3 halfExtents = new Vector3();
        private volatile short[] contactIndices;

        Range(UnitGeometry geometry, int first, int count) {
            this.geometry = geometry;
            this.first = first;
            this.count = count;
            var box = UnitBounds.extend(new BoundingBox().inf(), geometry, first, count, null);
            box.getCenter(center);
            box.getDimensions(halfExtents).scl(.5f);
        }

        /** Project each referenced vertex once, in memory order. Only parts that can touch down need this list. */
        short[] contactIndices() {
            if (geometry.indices.length == 0) { return geometry.indices; }
            var result = contactIndices;
            if (result == null) {
                var used = new BitSet(geometry.count());
                for (int i = first, end = first + count; i < end; i++) { used.set(geometry.index(i)); }
                result = new short[used.cardinality()];
                int at = 0;
                for (int i = used.nextSetBit(0); i >= 0; i = used.nextSetBit(i + 1)) { result[at++] = (short) i; }
                contactIndices = result;
            }
            return result;
        }
    }

    record Material(String id, Finish finish) { }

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
        if (groups.length == 1) { return groups[0]; }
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
