/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.Disposable;

/** Cosmetic water and steam from the installed geyser assets. The server alone changes eruption state. */
final class GpuGeysers implements Disposable {
    static final String GEYSERS = "scenery/geysers/";
    private static final int CAPACITY = 4096;
    private static final int MAX_PER_SOURCE = 96;
    private static final float DROP_DRIFT = 6;
    private static final float STREAK_SECONDS = .035f;
    private final GpuEffectBatch spray = new GpuEffectBatch(CAPACITY, "geyser-spray");
    private final List<Emitter> visible = new ArrayList<>();
    private final Vector3 point = new Vector3(), end = new Vector3(), width = new Vector3(), length = new Vector3();

    private final Vector2 travel = new Vector2(), tip = new Vector2();

    /** Chunk-owned positions, replaced atomically with the scenery that owns them. */
    record Emitter(Vector3 origin, float scale, float phase, boolean active, boolean magma) { }

    /**
     * A geyser asset's emitter at its vent, {@code vent} model units up ({@link #vent}). Each geyser comes in two looks,
     * {@code <state>} and {@code <state>-b} ({@link BoardFeatures#geyserLook}).
     */
    static Emitter emitter(String asset, Matrix4 transform, float vent) {
        if (!asset.startsWith(GEYSERS)) { return null; }
        String state = asset.substring(GEYSERS.length()).replaceFirst("-b$", "");
        if (!state.equals("water-dormant") && !state.equals("water-erupting") && !state.equals("magma")) { return null; }
        boolean magma = state.equals("magma");
        Vector3 origin = new Vector3(0, 0, vent).mul(transform);
        float scale = transform.getScale(new Vector3()).x;
        return new Emitter(origin, scale, noise(origin.x * .17f + origin.y * .31f), state.endsWith("-erupting"), magma);
    }

    /** The top of a geyser model's water or lava, where it vents: the steam and the eruption start there. */
    static float vent(Model model) {
        for (MeshPart part : model.meshParts) {
            if (part.id.equals("geyser-water") || part.id.equals("geyser-lava")) {
                return part.mesh.calculateBoundingBox(new BoundingBox(), part.offset, part.size).max.z;
            }
        }
        return 0;
    }

    void begin() { visible.clear(); }

    void add(List<Emitter> sources, Camera camera) {
        for (Emitter source : sources) {
            point.set(source.origin()).add(0, 0, source.active() ? 17 * source.scale() : 3 * source.scale());
            if (camera.frustum.sphereInFrustum(point, (source.active() ? 26 : 14) * source.scale())
                  && source.scale() * BoardCamera.pixelsPerUnit(camera, point) > .18f) { visible.add(source); }
        }
    }

    /** A droplet sampled from launch to return. Changing cameras cannot restart or move its trajectory. */
    void droplet(Emitter source, int index, float seconds, float gravity, BoardWind.Trail wind, Vector3 head,
          Vector3 tail) {
        float seed = index * 2.399963f + source.phase() * 31;
        float gravityScale = Math.max(.05f, gravity / BoardAtmosphere.STANDARD_GRAVITY);
        float g = gravityScale * 32 * source.scale();
        float height = (20 + 14 * noise(seed + 3)) * source.scale();
        float vertical = (float) Math.sqrt(2 * g * height), life = 2 * vertical / g;
        float t = phase(seconds / life + noise(seed)) * life;
        float spread = (1.0f + 2.3f * noise(seed + 8)) * source.scale() * (float) Math.sqrt(gravityScale);
        float vx = MathUtils.cos(seed) * spread, vy = MathUtils.sin(seed) * spread;
        // The quadratic response to a steady wind is unchanged. Both endpoints share one launch time.
        float drag = DROP_DRIFT * source.scale() / (life * life);
        wind.travel(t, travel);
        head.set(source.origin()).add(t * (vx + travel.x * drag), t * (vy + travel.y * drag),
              Math.max(0, vertical * t - .5f * g * t * t));
        t -= STREAK_SECONDS;
        if (t >= 0) {
            travel.sub(wind.travel(STREAK_SECONDS, tip));
            tail.set(source.origin()).add(t * (vx + travel.x * drag), t * (vy + travel.y * drag),
                  Math.max(0, vertical * t - .5f * g * t * t));
        }
        // Keep a short head at launch and cap fast streaks under high gravity.
        if (t < 0 || head.dst2(tail) > 9 * source.scale() * source.scale()) {
            tail.set(head).add(0, 0, .4f * source.scale());
        }
    }

    void render(Camera camera, float seconds, float gravity, BoardWind.Trail wind, Color light) {
        spray.setSmokeLight(light);
        collect(camera, seconds, gravity, wind);
        spray.render(camera, spray.size());
    }

