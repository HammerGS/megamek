/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNode;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;
import megamek.common.Configuration;
import megamek.common.ResolvedAttack;
import megamek.logging.MMLogger;

/**
 * Missile bodies and their smoke, all batched. A plain missile is four triangles; an Arrow IV round is drawn as the
 * real thing, 4 m long. Trails sample the same immutable flight curve.
 */
final class GpuMissileEffects implements Disposable {
    private static final MMLogger LOGGER = MMLogger.create(GpuMissileEffects.class);
    static final float LAUNCH_JITTER_SECONDS = .06f;
    static final int SMOKE_BUDGET = 7680;
    static final int SMOKE_PER_MISSILE = 20;
    static final float SMOKE_LIFE_SECONDS = .3f;
    private static final int MISSILES_PER_BATCH = 512;
    /** How much larger than its true size an Arrow IV round is drawn, so it reads at board zoom. */
    private static final float ARROW_IV_SCALE = 1.1f;
    /** An Arrow IV round's rocket plume, one entry per fire puff: its distance behind the tail in metres. */
    private static final float[] ROCKET_PLUME_OFFSETS = { .5f, 1.7f, 3.1f };
    /** Each plume puff's half size in metres. */
    private static final float[] ROCKET_PLUME_SIZES = { .45f, .7f, .85f };
    /** Each plume puff's age as fire, which sets its heat: young is white-hot, old is red. */
    private static final float[] ROCKET_PLUME_AGES = { .3f, .65f, .95f };
    /** Each plume puff's opacity. */
    private static final float[] ROCKET_PLUME_ALPHAS = { .8f, .6f, .4f };
    /** How often the plume's fire changes shape, in flickers per second. */
    private static final float ROCKET_FLICKER_PER_SECOND = 24;
    static final int STRIDE = 7;
    /** Arrow IV rounds a batch holds before it is drawn; a volley rarely has more than a few. */
    private static final int ARROW_IV_PER_BATCH = 32;
    private static final String MISSILE_MODEL = "models/effects/missile-body.glb";
    /** An Arrow IV round, authored in metres: 4 m long and twice its true thickness, so it reads at board zoom. */
    private static final String ARROW_IV_MODEL = "models/effects/arrow-iv.glb";

    /** Borrowed axes and origin in world space. A consumer must copy them before returning. */
    @FunctionalInterface
    interface Bodies {
        void add(Vector3 center, Vector3 side, Vector3 forward, Vector3 up, boolean arrowIV);
    }

    /**
     * One weapon's missiles in flight.
     *
     * @param openings for each missile, the share of its flight at which a cluster or minefield round opened in the
     *                 air, or {@code -1} for one that did not; its spent body flies on to the ground after that
     */
    record Launch(UnitAttack attack, Vector3[] origins, Vector3[] targets, int missiles, int hits, boolean indirect, int seed,
          ResolvedAttack.Shot profile, int intercepted, Vector3[] aims, UnitAttack.Contact[] contacts,
          float[] openings) {
        boolean hit(int missile) { return Math.floorMod(seed - missile, missiles) < hits; }
        boolean intercepted(int missile) {
            int rank = Math.floorMod(seed - missile, missiles);
            return rank >= hits && rank < hits + intercepted;
        }

        float endProgress(int missile) {
            return intercepted(missile) ? UnitAttack.interceptProgress(origins[missile % origins.length], targets[missile])
                  : contacts[missile] == null ? 1 : contacts[missile].progress();
        }

        float endSeconds(int missile) {
            return secondsAt(missile, endProgress(missile));
        }

        /** Whether the missile opened in the air, a cluster burst or a minefield dispenser. */
        boolean opened(int missile) { return openings[missile] >= 0; }

        /** The moment the missile opened in the air; only for one that {@link #opened} did. */
        float openingSeconds(int missile) {
            return secondsAt(missile, openings[missile]);
        }

        /**
         * How far the missile flies under power, trailing flame and smoke: to its opening, after which its spent
         * body falls on without either, or else to the end of its flight.
         */
        float poweredProgress(int missile) {
            return opened(missile) ? openings[missile] : endProgress(missile);
        }

        private float secondsAt(int missile, float progress) {
            float start = UnitAttack.ANTICIPATION_SECONDS + launchDelay(this, missile);
            return MathUtils.lerp(start, attack.roundContactSeconds(profile, 0), progress);
        }
    }

