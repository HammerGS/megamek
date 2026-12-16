/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;

/** Short-lived, sampled from posture playback. No particle state to advance, rewind or retire. */
final class VulkanSplashes {
    static final int MAX = 6;
    private static final float SECONDS = 3.6f;
    private static final int FINGERS = 32;
    final GpuEffectBatch spray = new GpuEffectBatch(MAX * FINGERS * 6);
    private final int[] ids = new int[MAX];
    private final float[] rings = new float[MAX * 12];
    private final Vector3 base = new Vector3(), tip = new Vector3(), drift = new Vector3();
    private final Map<Coords, BoardFlow.Current> currents;
    private Camera camera;
    private float rate;
    private int count;

    VulkanSplashes(Map<Coords, BoardFlow.Current> currents) { this.currents = currents; }

    void begin(Camera view, BoardAtmosphere.Settings settings, boolean enabled) {
        spray.begin();
        count = 0;
        camera = view;
        // Sample gravity-scaled seconds relative to normal presentation speed, including the settled pose.
        rate = enabled ? (float) (Math.sqrt(settings.gravity()) / UnitMotion.Speed.NORMAL.rate) : 0;
        settings.effects().windVector(drift);
        drift.scl(drift.z);
    }

    int count() { return count; }

    void pack(float[] parameters, int offset) {
        System.arraycopy(rings, 0, parameters, offset, count * 12);
    }

    void add(BoardScene scene, BoardScene.Unit unit, UnitMotion motion, GpuUnitModel model) {
        if (rate <= 0 || count == MAX) { return; }
        var hit = motion.waterImpact(scene, SECONDS / rate);
        if (hit == null) { return; }
        for (int i = 0; i < count; i++) {
            if (ids[i] == unit.id()) { return; }
        }
        var p = hit.position();
        float metre = BoardRelief.metres(1);
        float forwardX = MathUtils.sinDeg(hit.facing()), forwardY = MathUtils.cosDeg(hit.facing());
        // UnitAnimator settles the body beside its feet. Use its standing dimensions, independent
        // of the camera, so seeking past the impact gives the same centre as watching it topple.
        boolean articulated = model != null && !model.meeple();
        float body = articulated ? model.figureHeight() * model.horizontalScale(unit) : 0;
        float reach = Math.min(.55f * body, BoardGeometry.width() * .34f);
        p.add(forwardX * reach, forwardY * reach, 0);
        float heightMetres = articulated ? body / metre : GpuWaterfall.METRES_PER_LEVEL * unit.height();
        float size = Math.clamp(.42f + .057f * heightMetres + .13f * hit.drop(), .54f, 1.58f);
        impact(scene, unit.id(), unit.id() * 31 + (int) hit.sequence(), p, forwardX, forwardY,
              hit.age() * rate, size, SECONDS);
    }

    /** Exterior releases enter one suit at a time. Per-member timestamps belong to the attachment playback. */
    void suits(BoardScene scene, UnitAttachmentMotion release, ModelInstance pose) {
        if (rate <= 0) { return; }
        for (var entry : release.waterEntries(scene, pose).entrySet()) {
            if (count == MAX) { break; }
            var splash = entry.getValue();
            float age = (release.seconds - splash.start()) * rate;
            if (age >= UnitAttachmentMotion.SPLASH_SECONDS) { continue; }
            int id = release.event.before().id();
            int seed = id * 31 + entry.getKey().hashCode();
            float angle = BoardRelief.hash(seed, 11) * MathUtils.PI2;
            impact(scene, id, seed, splash.origin(), MathUtils.cos(angle), MathUtils.sin(angle), age, .32f,
                  UnitAttachmentMotion.SPLASH_SECONDS);
        }
    }

    void debris(BoardScene scene, MeepleCasualties.Casualty casualty) {
        var entry = casualty.waterEntry(scene);
        if (entry == null || rate <= 0 || count == MAX) { return; }
        float age = (casualty.seconds() - entry.start()) * rate;
        float size = Math.clamp(entry.radius() / BoardRelief.metres(6), .18f, .52f);
        float lifetime = .68f + size;
        if (age >= lifetime) { return; }
        int id = casualty.unit.id();
        float angle = BoardRelief.hash(id, 13) * MathUtils.PI2;
        impact(scene, id, id, entry.origin(), MathUtils.cos(angle), MathUtils.sin(angle), age, size, lifetime);
    }

