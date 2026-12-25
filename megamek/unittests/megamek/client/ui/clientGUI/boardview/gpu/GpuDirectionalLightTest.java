/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import megamek.common.planetaryConditions.Atmosphere;
import megamek.common.planetaryConditions.AtmosphericTaint;
import org.junit.jupiter.api.Test;

/** The Vulkan lighting block carries linear RGB, shadow strength and a separate exposure. */
class GpuDirectionalLightTest {
    @Test
    void directionalLightRemainsFiniteAcrossAtmospheresAndCameraAngles() {
        var cameras = new Camera[7];
        for (int i = 0; i < cameras.length; i++) {
            double angle = Math.toRadians(30 * i);
            float sine = (float) Math.sin(angle), cosine = (float) Math.cos(angle);
            var camera = Camera.orthographic();
            camera.direction.set(0, sine, -cosine);
            camera.up.set(0, cosine, sine);
            cameras[i] = camera;
        }
        for (Atmosphere pressure : Atmosphere.values()) {
            for (AtmosphericTaint taint : AtmosphericTaint.values()) {
                for (int minute = 0; minute < 24 * 60; minute += 5) {
                    for (float clouds : new float[] { 0, 1 }) {
                        for (boolean moon : new boolean[] { false, true }) {
                            var settings = new BoardAtmosphere.Settings(minute / 60f, clouds, 0,
                                  BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT, 0, 2, BoardAtmosphere.Effects.NONE,
                                  pressure, 25, moon, taint);
                            assertLighting(settings, cameras);
                        }
                    }
                }
            }
        }
    }

    private static void assertLighting(BoardAtmosphere.Settings settings, Camera[] cameras) {
        var source = BoardAtmosphere.lighting(settings);
        var light = VulkanCamera.illumination(source, settings);
        assertEquals(16, light.length);
        assertEquals(source.shadowStrength(), light[3]);
        assertEquals(source.adaptation() * 4, light[7], 1e-5f);
        assertTrue(Float.isFinite(light[7]) && light[7] > 0);
        var ground = source.groundLight();
        assertEquals(ground.r, light[4] - source.direction().z * light[0], 1e-5f);
        assertEquals(ground.g, light[5] - source.direction().z * light[1], 1e-5f);
        assertEquals(ground.b, light[6] - source.direction().z * light[2], 1e-5f);
        for (Camera camera : cameras) {
            var fixed = source.relativeTo(camera);
            var turned = VulkanCamera.illumination(fixed, settings);
            for (int i = 0; i < 3; i++) {
                assertTrue(Float.isFinite(turned[i]) && turned[i] >= 0);
                assertEquals(light[i + 4], turned[i + 4]);
                assertEquals(light[i] * source.direction().z, turned[i] * fixed.direction().z,
                      1e-5f, "A fixed sun must preserve direct light reaching level ground");
            }
        }
    }

    @Test
    void changingExposureDoesNotPremultiplyTheSunOrSky() {
        var day = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS).tuned(.6f, .25f, 1, null);
        var dark = VulkanCamera.illumination(day, new BoardAtmosphere.Settings(12, 0, 0, 2, 0, -2));
        var bright = VulkanCamera.illumination(day, new BoardAtmosphere.Settings(12, 0, 0, 2, 0, 2));
        assertEquals(.6f, dark[3]);
        for (int i = 0; i < 7; i++) { assertEquals(dark[i], bright[i]); }
        assertEquals(dark[7] * 16, bright[7], 1e-5f);
    }
}