    static Launch capture(UnitAttack attack, Vector3[] origins, ModelInstance target, int missiles, int hits,
          boolean indirect, int seed) {
        return capture(attack, origins, target, missiles, hits, indirect, seed, attack.event.result().shot());
    }

    static Launch capture(UnitAttack attack, Vector3[] origins, ModelInstance target, int missiles, int hits,
          boolean indirect, int seed, ResolvedAttack.Shot profile) {
        return capture(attack, origins, target, missiles, hits, indirect, seed, profile,
              attack.interception() == null ? 0 : attack.interception().missiles());
    }

    static Launch capture(UnitAttack attack, Vector3[] origins, ModelInstance target, int missiles, int hits,
          boolean indirect, int seed, ResolvedAttack.Shot profile, int intercepted) {
        hits = MathUtils.clamp(hits, 0, missiles);
        var launch = new Launch(attack, origins, new Vector3[missiles], missiles, hits, indirect, seed, profile,
              MathUtils.clamp(intercepted, 0, missiles - hits), new Vector3[missiles], new UnitAttack.Contact[missiles],
              new float[missiles]);
        Arrays.fill(launch.openings, -1);
        int hitOrdinal = 0;
        float openingHeight = GpuArtilleryBlast.openingHeight(attack.event.result().equipmentName(), profile);
        for (int missile = 0; missile < missiles; missile++) {
            Vector3 origin = origins[missile % origins.length];
            // Observed artillery landings and counterfire retain their own targets rather than a body surface.
            launch.targets[missile] = launch.hit(missile) && !attack.defensive() && (profile == null || profile.impact() == null)
                  ? attack.hitEndpoint(target, origin, missile + seed, hitOrdinal++, launch.hits, new Vector3())
                  : attack.endpoint(target, origin, !launch.hit(missile) && !launch.intercepted(missile), missile + seed, new Vector3());
            launch.aims[missile] = launch.targets[missile].cpy();
            if (!launch.hit(missile) && !launch.intercepted(missile) && !attack.defensive()) {
                int index = missile;
                var contact = attack.landscapeContact(t -> position(launch, index, (float) t, new Vector3()), 32);
                launch.contacts[missile] = contact;
                if (contact != null) { launch.targets[missile] = contact.point(); }
            }
            if ((openingHeight > 0) && !launch.intercepted(missile)) {
                openInTheAir(launch, missile, openingHeight);
            }
        }
        return launch;
    }

    /**
     * Opens a cluster or minefield round where it comes down to its opening height, so its burst or dispenser opens
     * where the round is, not above a spot it has flown through. Its spent body falls on along its flight to the
     * ground and vanishes there. A round that strikes the landscape before it can open does not.
     */
    private static void openInTheAir(Launch launch, int missile, float height) {
        float progress = GpuArtilleryBlast.openingProgress(t -> position(launch, missile, (float) t, new Vector3()),
              launch.aims[missile], height);
        if (progress < 0) {
            LOGGER.debug("[ArtilleryBlast] missile {} never comes down from its opening height, it opens over its"
                  + " target", missile);
            return;
        }
        UnitAttack.Contact landscape = launch.contacts[missile];
        if ((landscape != null) && (landscape.progress() <= progress)) {
            LOGGER.debug("[ArtilleryBlast] missile {} strikes the landscape before it can open", missile);
            return;
        }
        launch.openings[missile] = progress;
        LOGGER.debug("[ArtilleryBlast] missile {} opens in the air {} of the way along its flight, at {}", missile,
              progress, openingPoint(launch, missile));
    }

