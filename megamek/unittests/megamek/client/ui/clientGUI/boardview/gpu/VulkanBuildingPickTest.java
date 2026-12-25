/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Arrays;
import java.util.List;

import megamek.common.board.Coords;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;

class VulkanBuildingPickTest {
    @Test
    void cachedAndStandaloneShellsHitTheSameRoofAndDeck() {
        var model = roof();
        var cached = VulkanBuildingPick.Faces.borrow(model);
        var standalone = VulkanBuildingPick.Faces.of(model);
        assertSame(model.vertices(), cached.xyz());
        assertNotSame(model.vertices(), standalone.xyz());
        assertEquals(6 * 3, standalone.xyz().length);
        for (var faces : List.of(cached, standalone)) {
            assertSame(model.indices(), faces.indices());
            var part = new VulkanBuildingPick(new Coords(0, 0), new Matrix4().setToTranslation(3, 6, 9),
                  "building", model.box(), faces, false, null);
            var deck = part.deck();
            assertSame(faces.xyz(), deck.shell().xyz());
            assertEquals(14, part.support(3.25f, 6.25f));
            assertEquals(11, deck.support(3.25f, 6.25f));
        }
    }

    private static VulkanModel roof() {
        // A raised fixture over the deck. Reads outside xyz must never participate in an intersection.
        var vertices = new float[6 * RigidGlb.STRIDE];
        Arrays.fill(vertices, Float.NaN);
        for (int i = 0; i < 6; i++) {
            int at = i * RigidGlb.STRIDE;
            vertices[at] = i % 3 == 1 ? 1 : 0;
            vertices[at + 1] = i % 3 == 2 ? 1 : 0;
            vertices[at + 2] = i < 3 ? 2 : 5;
        }
        var deck = new VulkanModel.Material("roof" + GeneratedMesh.ROOF_DECK, new float[4], 0, 0, 0,
              null, null, null, null, 0, false, false);
        return new VulkanModel(vertices, new int[] { 5, 3, 4, 2, 0, 1 }, new float[4],
              new BoundingBox(new Vector3(0, 0, 2), new Vector3(1, 1, 5)),
              List.of(new VulkanModel.Range(0, 3, deck, null)));
    }
}
