/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.util.List;

import megamek.common.units.BipedMek;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector3;

class GpuMeepleTableTest {
    @Test
    void cameraFitsAndCentresTheWholeFormationAtDifferentAspectRatios() {
        var camera = Camera.perspective();
        var point = new Vector3();
        float tall = GpuMeeplePreview.BASE_LEVELS * BoardGeometry.level() + GpuMeepleTable.hexWidth() * .55f;
        for (Rectangle formation : List.of(new Rectangle(-42, -30, 84, 72), new Rectangle(24, -600, 1200, 84),
              new Rectangle(-180, 30, 90, 520), new Rectangle(-900, 180, 480, 650))) {
            for (int width : new int[] { 320, 720, 1920 }) {
                int height = 720;
                GpuMeepleTable.fit(camera, formation, width, height, tall, point);
                float left = width, right = 0, bottom = height, top = 0;
                for (int corner = 0; corner < 8; corner++) {
                    point.set(formation.x + ((corner & 1) == 0 ? 0 : formation.width),
                          formation.y + ((corner & 2) == 0 ? 0 : formation.height), (corner & 4) == 0 ? 0 : tall);
                    camera.project(point, 0, 0, width, height);
                    assertTrue(point.z > 0 && point.z < 1);
                    left = Math.min(left, point.x);
                    right = Math.max(right, point.x);
                    bottom = Math.min(bottom, point.y);
                    top = Math.max(top, point.y);
                }
                assertEquals(width - right, left, .03f);
                assertEquals(height - top, bottom, .03f);
                assertEquals(0, Math.min(left, bottom), .03f);
            }
        }
    }

    @Test
    void preparedTokenKeepsTheExactBoardContourWithoutARenderer() {
        var mek = new BipedMek();
        mek.setWeight(75);
        var art = new BufferedImage(42, 36, BufferedImage.TYPE_INT_ARGB);
        for (int y = 4; y < 30; y++) {
            for (int x = 6; x < y + 6; x++) {
                art.setRGB(x, y, 0xffa07755);
            }
        }
        var token = GpuMeeplePreview.prepare(mek, art);
        assertTrue(token.height() > 0);
        var cutout = GpuStandee.build(art, MeepleVisual.HEIGHT);
        int offset = 0;
        for (var part : List.of(cutout.front(), cutout.walls(), cutout.back())) {
            for (short index : part.indices()) {
                int start = Short.toUnsignedInt(index) * GpuStandee.STRIDE;
                for (int i = 0; i < GpuStandee.STRIDE; i++) {
                    assertEquals(part.vertices()[start + i], token.vertices[offset++]);
                }
            }
        }
        assertEquals(offset, token.vertices.length);
        assertEquals(cutout.paint()[0] * .4f, token.underside.r, 1e-5);
    }

    @Test
    void emptyArtworkHasNoPhantomHeightOrFacets() {
        var token = GpuMeeplePreview.prepare(new BipedMek(), new BufferedImage(20, 8, BufferedImage.TYPE_INT_ARGB));
        assertEquals(0, token.height());
        assertEquals(0, token.vertices.length);
    }
}
