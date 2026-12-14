/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.when;

import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.utils.ShaderProvider;
import org.junit.jupiter.api.Test;

class GpuFamilyProgramsTest {
    @Test
    void genericAndSpecializedShadersKeepTheSameTopBatches() {
        String previous = System.getProperty(GpuFamilyPrograms.PROPERTY);
        try {
            for (String mode : new String[] { "false", "true" }) {
                System.setProperty(GpuFamilyPrograms.PROPERTY, mode);
                var board = new GpuFamilyPrograms(true, FloatAttribute.Shininess, material -> 0);
                var preview = new GpuFamilyPrograms(false, FloatAttribute.Shininess, material -> 0);
                assertTrue(board.splitTops());
                assertFalse(preview.splitTops());
            }
        } finally {
            if (previous == null) { System.clearProperty(GpuFamilyPrograms.PROPERTY); }
            else { System.setProperty(GpuFamilyPrograms.PROPERTY, previous); }
        }
    }

    @Test
    void losingTheHelperKeepsTheGenericShaderUntilTheNextLoad() {
        checkRecovery(true);
    }

    @Test
    void lightingChangeWhileLinkingReconsidersTheVariantWhenItsOldLinkFinishes() {
        checkRecovery(false);
    }

    /** Exhaust the queue while the only variant is in flight. No new material arrives to restart it. */
    private static void checkRecovery(boolean helper) {
        String previous = System.setProperty(GpuFamilyPrograms.PROPERTY, "true");
        try (var ignored = mockConstruction(Mesh.class)) {
            var programs = new GpuFamilyPrograms(true, FloatAttribute.Shininess, material -> 0);
            var material = new Material(new FloatAttribute(FloatAttribute.Shininess, 0));
            var light = new Environment();
            var provider = mock(ShaderProvider.class);
            var links = mock(GpuGlsl.Preparation.class);
            when(links.parallel()).thenReturn(true);
            programs.configure(light);
            programs.request(material, 3, new VertexAttributes(VertexAttribute.Position()));
            if (helper) {
                when(links.background()).thenReturn(true, false);
                when(links.run(any(), anyBoolean())).thenReturn(true);
                programs.prepare(links, provider, light);
                assertTrue(programs.adopting());
                programs.prepare(links, provider, light);
                assertFalse(programs.adopting());
                assertEquals(0, programs.programs());
            } else {
                when(links.run(any(), anyBoolean())).thenReturn(false, false, true);
                programs.prepare(links, provider, light);
                assertTrue(programs.building());
                light.set(new FloatAttribute(FloatAttribute.Shininess, 1));
                assertTrue(programs.configure(light));
                programs.prepare(links, provider, light);
            }
            assertFalse(material.has(GpuFamilyPrograms.Constants.TYPE));
            assertEquals(1, programs.pending());
            for (int step = 0; step < 3 && programs.pending() > 0; step++) {
                programs.prepare(links, provider, light);
            }
            assertEquals(0, programs.pending());
            assertTrue(material.has(GpuFamilyPrograms.Constants.TYPE));
            programs.dispose();
        } finally {
            if (previous == null) { System.clearProperty(GpuFamilyPrograms.PROPERTY); }
            else { System.setProperty(GpuFamilyPrograms.PROPERTY, previous); }
        }
    }
}