    /** Whether the missile opened in the air, a cluster burst or minefield dispenser, before it landed. */
    static boolean openedInTheAir(Launch launch, int missile) {
        return launch.opened(missile);
    }

    /** Where the missile opened in the air; only for one that {@link Launch#opened} did. */
    static Vector3 openingPoint(Launch launch, int missile) {
        return position(launch, missile, launch.openings[missile], new Vector3());
    }
    private static final class Puff {
        final Vector3 center = new Vector3();
        float radius, alpha, depth;
    }

    private final List<Launch> launches = new ArrayList<>();
    private final GpuEffectBatch exhaust = new GpuEffectBatch(SMOKE_BUDGET + MISSILES_PER_BATCH * ROCKET_PLUME_AGES.length);
    private final Puff[] smoke = new Puff[SMOKE_BUDGET];
    private final Vector3 point = new Vector3(), direction = new Vector3(), side = new Vector3(), up = new Vector3();
    private final Vector3 right = new Vector3(), width = new Vector3(), length = new Vector3();
    private float[] vertices;
    private float[] body;
    /** The Arrow IV round, or empty when its model is missing, which draws the plain missile instead. */
    private float[] arrowIVBody;
    private final Bodies glBodies = this::missile;
    private Camera glCamera;
    private Mesh mesh;
    private GpuShaderManager.Shared shader;
    private int offset, smokeCount, missileCount;
    private final Vector3 plume = new Vector3(), plumeAcross = new Vector3();

    void begin() { launches.clear(); smokeCount = 0; missileCount = 0; exhaust.begin(); }
    void add(Launch launch) { launches.add(launch); }
    void setSmokeLight(Color light) { exhaust.setSmokeLight(light); }
    int missileCount() { return missileCount; }
    int smokeCount() { return smokeCount; }
    GpuEffectBatch exhaust() { return exhaust; }

    private static float launchDelay(Launch launch, int missile) {
        return Math.min(LAUNCH_JITTER_SECONDS, launch.attack.flightSeconds * .25f)
              * noise(launch.seed + missile * 7919);
    }

    static float progress(Launch launch, int missile, float time) {
        float start = UnitAttack.ANTICIPATION_SECONDS + launchDelay(launch, missile);
        return (time - start) / (launch.attack.roundContactSeconds(launch.profile, 0) - start);
    }

    /** Includes a small fan-out, then converges on the authorized hit or a shared safe miss area. */
    static Vector3 position(Launch launch, int missile, float progress, Vector3 result) {
        float t = MathUtils.clamp(progress, 0, 1);
        if (launch.contacts[missile] != null && t >= launch.endProgress(missile)) { return result.set(launch.targets[missile]); }
        Vector3 origin = launch.origins[missile % launch.origins.length];
        Vector3 target = launch.aims[missile];
        float dx = target.x - origin.x, dy = target.y - origin.y;
        float horizontal = Math.max(.001f, (float) Math.hypot(dx, dy));
        float fan = (noise(launch.seed + missile * 31) - .5f) * 9 * MathUtils.sin(t * MathUtils.PI) * (1 - t);
        UnitAttack.projectile(origin, target, t, launch.indirect, result);
        result.x += dy / horizontal * fan;
        result.y -= dx / horizontal * fan;
        result.z += MathUtils.sin(t * MathUtils.PI) * ((launch.indirect ? 0 : 2) + noise(missile + launch.seed) * 3);
        return result;
    }

    void render(Camera camera) {
        if (launches.isEmpty()) { return; }
        glCamera = camera;
        offset = 0;
        try {
            collect(camera, glBodies);
            flush();
        } finally {
            glCamera = null;
        }
        exhaust.render(camera, smokeCount);
    }