    private void impact(BoardScene scene, int id, int seed, Vector3 p, float forwardX, float forwardY,
          float age, float size, float lifetime) {
        var pool = BoardGeometry.tile(scene, p.x, p.y);
        if (pool == null || !pool.liquid().present() || pool.frozen() || pool.liquid().molten()) { return; }

        float metre = BoardRelief.metres(1);
        float z = BoardGeometry.waterZ(pool);
        var flow = currents.getOrDefault(pool.coords(), BoardFlow.Current.STILL);
        float dx = -flow.u() * BoardGeometry.width() * age;
        float dy = flow.v() * BoardGeometry.height() * age;
        float extent = metre * Math.max(19, 21 * size) + Math.abs(dx) + Math.abs(dy);
        if (!camera.frustum.sphereInFrustum(p, extent)) { return; }
        // The pressure front outruns the entrained air. Drag both with the surface current.
        int at = count * 12;
        ids[count++] = id;
        rings[at] = p.x;
        rings[at + 1] = p.y;
        rings[at + 2] = z;
        rings[at + 3] = 1.1f * size + 6.6f * age / (float) Math.sqrt(1 + .65f * age);
        rings[at + 4] = forwardX;
        rings[at + 5] = forwardY;
        rings[at + 6] = .48f * size + .17f * age;
        rings[at + 7] = age;
        rings[at + 8] = dx;
        rings[at + 9] = dy;
        rings[at + 10] = Math.min(1, age * 14) * (1 - BoardRelief.smooth(age / lifetime));
        rings[at + 11] = size;
        if (age > 3.1f) { return; }
        crown(seed, GpuWaterShader.palette(pool.liquid()), p, z, age, size, forwardX, forwardY);
    }

    private void crown(int key, int palette, Vector3 p, float z, float age, float size, float forwardX, float forwardY) {
        float metre = BoardRelief.metres(1);
        float vertical = GpuWaterfall.verticalMetre();
        // A ragged crown spreads out from the footprint. Its fast tips tear free as droplets.
        // Longer bursts on the sides of the body keep a broadside entry from looking circular.
        for (int i = 0; i < FINGERS; i++) {
            float seed = BoardRelief.hash(key, i);
            float angle = (i + seed * .81f) * (MathUtils.PI2 / FINGERS);
            float x = MathUtils.cos(angle), y = MathUtils.sin(angle);
            float along = x * forwardX + y * forwardY;
            float t = age - .16f * seed - .065f * (1 + along);
            if (t <= 0) { continue; }
            float width = size * (.62f + .77f * BoardRelief.hash(i, key));
            float height = size * (1 - .54f * along * along) * (1.15f + 3.28f * BoardRelief.hash(key + 17, i));
            float speed = (float) Math.sqrt(2 * BoardAtmosphere.STANDARD_GRAVITY * height);
            float spread = (2.4f + 3.6f * seed) * size;
            float start = (1.12f + 1.68f * along * along) * size;
            float u = t * BoardAtmosphere.STANDARD_GRAVITY / (2 * speed);
            float tint = Color.toFloatBits(seed, Math.min(1, u), palette / 3f, 1);
            float reach = start + spread * t;
            float rise = (speed - .5f * BoardAtmosphere.STANDARD_GRAVITY * t) * t;
            if (u < 1) {
                float foot = start + spread * t * (.09f + .81f * u * u);
                base.set(p.x + metre * x * foot, p.y + metre * y * foot, z);
                tip.set(p.x + metre * x * reach, p.y + metre * y * reach, z + vertical * rise);
                spray.ribbon(camera, base, tip, metre * width * (.84f + .38f * u), 0,
                      Math.min(1, t * 13) * (1 - BoardRelief.smooth(u * u)), tint);
                spray.billboard(camera, tip, metre * width * (.33f + .45f * u), 1, .55f * (1 - u * u), tint);
            }
            // Mist loses momentum and peels downwind, while heavy drops follow short ballistic arcs.
            if ((i & 1) == 0 && t < 1.85f) {
                float haze = t / 1.85f;
                float edge = start + spread * t / (1 + t);
                float lift = height * t * (1.9f - .83f * t);
                tip.set(p.x + metre * (x * edge + drift.x * t * t * 1.9f),
                      p.y + metre * (y * edge + drift.y * t * t * 1.9f), z + vertical * lift);
                spray.billboard(camera, tip, metre * width * (.75f + 1.6f * haze), 2,
                      .16f * Math.min(1, t * 4) * (1 - BoardRelief.smooth(haze)), tint);
            }
            for (int j = 0; j < 3; j++) {
                float scatter = BoardRelief.hash(i * 3 + j, key + 1);
                float launch = speed * (.74f + .42f * scatter);
                float vz = launch - BoardAtmosphere.STANDARD_GRAVITY * t;
                if (vz < -launch) { continue; }
                float side = (scatter - .5f) * 3.4f;
                float outward = spread * (.74f + .52f * BoardRelief.hash(key + 47, i * 3 + j));
                float vx = outward * x - side * y, vy = outward * y + side * x;
                tip.set(p.x + metre * (x * start + vx * t), p.y + metre * (y * start + vy * t),
                      z + vertical * (launch + vz) * .5f * t);
                base.set(tip.x - metre * vx * .032f, tip.y - metre * vy * .032f, tip.z - vertical * vz * .032f);
                spray.ribbon(camera, base, tip, metre * (.025f + .043f * seed), 3,
                      .95f * Math.min(1, (launch + vz) * .8f), tint);
            }
        }
    }
}
