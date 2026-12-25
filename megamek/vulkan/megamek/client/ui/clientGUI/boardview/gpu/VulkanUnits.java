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
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.client.ui.clientGUI.boardview.gpu.VulkanUnitPage.Group;
import megamek.client.ui.clientGUI.boardview.gpu.VulkanUnitPage.Symbol;
import megamek.client.ui.widgets.Batch;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanInstancePass;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanShadow;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanUploads;

/** A revision's artwork and CPU picking meshes. Only the poses of the currently presented units reach the GPU. */
final class VulkanUnits implements AutoCloseable {
    private static final MMLogger LOGGER = MMLogger.create(VulkanUnits.class);
    /** Keep draw order and picking IDs while aim and impact wait for all the base poses. */
    private record CombatPose(BoardScene.Unit unit, GpuUnitInstance instance, VulkanUnitParts.Assembly assembly,
          VulkanUnitRun token, int id) { }

    /** A unit as this frame draws it: standing on the board, or as the preview the pointer still places. */
    private record Drawn(Group group, VulkanUnitParts.Assembly assembly, Matrix4 pose) {
        UnitPose shape() { return assembly == null ? group.model.restPose() : assembly.rig().instance; }
    }

    private record Hologram(Drawn drawn, float opacity) { }
    private final List<Hologram> holograms = new ArrayList<>();

    private static final class Coin {
        final GpuUnitInstance instance;
        final VulkanUnitRun run;
        Vector3 support;
        float size;

        Coin(Symbol symbol) {
            instance = new GpuUnitInstance(symbol.model());
            run = symbol.run();
        }
    }

    private final List<VulkanUnitPage> pages = new ArrayList<>();
    private final List<Group> groups = new ArrayList<>();
    private final Map<BoardScene.Unit, Group> assigned = new IdentityHashMap<>();
    private final List<VulkanUnitRun> runs = new ArrayList<>();
    private final List<CombatPose> pending = new ArrayList<>();
    private final Map<String, GpuUnitInstance> combat = new HashMap<>();
    private final Function<BoardScene.Unit, UnitPose> combatPose = unit -> GpuUnitInstance.pose(combat, unit);
    private final VulkanUnitLosses losses;
    private VulkanCasualtyPass fragments;
    private final BoardSurface.Cache surfaces = new BoardSurface.Cache();
    private final HexCrowds crowds = new HexCrowds();
    private final UnitAttachments attachments = new UnitAttachments(surfaces);
    private final Map<String, UnitAnimator> animators = new HashMap<>();
    private final Map<BoardScene.Unit, Vector3> grips = new HashMap<>();
    private final Map<String, GpuUnitInstance> combatView = Collections.unmodifiableMap(combat);
    private final Function<Ray, BoardGeometry.Hit> landscape;
    private final BiFunction<Ray, Float, BoardGeometry.Hit> segment;
    private UnitDisplayMode mode;
    private boolean streaming;
    private VulkanDevice gpu;
    private final List<BoardScene.Unit> loading = new ArrayList<>();
    private final List<BoardScene.Unit> incoming = new ArrayList<>();
    private final IdentityHashMap<VkCommandBuffer, VulkanUploads> staging = new IdentityHashMap<>();
    private int readyFrames;
    private float[] transitions = new float[0];
    private boolean transitioning;
    private final GpuUnitModels library;
    private final VulkanArtwork baseArtwork;
    final VulkanSearchlights searchlights = new VulkanSearchlights();
    private int modelsDrawn, culledDraws;
    private long poseView = -1;
    private final VulkanScene.Picking ground;
    private final Map<Coords, List<VulkanBuildingPick>> decks = new HashMap<>();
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
    final UnitBounds.Frame posedBounds = new UnitBounds.Frame();
    private List<BoundingBox> physical;
    VulkanWake wake;
    private final BoardSwell swell = new BoardSwell();
    private boolean afloat, wavesChanged, hovering, riders;
    private final List<BoundingBox> occupied = new ArrayList<>();
    private List<BoardMarker> captured = List.of();
    private Map<Coords, List<BoardMarker>> byHex = Map.of();
    private GpuHudProjection projection;
    private final float[] culledPlanes = new float[PLANE_FLOATS];
    private VulkanInstancePass visibility;
    private VulkanMaterials materials;
    private boolean offsets;
    private VulkanShadow shadow, nearShadow;
    private VulkanMeshPass depth, ghost;
    private GpuBattleStatus.Snapshot status;
    private GpuBattleCues cues;
    private boolean arriving;
    private BoardScene.Unit placing;
    private UnitPlacement.StackOffset[] stackOffsets;
    private float stackWidth;
    private Group preview;
    private VulkanUnitParts.Assembly previewAssembly;
    private final float[] ghostPush = new float[32];
    private final Matrix4 ghostTransform = new Matrix4(), destination = new Matrix4(), jointPose = new Matrix4();
    private boolean hazard;
    private GpuMoveRoute.Ghost plotted;
    private GpuFacingRing.Preview facing;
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
    private int sizeRevision;
    VulkanUnitVisibility outlines;
    private float growth;
    private int uploadedRuns, shadowPasses;
    private boolean restored;

