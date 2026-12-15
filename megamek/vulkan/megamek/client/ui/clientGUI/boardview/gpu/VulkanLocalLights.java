/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.utils.ByteArray;
import com.badlogic.gdx.utils.FloatArray;

/**
 * Finite lights fixed to the installed board. A cell holds indices into one packed source list.
 * The camera, wind and visual LOD never rebuild that list or move a light away from its near mesh.
 */
final class VulkanLocalLights {
    // Bound the index in each in-flight storage buffer. A denser board can use larger cells
    // without dropping lights, changing their falloff or blending sources across hexes.
    private static final int MAX_INDICES = 12 * 1024 * 1024;
    private static final int STRIDE = 4;
    private final FloatArray points = new FloatArray();
    private final FloatArray palette = new FloatArray();
    private final ByteArray colours = new ByteArray();

    void add(GpuLavaLighting.Source source, boolean night) {
        var p = source.position();
        float size = Math.max(.001f, source.size());
        // A negative inverse size marks a night lamp. Its extra vector spans the lamp in units
        // of its size. Billboard rows emit from the closest point along the entire row.
        points.add(p.x, p.y, p.z, (night ? -1 : 1) / size);
        float power = source.power();
        if (night) {
            var end = source.end() == null ? p : source.end();
            float length = p.dst(end) / size;
            points.add((end.x - p.x) / size, (end.y - p.y) / size, (end.z - p.z) / size, length * length);
            power /= 1 + .7f * length;
        }
        var c = source.color();
        colours.add(swatch(c.x * power, c.y * power, c.z * power, power));
    }

    // Repeated lamps and fungal caps share a radiance and power.
    private byte swatch(float r, float g, float b, float power) {
        for (int i = 0; i < palette.size; i += STRIDE) {
            if (palette.items[i] == r && palette.items[i + 1] == g && palette.items[i + 2] == b
                  && palette.items[i + 3] == power) { return (byte) (i / STRIDE); }
        }
        int index = palette.size / STRIDE;
        if (index >= 255) { throw new IllegalArgumentException("Too many local light colours"); }
        palette.add(r, g, b, power);
        return (byte) index;
    }

    /** One prefix sum over the board, then write the lists straight into the immutable surface buffer. */
    void pack(BoardScene scene, VulkanTextures textures, float[] terrain) {
        if (points.size == 0) { return; }
        float lightsPerTile = (float) colours.size / (scene.width() * scene.height());
        float scale = Math.max(1, Math.min(4, (float) Math.sqrt(12 * lightsPerTile))) / BoardGeometry.width();
        int width, height, entries;
        int[] starts;
        for (;;) {
            width = 2 + (int) Math.ceil((.75f * scene.width() + .25f) * BoardGeometry.width() * scale);
            height = 2 + (int) Math.ceil((scene.height() + .5f) * BoardGeometry.height() * scale);
            starts = new int[width * height + 1];
            entries = bins(starts, width, height, scale, null, 0, 0);
            if (entries <= MAX_INDICES) { break; }
            if (colours.size > MAX_INDICES) { throw new IllegalArgumentException("Too many local lights"); }
            scale *= .75f;
        }
        int offset = 0;
        for (int i = 0; i < starts.length; i++) {
            int count = starts[i];
            starts[i] = offset;
            offset += count;
        }
        // Directory and index offsets are scalar words. Palette and source offsets are vec4s.
        int words = (starts.length + entries + 3) & ~3;
        var storage = textures.storage(palette.size + words + points.size);
        storage.addAll(palette);
        int index = storage.size;
        int data = index + starts.length;
        int sources = index + words;
        storage.setSize(sources);
        for (int i = 0; i < starts.length; i++) {
            storage.items[index + i] = Float.intBitsToFloat(data + starts[i]);
        }
        bins(starts, width, height, scale, storage.items, data, sources);
        storage.addAll(points);
        // The last vector between the twelve retention values and the terrain palette.
        terrain[20] = width;
        terrain[21] = height;
        terrain[22] = scale;
        terrain[23] = index / 4;
    }

    private int bins(int[] starts, int width, int height, float scale, float[] output, int data, int sources) {
        int total = 0;
        for (int i = 0, light = 0; i < points.size; i += STRIDE, light++) {
            int point = i;
            float x = 1 + points.items[i] * scale;
            float y = 1 - points.items[i + 1] * scale;
            float size = scale / Math.abs(points.items[i + 3]);
            float reach = 2.001f * size;
            if (points.items[i + 3] < 0) {
                i += STRIDE;
                x += .5f * size * points.items[i];
                y -= .5f * size * points.items[i + 1];
                reach += .5f * size * (float) Math.sqrt(points.items[i + 3]);
            }
            int first = Math.max(0, (int) Math.floor(x - reach));
            int last = Math.min(width - 1, (int) Math.floor(x + reach));
            int bottom = Math.max(0, (int) Math.floor(y - reach));
            int top = Math.min(height - 1, (int) Math.floor(y + reach));
            // Low 24 bits select the point. The high byte counts backwards to its colour.
            int colour = palette.size / STRIDE - Byte.toUnsignedInt(colours.items[light]);
            int record = colour << 24 | (sources + point) / 4;
            for (int row = bottom; row <= top; row++) {
                for (int column = first; column <= last; column++) {
                    // Keep the corners of the bounding square out of distant stands.
                    float dx = Math.max(0, Math.abs(x - column - .5f) - .5f);
                    float dy = Math.max(0, Math.abs(y - row - .5f) - .5f);
                    if (dx * dx + dy * dy > reach * reach) { continue; }
                    if (++total > MAX_INDICES) { return total; }
                    int entry = starts[row * width + column]++;
                    if (output != null) { output[data + entry] = Float.intBitsToFloat(record); }
                }
            }
        }
        return total;
    }
}
