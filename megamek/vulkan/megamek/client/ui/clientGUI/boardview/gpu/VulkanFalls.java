/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import megamek.client.ui.clientGUI.boardview.gpu.VulkanFallClock.Key;
import megamek.common.board.Coords;
import megamek.common.board.RailRoute;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanIndexedBatch;

/** The installed board supplies the exact placements. The next board owns the transient draws until they settle. */
final class VulkanFalls {
    private static final int STRIDE = InstancePass.INSTANCE_FLOATS;
    private enum Power { UNCHANGED, UNTIL_IMPACT, OFF }
    private record Part(VulkanModel model, Matrix4 pose, int paint, Power power) { }
    private record Moving(List<Part> pieces, boolean span, int treeOrder) { }

    /** No reference to the old device, texture atlas, complete scene batch or a speculative loader result. */
    record Source(BoardScene scene, Map<Coords, BoardBridge.Shape> bridges, Map<Key, List<Part>> standing,
          Map<Key, Moving> moving) { }

    private final Map<Key, List<Part>> standing = new HashMap<>();
    private final Map<Key, Site> sites = new LinkedHashMap<>();
    private final Set<VulkanModel> rubble = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Pile> piles = new ArrayList<>();
    private final List<Body> bodies = new ArrayList<>();
    private final Matrix4 pose = new Matrix4();
    private final List<Consumer<GpuExplosionEffects>> dust = List.of(this::dust);
    private final List<Cloud> clouds = new ArrayList<>();
    private int firstInstance;
    private float[] records, launch;
    private VulkanFallClock clock;
    private double last = Double.NaN, installed = Double.NaN;
    private boolean dusty, retire;
    private float gravity;
    private BoardScene scene;

    void capture(BoardScene scene) { this.scene = scene; }

    void structure(Coords at, BoardScene.Feature feature, VulkanModel model, Matrix4 pose, int mask, int paint,
          BitSet unpowered) {
        if (scene == null || feature == null || model == null) { return; }
        if (feature.rubble()) {
            rubble.add(model);
            return;
        }
        if (mask != 0 && (mask & VulkanLod.display(VulkanLod.MIDDLE)) == 0) { return; }
        if (feature.kind() == BoardScene.FeatureKind.BUILDING || feature.kind() == BoardScene.FeatureKind.FUEL_TANK
              || BoardRail.route(feature) && RailRoute.onDeck(feature.decoration())) {
            var power = feature.kind() != BoardScene.FeatureKind.BUILDING ? Power.UNCHANGED
                  : unpowered.get(scene.index(at)) ? Power.OFF : Power.UNTIL_IMPACT;
            keep(new Key(at, null), model, pose, paint, power);
        } else if (BoardFeatures.cover(feature)) {
            keep(new Key(at, feature), model, pose, paint, Power.UNCHANGED);
        }
    }

    void tree(Coords at, BoardScene.Feature feature, VulkanModel[] levels, Matrix4 pose) {
        if (scene == null || feature == null || !BoardFeatures.cover(feature)) { return; }
        var model = levels.length > 1 && !levels[1].impostor() ? levels[1] : levels[0];
        keep(new Key(at, feature), model, pose, 0xffffff, Power.UNCHANGED);
    }

