/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.awt.Rectangle;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanAirPass;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanGeometry;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanInstancePass;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanOcclusion;
import org.megamek.render.vulkan.VulkanShadow;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanTimings;
import org.megamek.render.vulkan.VulkanUploads;
import org.megamek.render.vulkan.VulkanWaveField;

/** Render-thread view of one installed revision. The owner retires the batch after its last submitted frame. */
final class VulkanBoardRenderer implements BiConsumer<VkCommandBuffer, VulkanTarget>, AutoCloseable {
    /** Screen-space occlusion covers the relief detail below one sky visibility cell. */
    private static final float MAX_OCCLUSION_RADIUS_PIXELS = 160;
    /** Maximum march distance and occluder thickness along a contact shadow ray. */
    private static final float CONTACT_METRES = 2;
    private static final float CONTACT_THICKNESS_METRES = 1;
    private static final float[] TACTICAL_SKY = palette(BoardAtmosphere.DEFAULTS, GpuAtmosphere.Options.DEFAULTS);
    private float[] tacticalLight;
    private static final Vector3 TACTICAL_SUN = new Vector3(BoardAtmosphere.TACTICAL.direction()).scl(-1);
    private final Vector3 lightCenter;
    private final float lightSpan;
    private Vector3 worldSun;
    private BoardAtmosphere.Lighting sourceLight;
    private final Vector3 lightView = new Vector3(), lightUp = new Vector3();
    private boolean fixedSun, relativeSun, unitLinks = true;
    private float[] worldLight;
    private final Vector3 prevailing = new Vector3(), breeze = new Vector3(), surfaceBreeze = new Vector3();
    private boolean sunMoved;
    private boolean geometryMoved;
    private int wideShadowPasses;
    private final VulkanBackdrop background;
    /** A print tile's left and top edge and its size as shares of the print, and the print's aspect; null on screen. */
    private float[] printTile;
    private final VulkanBoardSession.Filters filters;
    private VulkanOcclusion occlusion;
    private final VulkanMeshPass occluders;
    private VulkanMeshPass cameraDepth, impostorDepth;
    private final float[] visibilityParameters = new float[16];
    private final Vector3 sunInView = new Vector3();
    private boolean antiAliasing;
    private boolean normalMaps = true;
    private boolean parallax = true;
    private boolean drawFringe;
    private final VulkanWeather weather;
    private final boolean hasSpaceTiles;
    private BoardAtmosphere.Settings atmosphere;
    /** Gradient colours, or null for the procedural space sky. */
    private float[] sky;
    private final BoardCamera board;
    private final VulkanCamera camera = new VulkanCamera();
    final VulkanSection section;
    private final VulkanLod lod = new VulkanLod();
    private final TreeLod.ZoomClock detailClock = new TreeLod.ZoomClock();
    private final VulkanTrees trees;
    private final BitSet transmitting, fading;
    private final VulkanFlags flags;
    private final VulkanLod.Group[] groups;
    private final float[] masks;
    private boolean perspective, grouped, smallHidden;
    private int scatter;
    private final VulkanWaveField waves;
    private final VulkanIcePass ice;
    private VulkanOcean ocean;
    private final BoundingBox heatBounds;
    private final float[] heatParams = new float[32];
    private final VulkanMeshPass mesh, roads, models, foliage, impostors, magma, water, fringe, glass, tokens;
    private final VulkanMeshPass edges, paneEdges;
    private final VulkanAirPass spray, shimmer;
    private final BoundingBox sprayBounds;
    private final float[] sprayParams = new float[32];
    private final VulkanUnits units;
    private final VulkanMaterials materials;
    private final VulkanDamage damage;
    private VulkanCombat combat;
    private VulkanFieldOfView fieldOfView;
    private int combatDraws;
    private final VulkanCover cover;
    private final VulkanShadow shadow;
    private final VulkanMeshPass depth;
    private final VulkanDevice gpu;
    private final VulkanCamera nearLight = new VulkanCamera();
    private final float[] shadowCrop = new float[8];
    private VulkanShadow nearShadow;
    private boolean tacticalShadow;
    private final int firstRoad, afterRoad;
    private final int[] modelRanges;
    private boolean eid;
    private final GpuLavaMotion melt;
    private final VulkanLocalLights.Visibility lights;
    private final VulkanLocalLights.Effects flashes = new VulkanLocalLights.Effects();
    private final int meshDraws, firstMagma, firstIce, opaqueDraws, waterDraws, paintDraws, totalDraws;
    private final BoundingBox[] waterBoxes, iceBoxes;
    private final VulkanWaterRegions regions = new VulkanWaterRegions();
    private final VulkanWaterReflection mirror;
    private final Rectangle snapshot = new Rectangle();
    private final float[] canopy = new float[InstancePass.WIND_FLOATS];
    private final float[] fronts = new float[GpuArtilleryBlast.MAX_SHOCKS * 4];
    private double seconds, gust, magmaTime;
    private float gustRate, magmaRate;
    private long pointerView;
    private int pointerX, pointerY, pointerWidth, pointerHeight, pointerPoses;
    private Ray pointer;
    private VulkanScene.Picking.Pointed pointed;
    private GpuBoardClicks.Pick hovered;
    private final VulkanIndexedBatch batch;
    private final VulkanScene.Picking picking;
    private final float[] coverParameters;
    private BoardSwitches switches;
    private final Map<Coords, BoundingBox> roofs;
    private final VulkanElevators elevators;
    private final VulkanFalls falls;
    private final VulkanCutaways cutaways;

    private final long uploadBytes;
    private final int stagingBytes;

    /** The session owns the passes. Keep the CPU revision and its upload buffers out of the installed set. */
    record Terrain(VulkanInstancePass visibility, VulkanMeshPass mesh, VulkanMeshPass roads, VulkanCover cover,
          VulkanMeshPass models, VulkanMeshPass foliage, VulkanMeshPass impostors, VulkanMeshPass fringe,
          VulkanMeshPass occluders) { }

    record Liquids(VulkanMaterials volcanic, VulkanMeshPass magma, VulkanAirPass shimmer, VulkanWaveField waves,
          VulkanIcePass ice, VulkanMeshPass water, VulkanAirPass spray) { }

    record Actors(VulkanUnits units, VulkanMeshPass tokens, VulkanMeshPass ghost, VulkanMeshPass depth) { }

    record Passes(Terrain terrain, Liquids liquids, VulkanMeshPass glass, VulkanMeshPass edges,
          VulkanMeshPass paneEdges, Actors actors, VulkanShadow shadow, VulkanMeshPass depth, VulkanBackdrop background,
          VulkanBoardSession.Filters filters, VulkanWeather weather, VulkanCombat combat, VulkanDamage damage) { }

