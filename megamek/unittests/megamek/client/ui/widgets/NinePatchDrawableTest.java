/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.megamek.render.math.Color;
import org.mockito.ArgumentCaptor;

class NinePatchDrawableTest {
    @Test
    void onlyTheCellsThatCoverAnyAreaAreDrawn() {
        Texture texture = mock(Texture.class);
        when(texture.getWidth()).thenReturn(8);
        when(texture.getHeight()).thenReturn(8);
        when(texture.getFilter()).thenReturn(Texture.Filter.LINEAR);
        // Corners of two texels, one stage unit each.
        var patch = new NinePatchDrawable(texture, 2, .5f);
        Batch batch = mock(Batch.class);
        when(batch.getColor()).thenReturn(new Color(Color.WHITE));
        var quads = ArgumentCaptor.forClass(float[].class);

        // A disc at its smallest is its four corners, which still meet in the middle.
        patch.draw(batch, 10, 20, 2, 2);
        verify(batch).draw(eq(texture), quads.capture(), eq(0), eq(4 * Batch.QUAD));
        float[] disc = quads.getValue();
        assertEquals(10, disc[0]);
        assertEquals(20, disc[1]);
        assertEquals(11, disc[3 * Batch.QUAD]);
        assertEquals(21, disc[3 * Batch.QUAD + 1]);
        assertEquals(12, disc[3 * Batch.QUAD + 10]);
        assertEquals(22, disc[3 * Batch.QUAD + 11]);

        // A pill has no middle row; a box has every cell.
        patch.draw(batch, 10, 20, 6, 2);
        verify(batch).draw(eq(texture), quads.capture(), eq(0), eq(6 * Batch.QUAD));
        patch.draw(batch, 10, 20, 6, 5);
        verify(batch).draw(eq(texture), quads.capture(), eq(0), eq(9 * Batch.QUAD));
    }
}