    private void keep(Key key, VulkanModel model, Matrix4 pose, int paint, Power power) {
        standing.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new Part(model, new Matrix4(pose), paint, power));
    }

    Source source(Map<Coords, BoardBridge.Shape> bridges) {
        if (scene == null) { return null; }
        var active = new HashMap<Key, Moving>();
        for (var site : sites.values()) {
            if (site.event != null && (!site.finished || site.dust(clock.seconds()))) {
                active.put(site.key, new Moving(site.parts, site.span, site.treeOrder));
            }
        }
        return new Source(scene, bridges, standing, active);
    }

    private static final class Site {
        final Key key;
        List<Part> parts;
        final float floor, roof, reach, dustHeight;
        final boolean wet, span;
        final float[] motion = new float[4 * FallForm.TEXELS];
        final BoundingBox pivots = new BoundingBox().inf();
        VulkanFallClock.Start event;
        float earliest;
        boolean finished, joined;
        int treeOrder;

        Site(BoardScene scene, Key key, List<Part> parts, boolean span) {
            this.key = key;
            this.parts = parts;
            this.span = span;
            var box = new BoundingBox().inf();
            for (var part : parts) { VulkanModel.extendBounds(box, part.model().box(), part.pose()); }
            var tile = scene.tile(key.at());
            wet = tile.water() && !tile.frozen();
            floor = span ? BoardGeometry.groundZ(tile) : Math.min(BoardGeometry.groundZ(tile), box.min.z);
            roof = box.max.z;
            reach = Math.max(1, Math.max(box.getWidth(), box.getHeight()) * .5f);
            dustHeight = wet ? BoardGeometry.waterZ(tile) : floor;
        }

        void start(float gravity) {
            Arrays.fill(motion, 0);
            event.fill(motion, key, floor, roof, gravity);
            // Bound the first contact using the same local wave time as FallForm. A blast can reach the
            // near side of a building before the hex centre, even with a negative local playback time.
            float x = motion[9], y = motion[10];
            float dx = x - Math.clamp(x, pivots.min.x, pivots.max.x);
            float dy = y - Math.clamp(y, pivots.min.y, pivots.max.y);
            earliest = FallForm.arrival(motion, (float) Math.hypot(dx, dy));
        }

        boolean dust(double time) {
            return event != null && key.tree() == null && time >= event.time()
                  && time - event.time() < GpuExplosionEffects.CLOUD_SECONDS;
        }
    }

    private static final class Body {
        final Site site;
        final Part part;
        final FallForm flight = new FallForm();
        VulkanFallClock.Start started;
        boolean tree;

        Body(Site site, Part part) {
            this.site = site;
            this.part = part;
        }
    }

    /** Runs on the loader. A cancelled job may read these immutable inputs but never consumes a playback event. */
    void prepare(Source old, Map<Coords, BoardBridge.Shape> bridges, GpuAssets assets,
          BiConsumer<VulkanModel, FloatArray> append) {
        if (scene == null || old == null || !TerrainEdits.sameBoard(old.scene(), scene)
              || old.scene().environment() != scene.environment()) { return; }
        old.moving().forEach((key, moving) -> {
            if (!standing.containsKey(key)) {
                sites.put(key, new Site(scene, key, moving.pieces(), moving.span()));
            }
        });
        old.standing().forEach((key, parts) -> {
            if (!standing.containsKey(key)) { sites.put(key, new Site(scene, key, parts, false)); }
        });
        old.bridges().forEach((at, shape) -> {
            var before = BoardBridge.feature(old.scene().tile(at));
            var next = BoardBridge.feature(scene.tile(at));
            if (before == null || before.ruined() || next != null && !next.ruined()) { return; }
            var span = VulkanBridgeFall.span(old.scene(), at, shape, bridges.get(at), assets);
            var key = new Key(at, null);
            // The on-deck rail or maglev beam is a separate placement. A span need not have piers.
            var parts = new ArrayList<>(old.standing().getOrDefault(key, List.of()));
            if (span != null) { parts.add(new Part(span, new Matrix4(), 0xffffff, Power.UNCHANGED)); }
            if (!parts.isEmpty()) { sites.put(key, new Site(scene, key, parts, true)); }
        });
        if (sites.isEmpty()) { return; }

        int count = 0;
        for (var site : sites.values()) {
            var moving = old.moving().get(site.key);
            if (moving == null) { count += site.parts.size(); }
            if (site.key.tree() != null) {
                // A carried tree no longer appears among the standing features on its tile.
                site.treeOrder = moving != null ? moving.treeOrder()
                      : old.scene().tile(site.key.at()).features().indexOf(site.key.tree());
            }
        }
        // The source is already split at modular seams. Spend additional cuts on smaller events.
        int cuts = count < 160 ? 3 : count < 750 ? 2 : count < 2400 ? 1 : 0;
        var pieces = new IdentityHashMap<VulkanModel, List<VulkanModel>>();
        var groups = new LinkedHashMap<VulkanModel, List<Body>>();
        // Keep equal-depth building faces in their draw order. Collect foliage last in board order so
        // hash buckets cannot scatter its blended pass among the opaque fragments.
        var ordered = new ArrayList<>(sites.values());
        ordered.sort(Comparator.comparingInt((Site s) -> s.key.tree() == null ? -1 : scene.index(s.key.at()))
              .thenComparingInt(s -> s.treeOrder));
        for (var site : ordered) {
            // A second terrain change must not fracture a moving wall a second time or change its pivot.
            if (cuts > 0 && !old.moving().containsKey(site.key)) {
                var parts = new ArrayList<Part>();
                int budget = site.key.tree() == null ? cuts : 1;
                for (var part : site.parts) {
                    var split = pieces.computeIfAbsent(part.model(), model -> VulkanBreakup.cut(model, budget));
                    for (var piece : split) {
                        parts.add(new Part(piece, part.pose(), part.paint(), part.power()));
                    }
                }
                site.parts = parts;
            }
            for (var part : site.parts) {
                groups.computeIfAbsent(part.model(), ignored -> new ArrayList<>()).add(new Body(site, part));
            }
        }
        // One contiguous update for every piece in this revision, regardless of city size.
        groups.forEach((model, group) -> {
            bodies.addAll(group);
            var initial = new FloatArray(STRIDE * group.size());
            initial.setSize(STRIDE * group.size());
            append.accept(model, initial);
        });
        records = new float[bodies.size() * STRIDE];
        // The loader owns the placements and boxes. Only the contact, gravity and playback time can change later.
        var inputs = new FloatArray(bodies.size() * FallForm.INPUTS);
        var centre = new Vector3();
        var half = new Vector3();
        for (var body : bodies) {
            int at = inputs.size;
            var part = body.part;
            GpuTreeInstances.append(inputs, part.pose(), 0);
            var box = part.model().box();
            int bounds = inputs.size;
            inputs.setSize(at + FallForm.INPUTS);
            FallForm.box(inputs.items, bounds, null, 0, box.getCenter(centre), box.getDimensions(half).scl(.5f));
            body.flight.place(inputs.items, at);
            var site = body.site;
            site.pivots.ext(body.flight.centre);
            // Living trees hinge at the root, while shattered trunks fly from their centres.
            if (site.key.tree() != null) { site.pivots.ext(body.flight.origin); }
        }
        launch = inputs.items;
    }

    boolean present() { return !bodies.isEmpty(); }
    int pieces() { return bodies.size(); }
    void first(int instance) {
        firstInstance = instance;
        rubble.clear();
    }

    /** One update per affected run, including its other LODs. Never move neighbouring intact ruins. */
    void rubble(VulkanModel model, FloatArray run, int first) {
        if (!present() || !rubble.contains(model)) { return; }
        int start = 0;
        for (int i = 0; i <= run.size; i += STRIDE) {
            if (i != run.size && structure(run.items, i) != null) { continue; }
            if (start < i) { piles.add(new Pile(first + start / STRIDE, model, Arrays.copyOfRange(run.items, start, i))); }
            start = i + STRIDE;
        }
    }

    private Site structure(float[] records, int offset) {
        var at = scene.tiles().get((int) records[offset + 13] - 1).coords();
        return sites.get(new Key(at, null));
    }

    private final class Pile {
        final int first;
        final Site[] locations;
        final float[] poses, heights, depths;

        Pile(int first, VulkanModel model, float[] poses) {
            this.first = first;
            this.poses = poses;
            locations = new Site[poses.length / STRIDE];
            heights = new float[locations.length];
            depths = new float[locations.length];
            for (int i = 0, p = 0; i < locations.length; i++, p += STRIDE) {
                locations[i] = structure(poses, p);
                heights[i] = poses[p + 2];
                depths[i] = model.box().getDepth() * Math.abs(poses[p + 6]) + .25f * BoardGeometry.level();
                // These are the packer's temporary editor and cutaway flags.
                Arrays.fill(poses, p + 8, p + 12, 0);
            }
        }

        void apply(VkCommandBuffer cmd, VulkanIndexedBatch batch, double now) {
            boolean changed = false;
            for (int i = 0; i < locations.length; i++) {
                var start = locations[i].event;
                float height = heights[i];
                if (start != null) {
                    float t = (float) (now - start.time()) - FallForm.RISE_DELAY;
                    float rise = Math.clamp(t / FallForm.RISE_SECONDS, 0, 1);
                    height -= depths[i] * (1 - rise * rise * (3 - 2 * rise));
                }
                int z = i * STRIDE + 2;
                changed |= height != poses[z];
                poses[z] = height;
            }
            if (changed) { batch.updateInstances(cmd, first, poses); }
        }
    }

    void track(VulkanFallClock clock, float gravity) {
        this.clock = clock;
        this.gravity = gravity * FallForm.GRAVITY;
    }

    boolean apply(VkCommandBuffer cmd, VulkanIndexedBatch batch) {
        if (clock == null || !present()) { return false; }
        boolean changed = sample();
        if (changed) {
            batch.beginUpdates(cmd);
            batch.updateInstances(cmd, firstInstance, records);
            for (var pile : piles) { pile.apply(cmd, batch, last); }
            batch.endUpdates(cmd);
        }
        if (retire) {
            // The device's source has been zeroed. Release the cut models and old placements now even
            // when the player spends the rest of the game on this terrain revision.
            sites.clear();
            bodies.clear();
            piles.clear();
            clouds.clear();
            records = null;
            launch = null;
        }
        return changed;
    }

    /** A single scratch pose and the original mesh-space box suffice, including for a mirrored building module. */
    private boolean sample() {
        double now = clock.seconds();
        if (Double.isNaN(installed)) { installed = now; }
        boolean changed = false, contacts = false, moving = false;
        dusty = false;
        for (var site : sites.values()) {
            var event = clock.get(site.key);
            if (event != site.event) {
                site.event = event;
                site.finished = event == null;
                contacts = changed = true;
                if (event != null) { site.start(gravity); }
            }
            dusty |= site.dust(now);
            if (site.finished || event == null) { continue; }
            // A phase can last minutes. Its settled pieces need neither pose uploads nor shadow refreshes.
            changed |= now != last && (Double.isFinite(event.cleared()) || last - event.time() < FallForm.MAX_DURATION);
            if (now - event.time() >= site.motion[8] + FallForm.SINK_SECONDS) { site.finished = true; }
            moving |= !site.finished;
        }
        if (contacts) { groupDust(); }
        // A combat shot can first report a contact while collecting its effects, after the first cull.
        retire = !moving && !dusty && (changed || Double.isFinite(last) || now - installed > FallForm.MAX_DURATION);
        if (!changed) { return false; }
        last = now;
        int offset = 0;
        for (var body : bodies) {
            var site = body.site;
            if (site.finished || site.event == null) {
                Arrays.fill(records, offset, offset + STRIDE, 0);
            } else {
                move(body, offset, (float) (now - site.event.time()));
            }
            offset += STRIDE;
        }
        return true;
    }

    private final float[] record = new float[STRIDE];

    private void move(Body body, int offset, float time) {
        var site = body.site;
        var part = body.part;
        var motion = body.flight;
        // Spread the throws over the advancing front, even when the entire district arrived in one revision.
        if (body.started != site.event && time > site.earliest) {
            body.started = site.event;
            body.tree = site.key.tree() != null && ((int) site.motion[1] & FallForm.BURST) == 0;
            if (body.tree) {
                motion.uproot(site.motion, part.pose());
            } else {
                motion.board(gravity, scene.width(), scene.height());
                motion.start(site.motion, launch, offset / STRIDE * FallForm.INPUTS);
            }
        }
        var placement = part.pose();
        if (body.started == site.event && (body.tree ? motion.topple(time) : motion.at(time))) {
            pose.setToTranslation(motion.position).rotate(motion.turn).scale(motion.scale, motion.scale, motion.scale)
                  .translate(-motion.centre.x, -motion.centre.y, -motion.centre.z).mul(part.pose());
            placement = pose;
        }
        record[12] = part.paint() - (1 << 24);
        record[13] = VulkanScene.id(scene, site.key.at());
        // Falling instances have no LOD group. Keep prior outages even before the wave reaches this hex.
        record[15] = part.power() == Power.OFF || part.power() == Power.UNTIL_IMPACT && time >= 0 ? -1 : 0;
        VulkanPlacement.place(record, placement);
        System.arraycopy(record, 0, records, offset, STRIDE);
    }

    List<Consumer<GpuExplosionEffects>> clouds() {
        return dusty ? dust : List.of();
    }

    private record Cloud(Site source, float x, float y, float floor, float height, float radius) { }

    /** Merge only adjacent footprints with matching contact times, never across a street or a waterline. */
    private void groupDust() {
        clouds.clear();
        var starts = new ArrayList<Site>();
        for (var site : sites.values()) {
            site.joined = false;
            if (site.event != null && site.key.tree() == null) { starts.add(site); }
        }
        starts.sort(Comparator.comparingDouble((Site s) -> s.event.time())
              .thenComparingInt(s -> VulkanScene.id(scene, s.key.at())));
        for (var first : starts) {
            if (first.joined) { continue; }
            first.joined = true;
            float x = first.motion[4], y = first.motion[5], floor = first.dustHeight;
            float height = Math.max(1, first.roof - floor), reach = first.reach;
            int count = 1;
            if (!first.span) {
                for (int side = 0; side < 6; side++) {
                    var next = sites.get(new Key(first.key.at().translated(side), null));
                    if (next == null || next.event == null || next.span || next.wet != first.wet || next.joined
                          || next.event.time() - first.event.time() > FallForm.JOIN_SECONDS) { continue; }
                    next.joined = true;
                    x += next.motion[4];
                    y += next.motion[5];
                    floor = Math.min(floor, next.dustHeight);
                    height = Math.max(height, next.roof - next.dustHeight);
                    count++;
                }
                if (count > 1) { reach = BoardGeometry.height() * .5f * (float) Math.sqrt(count); }
            }
            clouds.add(new Cloud(first, x / count, y / count, floor, height, reach));
        }
    }

    private void dust(GpuExplosionEffects effects) {
        int drawn = 0;
        for (var cloud : clouds) {
            var site = cloud.source();
            if (!site.dust(clock.seconds())) { continue; }
            float age = (float) (clock.seconds() - site.event.time());
            effects.playbackSource(site, age);
            var look = site.wet ? GpuExplosionEffects.Look.SPRAY : GpuExplosionEffects.Look.DUST;
            effects.collapseCloud(look, cloud.x(), cloud.y(), cloud.floor(), cloud.height(), cloud.radius(), age,
                  VulkanScene.id(scene, site.key.at()), !site.span);
            if (++drawn == FallForm.MAX_CLOUDS) { break; }
        }
    }
}
