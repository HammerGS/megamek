/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;

/** Visible jump exhaust only. Borrowed posed emitters feed a bounded world-space trail on the unit timeline. */
final class GpuJumpJets implements Disposable {
    static final int MAX_EMITTERS = 128;
    static final int PUFFS_PER_EMITTER = 64;
    private static final float EMISSION_STEP = .0125f;
    private static final float SMOKE_LIFE = .7f;
    private static final int MAX_QUADS = MAX_EMITTERS * (PUFFS_PER_EMITTER + 1);
    private final Map<String, Jet> jets = new LinkedHashMap<>();
    private final List<Puff> sortedSmoke = new ArrayList<>();
    private final Vector3 right = new Vector3(), across = new Vector3(), along = new Vector3();
    private final GpuEffectBatch batch = new GpuEffectBatch(MAX_QUADS);

    private static final class Puff {
        final Vector3 origin, velocity;
        final Vector3 center = new Vector3();
        final float birth, width;
        float radius, alpha, depth;

        Puff(Vector3 origin, Vector3 velocity, float birth, float width) {
            this.origin = origin;
            this.velocity = velocity;
            this.birth = birth;
            this.width = width;
        }
    }

    private static final class Jet {
        final ArrayDeque<Puff> smoke = new ArrayDeque<>();
        final Vector3 position = new Vector3(), previous = new Vector3(), direction = new Vector3();
        final int seed;
        long sequence = -1;
        float time, previousTime = -1, width;
        int tick;
        boolean seen;
        UnitMotion.JumpJets power;

        Jet(int seed) {
            this.seed = seed;
        }

        void update(Vector3 nozzle, Vector3 exhaust, UnitMotion.Sample motion, float nozzleWidth) {
            power = motion.jets();
            time = power.seconds();
            position.set(nozzle);
            direction.set(exhaust);
            width = nozzleWidth;
            if (sequence != power.sequence() || time < previousTime) {
                smoke.clear();
                previousTime = -1;
                sequence = power.sequence();
            }
            if (previousTime < 0) {
                // Newly revealed units never invent a trail through an unobserved portion of the path.
                previousTime = time;
                previous.set(position);
                tick = (int) Math.ceil(time / EMISSION_STEP);
            }
            smoke.removeIf(puff -> time - puff.birth >= SMOKE_LIFE);
            // Carry downward nozzle motion into the plume so descent does not overtake fresh exhaust.
            float carriedSpeed = time > previousTime
                  ? Math.max(0, (position.dot(direction) - previous.dot(direction)) / (time - previousTime)) : 0;
            while (tick * EMISSION_STEP <= time + .00001f) {
                float birth = tick * EMISSION_STEP;
                float strength = power.smoke(birth);
                int random = seed + tick++ * 7919;
                if (noise(random) < strength && time - birth < SMOKE_LIFE) {
                    float fraction = time == previousTime ? 1 : MathUtils.clamp((birth - previousTime) / (time - previousTime), 0, 1);
                    var origin = new Vector3(previous).lerp(position, fraction);
                    var velocity = new Vector3(noise(random + 1) - .5f, noise(random + 2) - .5f, .25f)
                          .scl(width * 3).mulAdd(direction, width * 20 + carriedSpeed);
                    if (smoke.size() == PUFFS_PER_EMITTER) {
                        smoke.removeFirst();
                    }
                    smoke.addLast(new Puff(origin, velocity, birth, width * (.85f + .3f * noise(random + 3))));
                }
            }
            previous.set(position);
            previousTime = time;
            seen = true;
        }
    }

    void beginFrame() {
        jets.values().forEach(jet -> jet.seen = false);
    }

    /** Call after bone animation, placement and hover. No sensor-contact or absent body is a source of effects. */
    void update(String key, GpuUnitModel model, ModelInstance instance, BoardScene.Unit unit, UnitMotion.Sample motion) {
        if (model.meeple()) {
            if (!unit.sensorContact() && motion.jets() != null) {
                var bounds = UnitBounds.local(instance);
                var scale = UnitAttachments.scale(instance.transform);
                var direction = new Vector3(0, 0, -1).rot(instance.transform).nor();
                for (int side = -1; side <= 1; side += 2) {
                    emit(key + "/meeple/" + side, MeepleVisual.nozzle(instance, side), direction, motion,
                          Math.max(.6f, Math.min(bounds.getWidth() * scale.x, bounds.getHeight() * scale.y) * .035f));
                }
            }
            return;
        }
        if (unit.sensorContact() || unit.model().state() == null || motion.jets() == null && motion.group() == null) {
            return;
        }
        for (var rig : model.rigs()) {
            var individual = motion.member(unit.id(), rig.container());
            Node container = rig.container() == null ? null : instance.getNode(rig.container());
            var nodes = container == null ? instance.nodes : container.getChildren();
            for (var emitter : rig.emitters()) {
                if ("exhaust".equals(emitter.role())) {
                    emit(key + "/body/" + rig.container() + "/" + emitter.id(), instance,
                          GpuUnitInstance.find(nodes, emitter.node()), emitter, individual, rig.trooper() ? .8f : 1.8f);
                }
            }
        }
        for (var binding : model.equipment()) {
            if (!binding.intact(unit.model())) {
                continue;
            }
            for (var emitter : binding.emitters()) {
                if ("exhaust".equals(emitter.role())) {
                    emit(key + "/" + binding.node() + "/" + emitter.id(), instance,
                          instance.getNode(emitter.node()), emitter, motion, 1.8f);
                }
            }
        }
    }