    /** Both backends consume the same culled, depth-sorted geometry. No graphics context is needed here. */
    GpuEffectBatch collect(Camera camera, float seconds, float gravity, BoardWind.Trail wind) {
        spray.begin();
        if (visible.isEmpty()) { return spray; }
        // Time from the vent to the jet's nominal apex, using the droplets' gravity and 25-unit rise.
        float rise = (float) Math.sqrt(50 / (32 * Math.max(.05f, gravity / BoardAtmosphere.STANDARD_GRAVITY)));
        visible.sort(Comparator.comparingDouble((Emitter e) -> e.origin().dot(camera.direction)).reversed());
        // Keep nearby vents at the fixed budget, then draw those back to front.
        for (int n = Math.max(0, visible.size() - CAPACITY / MAX_PER_SOURCE); n < visible.size(); n++) {
            Emitter source = visible.get(n);
            float scale = source.scale(), seed = source.phase() * 31;
            float detail = MathUtils.clamp(scale * BoardCamera.pixelsPerUnit(camera, source.origin()) / 2, .25f, 1);
            if (!source.magma()) {
                point.set(source.origin()).add(0, 0, .045f * scale);
                width.set(6.7f * scale, 0, 0); length.set(0, 6.7f * scale, 0);
                spray.quad(point, width, length, -1, 400 + phase(seconds / 8 + seed), .46f);
            }
            float tipSpeed = .25f * DROP_DRIFT * scale / rise;
            int wisps = source.active() ? 20 : 8;
            for (int i = 0; i < wisps; i++) {
                float angle = seed + i * 2.399963f;
                float life = 3.5f + noise(angle) * 2;
                float age = phase(seconds / life + noise(angle + 5));
                float top = source.active() && i >= 8 ? 21 : 0;
                float drift = (1 + age * 4) * scale;
                wind.travel(age * life, travel);
                if (top > 0) {
                    // Steam left the jet where its tip was at birth. The plume keeps this offset as it drifts.
                    wind.travel(age * life + rise, tip).sub(travel).scl(tipSpeed);
                }
                travel.scl(8 * scale / life);
                if (top > 0) { travel.add(tip); }
                point.set(source.origin()).add(MathUtils.cos(angle) * drift + travel.x,
                      MathUtils.sin(angle) * drift + travel.y,
                      (top + age * (source.active() ? 10 : 6)) * scale);
                float alpha = MathUtils.sin(age * MathUtils.PI);
                spray.billboard(camera, point, (2 + age * (top > 0 ? 5 : 3)) * scale,
                      200 + i + age, alpha * alpha * (source.active() ? .25f : .11f) * detail);
            }
            if (!source.active() || gravity <= 0) { continue; }
            wind.travel(rise, tip).scl(tipSpeed);
            // Several narrow, overlapping aerated ribbons form the continuous jet.
            // Fine turbulence is shaded within them, without an opaque mesh column.
            for (int i = 0; i < 3; i++) {
                float angle = seed + i * 2.399963f;
                point.set(source.origin()).add(MathUtils.cos(angle) * .45f * scale, MathUtils.sin(angle) * .45f * scale, 0);
                end.set(point).add(MathUtils.sin(seconds * 1.3f + angle) * 1.1f * scale + tip.x,
                      MathUtils.cos(seconds * 1.1f + angle) * .8f * scale + tip.y,
                      (25 + 2 * MathUtils.sin(seconds * 1.7f + angle)) * scale);
                spray.ribbon(camera, point, end, (1.15f + i * .32f) * scale,
                      100 + i + phase(seconds / 3 + source.phase()), .73f);
            }
            int drops = Math.max(12, Math.round(40 * detail));
            for (int i = 0; i < drops; i++) {
                droplet(source, i, seconds, gravity, wind, point, end);
                float size = (.12f + .15f * noise(i + seed)) * scale;
                spray.ribbon(camera, end, point, size, 300 + i, .58f * detail);
            }
            for (int i = 0; i < 4; i++) {
                float age = phase(seconds * .8f + i * .25f + source.phase());
                float radius = (1 + age * 5.8f) * scale;
                point.set(source.origin()).add(0, 0, .055f * scale);
                width.set(radius, 0, 0); length.set(0, radius, 0);
                spray.quad(point, width, length, -1, age, (1 - age) * .24f);
            }
        }
        return spray;
    }

    int particles() { return spray.size(); }

    private static float phase(float value) { return value - (float) Math.floor(value); }
    private static float noise(float value) { return phase(MathUtils.sin(value * 12.9898f) * 437.585f); }

    @Override
    public void dispose() { spray.dispose(); visible.clear(); }

    /** Links its program now (GpuTerrain.prepareEffects), not when a geyser first comes into view. */
    void prepare() { spray.prepare(); }
}