    static VulkanBoardRenderer install(VulkanDevice gpu, VulkanCommands commands, BoardCamera camera,
          VulkanScene.Revision revision, Passes passes, boolean offsets, VulkanGeometry.Cache geometry)
          throws IOException {
        passes.damage.install(revision.picking());
        var materials = passes.terrain.mesh.materials();
        var units = passes.actors.units;
        var volcanic = passes.liquids.volcanic;
        var ice = passes.liquids.ice;
        var magma = passes.liquids.magma;
        var weather = passes.weather;
        var filters = passes.filters;
        long bytes = (long) materials.uploadBytes() + revision.batch().uploadBytes(gpu, geometry) + units.uploadBytes(gpu);
        if (volcanic != null) { bytes += volcanic.uploadBytes(); }
        if (ice != null) { bytes += ice.materials.uploadBytes(); }
        bytes += weather.volumes.uploadBytes();
        VulkanIndexedBatch batch = null;
        try (var uploads = VulkanUploads.streaming(gpu, commands, bytes, geometry != null && geometry.relocating())) {
            uploads.begin();
            if (weather.volumes.uploadBytes() != 0) { weather.volumes.upload(uploads, GpuAtmosphere.noiseRg()); }
            var textures = revision.textures();
            materials.upload(uploads, textures.albedo(), textures.finish(), textures.metal(),
                  revision.masks(), revision.water(), textures.atlas(), units.artwork(), revision.cover());
            if (volcanic != null) {
                var lava = revision.magma();
                volcanic.upload(uploads, lava.maps().color(), lava.maps().data(), null, null, lava.field(), null, null, null);
            }
            if (ice != null) { ice.upload(uploads, revision.ice()); }
            // A closed basin can carry foam too. Its history sleeps until the first breaking waves.
            boolean river = false, melt = false;
            for (var flow : revision.currents().entrySet()) {
                if (flow.getValue().equals(BoardFlow.Current.STILL)) { continue; }
                if (revision.picking().scene().tile(flow.getKey()).liquid().molten()) { melt = true; }
                else { river = true; }
                if (river && melt) { break; }
            }
            float density = BoardGeometry.width() / WaterField.defaultSpacing();
            if (passes.liquids.water != null && revision.water() != null && revision.water().hasField()) {
                materials.prepareTransport(filters.cache(), shader("liquid-transport"), density,
                      revision.water(), false, river);
            }
            if (melt && volcanic != null && revision.magma().field() != null) {
                volcanic.prepareTransport(filters.cache(), shader("liquid-transport"), density,
                      revision.magma().field(), true, true);
            }
            batch = revision.batch().upload(gpu, passes.terrain.visibility, uploads, offsets, geometry);
            units.upload(gpu, passes.terrain.visibility, uploads, offsets, materials, passes.shadow,
                  passes.actors.depth, passes.actors.ghost);
            var renderer = new VulkanBoardRenderer(gpu, camera, revision, batch, passes, bytes, uploads.stagingBytes());
            if (!revision.transmitting().isEmpty()) {
                // Half-width on compact boards. Retain a full texel footprint on large maps.
                int size = passes.shadow.size();
                if (renderer.lightSpan < BoardGeometry.width() * 64) { size /= 2; }
                materials.transmission(filters.cache(), size, shader("transmission.vert"), shader("transmission.frag"));
            }
            materials.parameters(revision.terrain(), BoardGeometry.width(), BoardGeometry.level(),
                  renderer.worldLight, BoardRelief.metres(1), revision.scorchSlot(), revision.cover());
            if (ice != null) {
                ice.materials.parameters(revision.ice().parameters(), BoardGeometry.width(), BoardGeometry.level(),
                      renderer.worldLight, BoardRelief.metres(1), -1, revision.ice().grid());
            }
            if (magma != null) {
                magma.materials().parameters(revision.magma().parameters(), BoardGeometry.width(), BoardGeometry.level(),
                      renderer.worldLight, BoardRelief.metres(1), -1, null);
            }
            var cmd = uploads.finish();
            // The first playback sample positions the falling pieces and lowers the settled piles.
            // Casting before that would draw an obsolete map and immediately replace it.
            if (!renderer.falls.present()) { renderer.shadow(cmd); }
            uploads.submit();
            renderer.weather.volumes.geometryShadow(renderer.shadow);
            return renderer;
        } catch (IOException | RuntimeException | Error failure) {
            if (batch != null) { batch.close(); }
            throw failure;
        }
    }

    private VulkanBoardRenderer(VulkanDevice gpu, BoardCamera board, VulkanScene.Revision revision,
          VulkanIndexedBatch batch, Passes passes, long bytes, int stagingBytes) {
        this.gpu = gpu;
        uploadBytes = bytes;
        this.stagingBytes = stagingBytes;
        this.board = board;
        background = passes.background;
        filters = passes.filters;
        weather = passes.weather;
        mesh = passes.terrain.mesh;
        materials = mesh.materials();
        damage = passes.damage;
        combat = passes.combat;
        roads = passes.terrain.roads;
        edges = passes.edges;
        paneEdges = passes.paneEdges;
        tokens = passes.actors.tokens;
        shadow = passes.shadow;
        depth = passes.depth;
        units = passes.actors.units;
        flags = revision.flags();
        if (flags != null) { flags.install(revision.batch().wire(), batch, depth); }
        cover = passes.terrain.cover;
        firstRoad = revision.firstRoad();
        afterRoad = revision.afterRoad();
        modelRanges = revision.modelRanges();
        models = passes.terrain.models;
        occluders = passes.terrain.occluders;
        foliage = passes.terrain.foliage;
        impostors = passes.terrain.impostors;
        meshDraws = revision.meshDraws();
        magma = passes.liquids.magma;
        melt = revision.melt();
        lights = revision.lights();
        shimmer = passes.liquids.shimmer;
        heatBounds = shimmer == null ? null : revision.magma().heat().bounds;
        ice = passes.liquids.ice;
        firstIce = ice == null ? revision.opaqueDraws() : ice.first;
        waves = passes.liquids.waves;
        firstMagma = revision.firstMagma();
        water = passes.liquids.water;
        spray = passes.liquids.spray;
        sprayBounds = spray == null ? null : revision.spray().bounds();
        fringe = passes.terrain.fringe;
        drawFringe = fringe != null;
        glass = passes.glass;
        waterBoxes = revision.waterBoxes();
        iceBoxes = revision.iceBoxes();
        opaqueDraws = revision.opaqueDraws();
        totalDraws = revision.trees().firstCaster();
        waterDraws = totalDraws - opaqueDraws - revision.translucentDraws();
        paintDraws = revision.paintDraws();
        this.batch = batch;
        picking = revision.picking();
        section = picking.objects() == null ? null : new VulkanSection(gpu, this);
        hasSpaceTiles = BoardBackdrop.hasSpaceTiles(picking.scene());
        switches = picking.settings().switches();
        coverParameters = revision.cover().parameters();
        roofs = revision.roofs();
        elevators = revision.elevators();
        falls = revision.falls();
        cutaways = revision.cutaways();
        elevators.index(revision);
        trees = revision.trees();
        transmitting = revision.transmitting();
        fading = revision.fading();
        trees.install(batch, depth);
        groups = revision.groups();
        smallHidden = TreeLod.hideSmall(1 / board.camera.zoom, board.perspective(), false);
        masks = new float[groups.length * 4];
        var box = revision.box();
        mirror = waterDraws > 0 ? new VulkanWaterReflection(revision) : null;
        lightCenter = box.getCenter(new Vector3());
        lightSpan = box.getDimensions(new Vector3()).len() + 2 * BoardGeometry.width();
        atmosphere(revision.atmosphere());
    }

    /** Changing direction or switching between moving and stationary casters invalidates the cached depth. */
    void atmosphere(BoardAtmosphere.Settings settings) {
        if (settings.equals(atmosphere)) { return; }
        float strength = settings.effects().wind();
        if (!tacticalShadow && trees.sways() && atmosphere != null && strength != atmosphere.effects().wind()) {
            sunMoved |= trees.wide.refit(strength) || shadowCrop[3] > 0 && trees.near.refit(strength);
        }
        atmosphere = settings;
        magmaRate = (float) Math.sqrt(settings.gravity());
        gustRate = BoardAtmosphere.Effects.gustRate(settings.effects().wind());
        updateLighting();
    }