    /** Sample the bodies, trails and motors together, without requiring a GPU context. */
    void collect(Camera camera, Bodies bodies) {
        if (launches.isEmpty()) { return; }
        int total = launches.stream().mapToInt(Launch::missiles).sum();
        int perMissile = Math.max(1, Math.min(SMOKE_PER_MISSILE, SMOKE_BUDGET / Math.max(1, total)));
        int smokeStride = Math.max(1, (total + SMOKE_BUDGET - 1) / SMOKE_BUDGET);
        right.set(camera.direction).crs(camera.up).nor();
        smokeCount = 0;
        missileCount = 0;
        int ordinal = 0;
        for (var launch : launches) {
            float time = launch.attack.seconds;
            boolean arrowIV = firesArrowIV(launch);
            for (int missile = 0; missile < launch.missiles; missile++, ordinal++) {
                float t = progress(launch, missile, time);
                if (t >= 0 && t < launch.endProgress(missile)) {
                    position(launch, missile, t, point);
                    position(launch, missile, Math.min(1, t + .002f), direction).sub(point).nor();
                    side.set(direction).crs(Vector3.Z);
                    if (side.isZero(.001f)) { side.set(Vector3.X); }
                    side.nor();
                    up.set(side).crs(direction).nor();
                    bodies.add(point, side, direction, up, arrowIV);
                    missileCount++;
                }
                if (ordinal % smokeStride != 0) { continue; }
                float interval = SMOKE_LIFE_SECONDS / perMissile;
                float newest = (float) Math.floor(time / interval) * interval;
                for (int puff = 0; puff < perMissile && smokeCount < SMOKE_BUDGET; puff++) {
                    float birth = newest - puff * interval;
                    float at = progress(launch, missile, birth);
                    // A spent body leaves no smoke after it has opened.
                    if (at < 0 || at >= launch.poweredProgress(missile)) { continue; }
                    float age = time - birth, remaining = Math.max(0, 1 - age / SMOKE_LIFE_SECONDS);
                    Puff sample = smoke[smokeCount];
                    if (sample == null) { sample = new Puff(); smoke[smokeCount] = sample; }
                    float curl = launch.seed % 127 + missile * 2.4f + at * 19;
                    position(launch, missile, at, sample.center).add(age * 4 * MathUtils.sin(curl),
                          age * 4 * MathUtils.cos(curl), age * (5 + MathUtils.sin(curl * 2)));
                    sample.radius = (1.35f + age * 8) * (1 + .18f * MathUtils.sin(curl));
                    sample.alpha = .48f * remaining * remaining;
                    sample.depth = sample.center.dot(camera.direction);
                    smokeCount++;
                }
            }
        }
        Arrays.sort(smoke, 0, smokeCount, Comparator.comparingDouble((Puff puff) -> puff.depth).reversed());
        exhaust.begin();
        for (int index = 0; index < smokeCount; index++) {
            var puff = smoke[index];
            width.set(right).scl(puff.radius);
            length.set(camera.up).scl(puff.radius);
            exhaust.quad(puff.center, width, length, -1, 0, puff.alpha);
        }
        // Count only emitted quads. A puff at zero opacity can be dropped by the batch.
        smokeCount = exhaust.size();
        int flames = 0;
        for (var launch : launches) {
            boolean arrowIV = firesArrowIV(launch);
            for (int missile = 0; missile < launch.missiles && flames < MISSILES_PER_BATCH; missile++) {
                float t = progress(launch, missile, launch.attack.seconds);
                if (t < 0 || t >= launch.poweredProgress(missile)) { continue; }
                position(launch, missile, t, point);
                position(launch, missile, Math.max(0, t - .003f), direction).sub(point).nor();
                if (arrowIV) {
                    rocketMotor(camera, point, direction, launch.attack.seconds, missile);
                } else {
                    float pulse = MathUtils.sin(launch.attack.seconds * 91 + missile * 7);
                    plume.set(point).mulAdd(direction, 14 + 2 * pulse);
                    exhaust.ribbon(camera, point, plume, 2.2f, 1.25f, .85f);
                }
                flames++;
            }
        }
    }

    /**
     * Whether the launch's missiles are Arrow IV rounds: any shot from an Arrow IV launcher, or an aircraft's Arrow IV
     * homing missile, which is the same round.
     */
    static boolean firesArrowIV(Launch launch) {
        return UnitAttack.firesArrowIV(launch.attack.event.result());
    }

