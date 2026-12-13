/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.megamek.render.vulkan.VulkanEffects.Style.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanEffects;
import org.megamek.render.vulkan.VulkanTarget;

/** A session keeps the effect pipelines across terrain revisions. Poses come from the installed frame only. */
final class VulkanCombat implements GpuMissileEffects.Bodies, AutoCloseable {
    private VulkanEffects quads;
    private GpuAttackEffects effects;
    private Color light;
    private boolean active;
    private final FloatArray plain = new FloatArray(), large = new FloatArray();
    private VulkanEffects.Model missile, arrow;

    void prepare(VulkanDevice gpu, long cache, VulkanTarget target, BoardAtmosphere.Settings settings) throws IOException {
        if (quads == null) {
            quads = new VulkanEffects(gpu, cache, target, shader("effect-quads.vert"), shader("particles.frag"),
                  shader("projectiles.frag"), shader("beams.frag"),
                  shader("effect-model.vert"), shader("missile.frag"));
        }
        light = GpuAtmosphere.sceneParticleLight(BoardAtmosphere.lighting(settings));
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera camera, float[] projection, VulkanUnits units) {
        plain.clear();
        large.clear();
        var attacks = units.attacks();
        if (attacks.isEmpty()) {
            if (active) {
                effects.update(List.of(), List.of(), null, Map.of());
                effects.clearArtilleryBlasts();
                active = false;
            }
            return 0;
        }
        if (effects == null) { effects = new GpuAttackEffects(); }
        active = true;
        effects.update(attacks, List.of(), null, units.combatInstances());
        effects.collect(camera.camera, this);
        var exhaust = effects.exhaust();
        var flames = effects.flames();
        var shots = effects.projectiles();
        var beams = effects.beams();
        int count = exhaust.size() + flames.size() + shots.size() + beams.size();
        if (count == 0 && models() == 0) { return 0; }
        int smoke = effects.smokeCount();
        try (var pass = quads.begin(cmd, target, count, models(), projection, light.r, light.g, light.b)) {
            int calls = pass.draw(missile, plain.items, plain.size / 12);
            calls += pass.draw(arrow, large.items, large.size / 12);
            calls += pass.draw(SMOKE, exhaust.vertices(), 0, smoke);
            calls += pass.draw(GLOW, exhaust.vertices(), smoke, exhaust.size() - smoke);
            calls += pass.draw(SMOKE, flames.vertices(), 0, flames.size());
            calls += pass.draw(PROJECTILE, shots.vertices(), 0, shots.size());
            return calls + pass.draw(BEAM, beams.vertices(), 0, beams.size());
        }
    }

    int models() { return (plain.size + large.size) / 12; }

    @Override
    public void add(Vector3 center, Vector3 side, Vector3 forward, Vector3 up, boolean arrowIV) {
        var bodies = effects.missiles();
        if (arrowIV && arrow == null) {
            var vertices = bodies.template(true);
            if (vertices.length > 0) { arrow = quads.new Model(vertices); }
        }
        boolean special = arrowIV && arrow != null;
        if (!special && missile == null) { missile = quads.new Model(bodies.template(false)); }
        var rows = special ? large : plain;
        float scale = GpuMissileEffects.scale(special);
        rows.add(side.x * scale, forward.x * scale, up.x * scale, center.x);
        rows.add(side.y * scale, forward.y * scale, up.y * scale, center.y);
        rows.add(side.z * scale, forward.z * scale, up.z * scale, center.z);
    }

    @Override
    public void close() {
        if (arrow != null) { arrow.close(); }
        if (missile != null) { missile.close(); }
        if (effects != null) { effects.dispose(); }
        if (quads != null) { quads.close(); }
    }
}