    void marks(VulkanBoardUi ui, BoardSource.Frame presented, GpuHudState hud, int hovered, Coords hex,
          BoardSource.UiPreferences.Overlays overlays) throws IOException {
        if (!Objects.equals(facing, hud.facingPreview)) {
            facing = hud.facingPreview;
            dirty = true;
        }
        if (marks == null) {
            marks = ui.marks(ground);
            dirty = true;
        }
        marks.update(presented, hud, hovered, hex,
              BoardFiringGeometry.HIDE_TARGET_ARROWS_DURING_ATTACKS && !playback.attacks().isEmpty(), playback,
              overlays);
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
        return !tactical && library.hasInfantryTransports(unit);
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
    int modelDraws() {
        int count = 0;
        for (var page : pages) { count += page.models.draws(); }
        return count;
    }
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
    GpuUnitInstance posed(int unitId) {
        if (dirty || !visible) { return null; }
        for (var group : groups) {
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
            for (var group : groups) {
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
                splashes.suits(scene, release, combatPose.apply(release.event.before()));
            }
            if (splashes != null) {
                for (var casualty : casualties()) { splashes.debris(scene, casualty); }
            }
        }
        jets.endFrame();
    }

    /** Draw from the current pose, after the sensor contacts have also been placed. */
    void stems(VulkanShapes lines) {
        if (dirty || !visible) { return; }
        var top = new Vector3();
        for (var group : groups) {
            for (int i = 0; i < group.used; i++) {
                var unit = group.shown[i];
                if (!unit.airborne()) { continue; }
                var instance = group.active[i];
                var tile = scene.tile(unit.location().coords());
                if (instance == null || tile == null) { continue; }
                instance.transform.getTranslation(top);
                var motion = playback.motions.get(unit.id());
                float ground = UnitAnimator.tetherGround(unit, tile.elevation(), top,
                      motion != null && motion.isMoving());
                if (ground < top.z) { lines.line(top.x, top.y, top.z, top.x, top.y, ground, 1); }
            }
        }
    }

    /** Current identified poses for effects, valid after update and only during playback of an attack. */
    Map<String, GpuUnitInstance> combatInstances() {
        return dirty || playback.attacks().isEmpty() ? Map.of() : combatView;
    }

    VulkanUnits(VulkanScene.Picking ground, UnitDisplayMode mode, GpuUnitModels library,
          VulkanArtwork baseArtwork, boolean streaming) {
        this.mode = mode;
        this.ground = ground;
        surfaces.installed(ground.surfaces()::get);
        for (var part : ground.buildings()) {
            var deck = part.deck();
            if (deck != null) { decks.computeIfAbsent(part.owner(), ignored -> new ArrayList<>()).add(deck); }
        }
        losses = new VulkanUnitLosses(ground);
        this.library = library;
        this.baseArtwork = baseArtwork;
        streaming(streaming);
        landscape = ground::hit;
        segment = ground::segment;
        prepare(ground.scene());
    }

    /** Live boards assemble models between frames. A one-shot capture resolves every draw up front. */
    void streaming(boolean enabled) {
        streaming = enabled;
        library.setDisplayMode(mode, enabled);
    }

    int pages() { return pages.size(); }

    private void prepare(BoardScene next) {
        scene = next;
        int capacity = next.units().size();
        if (streaming) { capacity = Math.max(128, capacity * 2); }
        else if (capacity > 0) { capacity = Math.max(4, capacity); }
        transitions = new float[4 * capacity];
        transitioning = false;
        var counts = new LinkedHashMap<BoardScene.Pixels, Integer>();
        int drawable = 0;
        for (var unit : scene.units()) {
            var image = image(unit);
            if (image == null) { continue; }
            counts.merge(image, 1, Integer::sum);
            drawable++;
        }
        var needed = markerCounts(next);
        if (drawable == 0 && needed.isEmpty()) {
            baseArtwork.clear();
            return;
        }
        // Any identified token may become an anonymous contact without a new artwork upload.
        if (drawable > 0) { counts.put(sensorImage(), streaming ? capacity : drawable); }
        try {
            needed.forEach((kind, count) -> markerSlots.merge(kind, count, Math::max));
            var visible = new HashSet<Integer>();
            for (var unit : scene.units()) {
                if (VulkanUnitParts.supported(unit)) { visible.add(unit.id()); }
            }
            library.retainAssemblies(visible);
            pack(counts, markerSlots, scene.units());
            if (streaming) {
                for (var unit : scene.units()) {
                    if (waiting(unit)) { loading.add(unit); }
                }
            }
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

    private VulkanUnitPage pack(Map<BoardScene.Pixels, Integer> counts, Map<BoardMarker.Kind, Integer> needed,
          List<BoardScene.Unit> roster) {
        var page = new VulkanUnitPage(new VulkanUnitParts(library, this::scene, surfaces, crowds));
        pages.add(page);
        page.pack(pages.size() == 1 ? baseArtwork : new VulkanArtwork(), counts, needed, symbols, contact, roster,
              scene.tiles().size() + 1, transitions.length / 4, pages);
        runs.addAll(page.runs);
        groups.addAll(page.groups.values());
        if (sensors == null) { sensors = page.groups.get(contact); }
        for (var unit : roster) {
            var image = image(unit);
            if (image != null) { assigned.put(unit, page.groups.get(image)); }
        }
        return page;
    }

    VulkanMaterials.Artwork artwork() { return pages.isEmpty() ? null : pages.getFirst().artwork; }
    BoardScene scene() { return scene; }
    int uploadBytes(VulkanDevice gpu) { return pages.isEmpty() ? 0 : pages.getFirst().uploadBytes(gpu); }

    void upload(VulkanDevice gpu, VulkanInstancePass visibility, VulkanUploads uploads, boolean offsets,
          VulkanMaterials materials, VulkanShadow shadow, VulkanMeshPass depth, VulkanMeshPass ghost) {
        this.gpu = gpu;
        this.ghost = ghost;
        this.visibility = visibility;
        this.materials = materials;
        this.offsets = offsets;
        this.shadow = shadow;
        this.depth = depth;
        if (!pages.isEmpty()) { pages.getFirst().upload(gpu, visibility, uploads, offsets); }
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
        long bytes = (long) artwork().uploadBytes() + uploadBytes(gpu);
        try (var uploads = VulkanUploads.streaming(gpu, commands, bytes)) {
            uploads.begin();
            materials.replaceArtwork(gpu, uploads, artwork());
            pages.getFirst().upload(gpu, visibility, uploads, offsets);
            var cmd = uploads.finish();
            // New artwork may be entirely anonymous. It may never trigger another shadow draw.
            restore(cmd, shadow, previous);
            restore(cmd, nearShadow, previousNear);
            restored = true;
            uploads.submit();
        }
        LOGGER.debug("Replaced unit artwork, {} upload bytes in {} ms", bytes, (System.nanoTime() - start) / 1e6);
    }

    /** Reuse the resident draws on view changes. A new assembly needs a replacement after earlier frames retire. */
    boolean display(UnitDisplayMode next) {
        if (mode == next) { return true; }
        mode = next;
        dirty = true;
        library.setDisplayMode(mode, streaming);
        return fits(scene);
    }

    /** A false result requests new artwork or more slots. Hide the old poses and shadows pending that revision. */
    boolean present(BoardScene presented, UnitPlayback timeline) {
        boolean sameMarkers = captured.equals(presented.markers());
        boolean sameUnits = scene.units() == presented.units();
        boolean ready = sameMarkers && sameUnits || fits(presented);
        if (!ready || !sameUnits) { stackOffsets = null; }
        scene = ready ? presented : presented.withUnits(List.of());
        if (!ready) {
            loading.clear();
            incoming.clear();
        }
        if (!ready || !sameMarkers) { markers(ready ? presented.markers() : List.of()); }
        playback = timeline;
        combat.clear();
        dirty = true;
        poseRevision++;
        return ready;
    }

    GpuBattleStatus.Snapshot status() { return status; }
    UnitPlayback playback() { return playback; }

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
        stackOffsets = null;
        dirty = true;
        poseRevision++;
    }

    private boolean waiting(BoardScene.Unit unit) {
        return VulkanUnitParts.supported(unit) && !library.assembled(unit.model(), unit.id(), unit.part());
    }

    private boolean fits(BoardScene presented) {
        loading.clear();
        incoming.clear();
        if (presented.units().size() * 4 > transitions.length
              && presented.units().stream().anyMatch(VulkanUnits::drawable)) { return false; }
        if (!captured.equals(presented.markers())) {
            for (var entry : markerCounts(presented).entrySet()) {
                var symbol = symbols.get(entry.getKey());
                if (symbol == null || symbol.run().capacity < entry.getValue()) { return false; }
            }
        }
        assigned.clear();
        for (var group : groups) { group.required = 0; }
        for (var unit : presented.units()) {
            var image = image(unit);
            if (image == null) { continue; }
            if (streaming && waiting(unit)) {
                library.get(unit.model(), unit.id(), unit.part());
                if (waiting(unit)) { loading.add(unit); }
            }
            var group = compatible(unit, image);
            if (group == null) {
                if (!streaming || depth == null) { return false; }
                incoming.add(unit);
            } else {
                group.required++;
                assigned.put(unit, group);
            }
        }
        // Leave room for a final batch of resolved models. Compact accumulated pages only at the binding limit.
        int required = (incoming.isEmpty() ? 0 : 1) + (loading.isEmpty() ? 0 : 1);
        return required <= freeBindings();
    }

    private int freeBindings() {
        return VulkanMaterials.EXTRA_UNIT_PAGES - (pages.isEmpty() ? 0 : pages.getLast().binding);
    }

    private Group compatible(BoardScene.Unit unit, BoardScene.Pixels image) {
        for (int p = pages.size() - 1; p >= 0; p--) {
            var page = pages.get(p);
            var group = page.groups.get(image);
            if (group == null || group.required >= group.poses.length) { continue; }
            if (!VulkanUnitParts.supported(unit) || page.models.fits(unit, streaming)) { return group; }
        }
        return null;
    }

    private void stream(VkCommandBuffer cmd) {
        // A frame slot returns here only after its previous submission has completed.
        var retired = staging.remove(cmd);
        if (retired != null) { retired.close(); }
        if (!streaming) { return; }
        if (!loading.isEmpty()) {
            library.pump();
            int ready = 0;
            for (var unit : loading) {
                if (!waiting(unit)) { ready++; }
            }
            // A burst of decoded files should share a cull and bindings. Never hold up the final result.
            if (ready > 0 && (ready == loading.size() || freeBindings() > 1
                  && (ready >= 16 || ++readyFrames >= 4))) {
                readyFrames = 0;
                if (!fits(scene)) { throw new IllegalStateException("No room for resolved models"); }
                dirty = true;
            }
        }
        if (incoming.isEmpty()) { return; }
        var counts = new LinkedHashMap<BoardScene.Pixels, Integer>();
        for (var unit : incoming) { counts.merge(image(unit), 1, Integer::sum); }
        if (sensors == null) { counts.put(sensorImage(), transitions.length / 4); }
        var page = pack(counts, Map.of(), incoming);
        incoming.clear();
        int bytes = Math.addExact(page.artwork.uploadBytes(), page.uploadBytes(gpu));
        var uploads = VulkanUploads.record(gpu, cmd, bytes);
        staging.put(cmd, uploads);
        page.binding = materials.appendArtwork(uploads, page.artwork, page.sharedPaint);
        page.upload(gpu, visibility, uploads, offsets);
        uploads.finish();
        dirty = true;
    }

    private static void restore(VkCommandBuffer cmd, VulkanShadow map, Rectangle area) {
        if (map != null && !area.isEmpty()) {
            map.beginOverlay(cmd, area.x, area.y, area.width, area.height);
            map.end(cmd);
            area.setBounds(0, 0, 0, 0);
        }
    }

    void waves(Vector3 wind, Vector3 breeze, float gravity, float time, boolean enabled) {
        losses.gravity(gravity);
        wavesChanged = wake != null && swell.update(wind, breeze, enabled ? gravity : 0, enabled ? time : 0);
    }

    /** Final physical poses must be available before deciding which buildings cast a shadow. */
    boolean prepare(VkCommandBuffer cmd, BoardCamera camera, boolean thermal, boolean needBounds) {
        stream(cmd);
        float step = elapsed;
        elapsed = 0;
        clock += step;
        losses.advance(step, instant);
        if (pages.isEmpty()) { return false; }
        if (sizeRevision != BoardGeometry.unitRevision || stackWidth != BoardGeometry.width()) {
            sizeRevision = BoardGeometry.unitRevision;
            stackOffsets = null;
            dirty = true;
        }
        float factor = camera.unitGrowth();
        boolean bob = afloat && wavesChanged;
        boolean rebuild = dirty || bob || transitioning || step > 0 && (modelsDrawn > 0 || previewAssembly != null || hovering || riders)
              || growth != factor || tactical != camera.tactical()
              || eid != thermal || overhead != camera.isTopDown();
        boolean moved = poseView != camera.revision();
        if (!rebuild && (modelsDrawn > 0 || previewAssembly != null) && moved) {
            for (var page : pages) {
                if (page.models.detailChanged(camera)) { rebuild = true; break; }
            }
        }
        if (rebuild) {
            projection = null;
            posedBounds.begin();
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
            if (needBounds) {
                if (physical == null) { physical = new ArrayList<>(); }
                else { physical.clear(); }
            } else { physical = null; }
            for (var run : runs) { run.used = 0; }
            for (var group : groups) {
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
            // The roster keeps its order through motion. Store shifts by slot to avoid boxing IDs on each frame.
            var roster = scene.units();
            if (stackOffsets == null) {
                stackWidth = BoardGeometry.width();
                var byId = UnitPlacement.stackOffsets(scene, unit -> unit == placing);
                stackOffsets = new UnitPlacement.StackOffset[roster.size()];
                if (!byId.isEmpty()) {
                    for (int i = 0; i < roster.size(); i++) { stackOffsets[i] = byId.get(roster.get(i).id()); }
                }
            }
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
            for (int i = 0; i < roster.size(); i++) {
                var unit = roster.get(i);
                int id = scene.tiles().size() + 1 + i;
                var image = image(unit);
                if (image == null) { continue; }
                var death = playback.death(unit);
                boolean destroyed = playback.destroyed(unit, death);
                boolean rebuilt = destroyed && death == null && playback.builds();
                float ghost = destroyed ? playback.ghost(unit, death, rebuilt) : 0;
                if (destroyed && ghost == 0) { continue; }
                var group = assigned.get(unit);
                if (facing != null && unit != placing && !destroyed) {
                    unit = facing.pose(unit);
                }
                if (ghost > 0) { unit = unit.attackGhost(); }
                var shift = stackOffsets[i];
                var travel = UnitPlacement.travel(scene, unit, playback, shift);
                if (arriving) { travel = cues.walkOn(scene, unit, travel); }
                float built = rebuilt ? playback.built() : 1;
                if (cues != null && unit != placing) {
                    built = Math.min(built, UnitPlayback.materialized(cues.materializeStart(unit.id())));
                }
                pose(camera, group, unit, travel, id, step, defer, ghost, built, death);
                if (markPoses && unit != placing && !destroyed) { marks.pose(unit, travel, shift); }
                visible |= unit != placing;
            }
            crowds.pack(scene, combatPose);
            if (!pending.isEmpty()) { finishPoses(camera, attacks); }
            if (clearing || transitioning) {
                for (var page : pages) {
                    if (page.effects || page.clearing) {
                        materials.unitEffects(cmd, page.binding, page.transitionOffset, transitions);
                        page.clearing = page.effects;
                        page.effects = false;
                    }
                }
            }
            if (!riders) { attachments.clear(); }
            dirty = false;
        }
        return rebuild;
    }

    List<BoundingBox> occupants() { return pages.isEmpty() || physical == null ? List.of() : physical; }

    void update(VkCommandBuffer cmd, BoardCamera camera, VulkanCamera frame, boolean thermal, float seconds,
          boolean rebuild, boolean refit, VulkanCamera nearLight, VulkanShadow near, boolean nearRefit,
          VulkanFlags flags, VulkanTrees trees) {
        nearShadow = near;
        boolean redraw = refit || restored;
        restored = false;
        if (refit) { previous.setBounds(0, 0, 0, 0); }
        if (nearRefit) { previousNear.setBounds(0, 0, 0, 0); }
        if (pages.isEmpty()) {
            // A deployment zone or moving cloth can be visible before the first unit is placed.
            searchlights.clear();
            tactical = camera.tactical();
            if (marks != null) { marks.prepare(seconds, casualties(), cues == null ? List.of() : cues.notices()); }
            boolean changed = flags != null && (flags.update(cmd, List.of(), thermal) || previous.isEmpty());
            if (changed || trees.wide.changed || redraw) {
                shadows(cmd, frame, shadow, previous, flags, trees.wide);
            }
            if (near != null && (changed || redraw || nearRefit || trees.near.changed)) {
                shadows(cmd, nearLight, near, previousNear, flags, trees.near);
            }
            return;
        }
        boolean moved = poseView != camera.revision();
        poseView = camera.revision();
        if (marks != null) { marks.prepare(seconds, casualties(), cues == null ? List.of() : cues.notices()); }
        boolean changed = false, relight = redraw;
        boolean contacts = sensors != null && sensors.used > 0;
        if (rebuild || markerLayout || (contacts || !coins.isEmpty()) && (moved || !GpuMarkers.flat(camera.camera))) {
            if (contacts) { faceSensors(camera, seconds); }
            if (!coins.isEmpty()) { faceCoins(camera, seconds, rebuild || moved || contacts || markerLayout); }
            markerLayout = false;
            for (var page : pages) {
                boolean patched = false;
                page.draws = 0;
                for (var run : page.runs) {
                    if (run.used > 0) { page.draws = modelsDrawn == 0 ? page.symbolsAndTokens : page.runs.size(); }
                    boolean symbol = page.symbolDraws.get(run.draw);
                    if (!rebuild && !symbol) { continue; }
                    int change = run.firstChange();
                    if (change < 0) { continue; }
                    if (!patched) { page.batch.beginUpdates(cmd); }
                    if (!relight && !symbol) { relight = run.shadowChanged(change); }
                    if (!symbol && wake != null) { wake.invalidate(run); }
                    run.write(cmd, change);
                    uploadedRuns++;
                    patched = true;
                }
                if (patched) { page.batch.endUpdates(cmd); }
                changed |= patched;
            }
            if (rebuild || changed) { poseRevision++; }
        }
        if (flags != null) {
            relight |= flags.update(cmd, physical, thermal) || previous.isEmpty();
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
        cullPages(cmd, view.planes);
        System.arraycopy(view.planes, 0, culledPlanes, 0, culledPlanes.length);
    }

    private void cullPages(VkCommandBuffer cmd, float[] planes) {
        for (var page : pages) {
            if (page.draws > 0) { page.batch.cullPrefix(cmd, planes, 0, page.draws, 0); }
        }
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
        if (casters.isValid()) { cullPages(cmd, frame.lightPlanes); }
        if (foliage.active) { foliage.cull(cmd, frame); }
        if (casters.isValid() || foliage.active) { VulkanInstancePass.beforeDraw(cmd); }
        shadowPasses++;
        shadow.beginOverlay(cmd, previous.x, previous.y, previous.width, previous.height);
        if (casters.isValid()) {
            depth.bind(cmd, shadow.size(), shadow.size(), frame.camera);
            draw(cmd, depth, Layer.ALL);
        }
        if (foliage.active) { foliage.draw(cmd, frame, shadow.size()); }
        if (flags != null) { flags.shadow(cmd, shadow.size(), frame); }
        previous.setBounds(footprint);
        shadow.end(cmd);
        if (casters.isValid() || foliage.active) { VulkanInstancePass.beforeRewrite(cmd); }
    }

    float roofDeck(Coords at, float x, float y) {
        float z = Float.NEGATIVE_INFINITY;
        var raised = decks.get(at);
        if (raised != null) {
            for (var part : raised) { z = Math.max(z, part.support(x, y)); }
        }
        return z;
    }

    private void pose(BoardCamera camera, Group group, BoardScene.Unit unit, UnitPlacement travel,
          int id, float seconds, boolean defer, float ghost, float built, UnitAttack death) {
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
        position.z += playback.liftOffset(unit.location().coords());
        if (!airborne && !decks.isEmpty()) { position.z += UnitPlacement.roofLift(under, position, this::roofDeck); }
        position.z += deck;
        if (wake != null && !tactical && !eid && deck == 0 && BoardSwell.canFloat(unit, travel.sample())
              && BoardSwell.afloat(under, position)) {
            afloat = true;
            position.z += swell.offset(position);
        }
        boolean falling = airborne && ghost == 0 && UnitPlacement.descend(scene, tile, surfaces, position, unit.dead(), death);
        var bay = playback.bay(unit);
        // The playback lists a passenger after its carrier, which already stands in this frame's pose.
        var carrier = bay == null ? null : drawn(bay.event.carrier());
        var door = carrier == null ? null : UnitAttachmentMotion.door(carrier.shape(), carrier.pose());
        boolean resting = !airborne && (travel.motion() == null || !travel.motion().isMoving()) && tile != null;
        boolean waiting = resting && UnitAnimator.waiting(unit);
        var assembly = !tactical
              ? group.run.page.models.pose(camera, unit, travel, playback, door, clock, seconds, instant, previewDamage) : null;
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
            // Match the flat icon in unit.vert. Hidden walls must neither raise the cap nor take a perspective pick.
            for (var part : instance.joint(MeepleVisual.ROOT).parts) {
                part.enabled(!tactical || MeepleVisual.ARTWORK.equals(part.material()));
            }
            var placement = travel.placement();
            if (resting && !waiting) { UnitPlacement.pit(scene, tile, surfaces, position); }
            var anchor = MeepleAnimator.place(group.model, instance, placement, travel.sample(),
                  camera.camera.up, position, travel.facing(), playback.conversion(), overhead);
            UnitScreenScale.grow(placement, instance.transform, anchor, growth);
        }
        if (door != null && (assembly == null || !assembly.rig().walkedBay())) { bay.slide(instance.transform, door); }
        if (waiting) { UnitPlacement.hide(scene, tile, surfaces, instance, position); }
        if (assembly != null && unit.attachment() == null) {
            assembly.rig().animator.groundSupports(scene, travel.placement(), travel.sample());
        }
        var shove = playback.pushedOff(unit);
        float opacity = ghost == 0 ? 1 : ghost * UnitPlacement.GHOST_OPACITY;
        if (shove != null) { opacity *= shove.posePushedOff(instance); }
        if (airborne && !falling && built >= 1 && shove == null && !playback.flyingPass(unit.id())) {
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
        if (facing != null && resting && !tactical && ghost == 0) {
            facing.centerFallen(unit, instance, position);
        }
        if (built < 1 || opacity < 1) {
            var bounds = instance.world();
            int at = (id - scene.tiles().size() - 1) * 4;
            transitions[at] = 1 - built;
            transitions[at + 1] = bounds.min.z;
            transitions[at + 2] = Math.max(.001f, bounds.getDepth());
            transitions[at + 3] = 1 - opacity;
            group.run.page.effects = true;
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
                MeepleAnimator.attacks(pose.unit(), pose.instance(), attacks, combatPose, pose.id() < 0);
            }
        }
        for (var pose : pending) {
            if (pose.assembly() != null) {
                pose.assembly().rig().aim(pose.unit(), attacks, combatPose, picking);
            }
        }
        if (riders) {
            attachments.place(scene, combat, animators, playback.attachment(), camera.camera.up, grips, clock);
        }
        for (var pose : pending) {
            writePose(pose.unit(), pose.instance(), pose.assembly(), pose.token(), pose.id());
        }
        pending.clear();
    }

    private void writePose(BoardScene.Unit unit, GpuUnitInstance instance, VulkanUnitParts.Assembly assembly,
          VulkanUnitRun token, int id) {
        if (id > 0 && tactical && physical != null && !unit.sensorContact()) {
            physical.add(posedBounds.get(instance));
        } else if (id > 0 && !eid && !tactical) {
            var bounds = posedBounds.get(instance);
            casters.ext(bounds);
            if (assembly != null) { searchlights.add(ground, unit.model(), assembly.rig(), bounds); }
            // Keep physical poses separate from the camera-dependent sensor and marker layout.
            if (physical != null && !unit.sensorContact()) { physical.add(bounds); }
            if (wake != null && !unit.sensorContact()) { wake.pose(unit, id, instance, bounds); }
        }
        if (assembly != null) {
            token.page.models.write(assembly, unit, id, eid);
        } else if (!eid && !tactical && VulkanUnitParts.supported(unit)) {
            token.page.models.writeToken(unit, token, instance.transform, previewDamage, id);
        } else {
            token.transform(token.used, instance.transform, eid ? 2 : tactical ? 1 : 0,
                  eid ? VulkanUnitParts.thermalSignature(unit) : 0);
            token.records[token.used++ * INSTANCE_FLOATS + 15] = id;
        }
    }

    void stir(VkCommandBuffer cmd, Vector3 wind, float time) {
        if (wake != null) { wake.update(cmd, materials, wind, time, runs); }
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
            posedBounds.moved(sensors.poses[i]);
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
            occupied.clear();
            for (var group : groups) {
                for (int i = 0; i < group.used; i++) { occupied.add(posedBounds.get(group.active[i])); }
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
            var m = coin.instance.transform;
            GpuMarkers.transform(m, camera.camera, coin.support, seconds, coin.size,
                  BoardGeometry.level() * GpuMarkers.CLEARANCE_LEVELS);
            m.scale(1, 1, 1 / MeepleVisual.HEIGHT);
            if (outlines != null && GpuMarkers.outlineEnabled(marker.kind())) { outlines.coin(coin.instance); }
            int slot = coin.run.used++;
            // BoardMarker stores RGB24, exactly representable in the instance's tint float.
            coin.run.transform(slot, m, 4, marker.rgb());
            posedBounds.moved(coin.instance);
            coin.run.records[slot * INSTANCE_FLOATS + 15] = VulkanScene.id(scene, marker.coords());
        }
    }

    private int drawCount() {
        int count = 0;
        for (var page : pages) { count += page.draws; }
        return count;
    }

    enum Layer { ALL, PHYSICAL, SYMBOLS }

    boolean hasSymbols() { return visible && (!coins.isEmpty() || sensors != null && sensors.used > 0); }

    int draw(VkCommandBuffer cmd, VulkanMeshPass pipeline, Layer layer) {
        if (!visible) { return 0; }
        int calls = 0;
        for (var page : pages) {
            if (page.draws == 0 || layer == Layer.SYMBOLS && page.symbolDraws.isEmpty()) { continue; }
            if (page.binding != 0) { pipeline.bindUnits(cmd, page.binding); }
            calls += layer == Layer.ALL ? page.batch.draw(cmd, pipeline, 0, page.draws)
                  : page.batch.drawSelected(cmd, pipeline, 0, page.draws, page.symbolDraws, layer == Layer.SYMBOLS);
        }
        return calls;
    }

    VulkanUnitRun casualtyArtwork(BoardScene.Unit unit) {
        var current = assigned.get(unit);
        if (current != null) { return current.run; }
        for (int i = pages.size() - 1; i >= 0; i--) {
            var group = pages.get(i).groups.get(unit.image());
            if (group != null) { return group.run; }
        }
        return null;
    }

    int drawCasualties(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera) {
        return fragments == null ? 0 : fragments.draw(cmd, target, camera, this, eid, tactical);
    }

    int drawOverlays(VkCommandBuffer cmd, VulkanTarget target, VulkanTarget rendered, VulkanCamera camera) {
        int calls = visible && outlines != null && !tactical ? outlines.draw(cmd, target, rendered, camera, this) : 0;
        if (marks != null) { calls += marks.draw(cmd, target, camera, tactical); }
        if (pages.isEmpty() || preview == null && plotted == null && holograms.isEmpty()) { return calls; }
        // A route ghost and a walk-on preview share the retained geometry. Neither changes IDs or shadows.
        for (var copy : holograms) {
            var drawn = copy.drawn();
            ghostColor(false);
            ghostPush[31] *= copy.opacity();
            calls += drawPreview(cmd, target, camera, drawn.group(), drawn.assembly(), drawn.pose());
        }
        if (preview != null && (plotted == null || !plotted.arrival().coords().equals(placingHex()))) {
            ghostColor(hazard);
            calls += drawPreview(cmd, target, camera, preview, previewAssembly, ghostTransform);
        }
        if (plotted != null) { calls += drawDestination(cmd, target, camera); }
        return calls;
    }

    private int drawDestination(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera) {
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
        return drawPreview(cmd, target, camera, mover.group(), mover.assembly(), destination);
    }

    /** Null for a sensor contact or a unit this frame does not draw. */
    private Drawn drawn(BoardScene.Unit unit) {
        if (unit.sensorContact()) { return null; }
        if (preview != null && unit.equals(placing)) {
            return new Drawn(preview, previewAssembly, ghostTransform);
        }
        for (var page : pages) {
            var group = page.groups.get(unit.image());
            if (group == null) { continue; }
            for (int i = 0; i < group.used; i++) {
                var shown = group.shown[i];
                if (shown.id() == unit.id() && shown.part() == unit.part()) {
                    return new Drawn(group, group.assemblies[i], group.active[i].transform);
                }
            }
        }
        return null;
    }

    /** The hex of the route's ghost when the pointer is on it, else null. */
    Coords pickGhost(Ray ray) {
        var mover = plotted == null ? null : drawn(plotted.mover());
        if (mover == null) { return null; }
        plotted.place(destination, mover.pose());
        var pose = mover.assembly() == null ? mover.group().model.restPose() : mover.assembly().rig().instance;
        return picking.distance(pose, destination, ray) < Float.POSITIVE_INFINITY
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

    private int drawPreview(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera, Group group,
          VulkanUnitParts.Assembly assembly, Matrix4 root) {
        group.run.page.batch.beginOverlay(cmd, target, ghost);
        try {
            if (assembly == null) {
                drawGhost(cmd, camera, group.run, root);
                return 1;
            }
            int calls = 0;
            for (var joint : assembly.joints()) {
                if (!joint.visible()) { continue; }
                drawGhost(cmd, camera, joint.run(), jointPose.set(root).mul(joint.node().globalTransform));
                calls++;
            }
            return calls;
        } finally {
            target.end(cmd);
        }
    }

    private void drawGhost(VkCommandBuffer cmd, VulkanCamera camera, VulkanUnitRun run, Matrix4 transform) {
        // ghost.vert receives MVP, the model axes with the glow in W, then the linear tint and opacity.
        System.arraycopy(camera.camera, 0, ghostPush, 0, 16);
        Matrix4.mul(ghostPush, transform.val);
        for (int i = 0; i < 12; i += 4) {
            System.arraycopy(transform.val, i, ghostPush, 16 + i, 3);
        }
        run.page.batch.drawOverlay(cmd, ghost, run.start, run.length, run.vertex, ghostPush);
    }

    /** Use the poses selected for this draw. Stacked labels follow their displaced tokens, unlike the rings. */
    GpuHud.HudView hudView(BoardCamera camera, float stageWidth, float scale, boolean busy, GpuBoardClicks.Pick hovered,
          int hoveredUnit, GpuFireOrders.Snapshot fire) {
        if (projection == null || !projection.matches(scene, camera, stageWidth, scale)) {
            projection = new GpuHudProjection(scene, camera, stageWidth, scale);
            if (visible && !dirty) {
                for (var group : groups) {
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
        return instance.visual().anchor(instance, camera.camera.up);
    }

    int poseRevision() { return poseRevision; }

    BoundingBox visibleCasters() { return visible && casters.isValid() ? casters : null; }

    BoardScene.Unit pick(Ray ray) {
        // A concealment may arrive between input polling and recording the new poses.
        if (dirty) { return null; }
        float nearest = Float.POSITIVE_INFINITY;
        BoardScene.Unit picked = null;
        for (var group : groups) {
            for (int i = 0; i < group.used; i++) {
                float distance = picking.distance(group.active[i], ray, posedBounds);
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
        coins.forEach((marker, coin) -> labels.add(marker, coin.instance, coin.size));
        return true;
    }

    /** Units have first refusal. A symbol can only beat terrain behind its actual posed cutout. */
    BoardMarker pickMarker(Ray ray, float nearerThan) {
        if (dirty) { return null; }
        BoardMarker picked = null;
        for (var entry : coins.entrySet()) {
            if (drag.carries(entry.getKey())) { continue; }
            float distance = picking.distance(entry.getValue().instance, ray, posedBounds);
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
        if (fragments != null) { fragments.clear(); }
        staging.values().forEach(VulkanUploads::close);
        staging.clear();
        loading.clear();
        incoming.clear();
        readyFrames = 0;
        for (var page : pages) {
            if (page.batch != null) { page.batch.close(); }
        }
        pages.clear();
        assigned.clear();
        dirty = true;
        visible = false;
        preview = null;
        previewAssembly = null;
        holograms.clear();
        placing = null;
        stackOffsets = null;
        plotted = null;
        sensors = null;
        projection = null;
        animators.clear();
        grips.clear();
        combat.clear();
        pending.clear();
        if (marks != null) { marks.clearPoses(); }
        groups.clear();
        markers(List.of());
        symbols.clear();
        posedBounds.begin();
        occupied.clear();
        runs.clear();
        culledDraws = 0;
        modelsDrawn = 0;
    }
}
