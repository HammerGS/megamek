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
import org.megamek.render.vulkan.VulkanVolumes;

/** A session keeps the effect pipelines across terrain revisions. Poses come from the installed frame only. */
final class VulkanCombat implements GpuMissileEffects.Bodies, AutoCloseable {
    private VulkanEffects quads;
    private VulkanPlumes terrain;
    private VulkanSceneryEffects scenery;
    private int sceneryCount, plumeCount;
    private GpuAttackEffects effects;
    private VulkanFalls falls;
    VulkanFallClock strikes;
    private Color light;
    private BoardAtmosphere.Lighting sun;
    private BoardAtmosphere.Settings atmosphere;
    private final Matrix4 pixelToWorld = new Matrix4();
    private float[] volumes;
    int drawnVolumes;
    boolean showVolumes = true;
    boolean impactShake;
    private boolean active;
    private final FloatArray plain = new FloatArray(), large = new FloatArray();
    private VulkanEffects.Model missile, arrow;
    /** View > Unit Links: the C3 networks' arcs between the units, in the beam pass. */
    boolean unitLinks = true;
    private final GpuNetworkLinks network = new GpuNetworkLinks();
    private final GpuEffectBatch links = new GpuEffectBatch(GpuNetworkLinks.CAPACITY, "beams");
    private int linkCount;
    /** The TAGs that hit, held on their targets for semi-guided and homing rounds until the Firing phase ends. */
    private final GpuDesignators designators = new GpuDesignators();
    private int designationCount;
    /** The jump exhaust and the flamers' pilot flames, fed from the posed units as the OpenGL board feeds them. */
    private final GpuJumpJets jets = new GpuJumpJets();
    private final GpuPilotFlames pilots = new GpuPilotFlames();
    private int jetSmoke, jetQuads, pilotTongues, pilotQuads;
    private GpuEffectBatch spray;
    private float exposure;
    private float lastTime = Float.NaN;
    /** Illumination rounds' flares, their parachutes and their pools of light. */
    private final VulkanStarShells starShells = new VulkanStarShells();

    boolean install(VulkanDevice gpu, long cache, VulkanTarget target, VulkanVolumes field,
          VulkanScene.Revision revision, boolean dynamic) throws IOException {
        // The Classic tiles already depict burning and smoking terrain. Unit and attack effects stay live.
        boolean plumes = !revision.picking().classic()
              && revision.picking().scene().tiles().stream().anyMatch(tile -> tile.fireSmoke().present());
        boolean vents = revision.melt() != null || !revision.geysers().isEmpty() || !revision.spores().isEmpty();
        if (!plumes) { terrain = null; }
        scenery = null;
        falls = revision.falls().present() ? revision.falls() : null;
        if (!dynamic && !plumes && !vents) { return false; }
        if (quads == null) { quads = new VulkanEffects(gpu, field); }
        if (dynamic && !quads.modelsReady()) {
            var vertex = shader("effect-quads.vert");
            var particles = shader("particles.frag");
            quads.prepareQuad(SMOKE, cache, target, vertex, particles);
            quads.prepareQuad(GLOW, cache, target, vertex, particles);
            quads.prepareQuad(PROJECTILE, cache, target, vertex, shader("projectiles.frag"));
            quads.prepareQuad(BEAM, cache, target, vertex, shader("beams.frag"));
            quads.prepareQuad(FLARE, cache, target, vertex, shader("starshell.frag"));
            quads.prepareModels(cache, target, shader("effect-model.vert"), shader("missile.frag"),
                  shader("explosion.vert"), shader("explosion.frag"));
        }
        if (dynamic) { starShells.prepare(gpu, cache, target); }
        if (dynamic && revision.water() != null && revision.water().hasField() && !quads.ready(SPLASH)) {
            quads.prepareQuad(SPLASH, cache, target, shader("effect-quads.vert"), shader("unit-splash.frag"));
        }
        if (plumes) { installTerrain(cache, target, revision.picking()); }
        if (vents) { scenery = new VulkanSceneryEffects(revision, quads, cache, target); }
        return true;
    }

    void clearTerrain() {
        terrain = null;
        scenery = null;
        falls = null;
        strikes = null;
    }

    void clearBoardEffects() {
        jets.clear();
        starShells.clear();
        lastTime = Float.NaN;
    }

    void installTerrain(long cache, VulkanTarget target, VulkanScene.Picking picking) throws IOException {
        if (!quads.terrainReady()) {
            quads.prepareTerrain(cache, target, shader("terrain-effects.vert"), shader("terrain-effects.frag"));
        }
        if (terrain == null) { terrain = new VulkanPlumes(); }
        try (var ignored = TerrainSettings.use(picking.settings())) {
            terrain.install(picking);
        }
        if (sun != null) { terrain.lighting(sun); }
    }

    void advanceTerrain(float delta, float windSeconds) {
        if (terrain != null) { terrain.advance(atmosphere.effects(), delta, windSeconds); }
    }

