/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;

/** Transfer the last visible pose to the casualty simulation before the next occupant reuses its slot. */
final class VulkanUnitLosses implements AutoCloseable {
    private final DebrisGround ground;
    private final MeepleCasualties fallen = new MeepleCasualties(null);
    private final Map<String, GpuUnitInstance> standing = new HashMap<>();
    private final Map<String, UnitFootprint.Pose> footprints = new HashMap<>();
    private final Map<Integer, UnitHit> hits = new HashMap<>();
    private final List<GpuUnitModel> retired = new ArrayList<>();
    private final Set<String> dead = new HashSet<>();
    private float gravity = 1;

    VulkanUnitLosses(VulkanScene.Picking picking) { ground = new DebrisGround(picking); }

    void gravity(float value) { gravity = value / BoardAtmosphere.STANDARD_GRAVITY; }

    List<MeepleCasualties.Casualty> casualties() { return fallen.casualties(); }

    void advance(float elapsed, boolean skip) {
        if (skip) {
            fallen.dispose();
            hits.clear();
        } else if (!casualties().isEmpty()) {
            fallen.advance(elapsed, ground, gravity);
        }
        retired.removeIf(model -> {
            if (used(model)) { return false; }
            model.dispose();
            return true;
        });
    }

    /** A token can outlive a roster upload by the length of its fall. */
    void release(GpuUnitModel model) {
        if (used(model)) { retired.add(model); }
        else { model.dispose(); }
    }

    private boolean used(GpuUnitModel model) {
        for (var pose : standing.values()) {
            if (pose.visual() == model) { return true; }
        }
        for (var casualty : casualties()) {
            if (casualty.instance.visual() == model) { return true; }
        }
        return false;
    }

    /** A disappearance alone is never a death. Hidden contacts must not leave fragments of a known unit. */
    void begin(BoardScene scene, UnitPlayback playback, GpuUnitModels library, UnitDisplayMode mode, float clock,
          boolean instant) {
        hits.values().removeIf(hit -> clock - hit.clock() > UnitHit.MEMORY_SECONDS);
        ground.scene = scene;
        var attacks = playback.attacks();
        for (var unit : scene.units()) {
            if (unit.sensorContact() || unit.image() == null) { continue; }
            String key = unit.id() + ":" + unit.part();
            var old = standing.get(key);
            var death = death(attacks, unit);
            boolean destroyed = death == null ? unit.dead() || playback.reviewedDead(unit) : death.seconds >= 0;
            var recent = instant ? null : UnitHit.track(hits, playback, standing, unit, clock);
            var push = recent == null ? null : recent.push();
            var cause = recent == null ? null : recent.cause();
            if (destroyed) {
                if (!playback.reviewedDead(unit) && dead.add(key) && old != null && !instant) {
                    fallen.died(new GpuUnitInstance(old), unit, push, death,
                          death != null && death.cause != null ? death.cause : cause, footprints.get(key));
                }
                continue;
            }
            if (dead.remove(key)) { fallen.revived(unit); }
            if (old == null || instant) { continue; }
            if (death != null && !death.event.result().crewLoss()) { fallen.prepare(death, old, unit); }
            if (old.visual().infantry() && unit.attachment() == null && mode.meeple(unit.model())
                  && UnitAnimator.troops(unit)) {
                var next = library.loaded(unit.model(), unit.id(), unit.part());
                if (next != null && next != old.visual() && next.infantry()) {
                    fallen.lost(new GpuUnitInstance(old), next, unit, push, cause);
                }
            }
        }
        standing.clear();
        footprints.clear();
    }

    static UnitAttack death(List<UnitAttack> attacks, BoardScene.Unit unit) {
        for (var attack : attacks) {
            if (attack.death() && attack.event.entityId() == unit.id()) { return attack; }
        }
        return null;
    }

    void shown(BoardScene.Unit unit, GpuUnitInstance pose, UnitPlacement travel) {
        String key = unit.id() + ":" + unit.part();
        standing.put(key, pose);
        footprints.put(key, new UnitFootprint.Pose(travel.placement(), travel.position(), travel.facing()));
    }

    @Override
    public void close() {
        fallen.dispose();
        standing.clear();
        footprints.clear();
        retired.forEach(GpuUnitModel::dispose);
        retired.clear();
        hits.clear();
        dead.clear();
    }

    /** The highest physical surface beneath a fragment, ignoring a deck or roof above the initial pose. */
    private static final class DebrisGround implements MeepleDebris.Ground {
        private final VulkanScene.Picking picking;
        private final Ray ray = new Ray(new Vector3(), new Vector3(0, 0, -1));
        BoardScene scene;

        DebrisGround(VulkanScene.Picking picking) { this.picking = picking; }

        @Override
        public float height(float x, float y, float from, boolean own) {
            var tile = BoardGeometry.tile(scene, x, y);
            if (tile == null) { return Float.NaN; }
            float top = (tile.elevation() + 40) * BoardGeometry.level();
            ray.origin.set(x, y, top);
            var hit = picking.hit(ray);
            float height = hit == null ? BoardGeometry.surfaceZ(tile) : top - (float) Math.sqrt(hit.distance());
            if (height > from && hit != null && ("bridge".equals(hit.receiver()) || own && "building".equals(hit.receiver()))) {
                ray.origin.z = from;
                hit = picking.hit(ray);
                height = hit == null ? BoardGeometry.surfaceZ(tile) : from - (float) Math.sqrt(hit.distance());
            }
            boolean liquid = tile.liquid().present() && !tile.frozen() && height <= BoardGeometry.surfaceZ(tile) + 1;
            return (liquid ? BoardGeometry.groundZ(tile) : height) + .5f;
        }
    }
}
