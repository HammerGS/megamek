/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.megamek.render.FloatArray;
import org.megamek.render.IntArray;
import org.megamek.render.vulkan.VulkanMaterials;

class VulkanArtworkTest {
    private static BoardScene.Pixels sprite(int rgb) {
        var image = new BufferedImage(16, 12, BufferedImage.TYPE_INT_ARGB);
        for (int y = 2; y < 10; y++) {
            for (int x = 2; x < 14; x++) { image.setRGB(x, y, 0xff000000 | rgb); }
        }
        return new BoardScene.Pixels(image);
    }

    @Test
    void immutableContoursFollowTheirImagesAcrossAtlasEditsAndClearWithTheSession() {
        var artwork = new VulkanArtwork();
        var red = sprite(0xff0000);
        var green = sprite(0x00ff00);
        var first = artwork.tokens(List.of(red, green));
        assertSame(first, artwork.tokens(List.of(sprite(0xff0000), green)));

        var moved = artwork.tokens(List.of(green, red));
        assertNotEquals(first.layers(), moved.layers());
        assertSame(first.contours().getFirst(), moved.contours().getLast());
        var updated = artwork.tokens(List.of(green, sprite(0xff0001)));
        assertNotEquals(moved.layers(), updated.layers());
        assertSame(moved.contours().getFirst(), updated.contours().getFirst());
        assertNotSame(moved.contours().getLast(), updated.contours().getLast());

        artwork.clear();
        var reset = artwork.tokens(updated.images());
        assertEquals(updated.layers(), reset.layers());
        assertNotSame(updated.contours().getFirst(), reset.contours().getFirst());
        var separate = new VulkanArtwork().tokens(reset.images());
        assertNotSame(reset.contours().getFirst(), separate.contours().getFirst());
    }

    @Test
    void aReusedContourGetsItsOwnLayerAndRelativeIndicesOnEachPage() {
        var artwork = new VulkanArtwork();
        var image = sprite(0x546321);
        var first = artwork.tokens(List.of(image));
        var token = first.contours().getFirst();
        var next = artwork.tokens(List.of(sprite(0x472451), image));
        assertSame(token, next.contours().getLast());
        var points = new FloatArray();
        var order = new IntArray();
        float radius = token.append(points, order, image, first.layers(), 0, false);
        assertTrue(radius > 0);
        int start = points.size, indices = order.size;
        assertEquals(radius, token.append(points, order, image, next.layers(), 1, false));
        assertEquals(token.vertexCount() * 16, start);
        assertEquals(token.indexCount(), indices);
        for (int i = 0; i < start; i += 16) {
            for (int j = i; j < i + 15; j++) { assertEquals(points.get(j), points.get(start + j)); }
            assertEquals(0, points.get(i + 15));
            assertEquals(1, points.get(start + i + 15));
        }
        for (int i = 0; i < indices; i++) {
            assertTrue(order.get(i) >= 0 && order.get(i) < token.vertexCount());
            assertEquals(order.get(i), order.get(indices + i));
        }
    }

    @Test
    void identicalPaintReusesFilteredPixelsButRebuildsPlacementAndTransitionData() {
        var artwork = new VulkanArtwork();
        var icons = artwork.tokens(List.of(sprite(0))).layers();
        var surfaces = new VulkanMaterials.UnitSurfaces(null, 0, null, new float[8]);
        var paint = List.of(sprite(0x3d734d));
        var first = artwork.pack(icons, paint, surfaces, 12, 2, null);
        var previous = first.surfaces().parameters();
        previous[previous.length - 1] = 5;
        var expanded = new VulkanMaterials.UnitSurfaces(null, 0, null, new float[12]);
        var next = artwork.pack(icons, List.of(sprite(0x3d734d)), expanded, 50, 3, null);
        assertSame(first.paint(), next.paint());
        var parameters = next.surfaces().parameters();
        assertEquals(3, parameters[0]);
        assertEquals(50, parameters[2]);
        assertEquals(3, parameters[3]);
        assertArrayEquals(Arrays.copyOfRange(previous, 8, previous.length - 8),
              Arrays.copyOfRange(parameters, 12, parameters.length - 12));
        assertEquals(0, parameters[parameters.length - 1]);

        var changed = artwork.pack(icons, List.of(sprite(0x3d734c)), expanded, 50, 3, null);
        assertNotEquals(next.paint(), changed.paint());
        artwork.clear();
        var reset = artwork.pack(icons, List.of(sprite(0x3d734c)), expanded, 50, 3, null);
        assertEquals(changed.paint(), reset.paint());
        assertNotSame(changed.paint(), reset.paint());
    }
}
