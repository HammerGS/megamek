/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.*;

import java.awt.Rectangle;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanInstancePass;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanShadow;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanUploads;

/** A revision's artwork and CPU picking meshes. Only the poses of the currently presented units reach the GPU. */
final class VulkanUnits implements AutoCloseable {
    private static final class Group {
        final GpuUnitModel model;
        final VulkanUnitRun run;
        final GpuUnitInstance[] poses, active;
        final VulkanUnitParts.Assembly[] assemblies;
        final BoardScene.Unit[] shown;
        final Vector3[] positions;
        int used, required;

        Group(GpuUnitModel model, VulkanUnitRun run) {
            this.model = model;
            this.run = run;
            poses = new GpuUnitInstance[run.capacity];
            active = new GpuUnitInstance[run.capacity];
            assemblies = new VulkanUnitParts.Assembly[run.capacity];
            shown = new BoardScene.Unit[run.capacity];
            positions = new Vector3[run.capacity];
        }
    }

    /** Keep draw order and picking IDs while aim and impact wait for all the base poses. */
    private record CombatPose(BoardScene.Unit unit, GpuUnitInstance instance, VulkanUnitParts.Assembly assembly,
          VulkanUnitRun token, int id) { }

    /** A unit as this frame draws it: standing on the board, or as the preview the pointer still places. */
    private record Drawn(Group group, VulkanUnitParts.Assembly assembly, Matrix4 pose) {
        ModelInstance shape() { return assembly == null ? group.model.instance : assembly.rig().instance; }
    }

    private record Hologram(Drawn drawn, float opacity) { }
    private final List<Hologram> holograms = new ArrayList<>();

    /** A single cutout and indirect draw per kind. The owner colour belongs to the instance. */
    private record Symbol(GpuUnitModel model, VulkanUnitRun run) { }

    private static final class Coin {
        final ModelInstance pose;
        final VulkanUnitRun run;
        Vector3 support;
        float size;

        Coin(Symbol symbol) {
            pose = new ModelInstance(symbol.model().instance.model);
            run = symbol.run();
        }
    }

    private final List<VulkanUnitRun> runs = new ArrayList<>();
    private final List<CombatPose> pending = new ArrayList<>();
    private final Map<String, ModelInstance> combat = new HashMap<>();
    private final VulkanUnitLosses losses;
    private VulkanCasualtyPass fragments;
    private final BoardSurface.Cache surfaces = new BoardSurface.Cache();
    private final HexCrowds crowds = new HexCrowds();
    private final UnitAttachments attachments = new UnitAttachments(surfaces);
    private final Map<String, UnitAnimator> animators = new HashMap<>();
    private final Map<BoardScene.Unit, Vector3> grips = new HashMap<>();
    private final Map<String, ModelInstance> combatView = Collections.unmodifiableMap(combat);
    private final Function<Ray, BoardGeometry.Hit> landscape;
    private final BiFunction<Ray, Float, BoardGeometry.Hit> segment;
    private UnitDisplayMode mode;
    private boolean streaming;
    private float[] transitions = new float[0];
    private int transitionOffset;
    private boolean transitioning;
    private final GpuUnitModels library;
    private VulkanUnitParts models;
    final VulkanSearchlights searchlights = new VulkanSearchlights();
    private int modelsDrawn, culledDraws;
    private long poseView = -1;
    private final VulkanScene.Picking ground;
    private final Map<BoardScene.Pixels, Group> groups = new LinkedHashMap<>();
    private final UnitPicking picking = new UnitPicking();
    private VulkanMarks marks;
    private BoardScene.Pixels contact;
    private Group sensors;
    // Keep slots for previously seen kinds through artwork replacements. Only the presented coins fill them.
    private final Map<BoardMarker.Kind, Integer> markerSlots = new EnumMap<>(BoardMarker.Kind.class);
    private final Map<BoardMarker.Kind, Symbol> symbols = new EnumMap<>(BoardMarker.Kind.class);
    private final Map<BoardMarker, Coin> coins = new LinkedHashMap<>();
    private GpuMarkers.Drag drag = GpuMarkers.Drag.NONE;
    private boolean markerLayout;
    private final UnitBounds.Frame posed = new UnitBounds.Frame();
    private List<BoundingBox> physical;
    VulkanWake wake;
    private final BoardSwell swell = new BoardSwell();
    private boolean afloat, wavesChanged, hovering, riders;
    private final List<BoundingBox> occupied = new ArrayList<>();
    private List<BoardMarker> captured = List.of();
    private Map<Coords, List<BoardMarker>> byHex = Map.of();
    private GpuHudProjection projection;
    private final float[] culledPlanes = new float[PLANE_FLOATS];
    private VulkanMaterials.Artwork artwork;
    private VulkanScene.Batch geometry;
    private VulkanIndexedBatch batch;
    private VulkanInstancePass visibility;
    private VulkanMaterials materials;
    private boolean offsets;
    private VulkanShadow shadow, nearShadow;
    private VulkanMeshPass depth, ghost;
    private GpuBattleStatus.Snapshot status;
    private GpuBattleCues cues;
    private boolean arriving;
    private BoardScene.Unit placing;
    private Group preview;
    private VulkanUnitParts.Assembly previewAssembly;
    private final float[] ghostPush = new float[32];
    private final Matrix4 ghostTransform = new Matrix4(), destination = new Matrix4(), jointPose = new Matrix4();
    private boolean hazard;
    private GpuMoveRoute.Ghost plotted;
    private final BoundingBox casters = new BoundingBox().inf();
    private final BoundingBox moving = new BoundingBox().inf();
    private final Rectangle previous = new Rectangle(), previousNear = new Rectangle(), footprint = new Rectangle();
    private BoardScene scene;
    private UnitPlayback playback = new UnitPlayback();
    private float clock, elapsed;
    private VulkanUnitParts.Preview previewDamage = VulkanUnitParts.Preview.ACTUAL;
    private boolean instant;
    private boolean dirty = true, tactical, eid, overhead, visible;
    private int poseRevision;
    VulkanUnitVisibility outlines;
    private float growth;
    private int uploadedRuns, shadowPasses;
    private boolean restored;

    void marks(VulkanBoardUi ui, BoardSource.Frame presented, GpuHudState hud, int hovered, Coords hex,
          BoardSource.UiPreferences.Overlays overlays) throws IOException {
        if (marks == null) {
            marks = ui.marks(ground);
            dirty = true;
        }
        marks.update(presented, hud, hovered, hex,
              GpuBattleView.HIDE_TARGET_ARROWS_DURING_ATTACKS && !playback.attacks().isEmpty(), playback, overlays);
    }

