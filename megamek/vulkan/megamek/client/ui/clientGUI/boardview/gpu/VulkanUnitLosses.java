/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Transfer the last visible pose to the casualty simulation before the next occupant reuses its slot. */
final class VulkanUnitLosses implements AutoCloseable {
    private BoardScene scene;
    private final MeepleDebris.Ground ground;
    private final MeepleCasualties fallen = new MeepleCasualties(null);
    private final Map<String, GpuUnitInstance> standing = new HashMap<>();
    private final Function<BoardScene.Unit, UnitPose> previousPose = unit -> GpuUnitInstance.pose(standing, unit);
    private final Map<String, UnitFootprint.Pose> footprints = new HashMap<>();
    private final Map<Integer, UnitHit> hits = new HashMap<>();
    private final List<GpuUnitModel> retired = new ArrayList<>();
    private final Set<String> dead = new HashSet<>();
    private float gravity = 1;

    VulkanUnitLosses(VulkanScene.Picking picking) {
        ground = MeepleDebris.surface(() -> scene, picking::hit);
    }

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
        this.scene = scene;
        for (var unit : scene.units()) {
            if (unit.sensorContact() || unit.image() == null) { continue; }
            String key = unit.id() + ":" + unit.part();
            var old = standing.get(key);
            var death = playback.death(unit);
            boolean destroyed = playback.destroyed(unit, death);
            if (!destroyed && dead.remove(key)) {
                // A repair or replay back before the kill also undoes the hit remembered for later trooper losses.
                hits.remove(unit.id());
                fallen.revived(unit);
            }
            var recent = instant ? null : UnitHit.track(hits, playback, previousPose, unit, clock);
            var push = recent == null ? null : recent.push();
            var cause = recent == null ? null : recent.cause();
            if (destroyed) {
                if (!playback.reviewedDead(unit) && dead.add(key) && old != null && !instant) {
                    fallen.died(new GpuUnitInstance(old), unit, push, death,
                          death != null && death.cause != null ? death.cause : cause, footprints.get(key));
                }
                continue;
            }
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
}