    /**
     * An Arrow IV round's rocket motor: a flickering plume of fire trailing from its tail, white-hot at the nozzle and
     * reddening as it streams back, about as long as the round itself.
     *
     * @param camera  the view, which the plume faces across its length
     * @param tail    where the round's tail is
     * @param back    the direction behind the round
     * @param seconds the attack's time, for the flicker
     * @param missile which round, so rounds flying together do not flicker in step
     */
    private void rocketMotor(Camera camera, Vector3 tail, Vector3 back, float seconds, int missile) {
        // The plume grows with the round, so the motor still fits its tail.
        float metre = scale(true);
        int flicker = (int) (seconds * ROCKET_FLICKER_PER_SECOND) + missile * 13;
        // Across the plume as the camera sees it; looking straight along the flight, any sideways direction will do.
        plumeAcross.set(back).crs(camera.direction);
        if (plumeAcross.isZero(.0001f)) {
            plumeAcross.set(right);
        }
        plumeAcross.nor();
        for (int puff = 0; puff < ROCKET_PLUME_OFFSETS.length; puff++) {
            plume.set(tail).mulAdd(back, ROCKET_PLUME_OFFSETS[puff] * metre);
            float size = ROCKET_PLUME_SIZES[puff] * metre;
            width.set(plumeAcross).scl(size);
            length.set(back).scl(size * 1.4f);
            // Fire's age sets its heat: the puff at the nozzle is youngest and brightest, the last the reddest.
            float kind = 2 + ((flicker + puff * 5) % 97) + ROCKET_PLUME_AGES[puff];
            exhaust.quad(plume, width, length, -1, kind, ROCKET_PLUME_ALPHAS[puff]);
        }
    }

    /**
     * Queues one missile body, its base at {@code center}, pointing along {@code forward}. An Arrow IV round's model
     * is in metres, so it is scaled to the board's metres, and drawn {@link #ARROW_IV_SCALE} larger; the plain
     * missile is already in board units.
     */
    private void missile(Vector3 center, Vector3 side, Vector3 forward, Vector3 up, boolean arrowIV) {
        if (mesh == null) { create(); }
        boolean drawsArrowIV = arrowIV && (arrowIVBody.length > 0);
        float[] template = drawsArrowIV ? arrowIVBody : body;
        float scale = scale(drawsArrowIV);
        if (offset + template.length > vertices.length) { flush(); }
        for (int i = 0; i < template.length; i += STRIDE) {
            float x = template[i] * scale, y = template[i + 1] * scale, z = template[i + 2] * scale;
            vertices[offset++] = center.x + side.x * x + forward.x * y + up.x * z;
            vertices[offset++] = center.y + side.y * x + forward.y * y + up.y * z;
            vertices[offset++] = center.z + side.z * x + forward.z * y + up.z * z;
            System.arraycopy(template, i + 3, vertices, offset, 4);
            offset += 4;
        }
    }

    private void flush() {
        if (offset == 0) { return; }
        mesh.setVertices(vertices, 0, offset);
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthMask(true);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        ShaderProgram program = shader.program();
        program.bind();
        program.setUniformMatrix("u_projView", glCamera.combined);
        mesh.render(program, GL20.GL_TRIANGLES, 0, offset / STRIDE);
        offset = 0;
    }

    /** Links its programs now (GpuBattleView's warm-up), not at the first launch in play. */
    void prepare() {
        exhaust.prepare();
        if (mesh == null) { create(); }
    }

    static float scale(boolean arrowIV) { return arrowIV ? BoardRelief.metres(ARROW_IV_SCALE) : 1; }

    /** Borrowed xyz/rgba triangles. An empty optional model falls back to the plain body and its scale. */
    float[] template(boolean arrowIV) {
        if (arrowIV) {
            if (arrowIVBody == null) { arrowIVBody = arrowIVTemplate(); }
            return arrowIVBody;
        }
        if (body == null) {
            var plain = template(MISSILE_MODEL);
            if (plain.length == 0) { throw new IllegalArgumentException("Empty missile body"); }
            body = plain;
        }
        return body;
    }