    private void emit(String key, ModelInstance instance, Node node, UnitModelDescriptor.Emitter emitter,
          UnitMotion.Sample motion, float width) {
        if (node == null || motion.jets() == null || !UnitModelAttachment.visible(node)) {
            return;
        }
        var nozzle = new Vector3();
        var exhaust = new Vector3();
        UnitModelAttachment.emitter(instance, node, emitter, nozzle, exhaust);
        emit(key, nozzle, exhaust, motion, width * node.globalTransform.getScaleX() * instance.transform.getScaleX());
    }

    private void emit(String key, Vector3 nozzle, Vector3 exhaust, UnitMotion.Sample motion, float width) {
        Jet jet = jets.get(key);
        if (jet == null) {
            if (jets.size() == MAX_EMITTERS) {
                return;
            }
            jet = new Jet(key.hashCode());
            jets.put(key, jet);
        }
        jet.update(nozzle, exhaust, motion, width);
    }

    void endFrame() {
        // Landing, skip, casualties, board changes and loss of visibility leave no detached/ghost flames or smoke.
        jets.values().removeIf(jet -> !jet.seen);
        sortedSmoke.clear();
    }

    int emitterCount() {
        return jets.size();
    }

    int smokeCount() {
        return jets.values().stream().mapToInt(jet -> jet.smoke.size()).sum();
    }

    void clear() {
        jets.clear();
        sortedSmoke.clear();
    }

    void setSmokeLight(Color light) { batch.setSmokeLight(light); }

    void render(Camera camera) {
        int smoke = collect(camera);
        if (batch.size() > 0) {
            batch.render(camera, smoke);
        }
    }

    /**
     * Queues the smoke, back to front, then the flames; the Vulkan board draws the queue ({@link #vertices}) in its
     * own effects pass, the smoke blended and the flames added.
     *
     * @return how many of the queued quads are smoke
     */
    int collect(Camera camera) {
        batch.begin();
        if (jets.isEmpty()) {
            return 0;
        }
        right.set(camera.direction).crs(camera.up).nor();
        sortedSmoke.clear();
        for (Jet jet : jets.values()) {
            for (Puff puff : jet.smoke) {
                float age = jet.time - puff.birth, remaining = 1 - age / SMOKE_LIFE;
                puff.center.set(puff.origin).mulAdd(puff.velocity, age);
                puff.radius = puff.width * (.5f + age * 8);
                // Jump power already controls emission density; emitted smoke fades only with its own age.
                puff.alpha = .5f * remaining * remaining;
                puff.depth = puff.center.dot(camera.direction);
                sortedSmoke.add(puff);
            }
        }
        sortedSmoke.sort(Comparator.comparingDouble((Puff puff) -> puff.depth).reversed());
        for (Puff puff : sortedSmoke) {
            across.set(right).scl(puff.radius);
            along.set(camera.up).scl(puff.radius);
            batch.quad(puff.center, across, along, -1, 0, puff.alpha);
        }
        int smokeCount = batch.size();
        for (Jet jet : jets.values()) {
            across.set(jet.direction).crs(camera.direction);
            if (across.isZero(.001f)) {
                across.set(right);
            }
            across.nor().scl(jet.width * 1.5f);
            float flicker = .94f + .06f * MathUtils.sin(jet.time * 89 + (jet.seed & 1023) * .017f);
            along.set(jet.direction).scl(jet.width * 10 * jet.power.flame() * flicker);
            batch.quad(jet.position, across, along, 0, 1, jet.power.flame());
        }
        return smokeCount;
    }

    /** The quads {@link #collect} queued, borrowed until it next runs. */
    float[] vertices() { return batch.vertices(); }

    int quads() { return batch.size(); }

    private static float noise(int value) {
        value ^= value >>> 16;
        value *= 0x45d9f3b;
        value ^= value >>> 16;
        return (value & 0xFFFFFF) / 16777216f;
    }

    /** Links its program now (GpuBattleView's warm-up), not at the first jump in play. */
    void prepare() { batch.prepare(); }

    @Override
    public void dispose() {
        clear();
        batch.dispose();
    }
}
