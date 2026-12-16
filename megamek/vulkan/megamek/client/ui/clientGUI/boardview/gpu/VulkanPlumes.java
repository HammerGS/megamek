/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector3;

/** Pack the visible field into the shared effects stream, one instance per burning or smoking hex. */
final class VulkanPlumes {
    private static final int STRIDE = 32;
    private final BoardPlumes field = new BoardPlumes();
    private final Vector3 sun = new Vector3();
    private Color light;
    float[] instances = new float[0];

    void install(VulkanScene.Picking picking) {
        var surfaces = new BoardSurface.Cache();
        surfaces.installed(picking.surfaces()::get);
        field.install(picking.scene(), surfaces);
    }

    void lighting(BoardAtmosphere.Lighting lighting) {
        light = GpuAtmosphere.sceneParticleLight(lighting);
        sun.set(lighting.direction()).scl(-1);
    }

    void advance(BoardAtmosphere.Effects weather, float delta, float seconds) {
        field.motion.advance(weather, delta, seconds);
    }

    int pack(Camera camera) {
        field.collect(camera);
        int count = field.visibleCount();
        if (count == 0) { return 0; }
        if (instances.length < count * STRIDE) {
            instances = new float[Math.max(count * STRIDE, instances.length * 2)];
        }
        var wind = field.motion.wind;
        var drift = field.motion.drift;
        var offset = field.motion.offset;
        float level = BoardGeometry.level();
        for (int i = 0; i < count; i++) {
            var volume = field.visible.get(i);
            var origin = volume.origin;
            var effect = volume.effect;
            int at = i * STRIDE;
            put(at, origin.x, origin.y, origin.z, volume.radius);
            put(at + 4, volume.height, effect.flame(), effect.density(), effect.palette());
            put(at + 8, wind.x, wind.y, BoardPlumes.SPREAD, volume.lod);
            put(at + 12, offset.x, offset.y, offset.z, volume.pixels);
            put(at + 16, BoardPlumes.FLAME_LEVELS * level, BoardPlumes.SMOKE_LEVELS * level, drift.x, drift.y);
            put(at + 20, light.r, light.g, light.b, 0);
            put(at + 24, sun.x, sun.y, sun.z, 0);
        }
        return count;
    }

    private void put(int offset, float x, float y, float z, float w) {
        instances[offset] = x;
        instances[offset + 1] = y;
        instances[offset + 2] = z;
        instances[offset + 3] = w;
    }
}