    private void create() {
        int capacity = Math.max(MISSILES_PER_BATCH * template(false).length, ARROW_IV_PER_BATCH * template(true).length);
        shader = GpuShaderManager.shared(PROGRAM, GpuMissileEffects::colouredTriangles);
        vertices = new float[capacity];
        mesh = new Mesh(false, vertices.length / STRIDE, 0, VertexAttribute.Position(), VertexAttribute.ColorUnpacked());
    }

    /** The key of the program that draws coloured triangles as they come: missiles, and flare canopies. */
    static final String PROGRAM = "missile.vert+missile.frag";

    static ShaderProgram colouredTriangles() {
        return GpuGlsl.compile("GPU missile", GpuShaderSource.read("missile.vert"),
              GpuSceneRadiance.fragment(GpuShaderSource.read("missile.frag")));
    }

    /** The vertices of a missile model, its authored transforms baked in. */
    private static float[] template(String path) {
        var file = new FileHandle(new File(Configuration.dataDir(), path));
        var data = RigidGlb.loadLods(file).getFirst();
        var points = new com.badlogic.gdx.utils.FloatArray();
        for (var node : data.nodes) { body(data, node, new Matrix4(), points); }
        return points.toArray();
    }

    /** The Arrow IV round, or an empty template when its model cannot be read, so it falls back to the plain missile. */
    private static float[] arrowIVTemplate() {
        if (!new File(Configuration.dataDir(), ARROW_IV_MODEL).isFile()) {
            LOGGER.warn("[ArrowIV] {} is missing, Arrow IV rounds fly as plain missiles", ARROW_IV_MODEL);
            return new float[0];
        }
        try {
            float[] template = template(ARROW_IV_MODEL);
            LOGGER.info("[ArrowIV] loaded the Arrow IV round, {} triangles", template.length / STRIDE / 3);
            return template;
        } catch (RuntimeException exception) {
            LOGGER.warn(exception, "[ArrowIV] {} could not be read, Arrow IV rounds fly as plain missiles",
                  ARROW_IV_MODEL);
            return new float[0];
        }
    }

    /** Bake the authored rigid transforms once; the dynamic batch only rotates/translates this template. */
    private static void body(ModelData data, ModelNode node, Matrix4 parent, com.badlogic.gdx.utils.FloatArray points) {
        Matrix4 transform = new Matrix4(parent).mul(new Matrix4(node.translation, node.rotation, node.scale));
        Vector3 point = new Vector3();
        for (var binding : node.parts) {
            var material = data.materials.select(value -> value.id.equals(binding.materialId)).iterator().next();
            Color color = material.diffuse == null ? Color.WHITE : material.diffuse;
            for (var mesh : data.meshes) {
                for (var part : mesh.parts) {
                    if (!part.id.equals(binding.meshPartId)) { continue; }
                    for (short index : part.indices) {
                        int at = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                        point.set(mesh.vertices[at], mesh.vertices[at + 1], mesh.vertices[at + 2]).mul(transform);
                        points.addAll(point.x, point.y, point.z);
                        points.addAll(mesh.vertices[at + 6] * color.r, mesh.vertices[at + 7] * color.g,
                              mesh.vertices[at + 8] * color.b, mesh.vertices[at + 9]);
                    }
                }
            }
        }
        for (var child : node.children) { body(data, child, transform, points); }
    }

    private static float noise(int value) {
        value ^= value >>> 16; value *= 0x45d9f3b; value ^= value >>> 16;
        return (value & 0xFFFFFF) / 16777216f;
    }

    @Override
    public void dispose() {
        begin();
        exhaust.dispose();
        if (mesh != null) { mesh.dispose(); mesh = null; }
        if (shader != null) { shader.dispose(); shader = null; }
        vertices = null;
        body = null;
        arrowIVBody = null;
        Arrays.fill(smoke, null);
    }
}
