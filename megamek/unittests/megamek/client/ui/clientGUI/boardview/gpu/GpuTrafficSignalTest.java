/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import megamek.common.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GpuTrafficSignalTest {
    @ParameterizedTest
    @ValueSource(strings = { "traffic-signal", "traffic-signal-gantry" })
    void shippedSignalLevelsPreserveTheAmberMaterialAndTheirPulseMarker(String asset) {
        var root = Configuration.dataDir().toPath().resolve("models/board");
        var levels = RigidGlb.loadLods(root.resolve("scenery/road/" + asset + ".glb").toFile(), root)
              .stream().distinct().toList();
        assertEquals(3, levels.size(), "The shipped signals supply three distinct meshes");
        for (var data : levels) {
            ModelMaterial amber = null;
            for (ModelMaterial material : data.materials) {
                if (material.id.equals("Amber")) { amber = material; }
            }
            assertNotNull(amber, "The renderer marks the actual imported material id, not a node or part name");
            assertEquals(1f, amber.diffuse.r, .000001f);
            assertEquals(.34239164f, amber.diffuse.g, .000001f);
            assertEquals(.003095975f, amber.diffuse.b, .000001f);
            assertTrue(java.util.Arrays.stream(data.meshes.getFirst().parts).anyMatch(part -> part.id.endsWith("/Amber")));
            var source = (RigidGlb.Data) data;
            GpuTrafficSignal.mark("scenery/road/" + asset, source);
            assertEquals(RigidGlb.Emission.TRAFFIC, source.emissions.get("Amber"));
            assertEquals(1, source.emissions.values().stream().filter(e -> e == RigidGlb.Emission.TRAFFIC).count());
            source.emissions.put("Amber", RigidGlb.Emission.OFF);
            GpuTrafficSignal.mark("scenery/road/" + asset, source);
            assertEquals(RigidGlb.Emission.OFF, source.emissions.get("Amber"));
        }
    }

    @Test
    void unrelatedModelsKeepTheirAmberMaterial() {
        var data = new RigidGlb.Data();
        data.emissions.put("Amber", RigidGlb.Emission.ALWAYS);
        GpuTrafficSignal.mark("scenery/vehicles/car", data);
        assertEquals(RigidGlb.Emission.ALWAYS, data.emissions.get("Amber"));
    }
}