    void atmosphere(BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting sun, float exposure) {
        atmosphere = settings;
        this.exposure = exposure;
        // Jump smoke and pilot flames need the light before any attack starts the attack effects.
        light = GpuAtmosphere.sceneParticleLight(sun);
        this.sun = sun;
        if (scenery != null) { scenery.lighting(sun, exposure, settings); }
        if (terrain != null) { terrain.lighting(sun); }
        if (effects != null) { lightEffects(); }
    }

    private void lightEffects() {
        effects.setSmokeLight(light);
        effects.setLightDirection(sun.direction());
        effects.setFuelAirStrength(AreaEffectHelper.fuelAirStrength(atmosphere.pressure(), false));
    }

    private void start() {
        if (effects == null) {
            effects = new GpuAttackEffects();
            // The renderer may already have turned the tuned light into camera space for a fixed sun.
            lightEffects();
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
                if (ground.acceptsImpacts()) { effects.artilleryScorches(ground::scorch); }
                effects.clearArtilleryBlasts();
            }
        }
    }

    boolean shake(BoardProjectionCamera camera, VulkanUnits units) {
        if (!impactShake) { return false; }
        var attacks = units.attacks();
        if (effects == null && attacks.isEmpty()) { return false; }
        start();
        return effects.shake(camera, attacks);
    }

    int shocks(float[] parameters) {
        return effects == null || effects.artilleryBlastCount() == 0 ? 0 : effects.shocks(parameters);
    }

    List<GpuLavaLighting.Source> lights() {
        return active ? effects.lights() : List.of();
    }

    GpuArtilleryBlast.Flash flash() {
        return effects == null ? GpuArtilleryBlast.Flash.NONE : effects.nuclearFlash();
    }

    /** Resolve contacts against the current poses before drawing any ground, including completed-only frames. */
    void collect(BoardCamera camera, VulkanUnits units, VulkanDamage ground, float windSeconds, float magmaSeconds,
          BoardWind.Motion wind) {
        sceneryCount = scenery == null || wind == null ? 0
              : scenery.collect(camera.camera, windSeconds, magmaSeconds, wind.trail());
        plain.clear();
        large.clear();
        drawnVolumes = 0;
        // A still capture may render a newly installed field without ever advancing the board clock.
        advanceTerrain(0, windSeconds);
        // EID and tactical views suppress animated scenery but still need unit effects and ground impacts.
        plumeCount = terrain == null || wind == null ? 0 : terrain.pack(camera.camera);
        var status = units.status();
        linkCount = unitLinks && status != null && quads != null && quads.ready(BEAM)
              ? network.collect(links, camera.camera, status,
                    (id, at) -> GpuNetworkLinks.anchor(GpuUnitInstance.pose(units.posed(id)), at), windSeconds) : 0;
        var scene = units.scene();
        designationCount = scene != null && quads != null && quads.ready(BEAM)
              ? designators.collect(camera.camera, scene.designations(), windSeconds) : 0;
        collectAttacks(camera, units, ground, windSeconds);
        spray = null;
        if (scene != null && quads != null && quads.modelsReady()) {
            float elapsed = Float.isNaN(lastTime) ? 0 : Math.max(0, windSeconds - lastTime);
            lastTime = windSeconds;
            VulkanSplashes splashes = units.wake == null ? null : units.wake.splashes;
            if (splashes != null) {
                splashes.begin(camera.camera, atmosphere, wind != null);
                spray = splashes.spray;
            }
            units.effects(jets, pilots, splashes, elapsed);
            jetSmoke = jets.collect(camera.camera);
            jetQuads = jets.quads();
            pilotTongues = pilots.collect(camera.camera);
            pilotQuads = pilots.quads();
            // A round can open in the same frame that publishes its flare.
            if (starShells.visible() || !scene.starShells().isEmpty()) {
                starShells.collect(scene, effects == null ? Map.of() : effects.starShellOpenings(), elapsed,
                      camera.camera, sun.daylight());
            }
        }
    }

    private void collectAttacks(BoardCamera camera, VulkanUnits units, VulkanDamage ground, float windSeconds) {
        var attacks = units.attacks();
        var completed = units.takeCompletedAttacks();
        var casualties = units.casualties();
        var clouds = falls == null ? List.<java.util.function.Consumer<GpuExplosionEffects>>of() : falls.clouds();
        if (attacks.isEmpty() && completed.isEmpty() && casualties.isEmpty() && clouds.isEmpty()
              && (effects == null || effects.artilleryBlastCount() == 0)) {
            if (active) {
                effects.update(List.of(), List.of(), null, Map.of());
                effects.clearArtilleryBlasts();
                active = false;
            }
            return;
        }
        start();
        active = true;
        effects.setWind(atmosphere.effects(), windSeconds);
        effects.update(attacks, completed, null, units.combatInstances());
        if (ground.acceptsImpacts()) { effects.groundImpacts(completed, ground::impact); }
        effects.collect(camera.camera, this, casualties, clouds);
        if (strikes != null && units.scene() != null) {
            effects.artilleryStrikes((result, at) -> {
                var strike = GpuArtilleryBlast.strike(units.scene(), result, at);
                if (strike != null) { strikes.strike(strike); }
            });
        }
        if (ground.acceptsImpacts()) {
            effects.artilleryGroundMarks(ground::impact);
            effects.artilleryScorches(ground::scorch);
        }
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, BoardCamera camera, float[] projection) {
        if (!starShells.visible()) { return effects(cmd, target, camera, projection, 0); }
        // As in the OpenGL board, the flares light the opaque scene before smoke and fire are drawn over it.
        int calls = starShells.drawPools(cmd, target, projection);
        calls += effects(cmd, target, camera, projection, starShells.flareQuads());
        // The parachutes cover the glow behind them, as their depth does in the OpenGL board.
        return calls + starShells.drawCanopies(cmd, target, projection);
    }

    private int effects(VkCommandBuffer cmd, VulkanTarget target, BoardCamera camera, float[] projection, int flares) {
        int droplets = spray == null ? 0 : spray.size();
        if (!active && plumeCount == 0 && sceneryCount == 0
              && linkCount + designationCount + jetQuads + pilotQuads + flares + droplets == 0) {
            return 0;
        }
        if (active && showVolumes && effects.explosionCount() != 0) {
            if (volumes == null) { volumes = new float[GpuExplosionEffects.CAPACITY * GpuExplosionEffects.STRIDE]; }
            drawnVolumes = effects.explosions().pack(camera.camera, volumes);
        }
        if (plumeCount + drawnVolumes > 0) {
            VulkanCamera.pixelToWorld(pixelToWorld, projection, target.width(), target.height());
        }
        int count = plumeCount + drawnVolumes + sceneryCount + linkCount + designationCount + jetQuads + pilotQuads
              + flares + droplets;
        if (active) {
            count += effects.exhaust().size() + effects.flames().size() + effects.projectiles().size() + effects.beams().size();
        }
        if (count == 0 && models() == 0) { return 0; }
        try (var pass = quads.begin(cmd, target, count, models(), projection)) {
            int calls = pass.draw(missile, plain.items, plain.size / 12);
            calls += pass.draw(arrow, large.items, large.size / 12);
            if (plumeCount > 0) { calls += pass.drawTerrain(terrain.instances, plumeCount, pixelToWorld.val); }
            if (sceneryCount > 0) { calls += scenery.draw(pass); }
            if (droplets > 0) {
                pass.light(light.r * exposure, light.g * exposure, light.b * exposure);
                calls += pass.draw(SPLASH, spray.vertices(), 0, droplets);
            }
            if (linkCount > 0) { calls += pass.draw(BEAM, links.vertices(), 0, linkCount); }
            if (designationCount > 0) { calls += pass.draw(BEAM, designators.vertices(), 0, designationCount); }
            if (jetQuads + pilotQuads > 0) {
                // Smoke and tongues blend over the scene; flames and the pilots' blue cores add their light.
                pass.light(light.r, light.g, light.b);
                calls += pass.draw(SMOKE, jets.vertices(), 0, jetSmoke);
                calls += pass.draw(GLOW, jets.vertices(), jetSmoke, jetQuads - jetSmoke);
                calls += pass.draw(SMOKE, pilots.vertices(), 0, pilotTongues);
                calls += pass.draw(GLOW, pilots.vertices(), pilotTongues, pilotQuads - pilotTongues);
            }
            if (flares > 0) { calls += starShells.drawFlares(pass); }
            return active ? calls + drawAttacks(pass) : calls;
        }
    }

    private int drawAttacks(VulkanEffects.Pass pass) {
        var exhaust = effects.exhaust();
        var flames = effects.flames();
        var shots = effects.projectiles();
        var beams = effects.beams();
        int smoke = effects.smokeCount();
        if (exhaust.size() != 0 || flames.size() != 0) { pass.light(light.r, light.g, light.b); }
        int calls = pass.draw(SMOKE, exhaust.vertices(), 0, smoke);
        calls += pass.draw(GLOW, exhaust.vertices(), smoke, exhaust.size() - smoke);
        if (drawnVolumes > 0) {
            calls += pass.drawVolumes(volumes, drawnVolumes, pixelToWorld.val);
            if (flames.size() != 0) { pass.light(light.r, light.g, light.b); }
        }
        calls += pass.draw(SMOKE, flames.vertices(), 0, flames.size());
        calls += pass.draw(PROJECTILE, shots.vertices(), 0, shots.size());
        return calls + pass.draw(BEAM, beams.vertices(), 0, beams.size());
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
        links.dispose();
        designators.dispose();
        jets.dispose();
        pilots.dispose();
        starShells.close();
        if (quads != null) { quads.close(); }
    }
}
