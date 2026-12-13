/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Skin;
import com.badlogic.gdx.scenes.scene2d.ui.Widget;
import megamek.client.ui.gdx.UiTheme;

/** One hex per terrain section. Borrows the loading skin's font and white texture; owns no GL resources. */
final class GpuLoadingGrid extends Widget {
    static final Color WAITING = Color.valueOf("34464D");
    static final Color LOADING = UiTheme.AMBER;
    static final Color READY = UiTheme.MINT;
    private static final Color EMPTY = Color.valueOf("111E23");
    private static final Color INK = Color.valueOf("102923");
    /** The numbers on unfinished sections: the old loading skin's neutral text (the HUD's whites are sage). */
    private static final Color TEXT = Color.valueOf("E6E9E9");
    private static final float HALF_HEIGHT = .8660254f;
    private final Texture white;
    private final BitmapFont font;
    private final GlyphLayout label = new GlyphLayout();
    private final Color tint = new Color();
    private final Color fontColor = new Color();
    private final float[] vertices = new float[20];
    private TerrainLoadProgress.Sections sections = TerrainLoadProgress.Sections.EMPTY;
    private float pulse;
    private String[] numbers = new String[0];

    GpuLoadingGrid(Skin skin) {
        white = skin.get("white", Texture.class);
        font = skin.getFont("hud-small");
        setName("board-loading-grid");
        setTouchable(Touchable.disabled);
    }

    void update(TerrainLoadProgress.Sections next) {
        sections = next;
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        pulse = (pulse + delta * 3) % MathUtils.PI2;
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        if (sections.states().isEmpty()) { return; }
        // Swap tall maps' axes to fit the screen while keeping the first section at the top left.
        int columns = sections.columns(), rows = sections.rows();
        float across = 2 + 1.5f * (columns - 1);
        float down = 2 * HALF_HEIGHT * (rows + (columns > 1 ? .5f : 0));
        boolean turned = rows > columns;
        float radius = Math.min(30, Math.min(getWidth() / (turned ? down : across),
              getHeight() / (turned ? across : down)));
        if (radius <= 0) { return; }
        float centerX = getX() + getWidth() / 2, centerY = getY() + getHeight() / 2;
        fontColor.set(font.getColor());
        float batchColor = batch.getPackedColor();
        batch.setColor(Color.WHITE);
        try {
            // Draw the cells together, then the numbers. Interleaving them switches textures twice per section.
            int count = sections.states().size();
            float inset = Math.min(2, radius * .12f);
            float brightness = .30f + .12f * (1 + MathUtils.sin(pulse));
            boolean numbered = radius >= 14;
            if (numbered && numbers.length < count) {
                numbers = new String[count];
                for (int i = 0; i < count; i++) { numbers[i] = Integer.toString(i + 1); }
            }
            for (int pass = 0; pass < (numbered ? 2 : 1); pass++) {
                for (int index = 0; index < count; index++) {
                    int column = index / rows, row = index % rows;
                    float mapX = (1 + column * 1.5f - across / 2) * radius;
                    float mapY = (down / 2 - (1 + 2 * row + column % 2) * HALF_HEIGHT) * radius;
                    float x = centerX + (turned ? -mapY : mapX);
                    float y = centerY + (turned ? -mapX : mapY);
                    var state = sections.states().get(index);
                    if (pass == 0) {
                        Color edge = switch (state) {
                            case WAITING -> WAITING;
                            case LOADING -> LOADING;
                            case READY -> READY;
                        };
                        hex(batch, x, y, radius - inset / 2, color(edge, 1, parentAlpha), turned);
                        Color fill = state == TerrainLoadProgress.SectionState.WAITING ? EMPTY : edge;
                        float light = state == TerrainLoadProgress.SectionState.LOADING ? brightness : 1;
                        hex(batch, x, y, radius - inset, color(fill, light, parentAlpha), turned);
                    } else {
                        Color text = state == TerrainLoadProgress.SectionState.READY ? INK : TEXT;
                        font.setColor(text.r, text.g, text.b, getColor().a * parentAlpha);
                        label.setText(font, numbers[sections.number(index) - 1]);
                        if (label.width < radius * 1.4f) {
                            font.draw(batch, label, x - label.width / 2, y + label.height / 2);
                        }
                    }
                }
            }
        } finally {
            font.setColor(fontColor);
            batch.setPackedColor(batchColor);
        }
    }

    private float color(Color base, float brightness, float parentAlpha) {
        return tint.set(base).mul(getColor()).mul(brightness, brightness, brightness, parentAlpha).toFloatBits();
    }

    /** Two trapezoids use the existing sprite batch, without interrupting the stage or allocating meshes. */
    private void hex(Batch batch, float x, float y, float radius, float color, boolean turned) {
        float h = HALF_HEIGHT * radius;
        vertex(0, x, y, -radius, 0, color, turned);
        vertex(5, x, y, -radius / 2, -h, color, turned);
        vertex(10, x, y, radius / 2, -h, color, turned);
        vertex(15, x, y, radius, 0, color, turned);
        batch.draw(white, vertices, 0, vertices.length);
        vertex(5, x, y, radius, 0, color, turned);
        vertex(10, x, y, radius / 2, h, color, turned);
        vertex(15, x, y, -radius / 2, h, color, turned);
        batch.draw(white, vertices, 0, vertices.length);
    }

    private void vertex(int offset, float x, float y, float dx, float dy, float color, boolean turned) {
        vertices[offset] = x + (turned ? dy : dx);
        vertices[offset + 1] = y + (turned ? -dx : dy);
        vertices[offset + 2] = color;
        vertices[offset + 3] = .5f;
        vertices[offset + 4] = .5f;
    }
}