    private void updateLighting() {
        var settings = atmosphere;
        var options = weather.options;
        var base = BoardAtmosphere.lighting(settings, options.moonShadowContrast(), options.taintStrength());
        if (options.environmentImage() == null && (options.lightingSky() || !settings.taint().isBreathable())) {
            var image = sourceLight != null && sourceLight.environmentImage() != null
                  && sourceLight.environmentImage().generated && sourceLight.skySource().same(base.skySource())
                  ? sourceLight.environmentImage() : GpuLightingEnvironment.generated(BoardLightingSky.generate(base.skySource()));
            base = base.withEnvironment(image);
        }
        var lighting = options.tune(base);
        sourceLight = lighting;
        relativeSun = false;
        var sun = new Vector3(lighting.direction()).scl(-1);
        sunMoved |= !sun.equals(worldSun);
        worldSun = sun;
        worldLight = VulkanCamera.illumination(lighting, settings);
        // Meter before the manual controls so eye adaptation doesn't undo a change in fill light.
        worldLight[7] = base.exposure(settings.exposure());
        tacticalLight = VulkanCamera.illumination(options.tune(BoardAtmosphere.TACTICAL), BoardAtmosphere.DEFAULTS);
        tacticalLight[7] = BoardAtmosphere.TACTICAL.exposure(0);
        sky = BoardBackdrop.spaceSky(hasSpaceTiles, settings) ? null : palette(settings, options);
        background.prepare(sky == null);
        weather.configure(picking.scene(), settings, lighting, worldLight[7], hasSpaceTiles);
        if (combat != null) { combat.atmosphere(settings, lighting, worldLight[7]); }
    }

    void tuneWeather(GpuAtmosphere.Options tuning) {
        var previous = weather.options;
        fixedSun(tuning.fixedSun());
        if (previous.equals(tuning)) { return; }
        weather.tune(tuning);
        if (previous.moonShadowContrast() != tuning.moonShadowContrast() || previous.taintStrength() != tuning.taintStrength()
              || previous.shadowStrength() != tuning.shadowStrength() || previous.ambientShare() != tuning.ambientShare()
              || previous.skyContribution() != tuning.skyContribution() || previous.environmentImage() != tuning.environmentImage()
              || previous.lightingSky() != tuning.lightingSky()) {
            updateLighting();
        }
    }

    void fixedSun(boolean fixed) { fixedSun = fixed; }

    /** View > Unit Links: the C3 networks drawn between the units. */
    void unitLinks(boolean shown) { unitLinks = shown; }

    void onThunder(VulkanStorm.Thunder listener) { weather.storm.onThunder(listener); }

    /** Reproject only on a turn or mode change. Panning must preserve the shadow cache and exposure. */
    private void orientSun() {
        boolean relative = fixedSun && !board.tactical() && !board.firstPerson();
        var view = board.camera;
        if (relative == relativeSun && (!relative
              || lightView.equals(view.direction) && lightUp.equals(view.up))) { return; }
        relativeSun = relative;
        lightView.set(view.direction);
        lightUp.set(view.up);
        var light = relative ? sourceLight.relativeTo(view) : sourceLight;
        var direction = light.direction();
        sunMoved |= worldSun.x != -direction.x || worldSun.y != -direction.y || worldSun.z != -direction.z;
        worldSun.set(direction).scl(-1);
        var direct = light.direct();
        worldLight[0] = direct.r;
        worldLight[1] = direct.g;
        worldLight[2] = direct.b;
        weather.relight(picking.scene(), atmosphere, light, worldLight[7]);
        if (combat != null) { combat.atmosphere(atmosphere, light, worldLight[7]); }
    }

    /** SMAA 1x reference bytes from AreaTex.h and SearchTex.h (Jimenez et al., MIT). */
    private static byte[] smaaTable(String name) throws IOException {
        try (var resource = VulkanBoardRenderer.class.getResourceAsStream(name)) {
            if (resource == null) { throw new IOException("Missing " + name); }
            return resource.readAllBytes();
        }
    }

    void antiAliasing(boolean enabled) throws IOException {
        var smaa = filters.smaa();
        if (enabled && !smaa.ready()) {
            smaa.prepare(shader("fov.vert"), shader("smaa-edges.frag"), shader("smaa-weights.frag"),
                  shader("smaa-blend.frag"), smaaTable("smaa-area.bin"), smaaTable("smaa-search.bin"));
        }
        antiAliasing = enabled;
    }

    boolean antiAliasing() { return antiAliasing; }

    void normalMaps(boolean enabled) { normalMaps = enabled; }

    boolean normalMaps() { return normalMaps; }

    void parallax(boolean enabled) { parallax = enabled; }

    boolean parallax() { return parallax; }

    /** Isolate the opaque silhouette for captures that compare color to the depth and ID planes. */
    boolean fringes(boolean enabled) {
        boolean previous = drawFringe;
        drawFringe = enabled && fringe != null;
        return previous;
    }

    boolean scaling() { return !eid && filters.fsr().enabled(); }

    void depthCues(boolean enabled) { weather.depthCues = enabled; }

    void vignette(boolean enabled) { weather.vignette = enabled; }

    void eid(boolean enabled) {
        if (enabled) {
            if (edges == null) { throw new IllegalStateException("Wireframe pipeline unavailable"); }
            board.setTactical(false, picking.scene());
        }
        eid = enabled;
    }

    /** Borrow the reversed-depth view matrix through this frame's overlay draws. */
    float[] projection() { return camera.camera; }
    VulkanCamera camera() { return camera; }
    VulkanHexInk ink() { return filters.ink(); }

    private static float[] palette(BoardAtmosphere.Settings settings, GpuAtmosphere.Options options) {
        var palette = BoardAtmosphere.skyPalette(settings, options.taintStrength(), false);
        var high = palette.sky();
        var low = palette.horizon();
        return new float[] { high.r, high.g, high.b, (float) Math.pow(2, settings.exposure()),
              low.r, low.g, low.b, GpuAtmosphere.BACKDROP_ROWS };
    }

    BoardAtmosphere.Settings backdrop() {
        if (sky == null) { return null; }
        return board.tactical() ? BoardAtmosphere.DEFAULTS : atmosphere;
    }

    boolean eid() { return eid; }

    /** Borrowed from the live HUD for this frame, after opaque surfaces and before tactical marks. */
    void fieldOfView(VulkanFieldOfView field) { fieldOfView = field; }
    long uploadBytes() { return uploadBytes; }
    BoardSwitches switches() { return switches; }