    /** The Tactical View's badges over the board, in the HUD's pixel batch. */
    void drawBadges(Batch batch, Camera camera) {
        if (marks != null) { marks.drawBadges(batch, camera); }
    }

    float tagOpacity(Coords hex) { return playback.minefields.tagOpacity(hex); }

    Map<Coords, Integer> damageNumbers() { return marks == null ? Map.of() : marks.damageNumbers(); }

    List<GpuBoardTagProjection.HexTag> botTags() { return marks == null ? List.of() : marks.orders.botTags(); }

    GpuRoutePulse botPulse() { return marks == null || plotted != null ? null : marks.orders.pulse; }

    void clearMarks() { marks = null; }

    int modelsDrawn() { return modelsDrawn; }

    boolean hasTransports(BoardScene.Unit unit) {
        if (tactical || unit == null || unit.sensorContact()) { return false; }
        var visual = library.loaded(unit.model(), unit.id(), unit.part());
        return visual != null && visual.rigs().stream().anyMatch(UnitRig::transport);
    }

    /** Accumulate presentation time across missed acquisitions, consume it once when actually recording poses. */
    void advance(float seconds, boolean skip, GpuBoardTuning tuning) {
        elapsed = skip ? 0 : elapsed + seconds;
        dirty |= instant != skip;
        instant = skip;
        if (tuning != null) { damage(tuning.damageOverride(), tuning.damageLocation()); }
    }

    void damage(float loss, UnitDamageDisplay.Location location) {
        if (loss == previewDamage.loss() && location == previewDamage.location()) { return; }
        previewDamage = new VulkanUnitParts.Preview(loss, location);
        dirty = true;
    }

    Coords placingHex() { return preview == null || placing == null ? null : placing.location().coords(); }
    int modelDraws() { return models == null ? 0 : models.draws(); }
    int uploadedRuns() { return uploadedRuns; }
    int shadowPasses() { return shadowPasses; }

    List<UnitAttack> attacks() { return playback.attacks(); }

    List<MeepleCasualties.Casualty> casualties() { return losses.casualties(); }

    void casualtyPass(VulkanDevice gpu, long cache, VulkanTarget target, VulkanMaterials materials) throws IOException {
        fragments = new VulkanCasualtyPass(gpu, cache, target, materials);
    }

    List<UnitAttack> takeCompletedAttacks() {
        var completed = playback.takeCompletedAttacks();
        terrain(completed);
        return completed;
    }

    private void terrain(List<UnitAttack> attacks) {
        for (var attack : attacks) {
            attack.landscape = landscape;
            attack.landscapeSegment = segment;
        }
    }

    /** The posed model of a shown, identified unit, valid after update; null for none or while poses are stale. */
    ModelInstance posed(int unitId) {
        if (dirty || !visible) { return null; }
        for (var group : groups.values()) {
            for (int i = 0; i < group.used; i++) {
                var unit = group.shown[i];
                // A whole unit (part -1), or the first part of one spread over several hexes.
                if (unit.id() == unitId && unit.part() <= 0 && !unit.sensorContact()) { return group.active[i]; }
            }
        }
        return null;
    }

    /**
     * Sample only identified, shown units. Splashes and jets follow playback, pilot flames burn on real time.
     */
    void effects(GpuJumpJets jets, GpuPilotFlames pilots, VulkanSplashes splashes, float seconds) {
        jets.beginFrame();
        pilots.beginFrame(seconds);
        if (!dirty && visible) {
            for (var group : groups.values()) {
                for (int i = 0; i < group.used; i++) {
                    var unit = group.shown[i];
                    var instance = group.active[i];
                    if (instance == null || unit.sensorContact()) { continue; }
                    var motion = playback.motions.get(unit.id());
                    var model = instance.visual();
                    if (motion != null && splashes != null) { splashes.add(scene, unit, motion, model); }
                    if (model == null) { continue; }
                    var sample = motion == null ? null : motion.sample();
                    if (sample != null && (sample.jets() != null || sample.group() != null)) {
                        jets.update(unit.id() + ":" + unit.part(), model, instance, unit, sample);
                    }
                    pilots.update(model, instance, unit);
                }
            }
            var release = playback.attachment();
            if (splashes != null && release != null && !release.bay() && !release.boarding()) {
                var unit = release.event.before();
                splashes.suits(scene, release, combat.get(unit.id() + ":" + unit.part()));
            }
        }
        jets.endFrame();
    }

    /** Draw from the current pose, after the sensor contacts have also been placed. */
    void stems(VulkanShapes lines) {
        if (dirty || !visible) { return; }
        var top = new Vector3();
        for (var group : groups.values()) {
            for (int i = 0; i < group.used; i++) {
                var unit = group.shown[i];
                if (!unit.airborne()) { continue; }
                var instance = group.active[i];
                var tile = scene.tile(unit.location().coords());
                if (instance == null || tile == null) { continue; }
                instance.transform.getTranslation(top);
                var motion = playback.motions.get(unit.id());
                float ground = GpuBattleView.tetherGround(unit, tile.elevation(), top, motion != null && motion.isMoving());
                if (ground < top.z) { lines.line(top.x, top.y, top.z, top.x, top.y, ground, 1); }
            }
        }
    }

    /** Current identified poses for effects, valid after update and only during playback of an attack. */
    Map<String, ModelInstance> combatInstances() {
        return dirty || playback.attacks().isEmpty() ? Map.of() : combatView;
    }

    VulkanUnits(VulkanScene.Picking ground, UnitDisplayMode mode, GpuUnitModels library, boolean streaming) {
        this.streaming = streaming;
        this.mode = mode;
        this.ground = ground;
        losses = new VulkanUnitLosses(ground);
        this.library = library;
        landscape = ground::hit;
        segment = ground::segment;
        prepare(ground.scene());
    }

