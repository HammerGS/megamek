/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.megamek.render.math.Color;

class VulkanModelLightTest {
    @Test
    void switchedOffAmberKeepsItsDiffuseMaterialWhenPlacedAsASignal() {
        var source = new RigidGlb.Data();
        var lens = new ModelMaterial("Amber", new Color(1, .6f, .1f, 1));
        lens.emissive = new Color(1, .3f, 0, 1);
        source.surfaces.put(lens.id, new RigidGlb.Surface(.6f, 0, null));
        source.emissions.put(lens.id, RigidGlb.Emission.OFF);
        GpuTrafficSignal.mark("scenery/road/traffic-signal", source);
        var material = VulkanModel.Material.read(source, lens);
        assertNull(material.light());
        assertArrayEquals(new float[] { 1, .6f, .1f, 1 }, material.baseColor());
    }

    /** The shader samples clocks and daylight. The shared material carries only its mode and linear colour. */
    @ParameterizedTest
    @CsvSource({ "ALWAYS,0", "NIGHT,1", "BLINK,2", "TRAFFIC,3" })
    void packsLightControlsWithoutChangingTheSourceTint(RigidGlb.Emission mode, float code) {
        var source = new RigidGlb.Data();
        var lamp = new ModelMaterial("Lamp", new Color(.25f, .5f, .75f, 1));
        lamp.emissive = new Color(1, .5f, .25f, 1);
        float[] tint = { .5f, .5f, .5f, 2, .125f };
        source.surfaces.put(lamp.id, new RigidGlb.Surface(.75f, .25f, 0, null, tint,
              new float[] { 0, .25f, .125f }, null, null, false));
        source.emissions.put(lamp.id, mode);
        var material = VulkanModel.Material.read(source, lamp);
        var textures = VulkanTextures.pack();
        int offset = (int) textures.modelSurface(material) - (1 << 24);
        float[] data = textures.surfaceData();
        assertArrayEquals(new float[] {
              .5f, .25f, .125f, -1,
              .5f, .5f, .25f, code,
              .75f, .25f, 2, .125f,
              .25f, .5f, .75f, 0
        }, Arrays.copyOfRange(data, offset, offset + 16));
        assertArrayEquals(new float[] { .5f, .5f, .5f, 2, .125f }, tint);
    }
}
