/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.List;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;

/** Road outlines are shared between roads alike (BoardRoad#footprint): each caller still gets its own copy. */
class BoardRoadOutlineTest {
    @Test
    void clippedStraightEdgesAgreeAcrossRoundingVariantsAndKeepRealBends() {
        // Two clipped outlines from Industrial Park 0606. The road meets the same straight edge.
        float[] a = { 330.35837f, -464.29f }, b = { 336.78125f, -460.58115f }, c = { 330, -450 };
        var expected = new Path2D.Float();
        expected.moveTo(a[0], a[1]);
        expected.lineTo(b[0], b[1]);
        expected.lineTo(c[0], c[1]);
        expected.closePath();
        for (float[] cut : List.of(new float[] { 330.36206f, -464.28787f }, new float[] { 330.36053f, -464.28876f })) {
            var outline = new Path2D.Float();
            BoardRoadGrade.closeStraight(outline, List.of(a, new float[] { 330.36038f, -464.28885f }, cut, b, c));
            assertTrue(new Area(expected).equals(new Area(outline)), "The clip must not leave a sliver of road");
        }
        var bent = new Path2D.Float();
        BoardRoadGrade.closeStraight(bent, List.of(a, new float[] { 330.36206f, -464.285f }, b, c));
        assertFalse(new Area(expected).equals(new Area(bent)));
    }

    /** A two-lane road north narrowing into a single lane south: a course whose width varies along it. */
    private static BoardRoad narrowing(Coords at) {
        return BoardRoad.layout(at, 1 | 8, BoardRoad.Kind.PAVED, direction -> BoardRoad.Kind.PAVED, 8, false);
    }

    @Test
    void roadsAlikeShareTheirOutlineAndChangingACopyChangesNoOther() {
        BoardRoad first = narrowing(new Coords(3, 3)), second = narrowing(new Coords(9, 7));
        Area outline = first.footprint(0);
        assertTrue(outline.equals(second.footprint(0)), "The same outline at another hex");
        outline.subtract(new Area(new Rectangle2D.Float(-200, -200, 400, 400)));
        assertTrue(outline.isEmpty());
        assertFalse(second.footprint(0).isEmpty(), "Emptying one copy leaves another road's outline whole");
        assertFalse(first.footprint(0).isEmpty(), "And the road's own");
        assertTrue(first.footprint(0).equals(second.footprint(0)));
    }

    @Test
    void anOutlineIsItsOwnRoadsAndMargins() {
        BoardRoad narrowing = narrowing(new Coords(3, 3));
        BoardRoad plain = BoardRoad.layout(new Coords(3, 3), 1 | 8, BoardRoad.Kind.PAVED, direction -> BoardRoad.Kind.PAVED);
        assertFalse(plain.footprint(0).equals(narrowing.footprint(0)), "Two lanes all the way are another outline");
        assertFalse(narrowing.footprint(0).equals(narrowing.footprint(1.5f)), "Another margin is another outline");
        Area wider = narrowing.footprint(1.5f);
        wider.subtract(narrowing.footprint(0));
        assertFalse(wider.isEmpty(), "The wider margin reaches past the road's own outline");
    }
}
