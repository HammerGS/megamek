/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;


/** A texture cut three by three with square corners: the corners keep their size, the rest stretches to fill. */
public final class NinePatchDrawable extends Drawable implements TransformDrawable {
    private static final int QUAD = 20;
    private final Texture texture;
    private final Color tint;
    /** A corner's side in stage units. */
    private final float corner;
    /** For each cell from the lower left, a row at a time: its left, lower, right and upper texture coordinate. */
    private final float[] cells;
    private final float[] vertices;
    private final Color mixed = new Color();

    /** Corners of {@code split} texels a side, drawn at {@code scale} stage units a texel. */
    public NinePatchDrawable(Texture texture, int split, float scale) {
        this.texture = texture;
        tint = new Color(Color.WHITE);
        corner = split * scale;
        boolean linear = texture.getFilter() != Texture.Filter.NEAREST;
        float[] u = cuts(texture.getWidth(), split, linear);
        float[] v = cuts(texture.getHeight(), split, linear);
        // A corner of one texel is sampled nearer its centre: stretched from its edges it bleeds on some drivers.
        float nudgeU = split == 1 ? .25f / texture.getWidth() : 0;
        float nudgeV = split == 1 ? .25f / texture.getHeight() : 0;
        cells = new float[(split > 0 ? 9 : 1) * 4];
        int at = 0;
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                boolean middle = row == 1 && column == 1;
                if (split == 0 && !middle) {
                    continue;
                }
                boolean single = row != 1 && column != 1;
                // Texture rows count down from the top.
                cells[at++] = u[2 * column] + (single ? nudgeU : 0);
                cells[at++] = v[5 - 2 * row] - (single ? nudgeV : 0);
                cells[at++] = u[2 * column + 1] - (single ? nudgeU : 0);
                cells[at++] = v[4 - 2 * row] + (single ? nudgeV : 0);
            }
        }
        vertices = new float[cells.length / 4 * QUAD];
        setMinWidth(texture.getWidth() * scale);
        setMinHeight(texture.getHeight() * scale);
        setLeftWidth(corner);
        setRightWidth(corner);
        setBottomHeight(corner);
        setTopHeight(corner);
    }

    public NinePatchDrawable(NinePatchDrawable source) {
        this(source, Color.WHITE);
    }

    NinePatchDrawable(NinePatchDrawable source, Color tint) {
        super(source);
        texture = source.texture;
        this.tint = new Color(source.tint).mul(tint);
        corner = source.corner;
        cells = source.cells;
        vertices = new float[source.vertices.length];
    }

    public Color tint() {
        return tint;
    }

    /** The texture coordinates where the three columns or rows begin and end, counted from the first texel. */
    private static float[] cuts(int size, int split, boolean linear) {
        float texel = 1f / size;
        float near = split * texel;
        float far = (size - split) * texel;
        // A filtered stretch would bleed the neighbouring corner in: it stops at the centres of its end texels.
        float inset = linear && split > 0 ? .5f / size : 0;
        return new float[] { 0, near, near + inset, far - inset, far, size * texel };
    }

    /** Places every cell and tints it for {@code batch}. */
    private void lay(Batch batch, float x, float y, float width, float height) {
        float packed = mixed.set(tint).mul(batch.getColor()).toFloatBits();
        if (cells.length == 4) {
            quad(0, x, y, width, height, packed);
            return;
        }
        float middleX = x + corner;
        float rightX = x + width - corner;
        float across = width - corner - corner;
        float middleY = y + corner;
        float topY = y + height - corner;
        float up = height - corner - corner;
        quad(0, x, y, corner, corner, packed);
        quad(1, middleX, y, across, corner, packed);
        quad(2, rightX, y, corner, corner, packed);
        quad(3, x, middleY, corner, up, packed);
        quad(4, middleX, middleY, across, up, packed);
        quad(5, rightX, middleY, corner, up, packed);
        quad(6, x, topY, corner, corner, packed);
        quad(7, middleX, topY, across, corner, packed);
        quad(8, rightX, topY, corner, corner, packed);
    }

    private void quad(int cell, float x, float y, float width, float height, float packed) {
        float right = x + width;
        float top = y + height;
        float u = cells[cell * 4];
        float v = cells[cell * 4 + 1];
        float u2 = cells[cell * 4 + 2];
        float v2 = cells[cell * 4 + 3];
        int at = vertex(cell * QUAD, x, y, packed, u, v);
        at = vertex(at, x, top, packed, u, v2);
        at = vertex(at, right, top, packed, u2, v2);
        vertex(at, right, y, packed, u2, v);
    }

    private int vertex(int at, float x, float y, float packed, float u, float v) {
        vertices[at] = x;
        vertices[at + 1] = y;
        vertices[at + 2] = packed;
        vertices[at + 3] = u;
        vertices[at + 4] = v;
        return at + 5;
    }

    @Override
    public void draw(Batch batch, float x, float y, float width, float height) {
        lay(batch, x, y, width, height);
        batch.draw(texture, vertices, 0, vertices.length);
    }

    @Override
    public void draw(Batch batch, float x, float y, float originX, float originY, float width, float height,
          float scaleX, float scaleY, float rotation) {
        lay(batch, x, y, width, height);
        if (rotation != 0 || scaleX != 1 || scaleY != 1) {
            float pivotX = x + originX;
            float pivotY = y + originY;
            float cos = (float) Math.cos(Math.toRadians(rotation));
            float sin = (float) Math.sin(Math.toRadians(rotation));
            for (int i = 0; i < vertices.length; i += 5) {
                float dx = (vertices[i] - pivotX) * scaleX;
                float dy = (vertices[i + 1] - pivotY) * scaleY;
                vertices[i] = cos * dx - sin * dy + pivotX;
                vertices[i + 1] = sin * dx + cos * dy + pivotY;
            }
        }
        batch.draw(texture, vertices, 0, vertices.length);
    }
}
