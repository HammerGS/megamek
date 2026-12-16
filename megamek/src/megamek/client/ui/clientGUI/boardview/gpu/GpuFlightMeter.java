/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.function.IntSupplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.scenes.scene2d.ui.Widget;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;

/**
 * A flight's meter in the dock. THRUST: a cell per thrust point up to the maximum, spent cells filled (mint within the
 * safe thrust, amber beyond), the cells a hovered action would spend dashed, a tick at the safe thrust and the
 * overthrust cells hatched. FLOWN: the hexes flown filled in mint and those the velocity still owes as a dotted track.
 */
final class GpuFlightMeter extends Widget {
    enum Kind { THRUST, FLOWN }

    private static final float HEIGHT = 6;
    private static final float GAP = 2;
    private static final float STRIPE = 2;
    private static final float STRIPE_STEP = 5;

    private final UiKit ui;
    private final Kind kind;
    private int value;
    private int safe;
    private int max;
    private IntSupplier preview = () -> 0;

    GpuFlightMeter(UiKit ui, Kind kind, String name) {
        this.ui = ui;
        this.kind = kind;
        setName(name);
    }

    /** THRUST: the thrust spent, the safe and the maximum; FLOWN: the hexes flown and the total ({@code safe} unused). */
    void set(int value, int safe, int max) {
        this.value = value;
        this.safe = safe;
        this.max = max;
    }

    /** THRUST: the cells an action under the pointer would spend after the spent ones, dashed; 0 shows none. */
    void preview(IntSupplier cells) {
        preview = cells;
    }

    int preview() {
        return Math.max(0, preview.getAsInt());
    }

    int value() {
        return value;
    }

    @Override
    public float getPrefHeight() {
        return HEIGHT;
    }

    @Override
    public float getPrefWidth() {
        return 0;
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        float previous = batch.getPackedColor();
        float alpha = getColor().a * parentAlpha;
        if (kind == Kind.THRUST) {
            drawThrust(batch, alpha);
        } else {
            drawFlown(batch, alpha);
        }
        batch.setPackedColor(previous);
    }

    private void drawThrust(Batch batch, float alpha) {
        int preview = preview();
        int cells = Math.max(1, Math.max(max, value + preview));
        float cell = (getWidth() - GAP * (cells - 1)) / cells;
        float y = getY() + 1;
        float height = getHeight() - 2;
        for (int i = 0; i < cells; i++) {
            float x = getX() + i * (cell + GAP);
            boolean spent = i < value;
            boolean over = i >= safe;
            if (spent) {
                ui.fill(batch, over ? UiTheme.AMBER : UiTheme.MINT, alpha, x, y, cell, height);
            } else if (i < value + preview) {
                ui.fill(batch, UiTheme.TRACK, alpha, x, y, cell, height);
                for (float dash = x; dash < x + cell; dash += STRIPE_STEP) {
                    ui.fill(batch, over ? UiTheme.AMBER : UiTheme.MINT, alpha, dash, y, Math.min(3, x + cell - dash),
                          height);
                }
            } else if (over) {
                hatch(batch, alpha, x, y, cell, height);
            } else {
                ui.fill(batch, UiTheme.TRACK, alpha, x, y, cell, height);
            }
        }
        if (safe > 0 && safe < cells) {
            float tick = getX() + safe * (cell + GAP) - GAP / 2 - 1;
            ui.fill(batch, UiTheme.TEXT, alpha, tick, getY() - 2, 2, getHeight() + 4);
        }
    }

    /** The overthrust zone: amber stripes over the track. */
    private void hatch(Batch batch, float alpha, float x, float y, float width, float height) {
        ui.fill(batch, UiTheme.TRACK, alpha, x, y, width, height);
        for (float stripe = x + 1; stripe < x + width; stripe += STRIPE_STEP) {
            ui.fill(batch, UiTheme.AMBER, alpha * .45f, stripe, y, Math.min(STRIPE, x + width - stripe), height);
        }
    }

    private void drawFlown(Batch batch, float alpha) {
        float y = getY() + 1;
        float height = getHeight() - 2;
        if (max <= 0) {
            ui.fill(batch, UiTheme.TRACK, alpha, getX(), y, getWidth(), height);
            return;
        }
        float share = Math.clamp((float) value / max, 0, 1);
        float filled = getWidth() * share;
        ui.fill(batch, UiTheme.MINT, alpha, getX(), y, filled, height);
        // The owed hexes as dots: short ticks along the rest of the track.
        Color dots = UiTheme.MUTED;
        for (float x = getX() + filled + 3; x < getX() + getWidth(); x += 4) {
            ui.fill(batch, dots, alpha, x, y, 2, height);
        }
    }
}