    void switches(BoardSwitches next) {
        if (switches.equals(next)) { return; }
        switches = next;
        try {
            prepareOcclusion();
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
        float filter = switches.get(BoardSwitch.TERRAIN_ANISOTROPY);
        materials.anisotropy(filter);
        if (magma != null) { magma.materials().anisotropy(filter); }
        if (ice != null) { ice.materials.anisotropy(filter); }
        VulkanScene.coverSettings(coverParameters, switches);
    }

    void setGrass(boolean enabled, float height) {
        if (cover != null) { cover.setGrass(enabled, height); }
    }

    int wideShadowPasses() { return wideShadowPasses; }
    int coverRedraws() { return cover == null ? 0 : cover.redraws(); }
    int stagingBytes() { return stagingBytes; }
    int snapshotPixels() { return regions.pixels(); }
    boolean drawsImpostors() { return impostors != null && trees.active(meshDraws); }

    @Override
    public void close() {
        if (mirror != null) { mirror.close(); }
        if (section != null) { section.close(); }
        if (impostorDepth != null) { impostorDepth.close(); }
        if (cameraDepth != null) { cameraDepth.close(); }
        batch.close();
    }

    BoardScene scene() { return units.scene(); }
    VulkanUnits units() { return units; }
    VulkanWeather weather() { return weather; }
    VulkanScene.Picking picking() { return picking; }
    VulkanFalls falls() { return falls; }

    /** Borrowed world bounds of the installed roof or span, or null if the hex has neither. */
    BoundingBox roofBounds(Coords at) { return roofs.get(at); }

    VulkanCombat combat() { return combat; }
    VulkanDamage damage() { return damage; }

    void resetDamage() {
        materials.clearFrames();
        damage.reset();
        damage.install(picking);
    }

    VulkanCombat combat(VulkanCombat next) {
        var previous = combat;
        combat = next;
        return previous;
    }

    int combatDraws() { return combatDraws; }
    int combatModels() { return combat == null ? 0 : combat.models(); }

    void status(GpuBattleStatus.Snapshot status) { units.status(status); }

    boolean units(BoardScene presented, UnitPlayback playback) {
        elevators.track(playback);
        return units.present(presented, playback);
    }

    BoardScene.Unit pickUnit(int x, int y, int width, int height) {
        return units.pick(VulkanCamera.ray(board, x, y, width, height));
    }

    Coords pickGhost(int x, int y, int width, int height) {
        return units.pickGhost(VulkanCamera.ray(board, x, y, width, height));
    }

    Vector3 turnPivot(Coords from) { return units.turnPivot(from); }

    BoardGeometry.Hit pick(int x, int y, int width, int height) {
        return picking.hit(VulkanCamera.ray(board, x, y, width, height));
    }

    void carry(GpuBots.Waypoint flag, Vector3 point) { units.carry(flag, point); }

    /** A drag follows the walkable floor. The selection under the flag uses the very same ray. */
    Vector3 boardPoint(int x, int y, int width, int height) {
        point(x, y, width, height);
        var floor = pointed.floor();
        return floor == null ? null : pointer.getEndPoint(new Vector3(), (float) Math.sqrt(floor.distance()));
    }

    private void point(int x, int y, int width, int height) {
        if (pointer == null || x != pointerX || y != pointerY || width != pointerWidth || height != pointerHeight
              || pointerView != board.revision()) {
            pointer = VulkanCamera.ray(board, x, y, width, height);
            pointerView = board.revision();
            pointerWidth = width;
            pointerHeight = height;
            pointerX = x;
            pointerY = y;
            pointed = picking.pointed(pointer);
            hovered = null;
        }
    }

    /** Terrain stays fixed for this installation. A stationary pointer only needs to retest moving poses. */
    GpuBoardClicks.Pick selection(int x, int y, int width, int height) {
        point(x, y, width, height);
        if (hovered == null || pointerPoses != units.poseRevision()) {
            pointerPoses = units.poseRevision();
            var unit = units.pick(pointer);
            if (unit == null && units.outlines != null) { unit = units.outlines.pick(units, x, y, width, height); }
            hovered = selection(pointer, unit, pointed);
        }
        return hovered;
    }

    GpuBoardClicks.Pick selection(Ray ray, BoardScene.Unit unit) {
        return selection(ray, unit, picking.pointed(ray));
    }

    private GpuBoardClicks.Pick selection(Ray ray, BoardScene.Unit unit, VulkanScene.Picking.Pointed pick) {
        var hit = pick.surface();
        var under = pick.floor();
        if (unit != null) {
            return GpuBoardClicks.Pick.resolve(scene(), ray, unit.location().coords(), unit.id(), false, under,
                  units.status(), units.playback());
        }
        var marker = units.pickMarker(ray, hit == null ? Float.POSITIVE_INFINITY : hit.distance());
        if (marker == null && hit == null) { return GpuBoardClicks.Pick.NONE; }
        return GpuBoardClicks.Pick.resolve(scene(), ray, marker == null ? hit.coords() : marker.coords(), Entity.NONE,
              marker == null, under, units.status(), units.playback());
    }

    private void shadow(VkCommandBuffer cmd) {
        tacticalShadow = board.tactical();
        camera.light(lightCenter, lightSpan, tacticalShadow ? TACTICAL_SUN : worldSun);
        sunMoved = false;
        geometryMoved = false;
        shadowCrop[2] = 0;
        cast(cmd, camera, shadow);
        wideShadowPasses++;
    }

    private void cast(VkCommandBuffer cmd, VulkanCamera light, VulkanShadow map) {
        float texels = map.size() / light.lightSpan();
        int scatter = 0;
        if (!tacticalShadow) {
            for (var group : groups) { scatter |= group.casters(texels); }
        }
        var shadowLod = new VulkanLod();
        shadowLod.update(texels, 0, false);
        int mask = shadowLod.casters(scatter, smallHidden);
        int stationary = flags == null ? trees.firstDraw() : flags.firstDraw;
        var layer = map == shadow ? trees.wide : trees.near;
        batch.cullRange(cmd, light.lightPlanes, 0, stationary, mask, 0, 0, null);
        layer.prepare(cmd, light, map.size(), mask, tacticalShadow ? 0 : atmosphere.effects().wind());
        if (magma != null) {
            batch.cullRange(cmd, light.lightPlanes, firstMagma, firstIce - firstMagma, mask, 0, 0, null);
        }
        VulkanInstancePass.beforeDraw(cmd);
        map.begin(cmd);
        depth.bind(cmd, map.size(), map.size(), light.camera);
        batch.drawSelected(cmd, depth, 0, stationary, transmitting, false);
        layer.drawStatic(cmd, depth);
        if (magma != null) { batch.draw(cmd, depth, firstMagma, firstIce - firstMagma); }
        map.end(cmd);
        // Transmission is world-anchored. The near depth crop and moving leaves can change independently.
        var transmission = materials.transmission();
        if (map == shadow && transmission != null) {
            var filter = transmission.begin(cmd, light.camera);
            batch.drawSelected(cmd, filter, 0, stationary, transmitting, true);
            layer.drawStatic(cmd, filter);
            transmission.end(cmd);
        }
        VulkanInstancePass.beforeRewrite(cmd);
    }

    /** Preserve accumulated motion through a terrain edit, including any wave spectrum blend in progress. */
    record Time(double seconds, double gust, double magma, VulkanOcean ocean) { }

    Time time() { return new Time(seconds, gust, magmaTime, ocean); }

    void resume(Time time) {
        seconds = time.seconds();
        gust = time.gust();
        magmaTime = time.magma();
        ocean = water == null ? null : time.ocean();
    }

    void advance(double elapsed) { advance(elapsed, 1); }

    void advance(double elapsed, double animationRate) {
        if (combat != null) { combat.advanceTerrain((float) (elapsed * animationRate), (float) seconds); }
        weather.advance(atmosphere.effects(), (float) elapsed, (float) seconds);
        seconds += elapsed;
        magmaTime += elapsed * magmaRate;
        gust = (gust + elapsed * gustRate) % MathUtils.PI2;
    }

    @Override
    public void accept(VkCommandBuffer cmd, VulkanTarget target) {
        render(cmd, target, (float) seconds, null);
    }

    /** Return recorded draw calls, independent of how many indirect commands survive visibility culling. */
    int render(VkCommandBuffer cmd, VulkanTarget target, float seconds, VulkanTimings timings) {
        return render(cmd, target, seconds, seconds, timings);
    }

    /** Sample liquid motion independently of foliage, wet soil and the rest of the scene. */
    int render(VkCommandBuffer cmd, VulkanTarget output, float seconds, float liquidSeconds, VulkanTimings timings) {
        boolean shifted = combat != null && combat.shake(board.camera, units);
        try {
            return renderScene(cmd, output, seconds, liquidSeconds, timings);
        } finally {
            // World annotations keep the recorded projection. Input and the HUD use the stable camera.
            if (shifted) { board.camera.update(); }
        }
    }

    private int renderScene(VkCommandBuffer cmd, VulkanTarget output, float seconds, float liquidSeconds,
          VulkanTimings timings) {
        // The wireframe shader measures line widths in physical pixels. Keep its cached shaded scene for the return.
        var target = eid ? output : filters.fsr().scene(output);
        // Use the actual target, including offscreen views, rounded FSR sizes and full-resolution wireframes.
        board.camera.sceneScale = (float) target.height() / output.height();
        float parallel = board.perspective() ? 0 : BoardCamera.pixelsPerUnit(board.camera);
        // Crossing this threshold updates future shadow draws without discarding a cached whole-board map.
        smallHidden = TreeLod.hideSmall(parallel, board.perspective(), smallHidden);
        // Preparatory draws must never capture a descriptor set this frame is about to rewrite.
        materials.clearOverlay();
        camera.update(board);
        camera.camera[19] = seconds;
        geometryMoved |= elevators.apply(cmd, batch);
        geometryMoved |= falls.apply(cmd, batch);
        if (timings != null) { timings.begin(cmd); }
        orientSun();
        boolean showWeather = !eid && !board.tactical();
        weather.storm.update(target, board, picking, showWeather ? atmosphere.effects().lightning() : 0);
        if (picking.objects() != null && picking.objects().instances.apply(cmd, batch)) {
            // Wireframe draws no shadow map. Keep it dirty until the first shaded presentation.
            geometryMoved = true;
            pointer = null;
        }
        var light = board.tactical() ? tacticalLight : worldLight;
        if (!board.tactical()) {
            prevailing.set(light[12], light[13], atmosphere.effects().wind());
            weather.surfaceWind.update(prevailing, liquidSeconds, surfaceBreeze);
            // Captures can hold liquid motion still while the air and vegetation advance.
            if (seconds == liquidSeconds) { breeze.set(surfaceBreeze); }
            else { BoardWind.sample(prevailing, seconds, breeze); }
            light[8] = breeze.x;
            light[9] = breeze.y;
            light[10] = breeze.z;
            light[14] = weather.surfaceWind.travel.x;
            light[15] = weather.surfaceWind.travel.y;
        }
        float gravity = atmosphere.gravity() * BoardAtmosphere.STANDARD_GRAVITY;
        float flowTime = magmaSeconds(liquidSeconds);
        boolean waveMotion = !eid && !board.tactical() && gravity > 0;
        boolean waterEffects = switches.on(BoardSwitch.WATER_EFFECTS);
        // Scenery collection reads this frame's ejecta. Advance them with the same pulse as the molten surface.
        if (melt != null && waveMotion) { melt.update(flowTime); }
        units.waves(prevailing, surfaceBreeze, gravity, liquidSeconds, waterEffects);
        boolean rebuild = units.prepare(cmd, board, eid, flags != null || board.tactical() && cutaways.present());
        if (rebuild || !board.tactical() || units.occupants().isEmpty()) {
            geometryMoved |= cutaways.apply(cmd, batch, picking, board.tactical() ? units.occupants() : List.of());
        }
        if (combat != null) {
            // Unit poses and impact points are final. Gather the same fronts for the light, camera and ground.
            combat.unitLinks = unitLinks;
            combat.collect(board, units, damage, seconds, magmaSeconds(seconds),
                  eid || board.tactical() ? null : weather.surfaceWind);
        }
        int shocks = combat == null ? 0 : combat.shocks(fronts);
        boolean sway = !eid && !board.tactical() && shocks > 0 && trees.casterCount() > 0;
        geometryMoved |= trees.fronts(cmd, totalDraws + groups.length, fronts, sway);
        // Tactical has its own fixed sun even on bare boards with no scatter.
        // Initialize a deferred map even if playback was skipped or the first frame is wireframe.
        boolean refit = wideShadowPasses == 0 || !eid
              && (geometryMoved || tacticalShadow != board.tactical() || !tacticalShadow && sunMoved);
        if (refit) { shadow(cmd); }
        if (eid) { shadowCrop[2] = shadowCrop[3] = 0; }
        boolean nearRefit = !eid && nearLight.fitShadow(board, camera, shadow.size(),
              switches.on(BoardSwitch.HIGH_SHADOWS), shadowCrop);
        if (nearRefit) {
            // The first crop of a new board always refits the shared image before any receiver can sample it.
            nearShadow = filters.shadows().near(gpu);
            cast(cmd, nearLight, nearShadow);
        }
        // Explicit samples may use a different time from the presentation clock.
        float phase = (float) ((gust + (seconds - (float) this.seconds) * gustRate) % MathUtils.PI2);
        float[] wind = null;
        if (!eid && !tacticalShadow && (breeze.z > 0 || sway)) {
            wind = canopy;
            wind[0] = phase;
            wind[1] = breeze.x * breeze.z;
            wind[2] = breeze.y * breeze.z;
            wind[3] = light[12] / BoardRelief.metres(1);
            wind[4] = light[13] / BoardRelief.metres(1);
            wind[5] = sway ? shocks : 0;
        }
        // The ground, blades and water all measure hex width at unit clip W, independent of the receiving slope.
        float hexPixels = BoardGeometry.width() * Math.abs(board.camera.projection.val[5]) * target.height() * .5f;
        if (!eid && cover != null) {
            cover.lighting(switches, normalMaps, light[11]);
            cover.prepare(cmd, batch, picking.scene(), board, switches, afterRoad, firstMagma,
                  opaqueDraws - firstMagma + waterDraws, phase, hexPixels);
        }
        float detailTime = detail(cmd, seconds, parallel);
        if (flags != null && !eid) {
            if (tacticalShadow) { flags.wind(0, Vector3.Zero, Vector3.Zero, false); }
            else { flags.wind(phase, prevailing, breeze, atmosphere.pressure().isVacuum()); }
            flags.visibility(board.camera.frustum, tacticalShadow ? TACTICAL_SUN : worldSun, picking.floor());
        }
        trees.wind(wind);
        units.update(cmd, board, camera, eid, seconds, rebuild, refit, nearLight,
              !eid && shadowCrop[3] > 0 ? nearShadow : null, nearRefit, flags, trees);
        if (pointer != null && flags != null && flags.changed && Intersector.intersectRayBoundsFast(pointer, flags.bounds)) {
            pointer = null;
        }
        float wavePixels = waveMotion ? hexPixels : 0;
        damage.bind(cmd, materials, fronts, shocks);
        regions.reset();
        boolean visibleWater = false, visibleIce = false;
        // The tactical visibility mask is applied after water. Never mirror an unmasked neighbour through it.
        float reflection = waterEffects && switches.on(BoardSwitch.WATER_REFLECTIONS)
              && fieldOfView == null && !tacticalShadow ? BoardRelief.metres(250) : 0;
        if (!eid && (waterDraws > 0 || firstIce < opaqueDraws)) {
            // A parallel ray cannot project farther than its world length. Flight can cross the whole view.
            int radius = board.camera.perspective && reflection > 0 ? Math.max(target.width(), target.height())
                  : (int) Math.ceil(reflection * hexPixels / BoardGeometry.width());
            visibleWater = regions.include(waterBoxes, camera, board.camera, target.width(), target.height(),
                  Math.max(VulkanWater.REFRACTION_PIXELS, radius));
            visibleIce = regions.include(iceBoxes, camera, board.camera, target.width(), target.height(), 1);
        }
        var clouds = eid || tacticalShadow ? null : weather.prepareClouds(cmd, visibleWater && waterEffects);
        float[] projection = weather.clouds.projection.val;
        boolean specularAA = switches.on(BoardSwitch.SPECULAR_ANTI_ALIASING);
        boolean softShadows = switches.on(BoardSwitch.CONTACT_SHADOWS);
        float grassPixels = cover == null ? 0 : cover.grassPixels();
        var radiance = background.radiance(sourceLight.environmentImage());
        float daylight = tacticalShadow ? BoardAtmosphere.TACTICAL.daylight() : sourceLight.daylight();
        materials.lighting(cmd, light, camera.camera, nearShadow, shadowCrop, clouds, projection,
              coverParameters, phase, grassPixels, daylight,
              normalMaps, parallax, specularAA, softShadows);
        materials.environment(radiance, sourceLight.environmentGain());
        materials.boardView(BoardGeometry.gridShade(), detailTime);
        int[] hidden = lights == null ? null : lights.hidden(units.scene().fieldOfView());
        flashes.write(materials, hidden, combat == null ? List.of() : combat.lights());
        if (melt != null && melt.lights.size > 0) {
            materials.thermalLights(melt.lightOffset, melt.lights.items, melt.lights.size, wavePixels > 0);
        }
        units.searchlights.write(materials);
        weather.storm.illuminate(materials);
        if (waterEffects && !eid && !tacticalShadow && atmosphere.gravity() > 0) {
            units.stir(cmd, surfaceBreeze, liquidSeconds);
        }
        // Hold the water simulations at rest without freezing the magma, weather or authored Classic frames.
        float waterTime = waterEffects || picking.classic() ? flowTime : 0;
        if (waterDraws > 0 || picking.classic()) {
            materials.water(weather.surfaceWind.trail().offsets, waterTime, reflection, wavePixels, waterEffects);
        }
        if (visibleWater) {
            if (ocean == null) { ocean = new VulkanOcean(); }
            ocean.update(cmd, materials.ocean(), liquidSeconds, waterEffects ? gravity : 0,
                  light[12], light[13], tacticalShadow ? 0 : atmosphere.effects().wind());
            float surfWind = ocean.strength() > GpuOcean.CALM_BREEZE ? ocean.strength() : 0;
            materials.transport(cmd, waterTime, ocean.windX(), ocean.windY(), surfWind);
            materials.waterWind(ocean.windX(), ocean.windY(), ocean.strength(), ocean.storm(),
                  ocean.gustX(), ocean.gustY());
        }
        if (ice != null && !eid) {
            ice.materials.clearOverlay();
            ice.materials.lighting(cmd, light, camera.camera, nearShadow, shadowCrop, clouds, projection,
                  null, 0, 0, daylight, normalMaps, false, specularAA, softShadows);
            ice.materials.environment(radiance, sourceLight.environmentGain());
            ice.materials.borrowLights(switches.on(BoardSwitch.DETAILED_SKY) ? materials : null);
            units.searchlights.write(ice.materials);
            weather.storm.illuminate(ice.materials);
        }
        if (magma != null && !eid) {
            waves.update(cmd, liquidSeconds * GpuOcean.LAVA_SPEED % GpuOcean.LOOP_SECONDS,
                  atmosphere.gravity() * BoardAtmosphere.STANDARD_GRAVITY);
            magma.materials().clearOverlay();
            magma.materials().lighting(cmd, light, camera.camera, nearShadow, shadowCrop, clouds, projection,
                  null, 0, 0, 1, normalMaps, false, specularAA, softShadows);
            magma.materials().environment(radiance, sourceLight.environmentGain());
            magma.materials().borrowLights(materials);
            units.searchlights.write(magma.materials());
            magma.materials().transport(cmd, flowTime, 0, 0, 0);
            weather.storm.illuminate(magma.materials());
            magma.materials().displacement(wavePixels);
            if (wavePixels > 0) {
                magma.materials().moltenContacts(melt.pulses.items, melt.pulses.size);
            }
        }
        // Both views write the same indirect counts and wind poses. Cull the display last so its opaque
        // leaves and their blended edges always use the same instances, including on a mirror refresh.
        int calls = 0;
        if (visibleWater && reflection > 0 && mirror != null
              && mirror.update(cmd, target, board, camera, atmosphere, units, materials)) {
            calls += drawReflection(cmd);
        }
        if (grouped) {
            batch.cullGroups(cmd, camera.planes, totalDraws, eid, wind, totalDraws);
        } else if (eid) {
            batch.cullWireframe(cmd, camera.planes, lod.current());
        } else {
            batch.cullRange(cmd, camera.planes, 0, totalDraws, lod.current(scatter), lod.previous(scatter), lod.began(), wind);
        }
        VulkanInstancePass.beforeDraw(cmd);
        if (timings != null) { timings.mark(cmd); }
        calls += eid ? wireframe(cmd, target) : shaded(cmd, target, liquidSeconds, timings);
        // Reflected and refracted scene colour includes physical units. Draw sensor and order symbols
        // in the same depth-tested pass as the water, after it has sampled the opaque scene.
        boolean lateSymbols = tokens != null && visibleWater && units.hasSymbols();
        if (tokens != null) {
            tokens.bind(cmd, target.width(), target.height(), camera.camera);
            calls += units.draw(cmd, tokens, lateSymbols ? VulkanUnits.Layer.PHYSICAL : VulkanUnits.Layer.ALL);
        }
        if (ice != null && !eid) {
            calls += ice.coat(cmd, batch, target.width(), target.height(), camera.camera, null);
        }
        boolean panorama = sky != null && weather.options.lightingSky() && !board.tactical() && !eid;
        if (!panorama) {
            background.draw(cmd, target, board, board.tactical() && sky != null ? TACTICAL_SKY : sky,
                  board.tactical() ? TACTICAL_SUN : worldSun, light, eid ? 0 : seconds, relativeSun, printTile);
        }
        calls++;
        target.end(cmd);
        if (panorama) { background.lightingSky(cmd, target, board, camera.camera, sourceLight, light[7]); }
        if (timings != null) { timings.mark(cmd); }
        int firstTranslucent = opaqueDraws + waterDraws;
        // A submerged stamp belongs to the refracted scene. On dry views share the colour pass with the panes.
        if (!eid && paintDraws > 0 && (regions.count > 0 || spray != null)) {
            glass.beginTranslucent(cmd, target, camera.camera);
            calls += batch.draw(cmd, glass, firstTranslucent, paintDraws);
            target.end(cmd);
            firstTranslucent += paintDraws;
        }
        if (regions.count > 0) {
            // Symbols can be anywhere. Expand only the render area, keeping the snapshot transfers tight.
            if (lateSymbols) { regions.bounds.setBounds(0, 0, target.width(), target.height()); }
            long set = target.beginOverlay(cmd, regions.bounds, regions.copies, regions.count);
            if (visibleWater) {
                camera.camera[19] = liquidSeconds;
                water.bindWater(cmd, target.width(), target.height(), camera.camera, set);
                camera.camera[19] = seconds;
                calls += batch.draw(cmd, water, opaqueDraws, waterDraws);
            }
            if (visibleIce) {
                calls += ice.sheets(cmd, batch, target.width(), target.height(), camera.camera, set, null);
            }
            if (lateSymbols) {
                tokens.bind(cmd, target.width(), target.height(), camera.camera);
                calls += units.draw(cmd, tokens, VulkanUnits.Layer.SYMBOLS);
            }
            target.end(cmd);
        }
        // Like airborne lava, spray can cross dry ground. It follows scene time when a capture
        // advances the surface alone. Both use the same gravity clock in play.
        calls += drawSpray(cmd, target, liquidSeconds);
        if (!eid && drawFringe) {
            fringe.beginTranslucent(cmd, target, camera.camera);
            calls += batch.drawSelected(cmd, fringe, afterRoad, meshDraws - afterRoad, fading, true);
            target.end(cmd);
        }
        if (!eid && firstTranslucent < totalDraws) {
            glass.beginTranslucent(cmd, target, camera.camera);
            calls += batch.draw(cmd, glass, firstTranslucent, totalDraws - firstTranslucent);
            target.end(cmd);
        }
        // Falling pieces belong to the world. Smoke, night grading and scaling must include them.
        calls += units.drawCasualties(cmd, target, camera);
        combatDraws = combat == null ? 0 : combat.draw(cmd, target, board, camera.camera);
        if (shimmer != null && !eid && !tacticalShadow && fieldOfView == null && !atmosphere.pressure().isVacuum()) {
            calls += drawHeat(cmd, target, seconds, hexPixels);
        }
        if (fieldOfView != null) { fieldOfView.project(board, camera); }
        calls += weather.draw(cmd, target, board, camera.camera, picking.scene(), atmosphere, seconds, eid, light[7],
              fieldOfView, combat == null ? GpuArtilleryBlast.Flash.NONE : combat.flash());
        boolean measureFilters = timings != null && (antiAliasing || scaling());
        if (measureFilters) { timings.mark(cmd); }
        calls += filters.smaa().draw(cmd, target, antiAliasing && !eid);
        // LOS reconstructs cliff normals from adjacent depths. A nearest-upscaled 2x2 quad can be flat.
        if (fieldOfView != null) {
            fieldOfView.draw(cmd, target);
            calls++;
        }
        // Keep the same sample descriptor across EID toggles, even when EID bypasses upscaling.
        calls += ink().draw(cmd, filters.fsr().scene(output), output, board, camera.camera, picking.scene(), eid);
        if (target != output) { calls += filters.fsr().draw(cmd, output); }
        if (measureFilters) { timings.mark(cmd); }
        calls += combatDraws + units.drawOverlays(cmd, output, target, camera);
        VulkanInstancePass.beforeRewrite(cmd);
        if (timings != null) { timings.mark(cmd); }
        return calls;
    }

    private int drawHeat(VkCommandBuffer cmd, VulkanTarget target, float seconds, float hexPixels) {
        var view = board.camera;
        if ((!view.perspective && hexPixels < 36) || !view.frustum.boundsInFrustum(heatBounds)) { return 0; }
        // Reuse the water rectangle after refraction. Four pixels include the displacement and filter footprint.
        camera.project(view, heatBounds, target.width(), target.height(), 4, snapshot);
        if (snapshot.isEmpty()) { return 0; }
        System.arraycopy(camera.camera, 0, heatParams, 0, 19);
        heatParams[19] = seconds;
        heatParams[20] = view.direction.x;
        heatParams[21] = view.direction.y;
        heatParams[22] = view.direction.z;
        heatParams[23] = BoardRelief.metres(1);
        heatParams[24] = weather.surfaceWind.travel.x;
        heatParams[25] = weather.surfaceWind.travel.y;
        heatParams[26] = BoardAtmosphere.airDensity(atmosphere.pressure());
        heatParams[27] = hexPixels / BoardGeometry.width();
        heatParams[28] = snapshot.x + .5f;
        heatParams[29] = snapshot.y + .5f;
        heatParams[30] = snapshot.x + snapshot.width - .5f;
        heatParams[31] = snapshot.y + snapshot.height - .5f;
        shimmer.drawHeat(cmd, target, heatParams, snapshot.x, snapshot.y, snapshot.width, snapshot.height);
        return 1;
    }

    /** Water has already written its visible depth. Mist can drift beyond the refraction rectangle. */
    int drawSpray(VkCommandBuffer cmd, VulkanTarget target, float seconds) {
        if (spray == null || !switches.on(BoardSwitch.WATER_EFFECTS) || eid || board.tactical() || atmosphere.gravity() <= 0
              || !board.camera.frustum.boundsInFrustum(sprayBounds)) { return 0; }
        System.arraycopy(camera.camera, 0, sprayParams, 0, sprayParams.length);
        // Camera-facing strips derive their axes from the projection. Use the spare eye slot for gravity.
        sprayParams[16] = atmosphere.gravity() * BoardAtmosphere.STANDARD_GRAVITY;
        sprayParams[19] = magmaSeconds(seconds);
        spray.drawSpray(cmd, target, sprayParams);
        return 1;
    }

    private float detail(VkCommandBuffer cmd, float seconds, float parallel) {
        boolean cut = perspective != board.perspective();
        perspective = board.perspective();
        float now = detailClock.update(cut ? 0 : seconds, parallel);
        if (!perspective) { lod.update(parallel, now, !eid); }
        boolean dressing = !eid && !board.tactical();
        boolean visible = false, hidden = false, placed = false;
        var pinned = picking.objects() == null ? Set.<String>of() : picking.objects().pinned;
        for (var group : groups) {
            group.measure(board, parallel, dressing);
            if (group.visibility(smallHidden, pinned)) { pointer = null; }
            placed |= group.placed != null;
            if (group.stoneDiameter > 0) {
                if (group.stones()) { visible = true; }
                else { hidden = true; }
            }
        }
        // Keep the uniform fast path unless projected distances or different object sizes require masks.
        grouped = placed || (perspective ? groups.length > 0 : visible && hidden);
        scatter = dressing ? VulkanLod.SHRUBS | (visible ? VulkanLod.STONES : 0) : 0;
        boolean changed = false;
        if (grouped) {
            for (int i = 0; i < groups.length; i++) {
                changed |= groups[i].select(perspective ? null : lod, now, !eid, masks, i * 4);
            }
        }
        if (changed) {
            batch.beginUpdates(cmd);
            batch.updateBounds(cmd, totalDraws, masks);
            batch.endUpdates(cmd);
        }
        trees.update(cmd, batch, now, !eid);
        return now;
    }

    private int drawReflection(VkCommandBuffer cmd) {
        var target = mirror.target;
        var view = mirror.view;

        VulkanInstancePass.beforeRewrite(cmd);
        int mask = VulkanLod.display(VulkanLod.FAR) | VulkanLod.STONES;
        if (smallHidden) { mask &= ~VulkanLod.small(VulkanLod.FAR); }
        batch.cullPrefix(cmd, view.planes, mirror.minimumRadius(), firstMagma, mask);
        boolean actors = tokens != null && mirror.drawsUnits();
        if (actors) { units.cull(cmd, view); }
        VulkanInstancePass.beforeDraw(cmd);
        target.begin(cmd);
        int calls = opaqueMeshes(cmd, target, view, 0, impostors != null);
        if (actors) {
            tokens.bind(cmd, target.width(), target.height(), view.camera);
            calls += units.draw(cmd, tokens, VulkanUnits.Layer.PHYSICAL);
        }
        mirror.finish(cmd);
        VulkanInstancePass.beforeRewrite(cmd);
        if (actors) { units.cull(cmd, camera); }
        return calls;
    }

    private int drawRange(VkCommandBuffer cmd, VulkanTarget target, VulkanMeshPass pass, int first, int end) {
        return drawRange(cmd, target, pass, first, end, camera);
    }

    private int drawRange(VkCommandBuffer cmd, VulkanTarget target, VulkanMeshPass pass, int first, int end,
          VulkanCamera view) {
        if (first == end) { return 0; }
        pass.bind(cmd, target.width(), target.height(), view.camera);
        return batch.draw(cmd, pass, first, end - first);
    }

    /** Link the material-dependent depth passes at install or when the user enables occlusion. */
    void prepareOcclusion() throws IOException {
        if (hasSpaceTiles || meshDraws == 0 || !switches.on(BoardSwitch.AMBIENT_OCCLUSION)) { return; }
        if (occlusion == null) { occlusion = filters.shadows().ambient(gpu, filters.cache()); }
        if (cameraDepth == null) { cameraDepth = depthPipeline("mesh"); }
        if (impostors != null && impostorDepth == null) { impostorDepth = depthPipeline("impostor"); }
    }

    private VulkanMeshPass depthPipeline(String name) throws IOException {
        return VulkanMeshPass.prepass(gpu, filters.cache(), occlusion.depthPass(), materials,
              shader("depth-" + name + ".vert"), shader("depth-" + name + ".frag"));
    }

    // Detect subpixel radii before allocating images or recording the pre-pass for a distant board.
    private boolean screenOcclusion(int height) {
        if (occlusion == null || board.tactical() || !switches.on(BoardSwitch.AMBIENT_OCCLUSION)) {
            return false;
        }
        var view = board.camera;
        float[] params = visibilityParameters;
        params[0] = view.far;
        params[1] = view.near - view.far;
        params[2] = view.perspective ? 0 : view.pivotDepth;
        params[3] = view.perspective ? view.near / (view.far - view.near) : 0;
        params[4] = Math.abs(view.projection.val[0]);
        params[5] = Math.abs(view.projection.val[5]);
        params[6] = BoardRelief.metres(BoardSkyVisibility.CELL_METRES);
        params[7] = MAX_OCCLUSION_RADIUS_PIXELS;
        sunInView.set(worldSun).rot(view.view).nor();
        params[8] = sunInView.x;
        params[9] = -sunInView.y;
        params[10] = sunInView.z;
        boolean lit = worldLight[3] > 0 && worldLight[0] + worldLight[1] + worldLight[2] > 0;
        params[11] = lit ? BoardRelief.metres(CONTACT_METRES) : 0;
        params[12] = BoardRelief.metres(CONTACT_THICKNESS_METRES);
        float pixel = 2 / (params[5] * height);
        params[14] = view.perspective ? 0 : pixel;
        params[15] = view.perspective ? pixel : 0;
        return view.perspective || params[6] > 2 * pixel || params[11] >= pixel && params[12] > pixel;
    }

    private int ambient(VkCommandBuffer cmd, VulkanTarget target) {
        if (!screenOcclusion(target.height())) {
            materials.occlusion(null, null);
            return 0;
        }
        boolean billboards = drawsImpostors();
        // Coats inherit the terrain surface. Leave transparent water and moving units out of the static depth.
        occlusion.begin(cmd, target);
        int calls = drawRange(cmd, target, cameraDepth, 0, firstRoad);
        calls += drawRange(cmd, target, cameraDepth, afterRoad, meshDraws);
        if (billboards) { calls += drawRange(cmd, target, impostorDepth, meshDraws, firstMagma); }
        occlusion.finish(cmd, visibilityParameters);
        materials.occlusion(occlusion, visibilityParameters);
        return calls;
    }

    private float magmaSeconds(float liquidSeconds) {
        return (float) (magmaTime + (liquidSeconds - (float) seconds) * magmaRate);
    }

    private int opaqueMeshes(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera view, int first, boolean billboards) {
        int calls = 0;
        if (roads != null) {
            calls += drawRange(cmd, target, mesh, first, firstRoad, view);
            first = afterRoad;
        }
        for (int i = 0; i < modelRanges.length; i += 2) {
            calls += drawRange(cmd, target, mesh, first, modelRanges[i], view);
            first = modelRanges[i + 1];
            calls += drawRange(cmd, target, models, modelRanges[i], first, view);
        }
        calls += drawRange(cmd, target, mesh, first, trees.firstDraw(), view);
        if (foliage != null) { calls += drawRange(cmd, target, foliage, trees.firstDraw(), meshDraws, view); }
        if (billboards) { calls += drawRange(cmd, target, impostors, meshDraws, firstMagma, view); }
        // Blend roads after every camera-depth writer. A deck, tunnel floor or leaf under a
        // translucent edge may have occluded the terrain and must supply the backdrop first.
        if (roads != null) { calls += drawRange(cmd, target, roads, firstRoad, afterRoad, view); }
        return calls;
    }

    private int shaded(VkCommandBuffer cmd, VulkanTarget target, float liquidSeconds, VulkanTimings timings) {
        int calls = ambient(cmd, target);
        target.begin(cmd, calls > 0);
        // Ambient occlusion already populated camera depth. Otherwise reject terrain and interiors hidden
        // by solid structures. The depth shader leaves the original draw order in charge of ties and IDs.
        if (calls == 0 && occluders != null && !hasSpaceTiles && !board.tactical()) {
            int end = flags == null ? trees.firstDraw() : flags.firstDraw;
            calls += drawRange(cmd, target, occluders, afterRoad, end, camera);
        }
        if (timings != null) { timings.mark(cmd); }
        int first = 0;
        if (cover != null && cover.hasSoil()) {
            // Only the terrain prefix needs soil, biome and volcanic detail.
            calls += cover.drawSoil(cmd, target, camera, batch, firstRoad);
            first = firstRoad;
        }
        if (timings != null) { timings.mark(cmd); }
        calls += opaqueMeshes(cmd, target, camera, first, drawsImpostors());
        if (magma != null) {
            float clock = camera.camera[19];
            camera.camera[19] = magmaSeconds(liquidSeconds);
            magma.bind(cmd, target.width(), target.height(), camera.camera, waves.set());
            camera.camera[19] = clock;
            calls += batch.draw(cmd, magma, firstMagma, firstIce - firstMagma);
        }
        if (timings != null) { timings.mark(cmd); }
        if (cover != null) { calls += cover.draw(cmd, target, board, camera); }
        return calls;
    }

    BoardAtmosphere.Settings atmosphere() { return atmosphere; }

    /**
     * The next frames draw the {@code size} pixels square tile at {@code left, top} (rows downward) of a
     * {@code width} by {@code height} print, so the space sky spans the whole print; null ends printing.
     */
    void printTile(int[] tile) {
        printTile = tile == null ? null : new float[] { tile[0] / (float) tile[3], tile[1] / (float) tile[4],
              tile[2] / (float) tile[3], tile[2] / (float) tile[4], tile[3] / (float) tile[4] };
    }

    /** Reuse this frame's lighting. Only the orthographic camera and the draw ranges change. */
    void renderSection(VkCommandBuffer cmd, VulkanTarget target, VulkanSection cut, float[] view) {
        int width = target.width(), height = target.height();
        System.arraycopy(camera.camera, 19, view, 19, 13);
        target.begin(cmd, .035f, .055f, .062f);
        if (cover != null && cover.hasSoil()) { cover.bindSoil(cmd, target, view); }
        else { mesh.bind(cmd, width, height, view); }
        cut.draw(cmd, batch, 0, firstRoad);
        mesh.bind(cmd, width, height, view);
        cut.draw(cmd, batch, afterRoad, trees.firstDraw());
        if (foliage != null) {
            foliage.bind(cmd, width, height, view);
            cut.draw(cmd, batch, trees.firstDraw(), meshDraws);
        }
        if (roads != null) {
            roads.bind(cmd, width, height, view);
            cut.draw(cmd, batch, firstRoad, afterRoad);
        }
        if (magma != null) {
            view[19] = magmaSeconds((float) seconds);
            magma.bind(cmd, width, height, view, waves.set());
            cut.draw(cmd, batch, firstMagma, firstIce);
            view[19] = camera.camera[19];
        }
        int transparent = opaqueDraws + waterDraws;
        boolean wet = water != null && cut.has(opaqueDraws, transparent);
        boolean frozen = firstIce < opaqueDraws && cut.has(firstIce, opaqueDraws);
        if (ice != null) { ice.coat(cmd, batch, width, height, view, cut); }
        target.end(cmd);
        if (wet || frozen) {
            long set = target.beginOverlay(cmd);
            if (wet) {
                water.bindWater(cmd, width, height, view, set);
                cut.draw(cmd, batch, opaqueDraws, transparent);
            }
            if (frozen) { ice.sheets(cmd, batch, width, height, view, set, cut); }
            target.end(cmd);
        }
        if (fringe != null && cut.has(afterRoad, meshDraws)) {
            fringe.beginTranslucent(cmd, target, view);
            cut.draw(cmd, batch, afterRoad, meshDraws);
            target.end(cmd);
        }
        if (glass != null && cut.has(transparent, totalDraws)) {
            glass.beginTranslucent(cmd, target, view);
            cut.draw(cmd, batch, transparent, totalDraws);
            target.end(cmd);
        }
    }

    /** Opaque faces hide edges behind them. Glass contributes only its edges after the solid shell. */
    private int wireframe(VkCommandBuffer cmd, VulkanTarget target) {
        target.begin(cmd, .01f, .03f, .02f);
        int width = target.width(), height = target.height();
        int calls = firstRoad == afterRoad ? batch.wireframe(cmd, edges, width, height, camera.camera, 0, opaqueDraws)
              : batch.wireframe(cmd, edges, width, height, camera.camera, 0, firstRoad)
                    + batch.wireframe(cmd, edges, width, height, camera.camera, afterRoad, opaqueDraws);
        if (paneEdges != null) {
            int firstPane = opaqueDraws + waterDraws + paintDraws;
            calls += batch.wireframe(cmd, paneEdges, width, height, camera.camera, firstPane, totalDraws);
        }
        return calls;
    }
}
