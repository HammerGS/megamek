/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.List;
import java.util.function.IntConsumer;

import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;
import org.megamek.render.ByteArray;
import org.megamek.render.FloatArray;
import org.megamek.render.IntArray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanMaterials;

/**
 * A board cell references one installed list. Molten lights can move within their reserved reach.
 * A separate small grid bins the current effects without rebuilding the board's list.
 */
final class VulkanLocalLights {
    // Bound the index in each in-flight storage buffer. A denser board can use larger cells
    // without dropping lights, changing their falloff or blending sources across hexes.
    private static final int MAX_INDICES = 12 * 1024 * 1024;
    private static final int STRIDE = 4;
    private final FloatArray points = new FloatArray();
    private final FloatArray palette = new FloatArray();
    private final ByteArray colours = new ByteArray();
    private final IntArray owners = new IntArray();

    enum Kind { DISK, VOLUME, NIGHT_LAMP }

    void add(GpuLavaLighting.Source source, Kind kind) {
        var p = source.position();
        float size = Math.max(.001f, source.size());
        boolean night = kind == Kind.NIGHT_LAMP;
        // Negative size marks a night lamp. Its second vector stores the endpoint and normalized tube
        // radius used by lava-lighting.glsl. A negative radius distinguishes a point from a segment.
        points.add(p.x, p.y, p.z, night ? -size : size);
        owners.add(source.tile());
        if (night) {
            var end = source.end() == null ? p : source.end();
            points.add(end.x, end.y, end.z, source.end() == null ? -1 : source.radius() / size);
            owners.add(-1); // The shader addresses lights by vector. A lamp's second vector is never a source.
        }
        var c = source.color();
        // The sign of the installed swatch distinguishes luminous volumes from flat emitting disks.
        colours.add(swatch(c.x, c.y, c.z, kind == Kind.VOLUME ? -source.power() : source.power()));
    }

    // The molten points are a single contiguous range at the end of the board light list.
    private GpuLavaMotion melt;
    private int firstMolten = Integer.MAX_VALUE;

    void addMelt(GpuLavaLighting.Source source, GpuLavaMotion motion, BoardScene.Tile tile, BoardFlow.Current current) {
        if (melt == null) {
            melt = motion;
            firstMolten = points.size;
        }
        add(source, Kind.DISK);
        motion.light(tile.coords(), source.position(), points.peek(), current);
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

    /** One prefix sum over the board, then write the immutable lists straight into the surface buffer. */
    Visibility pack(BoardScene scene, VulkanTextures textures, float[] terrain) {
        if (points.size == 0) { return null; }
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
        if (melt != null) { melt.lightOffset = sources + firstMolten; }
        storage.setSize(sources);
        for (int i = 0; i < starts.length; i++) {
            storage.items[index + i] = Float.intBitsToFloat(data + starts[i]);
        }
        bins(starts, width, height, scale, storage.items, data, sources);
        storage.addAll(points);
        // The last vector between the twelve retention values and the terrain palette.
        int grid = VulkanMaterials.LIGHT_GRID_OFFSET;
        terrain[grid] = width;
        terrain[grid + 1] = height;
        terrain[grid + 2] = scale;
        terrain[grid + 3] = index / 4;
        return new Visibility(scene, sources / STRIDE, owners.toArray());
    }

    /** Keep the spatial index immutable. The client's line-of-sight changes only a bit per installed vector. */
    static final class Visibility {
        private final int width, height, first;
        private final int[] owners;
        private BoardFieldOfView field;
        private int[] mask;

        private Visibility(BoardScene scene, int first, int[] owners) {
            width = scene.width();
            height = scene.height();
            this.first = first;
            this.owners = owners;
        }

        int[] hidden(BoardFieldOfView next) {
            if (field == next) { return mask; }
            field = next;
            mask = null;
            // An inactive field contains only NONE, which never blocks a light.
            if (next.width() == width && next.height() == height) {
                for (int i = 0; i < owners.length; i++) {
                    if (owners[i] < 0 || next.hexes().get(owners[i]).hasLineOfSight()) { continue; }
                    if (mask == null) {
                        mask = new int[4 + 4 * ((owners.length + 127) / 128)];
                        mask[0] = first;
                    }
                    mask[4 + (i >> 5)] |= 1 << (i & 31);
                }
            }
            return mask;
        }
    }

    /**
     * The moving list is independent of the fixed board bins. Two 32-bit words select the brightest 64 emitters
     * touching a cell. Each point or beam is packed once, even when it covers the entire view.
     */
    static final class Effects implements IntConsumer {
        private static final int HEADER = 8;
        private static final int SOURCE = 12;
        private int[] data;
        private int word, bit;

        void write(VulkanMaterials materials, int[] hidden, List<GpuLavaLighting.Source> sources) {
            if (sources.isEmpty()) {
                materials.localLights(hidden, null, 0);
                return;
            }
            if (sources.size() > 2 * Integer.SIZE) { throw new IllegalArgumentException("Too many effect lights"); }
            // Bound the moving directory to 128 KiB even when distant attacks span thousands of hexes.
            var grid = GpuLavaLighting.Grid.covering(sources, 127);
            int first = HEADER + ((2 * grid.columns() * grid.rows() + 3) & ~3);
            int size = first + sources.size() * SOURCE;
            if (data == null || data.length < size) { data = new int[Integer.highestOneBit(size - 1) * 2]; }
            else { Arrays.fill(data, HEADER, first, 0); }
            data[0] = Float.floatToRawIntBits(grid.originX());
            data[1] = Float.floatToRawIntBits(grid.originY());
            data[2] = Float.floatToRawIntBits(1 / grid.cell());
            data[3] = first / 4;
            data[4] = grid.columns();
            data[5] = grid.rows();
            for (int i = 0; i < sources.size(); i++) {
                var source = sources.get(i);
                word = HEADER + (i >> 5);
                bit = 1 << (i & 31);
                grid.overlapped(source, this);
                int at = first + i * SOURCE;
                vector(at, source.position(), source.end() == null ? source.power() : -source.power());
                vector(at + 4, source.color(), source.size());
                if (source.end() != null) {
                    vector(at + 8, source.end(), source.radius() / Math.max(.001f, source.size()));
                }
            }
            materials.localLights(hidden, data, size);
        }

        private void vector(int at, Vector3 p, float w) {
            data[at] = Float.floatToRawIntBits(p.x);
            data[at + 1] = Float.floatToRawIntBits(p.y);
            data[at + 2] = Float.floatToRawIntBits(p.z);
            data[at + 3] = Float.floatToRawIntBits(w);
        }

        @Override
        public void accept(int cell) { data[2 * cell + word] |= bit; }
    }

    private int bins(int[] starts, int width, int height, float scale, float[] output, int data, int sources) {
        int total = 0;
        for (int i = 0, light = 0; i < points.size; i += STRIDE, light++) {
            int point = i;
            float x = 1 + points.items[i] * scale;
            float y = 1 - points.items[i + 1] * scale;
            float size = scale * Math.abs(points.items[i + 3]);
            float reach = 2.001f * size;
            if (point >= firstMolten) { reach += GpuLavaMotion.LIGHT_TRAVEL * size; }
            if (points.items[i + 3] < 0) {
                i += STRIDE;
                float dx = points.items[i] - points.items[point];
                float dy = points.items[i + 1] - points.items[point + 1];
                x += .5f * scale * dx;
                y -= .5f * scale * dy;
                reach += .5f * scale * (float) Math.sqrt(dx * dx + dy * dy);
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
