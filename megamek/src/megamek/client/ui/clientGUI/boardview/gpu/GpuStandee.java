/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.image.BufferedImage;

import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.ShortArray;
import jakarta.annotation.Nullable;

/**
 * A picture's alpha contour extruded into the cutout shared by board tokens and standalone previews.
 * Any thread can build the geometry. The renderer owns its buffers, textures and shading.
 */
public final class GpuStandee {
    /** Floats per vertex: position, normal and texture coordinates. */
    public static final int STRIDE = 8;

    private GpuStandee() { }

    /** Triangles: {@link #STRIDE} floats per vertex, three indices per triangle. */
    public record Part(float[] vertices, short[] indices) { }

    /**
     * A cutout in the picture's pixels, centred on it, Y up and Z its thickness from 0 to {@code depth}.
     *
     * @param front  the picture's face at Z = depth, facing +Z
     * @param back   its other face at Z = 0, facing -Z, mapped with the same picture (so it reads mirrored)
     * @param walls  the extruded contour's sides
     * @param paint  the picture's alpha-weighted average colour, linear RGB, for the walls
     * @param width  the picture's width in pixels
     * @param height its height in pixels
     * @param depth  the cutout's thickness in pixels
     */
    public record Geometry(Part front, Part back, Part walls, float[] paint, int width, int height, float depth) { }

    /** The cutout of {@code image}, {@code depth} pixels thick; null when the picture has nothing opaque. */
    public static @Nullable Geometry build(BufferedImage image, float depth) {
        return build(new BoardScene.Pixels(image), depth);
    }

    static @Nullable Geometry build(BoardScene.Pixels pixels, float depth) {
        var front = new Writer();
        var walls = new Writer();
        var back = new Writer();
        GpuCutout.extrude(pixels, depth, front, walls, back);
        if (front.vertices.size == 0) { return null; }
        var paint = GpuCutout.averageColor(pixels);
        return new Geometry(front.part(), back.part(), walls.part(), new float[] { paint.r, paint.g, paint.b },
              pixels.width(), pixels.height(), depth);
    }

    /** Standee and unit meshes use unsigned short indices. Board meshes may have larger indices. */
    private static final class Writer implements BoardMeshWriter {
        private final FloatArray vertices = new FloatArray();
        private final ShortArray indices = new ShortArray();

        @Override
        public int vertex(float... data) {
            int index = vertices.size / STRIDE;
            if (index > 0xffff) { throw new IllegalArgumentException("Too many vertices in the image contour"); }
            vertices.addAll(data, 0, STRIDE);
            return index;
        }

        @Override
        public void triangle(int a, int b, int c) {
            indices.add((short) a, (short) b, (short) c);
        }

        Part part() { return new Part(vertices.toArray(), indices.toArray()); }
    }
}
