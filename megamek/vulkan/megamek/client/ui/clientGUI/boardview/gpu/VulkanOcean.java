/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanWaveField;

/** Keeps wind-dependent shading in step with the two spectra blended by the wave transform. */
final class VulkanOcean {
    private final float[] parameters = new float[12];
    private final Vector3 from = new Vector3(), to = new Vector3(), target = new Vector3(), eased = new Vector3();
    private final GpuOcean.Gust gust = new GpuOcean.Gust();
    private VulkanWaveField field;
    private float acceleration, turnStart, blend;

    float windX() { return eased.x; }
    float windY() { return eased.y; }
    float strength() { return eased.z; }
    float storm() { return GpuOcean.storm(eased.z); }
    float gustX() { return gust.slope.x; }
    float gustY() { return gust.slope.y; }

    /** Wind direction is a unit vector. Only wave phases wrap, so a wind change can span a clock wrap. */
    void update(VkCommandBuffer cmd, VulkanWaveField waves, float seconds, float gravity,
          float windX, float windY, float strength) {
        float time = seconds % GpuOcean.LOOP_SECONDS;
        if (gravity <= 0) {
            field = null;
            eased.set(windX, windY, 0);
            gust.update(eased, seconds);
            waves.update(cmd, time, 0, 1, 0);
            return;
        }

        target.set(windX, windY, Math.clamp(strength, GpuOcean.CALM_BREEZE, 1));
        boolean first = waves != field || gravity != acceleration;
        if (first || !target.epsilonEquals(to, GpuOcean.WIND_EPSILON)) {
            GpuOcean.seedParameters(target, gravity, parameters);
            // Freeze the precise mixture on screen, even if the last wind change is still in progress.
            parameters[8] = first ? -1 : GpuOcean.ease(blend);
            waves.seed(cmd, parameters);
            field = waves;
            acceleration = gravity;
            from.set(first ? target : eased);
            to.set(target);
            turnStart = seconds;
            blend = first ? 1 : 0;
        }

        // Sample an in-progress turn on the liquid clock. Rewinding a preview must not count the
        // same interval twice. A finished transition keeps its new spectrum across subsequent loops.
        if (blend < 1) {
            blend = Math.clamp((seconds - turnStart) / GpuOcean.TRANSITION_SECONDS, 0, 1);
        }
        float weight = GpuOcean.ease(blend);
        if (blend == 0) {
            eased.set(from);
        } else if (blend == 1) {
            eased.set(to);
        } else {
            GpuOcean.easeWind(from, to, weight, eased);
        }
        gust.update(eased, seconds);
        waves.update(cmd, time, gravity, weight, eased.z);
    }
}
