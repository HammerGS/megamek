/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.megamek.render.vulkan.VulkanEffects.Style.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import megamek.common.weapons.handlers.AreaEffectHelper;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanEffects;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanUploads;

/** A session keeps the effect pipelines across terrain revisions. Poses come from the installed frame only. */
final class VulkanCombat implements GpuMissileEffects.Bodies, AutoCloseable {
    private VulkanEffects quads;
    private GpuAttackEffects effects;
    private Color light;
    private BoardAtmosphere.Settings atmosphere;
    private final Matrix4 pixelToWorld = new Matrix4(), viewport = new Matrix4();
    private float[] volumes;
    int drawnVolumes;
    boolean showVolumes = true;
    private boolean active;
    private final FloatArray plain = new FloatArray(), large = new FloatArray();
    private VulkanEffects.Model missile, arrow;

    void prepare(VulkanDevice gpu, long cache, VulkanTarget target) throws IOException {
        if (quads == null) {
            quads = new VulkanEffects(gpu, cache, target, shader("effect-quads.vert"), shader("particles.frag"),
                  shader("projectiles.frag"), shader("beams.frag"),
                  shader("effect-model.vert"), shader("missile.frag"), shader("explosion.vert"), shader("explosion.frag"));
        }
    }

    void atmosphere(BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting sun) {
        atmosphere = settings;
        if (effects != null) { lighting(sun); }
    }

    int uploadBytes() { return quads.uploadBytes(); }

    void upload(VulkanUploads uploads) {
        if (uploadBytes() != 0) { quads.upload(uploads, GpuAtmosphere.noiseRg()); }
    }

    private void lighting(BoardAtmosphere.Lighting sun) {
        light = GpuAtmosphere.sceneParticleLight(sun);
        effects.setSmokeLight(light);
        effects.setLightDirection(sun.direction());
        effects.setWind(atmosphere.effects());
        effects.setFuelAirStrength(AreaEffectHelper.fuelAirStrength(atmosphere.pressure(), false));
    }

    private void start() {
        if (effects == null) {
            effects = new GpuAttackEffects();
            lighting(BoardAtmosphere.lighting(atmosphere));
        }
    }

    void advance(float seconds, boolean reset, List<BoardScene.Detonation> detonations,
          boolean skipped, VulkanDamage ground) {
        if (reset && effects != null) {
            effects.update(List.of(), List.of(), null, Map.of());
            effects.clearArtilleryBlasts();
            active = false;
        }
        if (effects != null && seconds > 0) { effects.advance(seconds); }
        if (!detonations.isEmpty()) {
            start();
            for (var detonation : detonations) { effects.detonate(detonation.result()); }
            if (skipped) {
                effects.artilleryScorches(ground::scorch);
                effects.clearArtilleryBlasts();
            }
        }
    }

    int shocks(float[] parameters) {
        return effects == null || effects.artilleryBlastCount() == 0 ? 0 : effects.shocks(parameters);
    }

    /** Resolve contacts against the current poses before drawing any ground, including completed-only frames. */
    void collect(BoardCamera camera, VulkanUnits units, VulkanDamage ground) {
        plain.clear();
        large.clear();
        drawnVolumes = 0;
        var attacks = units.attacks();
        var completed = units.takeCompletedAttacks();
        if (attacks.isEmpty() && completed.isEmpty() && (effects == null || effects.artilleryBlastCount() == 0)) {
            if (active) {
                effects.update(List.of(), List.of(), null, Map.of());
                active = false;
            }
            return;
        }
        start();
        active = true;
        effects.update(attacks, completed, null, units.combatInstances());
        effects.groundImpacts(completed, ground::impact);
        effects.collect(camera.camera, this);
        effects.artilleryGroundMarks(ground::impact);
        effects.artilleryScorches(ground::scorch);
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera camera, float[] projection) {
        if (!active) { return 0; }
        var exhaust = effects.exhaust();
        var flames = effects.flames();
        var shots = effects.projectiles();
        var beams = effects.beams();
        if (showVolumes && effects.explosionCount() != 0) {
            if (volumes == null) { volumes = new float[GpuExplosionEffects.CAPACITY * GpuExplosionEffects.STRIDE]; }
            drawnVolumes = effects.explosions().pack(camera.camera, volumes);
            if (drawnVolumes > 0) {
                // Map top-left pixel coordinates and native reversed depth back to world space.
                pixelToWorld.set(projection).inv().mul(viewport.setToTranslationAndScaling(
                      -1, 1, 0, 2f / target.width(), -2f / target.height(), 1));
            }
        }
        int count = exhaust.size() + flames.size() + shots.size() + beams.size() + drawnVolumes;
        if (count == 0 && models() == 0) { return 0; }
        int smoke = effects.smokeCount();
        try (var pass = quads.begin(cmd, target, count, models(), projection)) {
            int calls = pass.draw(missile, plain.items, plain.size / 12);
            calls += pass.draw(arrow, large.items, large.size / 12);
            if (exhaust.size() != 0 || flames.size() != 0) { pass.light(light.r, light.g, light.b); }
            calls += pass.draw(SMOKE, exhaust.vertices(), 0, smoke);
            calls += pass.draw(GLOW, exhaust.vertices(), smoke, exhaust.size() - smoke);
            if (drawnVolumes > 0) {
                calls += pass.drawVolumes(volumes, drawnVolumes, pixelToWorld.val);
                if (flames.size() != 0) { pass.light(light.r, light.g, light.b); }
            }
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
