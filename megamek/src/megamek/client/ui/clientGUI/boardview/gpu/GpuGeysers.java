/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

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

/** Water, steam and molten spatter. The server alone changes the state of a geyser. */
final class GpuGeysers implements Disposable {
    static final String GEYSERS = "scenery/geysers/";
    private static final int CAPACITY = 4096;
    private static final int MAX_PER_SOURCE = 96;
    private static final float DROP_DRIFT = 6;
    private static final float STREAK_SECONDS = .035f;
    private final GpuEffectBatch spray = new GpuEffectBatch(CAPACITY, "geyser-spray");
    private final List<Emitter> visible = new ArrayList<>();
    private final Vector3 point = new Vector3(), end = new Vector3(), width = new Vector3(), length = new Vector3();
    private final Vector3 impact = new Vector3(), normal = new Vector3();
    private final Map<Emitter, List<BoardSurface.Face>> rocks = new IdentityHashMap<>();

    private final Vector2 travel = new Vector2(), tip = new Vector2();

    /** Landings retain the incoming direction and free-fall height. A model vents vertically and gives off steam. */
    record Emitter(Vector3 origin, float scale, float phase, boolean active, boolean magma, Vector3 inlet,
          GpuWaterfall.Landing[] landings) {
        boolean falling() { return landings != null; }
    }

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
        return new Emitter(origin, scale, noise(origin.x * .17f + origin.y * .31f), state.endsWith("-erupting"), magma,
              null, null);
    }

    /** Bind impacts to the liquid mesh once per terrain build. Level reaches and cooled crust have none. */
    static void addLava(List<Emitter> sources, BoardScene scene, BoardSurface surface) {
        var tile = surface.tile;
        if (!tile.liquid().molten() || tile.frozen()) { return; }
        var at = tile.coords();
        float seed = at.getX() * 1.73f + at.getY() * 5.59f;
        for (var drop : surface.waterfalls) {
            float height = BoardGeometry.waterZ(tile) - drop.lowA();
            float[] across = GpuWaterfall.across(surface, drop);
            for (var stream : GpuWaterfall.streams(surface, drop)) {
                var columns = stream.columns();
                var path = columns[columns.length / 2];
                Vector3 origin = path[path.length - 1];
                float phase = noise(seed + drop.edge() + 9 * stream.first());
                float span = columns[0][1].dst(columns[columns.length - 1][1]);
                float scale = Math.min(Math.min(BoardRelief.metres(.56f), .043f * height),
                      BoardRelief.metres(.25f) + .068f * span);
                sources.add(new Emitter(origin, scale, phase, false, true, path[1], stream.landings(across)));
            }
        }
        // A graded sheet has no separate curtain. Sample its foot on the receiving tile.
        for (int d = 0; d < 6; d++) {
            var upper = scene.tile(at.translated(d));
            if (!BoardSurface.waterSlope(tile, upper) || upper.elevation() <= tile.elevation()) { continue; }
            float phase = noise(seed + d + 17);
            var origin = BoardGeometry.center(at, 0);
            var inlet = BoardGeometry.center(upper.coords(), 0);
            origin.lerp(inlet, .24f + .13f * phase);
            origin.z = BoardSurface.sampleHeight(surface.waterFaces, origin.x, origin.y, Float.NaN);
            if (!Float.isFinite(origin.z)) { continue; }
            inlet.z = origin.z;
            float scale = BoardRelief.metres(.08f * (upper.elevation() - tile.elevation()));
            sources.add(new Emitter(origin, scale, phase, false, true, inlet, null));
        }
    }

    static float reach(Emitter source) { return 14 * source.scale(); }

    /** Keep only exposed rock within a splash of the landing. No particle casts rays during play. */
    void catchSpatter(Emitter source, List<BoardSurface.Face> faces) {
        float range = reach(source);
        for (var face : faces) {
            if (face.finish() == BoardSurface.Finish.BED || face.finish() == BoardSurface.Finish.DRESSING
                  || face.finish() == BoardSurface.Finish.ICE || face.finish() == BoardSurface.Finish.DUG) { continue; }
            point.set(face.a()).add(face.b()).add(face.c()).scl(1f / 3);
            float height = point.z - source.origin().z;
            if (height < .3f * source.scale() || height > 6 * source.scale()
                  || point.dst2(source.origin()) > range * range) { continue; }
            rocks.computeIfAbsent(source, key -> new ArrayList<>()).add(face);
        }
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
            float radius = source.active() ? 26 * source.scale() : reach(source);
            point.set(source.origin()).add(0, 0, source.active() ? 17 * source.scale() : 3 * source.scale());
            if (source.falling()) {
                radius += .5f * point.dst(source.inlet());
                point.lerp(source.inlet(), .5f);
            }
            if (camera.frustum.sphereInFrustum(point, radius)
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

    void render(Camera camera, float seconds, float magmaSeconds, float gravity, BoardWind.Trail wind, Color light) {
        spray.setSmokeLight(light);
        collect(camera, seconds, magmaSeconds, gravity, wind);
        spray.render(camera, spray.size());
    }

    /** Both backends consume the same culled, depth-sorted geometry. No graphics context is needed here. */
    GpuEffectBatch collect(Camera camera, float seconds, float magmaSeconds, float gravity, BoardWind.Trail wind) {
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
            if (source.magma()) {
                if (gravity > 0) { spatter(camera, source, magmaSeconds, detail); }
                if (source.inlet() != null) { continue; }
            } else {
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

    /** New vapour rises along the hot margin. Each cloud keeps the wind it encountered since emission. */
    void steam(Camera camera, List<Vector3> contacts, float seconds, float density, BoardWind.Trail wind) {
        if (density <= 0 || contacts.isEmpty()) { return; }
        float metre = BoardRelief.metres(1);
        for (int n = 0; n < contacts.size(); n++) {
            Vector3 origin = contacts.get(n);
            if (!camera.frustum.sphereInFrustum(origin, 26 * metre)) { continue; }
            float pixels = metre * BoardCamera.pixelsPerUnit(camera, origin);
            float detail = BoardRelief.smooth(pixels / 1.8f);
            if (detail <= .01f) { continue; }
            float seed = origin.x * .61f - origin.y * 1.91f;
            for (int i = 0; i < 7; i++) {
                float angle = seed + i * 2.399963f;
                float life = 2.4f + 2.1f * noise(angle);
                float age = phase(seconds / life + noise(angle + 4));
                float height = age * life * (1.9f + noise(angle + 6));
                float spread = .31f + age * (1 + noise(angle + 9));
                wind.travel(age * life, travel).scl(3.5f * (.42f + .58f * age));
                point.set(origin).add((travel.x + MathUtils.cos(angle) * spread) * metre,
                      (travel.y + MathUtils.sin(angle) * spread) * metre, (.32f + height) * metre);
                float radius = (.63f + .32f * height + age * 1.25f) * metre;
                float alpha = BoardRelief.smooth(age * 8) * BoardRelief.smooth((1 - age) * 1.32f);
                spray.billboard(camera, point, radius, 220 + (int) (75 * noise(angle + 3)) + age,
                      .39f * alpha * detail * density * (.68f + .32f * noise(angle + 8)));
            }
        }
    }

    /** A short sheet of melt stretches, tears, then falls back in heavier clots and fine beads.
     * The board's magma clock already includes gravity. Sample both ends of each strand on the same arc. */
    private void spatter(Camera camera, Emitter source, float seconds, float detail) {
        float scale = source.scale();
        float g = BoardRelief.metres(BoardAtmosphere.STANDARD_GRAVITY);
        float rise = (float) Math.sqrt(22 * scale / g);
        boolean falling = source.falling();
        float seed = 0, elapsed = 0, speed = 0;
        if (!falling) {
            float period = rise * (3.1f + 1.25f * source.phase());
            float cycle = seconds / period + source.phase();
            seed = (float) Math.floor(cycle) * 3.79f + source.phase() * 51;
            elapsed = phase(cycle) * period - noise(seed + 18) * .45f * rise;
            if (elapsed <= 0 || elapsed >= 2.55f * rise) { return; }
            speed = g * rise * (.68f + .32f * noise(seed + 1));
        }
        travel.setZero();
        if (source.inlet() != null) {
            travel.set(source.origin().x - source.inlet().x, source.origin().y - source.inlet().y)
                  .nor().scl(falling ? .27f : .18f);
        }
        int fans = Math.round(5 + 7 * detail);
        int clots = falling ? fans : 0;
        int strands = fans + clots;
        // Each strand also emits a bead. Falling clots share the same fixed budget.
        int fragments = Math.min(Math.round(12 + 47 * detail), MAX_PER_SOURCE - 2 * strands - clots);
        if (falling) {
            fallingClots(camera, source, seconds, g, clots);
            var banks = rocks.get(source);
            if (banks != null) {
                // Reserve part of the fine spray budget for clots heavy enough to stick.
                int count = Math.round(4 + 6 * detail);
                fragments -= count;
                deposits(camera, source, banks, seconds, g, rise, count);
            }
        }
        for (int i = 0; i < strands + fragments; i++) {
            boolean sheet = i < strands;
            int id = sheet ? i : (falling ? 24 : 12) + i - strands;
            Vector3 origin = source.origin();
            float strength = 1;
            float angle, t, vz, launch;
            if (falling) {
                // Stagger launch opportunities across the entire landing. Sample at birth, so a split
                // cuts off new spray without moving the clots already airborne. A weak hit lands early.
                float channel = source.phase() * 31 + id * 2.399963f;
                // Heavy tongues break close to the pool. Smaller beads can clear the fan.
                float hop = rise * (sheet ? .54f + .90f * noise(channel) : .78f + 1.02f * noise(channel));
                float offset = noise(channel + 11);
                float cycle = (float) Math.floor(seconds / hop + offset);
                float birth = (cycle - offset) * hop;
                angle = channel + cycle * 2.399963f;
                float along = phase(id * .618034f + .23f * noise(angle + 3) + source.phase());
                strength = GpuWaterfall.Landing.sample(source.landings(), along, birth, impact);
                if (strength <= 0) { continue; }
                t = seconds - birth;
                vz = .5f * g * hop * (.25f + .75f * strength);
                launch = g * rise * (.24f + (sheet ? .58f : .68f) * strength);
                origin = impact;
            } else {
                angle = seed + id * 2.399963f;
                t = elapsed - .53f * rise * noise(angle + 5);
                vz = speed * (.47f + .53f * noise(angle + 7));
                launch = speed;
            }
            float age = t * g / (2 * vz);
            if (age <= 0 || age >= 1) { continue; }
            float scatter = (.06f + (falling ? .41f : sheet ? .14f : .27f) * noise(angle + 9)) * launch;
            float vx = launch * travel.x + MathUtils.cos(angle) * scatter;
            float vy = launch * travel.y + MathUtils.sin(angle) * scatter;
            point.set(origin).add(vx * t, vy * t, (vz - .5f * g * t) * t);
            float alpha = Math.min(1, Math.min(age * 16, (1 - age) * 9));
            float size = scale * (.26f + .74f * noise(angle + 2));
            if (falling) {
                size *= .37f + .75f * strength;
                alpha *= .32f + .68f * strength;
            }
            if (sheet) {
                float start = Math.max(0, t - (falling ? .36f : .72f) * rise);
                end.set(origin).add(vx * start, vy * start, (vz - .5f * g * start) * start);
                float intact = 1 - BoardRelief.smooth((age - (falling ? .23f : .31f)) / .32f);
                spray.ribbon(camera, end, point, size * (falling ? 1.22f : 1.65f), 500 + id + age, alpha * intact);
            }
            spray.billboard(camera, point, size * (sheet ? 1.55f : .87f), 600 + id + age, alpha);
        }
    }

    /** An overpressured pocket tears the cap into a few short sheets and a spray of incandescent beads. */
    void burst(Camera camera, Vector3 p, float driftX, float driftY, float size, float age, float phase) {
        float metre = BoardRelief.metres(1);
        if (!camera.frustum.sphereInFrustum(p, 8 * metre)) { return; }
        float pixels = metre * BoardCamera.pixelsPerUnit(camera, p);
        float visible = BoardRelief.smooth((pixels - 1.3f) / 2);
        if (visible <= 0) { return; }
        float budget = Math.min(30, 5 + pixels * 2);
        float g = BoardAtmosphere.STANDARD_GRAVITY * metre;
        for (int i = 0; i < budget; i++) {
            float angle = phase * 51 + 2.399963f * i;
            float radius = metre * size * (.21f + .51f * noise(angle + 1));
            // The middle tears first. Pieces from the rim lift off lower and a little later.
            float rim = noise(angle + 5);
            float distance = metre * size * 1.74f * rim;
            float x = p.x + distance * MathUtils.cos(angle);
            float y = p.y + distance * MathUtils.sin(angle);
            float t = age - .14f * rim - .095f * noise(angle + 3);
            if (t <= 0) { continue; }
            float z = metre * size * (.9f + .39f * noise(angle + 7) - .58f * rim);
            float vertical = metre * size * (3.5f + 6.5f * noise(angle) - 1.6f * rim);
            float life = (vertical + (float) Math.sqrt(vertical * vertical + 2 * g * z)) / g;
            if (t >= life) { continue; }
            float speed = metre * (1.1f + 3.1f * noise(angle + 9));
            float vx = MathUtils.cos(angle) * speed + driftX;
            float vy = MathUtils.sin(angle) * speed + driftY;
            float f = t / life;
            float alpha = visible * Math.min(budget - i, Math.min(1, Math.min(f * 21, (1 - f) * 12)));
            point.set(x + vx * t, y + vy * t, p.z + z + (vertical - .5f * g * t) * t);
            if (i < 7 && f < .59f) {
                float tail = Math.max(0, t - .28f);
                end.set(x + vx * tail, y + vy * tail, p.z + z + (vertical - .5f * g * tail) * tail);
                spray.ribbon(camera, end, point, radius * 1.15f, 500 + i + f,
                      alpha * (1 - BoardRelief.smooth((f - .24f) / .35f)));
            }
            spray.billboard(camera, point, radius, 600 + i + f, alpha);
        }
    }

    /** The same parcel leaves the arriving stream, lands and cools in place. Derive its entire life from
     * the launch clock so pausing, seeking and returning to the fall never restart its cooling. */
    private void deposits(Camera camera, Emitter source, List<BoardSurface.Face> banks, float seconds, float g,
          float rise, int count) {
        for (int i = 0; i < count; i++) {
            float seed = 49 * source.phase() + i * 3.73f;
            float period = rise * (4.3f + 1.8f * noise(seed));
            float offset = noise(seed + 11);
            float cycle = (float) Math.floor(seconds / period + offset);
            float birth = (cycle - offset) * period;
            seed += cycle * 2.399963f;
            float strength = GpuWaterfall.Landing.sample(source.landings(), noise(seed + 2), birth, impact);
            if (strength <= 0) { continue; }
            var face = banks.get((int) (noise(seed + 4) * banks.size()));
            width.set(face.b()).sub(face.a());
            length.set(face.c()).sub(face.a());
            normal.set(width).crs(length).nor();
            // Stay inside this triangle. A hot clot cannot land on a submerged or unreachable ledge.
            end.set(face.a()).mulAdd(width, .18f + .29f * noise(seed + 5))
                  .mulAdd(length, .18f + .29f * noise(seed + 6));
            float distance = end.dst(impact);
            float height = end.z - impact.z;
            if (height < .24f * source.scale() || height > (2 + 5 * strength) * source.scale()
                  || distance > reach(source) * (.42f + .58f * strength)) { continue; }
            // Face winding varies. Lift off a shelf vertically and off a wall towards the splash.
            if (Math.abs(normal.z) > .72f ? normal.z < 0 : normal.dot(impact) < normal.dot(end)) { normal.scl(-1); }
            end.mulAdd(normal, BoardDecals.paintLift());
            float flight = rise * (.88f + .39f * noise(seed + 9));
            float t = seconds - birth;
            float size = source.scale() * (.42f + .35f * noise(seed + 7)) * (.57f + .53f * strength);
            if (t < flight) {
                point.set(impact).lerp(end, t / flight);
                point.z += .5f * g * t * (flight - t);
                spray.billboard(camera, point, 1.82f * size, 664 + i + .57f * t / flight,
                      BoardRelief.smooth(12 * t / flight));
            } else {
                float age = (t - flight) / (period - flight);
                float spread = size * (.6f + .64f * BoardRelief.smooth(age * 17));
                width.nor().scl(spread);
                length.set(normal).crs(width).scl(.81f);
                spray.quad(end, width, length, -1, 700 + i + age, BoardRelief.smooth((1 - age) * 4));
            }
        }
    }

    /** Torn fragments follow the same throw as the stream with a little lateral scatter. Each falls
     * through the full drop under gravity, leaving a longer glowing tail as it gathers speed. */
    private void fallingClots(Camera camera, Emitter source, float seconds, float g, int count) {
        Vector3 lip = source.inlet(), foot = source.origin();
        float height = lip.z - foot.z;
        float flight = (float) Math.sqrt(2 * height / g);
        for (int i = 0; i < count; i++) {
            float seed = 31 * source.phase() + i * 2.399963f;
            float cycle = seconds / flight + noise(seed);
            float age = phase(cycle);
            seed += (float) Math.floor(cycle) * 3.73f;
            float size = source.scale() * (.17f + .52f * noise(seed + 1));
            float span = source.scale() * (1.4f + 4.6f * noise(seed + 5));
            float x = foot.x - lip.x + MathUtils.cos(seed) * span;
            float y = foot.y - lip.y + MathUtils.sin(seed) * span;
            float tail = Math.max(0, age - (.009f + .022f * noise(seed + 8)));
            point.set(lip).add(x * age, y * age, -height * age * age);
            end.set(lip).add(x * tail, y * tail, -height * tail * tail);
            float alpha = BoardRelief.smooth((age - .12f) / .23f) * BoardRelief.smooth((1 - age) / .07f);
            spray.ribbon(camera, end, point, size, 585 + i + .43f * age, alpha);
        }
    }

    int particles() { return spray.size(); }

    private static float phase(float value) { return value - (float) Math.floor(value); }
    private static float noise(float value) { return phase(MathUtils.sin(value * 12.9898f) * 437.585f); }

    @Override
    public void dispose() { spray.dispose(); visible.clear(); rocks.clear(); }

    /** Links its program now (GpuTerrain.prepareEffects), not when a geyser first comes into view. */
    void prepare() { spray.prepare(); }
}