    private void prepare(BoardScene next) {
        scene = next;
        var counts = new LinkedHashMap<BoardScene.Pixels, Integer>();
        int drawable = 0;
        for (var unit : scene.units()) {
            var image = image(unit);
            if (image == null) { continue; }
            counts.merge(image, 1, Integer::sum);
            drawable++;
        }
        var needed = markerCounts(next);
        if (drawable == 0 && needed.isEmpty()) { return; }
        // Any identified token may become an anonymous contact without a new artwork upload.
        if (drawable > 0) { counts.put(sensorImage(), drawable); }
        try {
            needed.forEach((kind, count) -> markerSlots.merge(kind, count, Math::max));
            pack(counts, markerSlots);
            markers(next.markers());
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    static boolean drawable(BoardScene.Unit unit) {
        // A dead participant can still play an attack or a review. Only pose() decides what actually shows.
        return unit.sensorContact() || unit.image() != null;
    }

    private BoardScene.Pixels image(BoardScene.Unit unit) {
        if (!drawable(unit)) { return null; }
        return unit.sensorContact() ? sensorImage() : unit.image();
    }

    private BoardScene.Pixels sensorImage() {
        if (contact == null) { contact = GpuMarkers.artwork(BoardMarker.Kind.SENSOR_CONTACT); }
        return contact;
    }

    private static Map<BoardMarker.Kind, Integer> markerCounts(BoardScene next) {
        var counts = new EnumMap<BoardMarker.Kind, Integer>(BoardMarker.Kind.class);
        for (var marker : next.markers()) {
            if (GpuMarkers.hasCoin(marker.kind())) { counts.merge(marker.kind(), 1, Integer::sum); }
        }
        return counts;
    }

    /** Only the presented publication supplies markers, including during review and concealment. */
    private void markers(List<BoardMarker> next) {
        captured = next;
        coins.clear();
        for (var marker : next) {
            if (GpuMarkers.hasCoin(marker.kind())) { coins.put(marker, new Coin(symbols.get(marker.kind()))); }
        }
        byHex = coins.isEmpty() ? Map.of() : GpuMarkers.grouped(List.copyOf(coins.keySet()));
    }

    private void pack(Map<BoardScene.Pixels, Integer> counts, Map<BoardMarker.Kind, Integer> needed) {
        var kinds = List.copyOf(needed.keySet());
        var images = new ArrayList<>(counts.keySet());
        for (var kind : kinds) { images.add(GpuMarkers.artwork(kind)); }
        var patterns = new ArrayList<BoardScene.Pixels>();
        VulkanMaterials.UnitSurfaces materials = null;
        if (!counts.isEmpty()) {
            library.setDisplayMode(mode, false);
            models = new VulkanUnitParts(library, this::scene, surfaces, crowds);
            materials = models.prepare(patterns);
        }
        int capacity = counts.isEmpty() ? 0 : Math.max(4, scene.units().size());
        artwork = VulkanArtwork.pack(images, patterns, materials, scene.tiles().size() + 1, capacity);
        transitions = new float[4 * capacity];
        transitionOffset = capacity == 0 ? 0 : (int) artwork.surfaces().parameters()[1] * 4;
        transitioning = false;
        var vertices = new FloatArray();
        var indices = new IntArray();
        for (int draw = 0; draw < images.size(); draw++) {
            var image = images.get(draw);
            var kind = draw < counts.size() ? null : kinds.get(draw - counts.size());
            // Leave room for more of the same symbol without rebuilding the roster after each placement.
            int count = kind == null ? counts.get(image) : Math.max(4, Integer.highestOneBit(needed.get(kind)) * 2);
            var token = VulkanToken.create(image);
            var run = new VulkanUnitRun(runs, count, vertices.size / 16, indices.size, token.indices().length, token.radius());
            if (kind == null) {
                var group = new Group(token.visual(), run);
                groups.put(image, group);
                if (image == contact) { sensors = group; }
            } else {
                symbols.put(kind, new Symbol(token.visual(), run));
            }
            var local = UnitBounds.local(token.visual().instance);
            float sx = 2 / Math.max(.001f, local.getWidth());
            float sy = 2 / Math.max(.001f, local.getHeight());
            var tint = image == contact ? GpuColor.linear(GpuMarkers.color(GpuMarkers.SENSOR_RGB)) : null;
            float[] data = token.vertices();
            for (int i = 0; i < data.length; i += 16) {
                data[i + 6] *= (float) image.width() / artwork.tokens().width();
                data[i + 7] *= (float) image.height() / artwork.tokens().height();
                if (tint != null) {
                    // Both faces and the rim of a spinning contact carry the same solid marker color.
                    data[i + 8] = tint.r;
                    data[i + 9] = tint.g;
                    data[i + 10] = tint.b;
                }
                data[i + 12] = (data[i] - local.getCenterX()) * sx;
                data[i + 13] = (data[i + 1] - local.getCenterY()) * sy;
                data[i + 14] = data[i + 2] / MeepleVisual.HEIGHT;
                data[i + 15] = draw;
            }
            vertices.addAll(data);
            indices.addAll(token.indices());
        }
        if (models != null) { models.append(runs, vertices, indices); }
        int draws = runs.size();
        int[] jobs = new int[draws * JOB_WORDS], parts = new int[draws * PART_WORDS];
        int[] commands = new int[draws * COMMAND_WORDS];
        float[] bounds = new float[draws * 4];
        for (var run : runs) {
            writeJob(jobs, run.draw, run.first, run.first, 0);
            writePart(parts, run.draw, run.draw, 1, run.draw, run.first);
            writeCommand(commands, run.draw, run.length, 0, run.start, run.vertex, run.first);
            bounds[4 * run.draw + 3] = run.radius;
        }
        geometry = new VulkanScene.Batch(vertices.shrink(), indices.shrink(), new float[runs.getLast().end() * INSTANCE_FLOATS],
              jobs, parts, bounds, commands, null);
    }

    VulkanMaterials.Artwork artwork() { return artwork; }
    BoardScene scene() { return scene; }

    int uploadBytes(VulkanDevice gpu) { return geometry == null ? 0 : geometry.uploadBytes(gpu); }

    void upload(VulkanDevice gpu, VulkanInstancePass visibility, VulkanUploads uploads, boolean offsets,
          VulkanMaterials materials, VulkanShadow shadow, VulkanMeshPass depth, VulkanMeshPass ghost) {
        this.ghost = ghost;
        this.visibility = visibility;
        this.materials = materials;
        this.offsets = offsets;
        this.shadow = shadow;
        this.depth = depth;
        if (geometry != null) { uploadBatch(gpu, uploads); }
    }

    private void uploadBatch(VulkanDevice gpu, VulkanUploads uploads) {
        batch = geometry.upload(gpu, visibility, uploads, offsets);
        geometry = null;
        artwork = null;
    }

    /** Only after both frame slots retire. Keep the board, camera, pipelines and static shadow map. */
    void replace(VulkanDevice gpu, VulkanCommands commands, BoardScene next) {
        if (depth == null) { throw new IllegalStateException("No unit pipelines"); }
        if (next.units().stream().noneMatch(VulkanUnits::drawable)
              && next.markers().stream().noneMatch(marker -> GpuMarkers.hasCoin(marker.kind()))) {
            throw new IllegalArgumentException("Empty rosters require no artwork replacement");
        }
        long start = System.nanoTime();
        releaseBatch();
        prepare(next);
        long bytes = (long) artwork.uploadBytes() + uploadBytes(gpu);
        try (var uploads = VulkanUploads.streaming(gpu, commands, bytes)) {
            uploads.begin();
            materials.replaceArtwork(gpu, uploads, artwork);
            uploadBatch(gpu, uploads);
            var cmd = uploads.finish();
            // New artwork may be entirely anonymous. It may never trigger another shadow draw.
            restore(cmd, shadow, previous);
            restore(cmd, nearShadow, previousNear);
            restored = true;
            uploads.submit();
        }
        System.out.printf("Replaced unit artwork, %d upload bytes in %.1f ms%n", bytes, (System.nanoTime() - start) / 1e6);
    }

    /** Reuse the resident draws on view changes. A new assembly needs a replacement after earlier frames retire. */
    boolean display(UnitDisplayMode next) {
        if (mode == next) { return true; }
        mode = next;
        dirty = true;
        library.setDisplayMode(mode, false);
        return fits(scene);
    }

    /** A false result requests new artwork or more slots. Hide the old poses and shadows pending that revision. */
    boolean present(BoardScene presented, UnitPlayback timeline) {
        boolean sameMarkers = captured.equals(presented.markers());
        boolean ready = sameMarkers && scene.units() == presented.units() || fits(presented);
        scene = ready ? presented : presented.withUnits(List.of());
        if (!ready || !sameMarkers) { markers(ready ? presented.markers() : List.of()); }
        playback = timeline;
        combat.clear();
        dirty = true;
        poseRevision++;
        return ready;
    }

    GpuBattleStatus.Snapshot status() { return status; }

    void arrivals(GpuBattleCues next, GpuMovePlan.Snapshot move) {
        cues = next;
        if (status != null) { cues.trackDriveIns(status, move.walkedOn() ? move.entityId() : Entity.NONE); }
        // Include the first frame after a cue ends, so the last fractional step can't persist.
        dirty |= arriving;
        arriving = cues.arriving();
        dirty |= arriving;
    }

    void status(GpuBattleStatus.Snapshot next) {
        if (!dirty && status == next) { return; }
        status = next;
        BoardScene.Unit candidate = null;
        if (next != null && (next.phase().isDeployment() || next.phase().isMovement())) {
            // The source appends the placement after the occupants. Consult only units in this presentation.
            for (int i = scene.units().size() - 1; i >= 0; i--) {
                var unit = scene.units().get(i);
                // Only the current actor gets a preview. A standalone board may have no phase panel.
                if (next.actorId() != Entity.NONE && unit.id() != next.actorId()) { continue; }
                if (UnitPlacement.placingPreview(unit, next)) {
                    candidate = unit;
                    break;
                }
            }
        }
        if (candidate == placing) { return; }
        placing = candidate;
        dirty = true;
        poseRevision++;
    }

    private boolean fits(BoardScene presented) {
        if (presented.units().size() * 4 > transitions.length
              && presented.units().stream().anyMatch(VulkanUnits::drawable)) { return false; }
        if (!captured.equals(presented.markers())) {
            for (var entry : markerCounts(presented).entrySet()) {
                var symbol = symbols.get(entry.getKey());
                if (symbol == null || symbol.run().capacity < entry.getValue()) { return false; }
            }
        }
        for (var group : groups.values()) { group.required = 0; }
        for (var unit : presented.units()) {
            var image = image(unit);
            if (image == null) { continue; }
            var group = groups.get(image);
            if (group == null || ++group.required > group.poses.length) { return false; }
            if (VulkanUnitParts.supported(unit) && (models == null || !models.fits(unit))) { return false; }
        }
        return true;
    }

    private static void restore(VkCommandBuffer cmd, VulkanShadow map, Rectangle area) {
        if (map != null && !area.isEmpty()) {
            map.beginOverlay(cmd, area.x, area.y, area.width, area.height);
            map.end(cmd);
            area.setBounds(0, 0, 0, 0);
        }
    }

    void waves(Vector3 wind, Vector3 breeze, float gravity, float time) {
        losses.gravity(gravity);
        wavesChanged = wake != null && swell.update(wind, breeze, gravity, time);
    }

    void update(VkCommandBuffer cmd, BoardCamera camera, VulkanCamera frame, boolean thermal, float seconds,
          boolean refit, VulkanCamera nearLight, VulkanShadow near, boolean nearRefit, VulkanFlags flags, VulkanTrees trees) {
        nearShadow = near;
        float step = elapsed;
        elapsed = 0;
        clock += step;
        losses.advance(step, instant);
        boolean redraw = refit || restored;
        restored = false;
        if (refit) { previous.setBounds(0, 0, 0, 0); }
        if (nearRefit) { previousNear.setBounds(0, 0, 0, 0); }
        if (batch == null) {
            // A deployment zone or moving cloth can be visible before the first unit is placed.
            searchlights.clear();
            tactical = camera.tactical();
            if (marks != null) { marks.prepare(seconds, casualties(), cues == null ? List.of() : cues.notices()); }
            boolean changed = flags != null && (flags.update(cmd, List.of(), thermal || tactical) || previous.isEmpty());
            if (changed || trees.wide.changed || redraw) {
                shadows(cmd, frame, shadow, previous, flags, trees.wide);
            }
            if (near != null && (changed || redraw || nearRefit || trees.near.changed)) {
                shadows(cmd, nearLight, near, previousNear, flags, trees.near);
            }
            return;
        }
        float factor = camera.unitGrowth();
        boolean bob = afloat && wavesChanged;
        boolean rebuild = dirty || bob || transitioning || step > 0 && (modelsDrawn > 0 || previewAssembly != null || hovering || riders)
              || growth != factor || tactical != camera.tactical()
              || eid != thermal || overhead != camera.isTopDown();
        boolean moved = poseView != camera.revision();
        if (!rebuild && (modelsDrawn > 0 || previewAssembly != null) && moved) {
            rebuild = models.detailChanged(camera);
        }
        poseView = camera.revision();
        if (rebuild) {
            projection = null;
            searchlights.clear();
            modelsDrawn = 0;
            growth = factor;
            tactical = camera.tactical();
            overhead = camera.isTopDown();
            eid = thermal;
            visible = !coins.isEmpty();
            casters.inf();
            afloat = false;
            hovering = false;
            if (wake != null) { wake.reset(); }
            if (flags != null) {
                if (physical == null) { physical = new ArrayList<>(); }
                else { physical.clear(); }
            }
            for (var run : runs) { run.used = 0; }
            for (var group : groups.values()) {
                Arrays.fill(group.active, 0, group.used, null);
                Arrays.fill(group.assemblies, 0, group.used, null);
                Arrays.fill(group.shown, 0, group.used, null);
                Arrays.fill(group.positions, 0, group.used, null);
                group.used = 0;
            }
            preview = null;
            previewAssembly = null;
            boolean clearing = transitioning;
            if (clearing) { Arrays.fill(transitions, 0); }
            transitioning = false;
            holograms.clear();
            boolean markPoses = marks != null && (dirty || bob || clearing);
            if (markPoses) { marks.clearPoses(); }
            var stacks = UnitPlacement.stackOffsets(scene, unit -> unit == placing);
            var attacks = playback.attacks();
            losses.begin(scene, playback, library, mode, clock, instant);
            combat.clear();
            animators.clear();
            grips.clear();
            riders = playback.attachment() != null && !playback.attachment().bay()
                  || scene.units().stream().anyMatch(unit -> unit.attachment() != null);
            boolean defer = riders || !attacks.isEmpty() || !tactical && scene.units().stream().anyMatch(UnitAnimator::troops);
            terrain(attacks);
            if (outlines != null) { outlines.begin(scene, coins.size()); }
            int id = scene.tiles().size();
            for (var unit : scene.units()) {
                id++;
                var image = image(unit);
                if (image == null) { continue; }
                var death = VulkanUnitLosses.death(attacks, unit);
                boolean destroyed = death == null ? unit.dead() || playback.reviewedDead(unit) : death.seconds >= 0;
                boolean rebuilt = destroyed && death == null && playback.builds();
                float ghost = destroyed ? playback.ghost(unit, death, rebuilt) : 0;
                if (destroyed && ghost == 0) { continue; }
                var group = groups.get(image);
                var shift = stacks.get(unit.id());
                var travel = UnitPlacement.travel(scene, unit, playback, shift);
                if (arriving) { travel = cues.walkOn(scene, unit, travel); }
                float built = rebuilt ? playback.built() : 1;
                if (cues != null && unit != placing) {
                    built = Math.min(built, UnitPlayback.materialized(cues.materializeStart(unit.id())));
                }
                pose(camera, group, unit, travel, id, step, defer, ghost, built);
                if (markPoses && unit != placing && !destroyed) { marks.pose(unit, travel, shift); }
                visible |= unit != placing;
            }
            crowds.pack(scene, combat);
            if (!pending.isEmpty()) { finishPoses(camera, attacks); }
            if (clearing || transitioning) { materials.unitEffects(cmd, transitionOffset, transitions); }
            if (!riders) { attachments.clear(); }
            dirty = false;
        }
        if (marks != null) { marks.prepare(seconds, casualties(), cues == null ? List.of() : cues.notices()); }
        boolean changed = false, relight = redraw;
        boolean contacts = sensors != null && sensors.used > 0;
        if (rebuild || markerLayout || (contacts || !coins.isEmpty()) && (moved || !GpuMarkers.flat(camera.camera))) {
            if (contacts) { faceSensors(camera, seconds); }
            if (!coins.isEmpty()) { faceCoins(camera, seconds, rebuild || moved || contacts || markerLayout); }
            markerLayout = false;
            for (var run : runs) {
                boolean symbol = sensors != null && run == sensors.run
                      || run.draw >= groups.size() && run.draw < groups.size() + symbols.size();
                if ((!rebuild && !symbol) || !run.changed()) { continue; }
                if (!changed) { batch.beginUpdates(cmd); }
                if (!relight && !symbol) { relight = run.shadowChanged(); }
                if (!symbol && wake != null) { wake.invalidate(run); }
                run.write(cmd, batch);
                uploadedRuns++;
                changed = true;
            }
            if (rebuild || changed) { poseRevision++; }
            if (changed) { batch.endUpdates(cmd); }
        }
        if (flags != null) {
            relight |= flags.update(cmd, physical, thermal || tactical) || previous.isEmpty();
        }
        boolean wideMoved = relight || trees.wide.changed;
        boolean nearMoved = near != null && (relight || nearRefit || trees.near.changed);
        if (wideMoved) { shadows(cmd, frame, shadow, previous, flags, trees.wide); }
        if (nearMoved) { shadows(cmd, nearLight, near, previousNear, flags, trees.near); }
        // An entirely hidden squad can rejoin the draw prefix at the start of disembarking. Its empty run
        // already reached the GPU, but the old indirect command still describes its last visible frame.
        if (visible && (changed || wideMoved || nearMoved || culledDraws != drawCount()
              || !Arrays.equals(culledPlanes, frame.planes))) {
            cull(cmd, frame);
        }
    }

    void cull(VkCommandBuffer cmd, VulkanCamera view) {
        if (!visible) { return; }
        culledDraws = drawCount();
        batch.cullPrefix(cmd, view.planes, 0, culledDraws, 0);
        System.arraycopy(view.planes, 0, culledPlanes, 0, culledPlanes.length);
    }

    /** Restore the previous footprint once, then redraw every moving caster that can overlap it. */
    private void shadows(VkCommandBuffer cmd, VulkanCamera frame, VulkanShadow shadow, Rectangle previous,
          VulkanFlags flags, VulkanTrees.Layer foliage) {
        moving.inf();
        if (casters.isValid()) { moving.ext(casters); }
        if (flags != null) {
            for (var flag : flags.flags) { moving.ext(flag.posed); }
        }
        if (moving.isValid()) { frame.shadowArea(moving, shadow.size(), footprint); }
        else { footprint.setBounds(0, 0, 0, 0); }
        if (foliage.active) {
            if (footprint.isEmpty()) { footprint.setBounds(foliage.area); }
            else { footprint.add(foliage.area); }
        }
        if (footprint.isEmpty()) {
            restore(cmd, shadow, previous);
            return;
        }
        if (casters.isValid()) { batch.cullPrefix(cmd, frame.lightPlanes, 0, drawCount(), 0); }
        if (foliage.active) { foliage.cull(cmd, frame); }
        if (casters.isValid() || foliage.active) { VulkanInstancePass.beforeDraw(cmd); }
        shadowPasses++;
        shadow.beginOverlay(cmd, previous.x, previous.y, previous.width, previous.height);
        if (casters.isValid()) {
            depth.bind(cmd, shadow.size(), shadow.size(), frame.camera);
            batch.draw(cmd, depth, 0, drawCount());
        }
        if (foliage.active) { foliage.draw(cmd, frame, shadow.size()); }
        if (flags != null) { flags.shadow(cmd, shadow.size(), frame); }
        previous.setBounds(footprint);
        shadow.end(cmd);
        if (casters.isValid() || foliage.active) { VulkanInstancePass.beforeRewrite(cmd); }
    }

    private void pose(BoardCamera camera, Group group, BoardScene.Unit unit, UnitPlacement travel,
          int id, float seconds, boolean defer, float ghost, float built) {
        int slot = group.used;
        if (unit != placing && ghost == 0) {
            group.shown[slot] = unit;
            group.positions[slot] = travel.position();
            group.used++;
        }
        var position = travel.position();
        var tile = scene.tile(unit.location().coords());
        var under = BoardGeometry.tile(scene, position.x, position.y);
        boolean airborne = travel.sample().airborne(unit);
        float deck = UnitPlacement.ground(scene, tile, under, position, airborne, ground.bridges()::get);
        position.z += deck;
        if (wake != null && !tactical && !eid && deck == 0 && BoardSwell.canFloat(unit, travel.sample())
              && BoardSwell.afloat(under, position)) {
            afloat = true;
            position.z += swell.offset(position);
        }
        var bay = playback.bay(unit);
        // The playback lists a passenger after its carrier, which already stands in this frame's pose.
        var carrier = bay == null ? null : drawn(bay.event.carrier());
        var door = carrier == null ? null : UnitAttachmentMotion.door(carrier.shape(), carrier.pose());
        boolean resting = !airborne && (travel.motion() == null || !travel.motion().isMoving()) && tile != null;
        boolean waiting = resting && UnitAnimator.waiting(unit);
        var assembly = models != null && !tactical
              ? models.pose(camera, unit, travel, playback, door, clock, seconds, instant, previewDamage) : null;
        GpuUnitInstance instance;
        if (assembly != null) {
            instance = assembly.rig().instance;
            if (riders) { animators.put(unit.id() + ":" + unit.part(), assembly.rig().animator); }
        } else {
            if (group.poses[slot] == null) { group.poses[slot] = new GpuUnitInstance(group.model); }
            // A rebuilt token is never a pick target. Its slot may be reused by a living unit later this frame.
            instance = ghost > 0 ? new GpuUnitInstance(group.model) : group.poses[slot];
            if (unit.sensorContact()) {
                if (outlines != null && unit != placing && GpuMarkers.outlineEnabled(BoardMarker.Kind.SENSOR_CONTACT)) {
                    outlines.add(id, unit, null, instance);
                }
                // Only faceSensors supplies this transform. A blip must never enter the combat lookup.
                group.active[slot] = instance;
                group.run.records[group.run.used++ * INSTANCE_FLOATS + 15] = id;
                return;
            }
            var placement = travel.placement();
            if (resting && !waiting) { UnitPlacement.pit(scene, tile, surfaces, position); }
            var anchor = MeepleAnimator.place(group.model, instance, placement, travel.sample(), camera.camera, position,
                  travel.facing(), playback.conversion(), overhead);
            UnitScreenScale.grow(placement, instance, anchor, growth);
        }
        if (door != null && (assembly == null || !assembly.rig().walkedBay())) { bay.slide(instance.transform, door); }
        if (waiting) { UnitPlacement.hide(scene, tile, surfaces, instance, position); }
        var shove = playback.pushedOff(unit);
        float opacity = shove == null ? ghost == 0 ? 1 : ghost : shove.posePushedOff(instance);
        if (airborne && built >= 1 && shove == null) {
            hovering = true;
            float lift = UnitAnimator.hoverOffset(clock, unit.id(), unit.part());
            position.z += lift;
            instance.transform.trn(0, 0, lift);
        }
        if (unit == placing) {
            // A later occupant can reuse this token slot. Only the preview needs this transform.
            preview = group;
            previewAssembly = assembly;
            ghostTransform.set(instance.transform);
            hazard = UnitPlacement.hazard(tile) != null;
            return;
        }
        if (built < 1 || opacity < 1) {
            var bounds = UnitBounds.world(instance);
            int at = (id - scene.tiles().size() - 1) * 4;
            transitions[at] = 1 - built;
            transitions[at + 1] = bounds.min.z;
            transitions[at + 2] = Math.max(.001f, bounds.getDepth());
            transitions[at + 3] = 1 - opacity;
            transitioning = true;
            if (built < 1) { holograms.add(new Hologram(new Drawn(group, assembly, instance.transform), 1 - built)); }
        }
        if (assembly != null) { modelsDrawn++; }
        if (ghost > 0) {
            id = -id; // Keep all the rendered geometry, excluding its ID and shadow.
        } else {
            group.active[slot] = instance;
            group.assemblies[slot] = assembly;
            losses.shown(unit, instance, travel);
            if (outlines != null && !tactical) { outlines.add(id, unit, under, instance); }
        }
        if (defer) {
            combat.put(unit.id() + ":" + unit.part(), instance);
            pending.add(new CombatPose(unit, instance, assembly, group.run, id));
        } else {
            writePose(unit, instance, assembly, group.run, id);
        }
    }

    private void finishPoses(BoardCamera camera, List<UnitAttack> attacks) {
        for (var pose : pending) {
            if (pose.assembly() == null) {
                MeepleAnimator.attacks(pose.unit(), pose.instance(), attacks, combat, false);
            }
        }
        for (var pose : pending) {
            if (pose.assembly() != null) {
                pose.assembly().rig().aim(pose.unit(), attacks, combat, picking);
            }
        }
        if (riders) {
            attachments.place(scene, library, combat, animators, playback.attachment(), camera.camera, grips, clock);
        }
        for (var pose : pending) {
            writePose(pose.unit(), pose.instance(), pose.assembly(), pose.token(), pose.id());
        }
        pending.clear();
    }

    private void writePose(BoardScene.Unit unit, GpuUnitInstance instance, VulkanUnitParts.Assembly assembly,
          VulkanUnitRun token, int id) {
        if (id > 0 && !eid && !tactical) {
            var bounds = UnitBounds.world(instance);
            casters.ext(bounds);
            if (assembly != null) { searchlights.add(ground, unit.model(), assembly.rig(), bounds); }
            // Keep physical poses separate from the camera-dependent sensor and marker layout.
            if (physical != null && !unit.sensorContact()) { physical.add(bounds); }
            if (wake != null && !unit.sensorContact()) { wake.pose(unit, id, instance, bounds); }
        }
        if (assembly != null) {
            models.write(assembly, unit, id, eid);
        } else if (!eid && !tactical && VulkanUnitParts.supported(unit)) {
            models.writeToken(unit, token, instance.transform, previewDamage, id);
        } else {
            token.transform(token.used, instance.transform, eid ? 2 : tactical ? 1 : 0,
                  GpuThermalUnits.intensity(unit.heat()));
            token.records[token.used++ * INSTANCE_FLOATS + 15] = id;
        }
    }

    void stir(VkCommandBuffer cmd, Vector3 wind, float time) {
        if (wake != null) { wake.update(cmd, materials, wind, time, runs, batch); }
    }

    void route(GpuMoveRoute.Ghost next) { plotted = next; }

    private void ghostColor(boolean hazard) {
        var color = hazard ? UnitPlacement.HAZARD : UnitPlacement.GHOST;
        var glow = hazard ? UnitPlacement.HAZARD_GLOW : UnitPlacement.GHOST_GLOW;
        ghostPush[19] = GpuColor.linear(glow.r);
        ghostPush[23] = GpuColor.linear(glow.g);
        ghostPush[27] = GpuColor.linear(glow.b);
        ghostPush[28] = GpuColor.linear(color.r);
        ghostPush[29] = GpuColor.linear(color.g);
        ghostPush[30] = GpuColor.linear(color.b);
        ghostPush[31] = UnitPlacement.GHOST_OPACITY;
    }

    private void faceSensors(BoardCamera camera, float seconds) {
        for (int i = 0; i < sensors.used; i++) {
            var m = sensors.poses[i].transform;
            GpuMarkers.transform(m, camera.camera, sensors.positions[i], seconds,
                  sensorSize(camera, sensors.shown[i]), .5f * BoardGeometry.hexScale());
            m.scale(1, 1, 1 / MeepleVisual.HEIGHT);
            sensors.run.transform(i, m, 3, 0);
        }
    }

    private float sensorSize(BoardCamera camera, BoardScene.Unit sensor) {
        return GpuMarkers.sensorSize(camera.camera, byHex.getOrDefault(sensor.location().coords(), List.of()).size());
    }

    void carry(GpuBots.Waypoint flag, Vector3 point) {
        if (flag == null || point == null) {
            if (drag == GpuMarkers.Drag.NONE) { return; }
            drag = GpuMarkers.Drag.NONE;
        } else {
            drag = new GpuMarkers.Drag(flag::flaggedBy, point);
        }
        // Picking changes immediately, including during a drag before the next frame has been recorded.
        poseRevision++;
        markerLayout = true;
    }

    private void faceCoins(BoardCamera camera, float seconds, boolean layout) {
        if (outlines != null) { outlines.beginCoins(); }
        if (layout) {
            posed.begin();
            occupied.clear();
            for (var group : groups.values()) {
                for (int i = 0; i < group.used; i++) { occupied.add(posed.get(group.active[i])); }
            }
            drag.place(byHex.values(), occupied, camera.camera, (marker, view, support, size) -> {
                var coin = coins.get(marker);
                coin.support = support;
                coin.size = size;
            });
        }
        for (var symbol : symbols.values()) { symbol.run().used = 0; }
        for (var entry : coins.entrySet()) {
            var marker = entry.getKey();
            var coin = entry.getValue();
            var m = coin.pose.transform;
            GpuMarkers.transform(m, camera.camera, coin.support, seconds, coin.size,
                  BoardGeometry.level() * GpuMarkers.CLEARANCE_LEVELS);
            m.scale(1, 1, 1 / MeepleVisual.HEIGHT);
            if (outlines != null && GpuMarkers.outlineEnabled(marker.kind())) { outlines.coin(coin.pose); }
            int slot = coin.run.used++;
            // BoardMarker stores RGB24, exactly representable in the instance's tint float.
            coin.run.transform(slot, m, 4, marker.rgb());
            coin.run.records[slot * INSTANCE_FLOATS + 15] = VulkanScene.id(scene, marker.coords());
        }
    }

    private int drawCount() { return modelsDrawn == 0 ? groups.size() + symbols.size() : runs.size(); }

    int draw(VkCommandBuffer cmd, VulkanMeshPass pipeline) {
        return visible ? batch.draw(cmd, pipeline, 0, drawCount()) : 0;
    }

    int drawOverlays(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera) {
        int calls = visible && outlines != null && !tactical ? outlines.draw(cmd, target, camera, this) : 0;
        if (fragments != null) {
            calls += fragments.draw(cmd, target, camera, casualties(), image -> {
                var group = groups.get(image);
                return group == null ? -1 : group.run.draw;
            });
        }
        if (marks != null) { calls += marks.draw(cmd, target, camera, tactical); }
        if (batch == null || preview == null && plotted == null && holograms.isEmpty()) { return calls; }
        // A route ghost and a walk-on preview share the retained geometry. Neither changes IDs or shadows.
        batch.beginOverlay(cmd, target, ghost);
        try {
            for (var copy : holograms) {
                var drawn = copy.drawn();
                ghostColor(false);
                ghostPush[31] *= copy.opacity();
                calls += drawPreview(cmd, camera, drawn.group(), drawn.assembly(), drawn.pose());
            }
            if (preview != null && (plotted == null || !plotted.arrival().coords().equals(placingHex()))) {
                ghostColor(hazard);
                calls += drawPreview(cmd, camera, preview, previewAssembly, ghostTransform);
            }
            if (plotted != null) { calls += drawDestination(cmd, camera); }
        } finally {
            target.end(cmd);
        }
        return calls;
    }

    private int drawDestination(VkCommandBuffer cmd, VulkanCamera camera) {
        var mover = drawn(plotted.mover());
        if (mover == null) { return 0; }
        ghostColor(false);
        float surge = marks == null ? 0 : marks.pulse.surge();
        if (surge > 0) {
            var glow = marks.pulse.arrivalColor(new Color()).mul(surge * GpuRoutePulse.GHOST_SURGE)
                  .add(UnitPlacement.GHOST_GLOW);
            ghostPush[19] = GpuColor.linear(glow.r);
            ghostPush[23] = GpuColor.linear(glow.g);
            ghostPush[27] = GpuColor.linear(glow.b);
            ghostPush[31] += (1 - ghostPush[31]) * Math.min(1, surge) * GpuRoutePulse.GHOST_SURGE_OPACITY;
        }
        plotted.place(destination, mover.pose());
        return drawPreview(cmd, camera, mover.group(), mover.assembly(), destination);
    }

    /** Null for a sensor contact or a unit this frame does not draw. */
    private Drawn drawn(BoardScene.Unit unit) {
        if (unit.sensorContact()) { return null; }
        if (preview != null && unit.equals(placing)) {
            return new Drawn(preview, previewAssembly, ghostTransform);
        }
        var group = groups.get(unit.image());
        if (group == null) { return null; }
        for (int i = 0; i < group.used; i++) {
            var shown = group.shown[i];
            if (shown.id() == unit.id() && shown.part() == unit.part()) {
                return new Drawn(group, group.assemblies[i], group.active[i].transform);
            }
        }
        return null;
    }

    /** The hex of the route's ghost when the pointer is on it, else null. */
    Coords pickGhost(Ray ray) {
        var mover = plotted == null ? null : drawn(plotted.mover());
        if (mover == null) { return null; }
        plotted.place(destination, mover.pose());
        return picking.distance(new ModelInstance(mover.shape(), destination), ray) < Float.POSITIVE_INFINITY
              ? plotted.arrival().coords() : null;
    }

    /** Where the model a drag on {@code from} turns stands: the route's ghost there, else the selected unit. */
    Vector3 turnPivot(Coords from) {
        if (plotted != null && from.equals(plotted.arrival().coords())) {
            var mover = drawn(plotted.mover());
            if (mover != null) {
                plotted.place(destination, mover.pose());
                return destination.getTranslation(new Vector3());
            }
        }
        for (var unit : scene.units()) {
            var selected = unit.id() == scene.selectedId() && from.equals(unit.location().coords()) ? drawn(unit) : null;
            if (selected != null) { return selected.pose().getTranslation(new Vector3()); }
        }
        return null;
    }

    private int drawPreview(VkCommandBuffer cmd, VulkanCamera camera, Group group, VulkanUnitParts.Assembly assembly,
          Matrix4 root) {
        if (assembly == null) {
            drawGhost(cmd, camera, group.run, root);
            return 1;
        }
        int calls = 0;
        for (var joint : assembly.joints()) {
            if (!joint.visible(assembly.rig().instance)) { continue; }
            drawGhost(cmd, camera, joint.run(), jointPose.set(root).mul(joint.node().globalTransform));
            calls++;
        }
        return calls;
    }

    private void drawGhost(VkCommandBuffer cmd, VulkanCamera camera, VulkanUnitRun run, Matrix4 transform) {
        // ghost.vert receives MVP, the model axes with the glow in W, then the linear tint and opacity.
        System.arraycopy(camera.camera, 0, ghostPush, 0, 16);
        Matrix4.mul(ghostPush, transform.val);
        for (int i = 0; i < 12; i += 4) {
            System.arraycopy(transform.val, i, ghostPush, 16 + i, 3);
        }
        batch.drawOverlay(cmd, ghost, run.start, run.length, run.vertex, ghostPush);
    }

    /** Use the poses selected for this draw. Stacked labels follow their displaced tokens, unlike the rings. */
    GpuHud.HudView hudView(BoardCamera camera, float stageWidth, float scale, boolean busy, GpuBoardClicks.Pick hovered,
          int hoveredUnit, GpuFireOrders.Snapshot fire) {
        if (projection == null || !projection.matches(scene, camera, stageWidth, scale)) {
            projection = new GpuHudProjection(scene, camera, stageWidth, scale);
            if (visible && !dirty) {
                for (var group : groups.values()) {
                    for (int slot = 0; slot < group.used; slot++) {
                        var unit = group.shown[slot];
                        if (unit.part() > 0) { continue; }
                        var position = group.positions[slot];
                        projection.unit(unit, position, hudAnchor(camera, unit, group.active[slot], position));
                    }
                }
            }
        }
        return projection.view(busy, hovered.coords(), hoveredUnit, fire);
    }

    private Vector3 hudAnchor(BoardCamera camera, BoardScene.Unit unit, GpuUnitInstance instance, Vector3 position) {
        var grip = grips.get(unit);
        if (grip != null) { return grip; }
        if (tactical) {
            var north = GpuUnitBases.oval(scene, unit).rim(0);
            return position.cpy().add(north.x, north.y, 0);
        }
        if (unit.sensorContact()) {
            // The centre of a spinning contact stays fixed, even as its mesh turns.
            float size = sensorSize(camera, unit);
            return GpuMarkers.center(position, size, .5f * BoardGeometry.hexScale()).mulAdd(camera.camera.up, size / 2);
        }
        return instance.visual().anchor(instance, camera.camera);
    }

    int poseRevision() { return poseRevision; }

    BoundingBox visibleCasters() { return visible && casters.isValid() ? casters : null; }

    BoardScene.Unit pick(Ray ray) {
        // A concealment may arrive between input polling and recording the new poses.
        if (dirty) { return null; }
        float nearest = Float.POSITIVE_INFINITY;
        BoardScene.Unit picked = null;
        for (var group : groups.values()) {
            for (int i = 0; i < group.used; i++) {
                float distance = picking.distance(group.active[i], ray);
                if (distance < nearest) {
                    nearest = distance;
                    picked = group.shown[i];
                }
            }
        }
        return picked;
    }

    boolean labels(GpuMarkers.Labels labels) {
        if (!labels.begin(dirty ? List.of() : captured)) { return false; }
        coins.forEach((marker, coin) -> labels.add(marker, coin.pose, coin.size));
        return true;
    }

    /** Units have first refusal. A symbol can only beat terrain behind its actual posed cutout. */
    BoardMarker pickMarker(Ray ray, float nearerThan) {
        if (dirty) { return null; }
        BoardMarker picked = null;
        for (var entry : coins.entrySet()) {
            if (drag.carries(entry.getKey())) { continue; }
            float distance = picking.distance(entry.getValue().pose, ray);
            if (distance < nearerThan) {
                nearerThan = distance;
                picked = entry.getKey();
            }
        }
        return picked;
    }

    @Override
    public void close() {
        if (fragments != null) { fragments.close(); }
        losses.close();
        releaseBatch();
    }

    private void releaseBatch() {
        if (batch != null) {
            batch.close();
            batch = null;
        }
        dirty = true;
        visible = false;
        preview = null;
        previewAssembly = null;
        holograms.clear();
        placing = null;
        plotted = null;
        sensors = null;
        projection = null;
        picking.clear();
        attachments.geometryChanged();
        animators.clear();
        grips.clear();
        combat.clear();
        pending.clear();
        if (marks != null) { marks.clearPoses(); }
        groups.values().forEach(group -> losses.release(group.model));
        groups.clear();
        markers(List.of());
        symbols.values().forEach(symbol -> symbol.model().dispose());
        symbols.clear();
        posed.begin();
        occupied.clear();
        runs.clear();
        models = null;
        culledDraws = 0;
        modelsDrawn = 0;
    }
}
