/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.Set;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.loaders.MekFileParser;
import org.junit.jupiter.api.Test;

class GpuUnitModelsCpuTest {
    @Test
    void twoAtlasesShareGeometryAndPoseIndependentlyWithoutGl() throws Exception {
        GdxNativesLoader.load();
        var atlas = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
        var selection = new BoardScene.UnitModel("units/modular/meks/atlas.json", null, "Atlas AS7-D", 1, 0,
              BoardScene.LocationDamage.NONE, UnitModelState.capture(atlas));
        var models = GpuUnitModels.cpu();
        try {
            var first = models.get(selection, 1);
            assertNotNull(first);
            assertSame(first, models.get(selection, 1));
            assertFalse(first.rigs().isEmpty());
            assertFalse(first.equipment().isEmpty());
            var a = new GpuUnitInstance(first);
            var b = new GpuUnitInstance(models.get(selection, 2));
            var torso = a.getNode("CT");
            var other = b.getNode("CT");
            assertNotSame(torso, other);
            var part = torso.parts.first().meshPart;
            assertSame(part.mesh, other.parts.first().meshPart.mesh);
            assertEquals(RigidGlb.STRIDE * Float.BYTES, part.mesh.getVertexSize());
            assertTrue(part.size > 0 && part.offset + part.size <= part.mesh.getNumIndices());
            assertTrue(part.radius > 0);
            float x = other.globalTransform.val[Matrix4.M03];
            torso.translation.x += 1;
            a.calculateTransforms();
            assertNotEquals(x, torso.globalTransform.val[Matrix4.M03]);
            assertEquals(x, other.globalTransform.val[Matrix4.M03]);
            models.retainAssemblies(Set.of(2));
            assertTrue(UnitBounds.local(b).isValid());
        } finally {
            models.dispose();
        }
    }
}
