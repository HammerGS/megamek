/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.badlogic.gdx.graphics.g2d.Batch;
import org.junit.jupiter.api.Test;

class LayoutTest {
    private static Widget box(float width, float height) {
        return new Widget() {
            @Override public float getPrefWidth() { return width; }
            @Override public float getPrefHeight() { return height; }
        };
    }

    private static void bounds(Actor child, float x, float y, float w, float h) {
        assertEquals(x, child.getX(), .001f);
        assertEquals(y, child.getY(), .001f);
        assertEquals(w, child.getWidth(), .001f);
        assertEquals(h, child.getHeight(), .001f);
    }

    @Test
    void gapsCollapseAndDefaultsApplyOnlyToSubsequentCells() {
        var table = new Table();
        table.defaults().space(4).pad(2).left();
        var first = box(23, 11);
        var second = box(30, 17);
        var third = box(11, 14);
        table.add(first);
        table.add(second).row();
        table.add(third);
        table.defaults().pad(10).right();
        assertEquals(65, table.getPrefWidth());
        assertEquals(43, table.getPrefHeight());
        table.setSize(101, 43);
        table.validate();
        bounds(first, 20, 27, 23, 11);
        bounds(second, 51, 24, 30, 17);
        bounds(third, 20, 2, 11, 14);
        assertSame(second, table.hit(55, 28, true));
        assertNull(table.hit(50, 28, true));
    }

    @Test
    void bottomAlignedRowKeepsItsPixelWhenSplittingTwoPixelsAcrossThreeRows() {
        var table = new Table();
        table.pad(1, 0, 6, 0);
        var last = box(12, 25);
        table.add(box(12, 33)).padBottom(3).growY().row();
        table.add(box(12, 27)).pad(2, 0, 4, 0).growY().row();
        table.add(last).pad(1, 0, 1, 0).expandY().bottom();
        table.setSize(12, 105);
        table.validate();
        bounds(last, 0, 6, 12, 25);
    }

    @Test
    void spanningCaptionAndUniformColumnsRetainIndependentInsets() {
        Table table = new Table();
        Widget a = box(24, 17);
        Widget b = box(30, 15);
        Widget caption = box(94, 40);
        table.add(a).uniformX().padLeft(3).growX();
        table.add(b).uniformX().pad(3).growX().row();
        table.add(caption).colspan(2);
        table.setSize(101, 43);
        table.validate();
        bounds(a, 3, 33, 46, 17);
        bounds(b, 52, 34, 46, 15);
        bounds(caption, 3, -9, 94, 40);
        table.setRound(false);
        table.setSize(35, 16);
        table.validate();
        bounds(a, -26.5f, 19.5f, 42.5f, 17);
        bounds(b, 19, 20.5f, 42.5f, 15);
        bounds(caption, -29.5f, -22.5f, 94, 40);
    }

    @Test
    void swappingAChildRetainsItsCellAndRecomputesAncestorSizes() {
        Table table = new Table();
        Actor before = new Actor();
        before.setSize(40, 16);
        var cell = table.add(before).pad(3);
        var outer = new Container<>(table).pad(2);
        outer.pack();
        assertEquals(50, outer.getWidth());
        cell.setActor(box(73, 20));
        assertNull(before.getParent());
        outer.pack();
        assertEquals(83, outer.getWidth());
        assertEquals(30, outer.getHeight());
        assertFalse(outer.needsLayout());
        cell.getActor().remove();
        assertFalse(cell.hasActor());
        assertEquals(6, table.getPrefWidth());
    }

    @Test
    void frameReserveAndContentPaddingAreIndependent() {
        Drawable art = new Drawable() {
            @Override public void draw(Batch batch, float x, float y, float w, float h) { }
        };
        art.setMinWidth(90);
        art.setLeftWidth(3);
        art.setRightWidth(5);
        Table table = new Table();
        table.setBackground(art);
        table.add(box(26, 11)).grow();
        assertEquals(34, table.getMinWidth());
        assertEquals(90, table.getPrefWidth());
        assertEquals(98, new Container<>(box(26, 11)).background(art).getPrefWidth());
        table.padLeft(7);
        table.setBackground(null);
        assertEquals(33, table.getPrefWidth());
    }

    @Test
    void flowRemeasuresOnResizeAndDoesNotStretchItsRuns() {
        var flow = new HorizontalGroup().wrap().top().rowLeft().space(3.3f).wrapSpace(5.2f).pad(1.5f, 3, 1.5f, 5);
        flow.addActor(box(26.1f, 11.5f));
        flow.addActor(box(29, 8));
        flow.addActor(box(24, 16));
        flow.setSize(67, 51);
        flow.validate();
        assertEquals(36, flow.getPrefHeight());
        bounds(flow.getChild(2), 3, 16, 24, 16);
        flow.setWidth(113);
        flow.validate();
        assertEquals(19, flow.getPrefHeight());
        bounds(flow.getChild(2), 64, 33, 24, 16);
    }
}
