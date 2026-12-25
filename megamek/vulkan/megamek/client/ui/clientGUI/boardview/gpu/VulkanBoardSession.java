/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK11.VK_TRUE;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BiConsumer;

import megamek.logging.MMLogger;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** One render thread keeps the device, window and frame slots through any number of scene installations. */
record VulkanBoardSession(VulkanDevice gpu, VulkanCommands commands, VulkanTarget target, VulkanBoardRenderer board,
      VulkanUnits units, VulkanWindow window, VulkanSwapchain chain, VulkanInput input, VulkanBoardUi ui, Filters filters,
      Assets assets, VulkanBoardPrint printer)
      implements BiConsumer<VkCommandBuffer, VulkanTarget> {
    private static final MMLogger LOGGER = MMLogger.create(VulkanBoardSession.class);

    private static final int SHADOW_SIZE = 2048;
    // mesh.frag specialization 0. The default range also accepts terrain and Classic tiles.
    private static final int MODELS = 1, FOLIAGE = 2, PLAIN_FOLIAGE = 3;

    record Filters(VulkanSmaa smaa, VulkanFsr fsr, VulkanHexInk ink, Shadows shadows, long cache) { }

    /** Terrain replacements reuse both depth targets and the occlusion kernels. A print owns a separate set. */
    static final class Shadows implements AutoCloseable {
        VulkanShadow wide, near;
        VulkanOcclusion ambient;

        void install(VulkanDevice gpu) {
            // A later roster or a swaying tree may need a dynamic overlay even on an initially bare map.
            if (wide == null) { wide = new VulkanShadow(gpu, SHADOW_SIZE, true); }
        }

        /** A close view reuses the board's depth pipelines. Keep its image across zooms and terrain edits. */
        VulkanShadow near(VulkanDevice gpu) {
            if (near == null) { near = new VulkanShadow(gpu, SHADOW_SIZE, true); }
            return near;
        }

        VulkanOcclusion ambient(VulkanDevice gpu, long cache) throws IOException {
            if (ambient == null) {
                ambient = new VulkanOcclusion(gpu, cache, shader("occlusion"), shader("occlusion-blur"));
            }
            return ambient;
        }

        void releaseTargets() {
            if (ambient != null) { ambient.releaseTargets(); }
        }

        /** A genuinely empty session can drop its image memory without recompiling shaders later. */
        void clear() {
            releaseTargets();
            if (wide != null) { wide.close(); wide = null; }
            if (near != null) { near.close(); near = null; }
        }

        @Override
        public void close() {
            if (ambient != null) { ambient.close(); ambient = null; }
            clear();
        }
    }

    @FunctionalInterface
    interface Frames {
        /** Return true to retire this revision and prepare the next one. */
        boolean run(VulkanBoardSession session) throws IOException;
    }

    @FunctionalInterface
    interface Prepare {
        VulkanScene.Revision load(VulkanBoardSession empty) throws IOException;
    }

    static void run(String filter, VulkanWindow window, VulkanTarget.Mode mode, BoardCamera camera,
          Prepare prepare, boolean wireframe, boolean offsets, UnitDisplayMode gameplay, Frames frames) throws IOException {
        try (var gpu = window == null ? VulkanDevice.open(filter) : window.openDevice(filter);
              var cache = new VulkanPipelineCache(gpu, Path.of("cache"))) {
            run(gpu, cache, window, mode, camera, prepare, wireframe, offsets, gameplay, frames);
            System.out.printf("Vulkan pipeline cache loaded %s saved %s%n", cache.loaded(), cache.save());
        }
    }

    static void run(VulkanDevice gpu, VulkanPipelineCache cache, VulkanWindow window, VulkanTarget.Mode mode,
          BoardCamera camera, Prepare prepare, boolean wireframe, boolean offsets, UnitDisplayMode gameplay,
          Frames frames) throws IOException {
        try (var noise = new VulkanVolumes.Noise(gpu);
              var assets = new Assets(gpu, cache, noise)) {
            run(assets, window, mode, camera, prepare, wireframe, offsets, gameplay, frames);
        }
    }

    static void run(Assets assets, VulkanWindow window, VulkanTarget.Mode mode,
          BoardCamera camera, Prepare prepare, boolean wireframe, boolean offsets, UnitDisplayMode gameplay,
          Frames frames) throws IOException {
        var gpu = assets.gpu;
        var cache = assets.cache;
        int width = (int) camera.camera.viewportWidth, height = (int) camera.camera.viewportHeight;
        try (var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, width, height, mode);
              var background = new VulkanBackdrop(gpu, cache.handle(), target);
              var smaa = new VulkanSmaa(gpu, cache.handle());
              var fsr = new VulkanFsr(gpu, cache.handle());
              var shadows = new Shadows();
              var volumes = new VulkanVolumes(gpu, cache.handle(), target, assets.noise,
                    shader("ground-weather.vert"), shader("ground-weather.frag"), shader("depth-focus"));
              var grade = new VulkanComposite(gpu, cache.handle(), target, shader("fov.vert"), shader("color-grade.frag"));
              // Prints draw their own grid on each strip (GpuBoardPrint.drawGrid).
              var ink = new VulkanHexInk(gpu, cache.handle(), target, window != null);
              var clouds = new VulkanCloudField(gpu, cache.handle(), volumes, shader("cloud-field"), BoardClouds.SIZE);
              var precipitation = new VulkanPrecipitation(gpu, cache.handle(), target, volumes);
              var storm = new VulkanStorm(gpu, cache.handle(), volumes, window != null);
              var weather = new VulkanWeather(volumes, clouds, precipitation, storm, grade);
              var combat = new VulkanCombat();
              var damage = new VulkanDamage(gpu);
              var ui = new VulkanBoardUi(gpu, cache, target, window, camera, gameplay);
              var chain = window == null ? null : new VulkanSwapchain(gpu);
              var input = window == null ? null : new VulkanInput(window, camera);
              var printer = new VulkanBoardPrint()) {
            if (chain != null) { chain.vsync(GpuBoardWindow.DEFAULT_VSYNC); }
            var host = new Host(gpu, commands, target, window, chain, input, camera, ui, background,
                  new Filters(smaa, fsr, ink, shadows, cache.handle()),
                  weather, combat, damage, assets, printer);
            var empty = host.empty();
            while (host.install(prepare.load(empty), wireframe, offsets, gameplay, frames)) {
                ui.clear();
                if (input != null) { input.retireBoard(); }
            }
        }
    }

    /** Each session owns its cache entries. A print takes references to the last completed uploads only. */
    static final class Assets implements AutoCloseable {
        final GpuUnitModels models = new GpuUnitModels();
        final VulkanArtwork artwork = new VulkanArtwork();
        // CPU foam survives terrain installs. A print or preview fork gets its own undisturbed field.
        final BoardWaterWake wake = new BoardWaterWake();
        final VulkanDevice gpu;
        final VulkanPipelineCache cache;
        final VulkanVolumes.Noise noise;
        final VulkanMaterials.TextureCache textures, iceTextures, lavaTextures;
        VulkanScene.Palettes palette = VulkanScene.Palettes.EMPTY;
        final VulkanGeometry.Cache geometry;
        private long signature;
        private VulkanShared<VulkanMaterials.Sky> sky;
        private VulkanWaveField ocean, lava;

        Assets(VulkanDevice gpu, VulkanPipelineCache cache, VulkanVolumes.Noise noise) {
            this.gpu = gpu;
            this.cache = cache;
            this.noise = noise;
            textures = new VulkanMaterials.TextureCache();
            iceTextures = new VulkanMaterials.TextureCache();
            lavaTextures = new VulkanMaterials.TextureCache();
            geometry = new VulkanGeometry.Cache();
        }

        Assets(Assets board) {
            gpu = board.gpu;
            cache = board.cache;
            noise = board.noise;
            textures = board.textures.fork();
            iceTextures = board.iceTextures.fork();
            lavaTextures = board.lavaTextures.fork();
            palette = board.palette;
            geometry = board.geometry.fork();
            signature = board.signature;
            sky = board.sky == null ? null : board.sky.retain();
        }

        VulkanMaterials.Sky horizon(VulkanScene.Revision revision) throws IOException {
            try (var ignored = TerrainSettings.use(revision.picking().settings())) {
                return horizon(revision.sky(), revision.picking().scene());
            }
        }

        private VulkanMaterials.Sky horizon(BoardSkyVisibility.Field field, BoardScene scene) throws IOException {
            long key = field == null ? 0 : BoardSkyVisibility.signature(scene);
            if (sky != null && key == signature) { return sky.get(); }
            releaseSky();
            signature = key;
            VulkanMaterials.Sky next;
            if (field == null) {
                next = new VulkanMaterials.Sky(new VulkanSkyVisibility(gpu), new float[8]);
            } else {
                float cell = field.cell(), layer = field.layer();
                float[] mapping = { field.x() - .5f * cell, field.y() - .5f * cell, field.z() - .5f * layer,
                      BoardSkyVisibility.STRENGTH, 1 / (field.width() * cell), 1 / (field.height() * cell),
                      1 / (field.layers() * layer), cell };
                var volume = new VulkanSkyVisibility(gpu, cache.handle(), shader("sky-volume"), field.width(), field.height(),
                      field.layers(), field.z(), layer, field.heights(), field.floors(), field.rays());
                next = new VulkanMaterials.Sky(volume, mapping);
            }
            sky = new VulkanShared<>(next, value -> value.volume().close());
            return next;
        }

        /** The Fourier grids depend on the device and shaders, never on the shoreline. Each new ocean
         * controller seeds both spectra on its first update. A concurrent print has its own grids. */
        private void waves(boolean water, boolean molten) throws IOException {
            if (!water && ocean != null) { ocean.close(); ocean = null; }
            if (!molten && lava != null) { lava.close(); lava = null; }
            if (water && ocean == null) {
                ocean = new VulkanWaveField(gpu, cache.handle(), shader("ocean-seed"), shader("ocean-fft"),
                      shader("ocean-finish"), GpuOcean.SIZE, GpuOcean.deviates());
            }
            if (molten && lava == null) {
                lava = new VulkanWaveField(gpu, cache.handle(), shader("lava-fft"), GpuOcean.SIZE, GpuOcean.lavaSpectrum());
            }
        }

        private void releaseSky() {
            if (sky != null) { sky.close(); }
            sky = null;
        }

        @Override
        public void close() {
            models.dispose();
            artwork.clear();
            geometry.close();
            textures.close();
            palette = VulkanScene.Palettes.EMPTY;
            iceTextures.close();
            lavaTextures.close();
            if (ocean != null) { ocean.close(); ocean = null; }
            if (lava != null) { lava.close(); lava = null; }
            releaseSky();
        }
    }

    private record Host(VulkanDevice gpu, VulkanCommands commands, VulkanTarget target,
          VulkanWindow window, VulkanSwapchain chain, VulkanInput input, BoardCamera camera, VulkanBoardUi ui,
          VulkanBackdrop background, Filters filters, VulkanWeather weather, VulkanCombat combat, VulkanDamage damage,
          Assets assets, VulkanBoardPrint printer) {
        VulkanBoardSession empty() {
            return new VulkanBoardSession(gpu, commands, target, null, null, window, chain, input, ui, filters, assets, printer);
        }

        private void prepareSurface(VulkanMaterials.TextureCache cache, VulkanSurfaceMaps maps,
              VulkanMaterials.Water field, VulkanMaterials.Cover grid) {
            if (maps.resident()) {
                cache.reusePalette(gpu, null, field, grid);
            } else {
                cache.prepare(gpu, maps.layout(), maps.color(), maps.data(), null, null, field, null, grid);
            }
        }

        boolean install(VulkanScene.Revision revision, boolean wireframe, boolean offsets, UnitDisplayMode gameplay,
              Frames frames) throws IOException {
            // A retained revision shares unchanged textures and mesh pages across edits and combat impacts.
            boolean retain = revision != null && revision.retained();
            var installed = retain ? assets.palette : VulkanScene.Palettes.EMPTY;
            if (revision != null && !installed.supports(revision)) {
                throw new IllegalStateException("Prepared terrain belongs to a different material palette");
            }
            // Only publish the next palette once all of its uploads have succeeded.
            assets.palette = VulkanScene.Palettes.EMPTY;
            if (!retain) {
                assets.textures.close();
                assets.geometry.close();
            }
            if (!retain || revision.ice() == null) { assets.iceTextures.close(); }
            if (!retain || revision.magma() == null) { assets.lavaTextures.close(); }
            boolean refractive = revision != null && revision.water() != null && revision.water().hasField();
            var sceneTarget = filters.fsr().scene(target);
            boolean frozen = revision != null && revision.ice() != null
                  && revision.ice().firstSheet() < revision.opaqueDraws();
            var lava = revision == null ? null : revision.magma();
            boolean heat = lava != null && lava.field() != null;
            assets.waves(refractive, heat);
            weather.molten(gpu, filters.cache(), target, heat);
            if (!refractive && !frozen && !heat) { sceneTarget.releaseSnapshot(); }
            if (revision == null) {
                target.releaseUnusedPipelines();
                filters.shadows().clear();
                assets.releaseSky();
                assets.artwork.clear();
                combat.clearTerrain();
                damage.reset();
                return frames.run(empty());
            }
            var scene = revision.picking().scene();
            filters.shadows().install(gpu);
            var shadow = filters.shadows().wide;
            var waves = assets.lava;
            var cache = assets.cache;
            boolean dynamic = gameplay != null || scene.units().stream().anyMatch(VulkanUnits::drawable);
            boolean drawTokens = dynamic || scene.markers().stream().anyMatch(marker -> GpuMarkers.hasCoin(marker.kind()));
            boolean effects = combat.install(gpu, cache.handle(), target, weather.volumes, revision,
                  dynamic || revision.falls().present());
            var vertex = shader("mesh.vert");
            boolean crystals = revision.textures().crystals();
            var modelVertex = crystals ? shader("crystal.vert") : vertex;
            var fragment = shader(crystals ? "crystal.frag" : "mesh.frag");
            int foliageRange = revision.treeSurfaceTable() ? FOLIAGE : PLAIN_FOLIAGE;
            // Trees follow all solid models. Use the same shading path for their translucent edges
            // unless the edge pass also contains an earlier cutout such as a building decoration.
            int firstFade = revision.fading().nextSetBit(0);
            int edgeRange = firstFade >= revision.trees().firstDraw() ? foliageRange : 0;
            boolean crust = revision.hasCrust();
            boolean hasBuildings = revision.modelRanges().length != 0 && revision.picking().structures().stream()
                  .anyMatch(group -> "building".equals(group.receiver()));
            float anisotropy = revision.picking().settings().switches().get(BoardSwitch.TERRAIN_ANISOTROPY);
            var sky = assets.horizon(revision);
            if (retain) {
                var pixels = revision.textures();
                var roads = revision.masks();
                if (pixels.resident()) {
                    assets.textures.reusePalette(gpu, roads, revision.water(), revision.cover());
                } else if (pixels.insertion >= 0) {
                    assets.textures.insertPalette(gpu, pixels.layout(), pixels.insertion, pixels.albedo(),
                          pixels.finish(), roads, revision.water(), revision.cover());
                } else {
                    assets.textures.prepare(gpu, pixels.layout(), pixels.albedo(), pixels.finish(), pixels.metal(),
                          roads, revision.water(), pixels.atlas(), revision.cover());
                }
                if (lava != null) { prepareSurface(assets.lavaTextures, lava.maps(), lava.field(), null); }
                if (revision.ice() != null) {
                    prepareSurface(assets.iceTextures, revision.ice().maps(), null, revision.ice().grid());
                }
                assets.geometry.prepare(revision.batch().geometry(), revision.flags() != null);
            }
            try (var ignored = TerrainSettings.use(revision.picking().settings());
                  var visibility = new VulkanInstancePass(gpu.handle(), cache.handle(),
                        3 + revision.batch().wire().pages() + (dynamic ? VulkanMaterials.EXTRA_UNIT_PAGES : 0),
                        shader("compact"), shader("cull"));
                  var wake = refractive && dynamic ? new VulkanWake(gpu, cache.handle(), revision, assets.wake) : null;
                  var units = new VulkanUnits(revision.picking(), ui.unitDisplayMode(), assets.models,
                        assets.artwork, window != null);
                  var volcanic = lava == null ? null : new VulkanMaterials(gpu, lava.maps().layout(), shadow, sky,
                        anisotropy, retain ? assets.lavaTextures : null, lava.field(), null,
                        VulkanMaterials.Terrain.NONE);
                  var materials = materials(gpu, shadow, revision, units.artwork(), dynamic, anisotropy,
                        crust ? volcanic : null, assets.ocean, sky, retain ? assets.textures : null)
                              .retainPipelines(retain ? target : null);
                  var ice = revision.ice() == null ? null : new VulkanIcePass(gpu, cache.handle(), sceneTarget,
                        revision, shadow, anisotropy, sky, retain ? assets.iceTextures : null);
                  var magma = waves == null ? null : VulkanMeshPass.coverage(gpu, cache.handle(), target.renderPass(),
                        volcanic, shader("magma.vert"), shader("magma.frag"), waves.layout());
                  var shimmer = heat ? new VulkanAirPass(gpu, cache.handle(), sceneTarget, null, weather.volumes,
                        lava.heat().plumes.toArray(), shader("lava-heat.vert"), shader("lava-heat.frag")) : null;
                  var mesh = new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                        modelVertex, fragment, false);
                  var models = revision.modelRanges().length == 0 ? null
                        : VulkanMeshPass.specialized(gpu, cache.handle(), target.renderPass(), materials,
                              modelVertex, fragment, MODELS);
                  var occluders = hasBuildings ? VulkanMeshPass.occluders(gpu, cache.handle(), target.renderPass(),
                        materials, shader("depth-mesh.vert"), shader("depth-mesh.frag")) : null;
                  var foliage = revision.trees().firstDraw() == revision.meshDraws() ? null
                        : VulkanMeshPass.specialized(gpu, cache.handle(), target.renderPass(), materials,
                              modelVertex, fragment, foliageRange);
                  var roads = revision.firstRoad() < revision.afterRoad() ? VulkanMeshPass.coverage(gpu,
                        cache.handle(), target.renderPass(), materials, vertex, shader("road.frag"), 0) : null;
                  var depth = new VulkanMeshPass(gpu, cache.handle(), shadow.renderPass(), materials,
                        shader("shadow.vert"), shader("shadow.frag"), true);
                  var impostors = revision.firstMagma() == revision.meshDraws() ? null
                        : new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                              shader("impostor.vert"), shader("impostor.frag"), false);
                  var water = refractive ? VulkanMeshPass.coverage(gpu, cache.handle(), target.renderPass(),
                        materials, shader("water.vert"), shader("water.frag"), sceneTarget.snapshotLayout()) : null;
                  var spray = revision.spray() == null ? null : new VulkanAirPass(gpu, cache.handle(), target,
                        materials, weather.volumes, revision.spray().launches(), shader("spray.vert"), shader("spray.frag"));
                  var fringe = firstFade < 0 ? null : VulkanMeshPass.fringe(gpu, cache.handle(),
                        target, materials, shader("fade.vert"), shader("fade.frag"), edgeRange);
                  var glass = revision.translucentDraws() == 0 ? null : VulkanMeshPass.translucent(gpu, cache.handle(),
                        target, materials, vertex, shader("glass.frag"));
                  var edges = !wireframe && !dynamic ? null : VulkanMeshPass.wireframe(gpu, cache.handle(),
                        target.renderPass(), materials, shader("eid.vert"), shader("eid.frag"), visibility.vertexLayout());
                  var paneEdges = edges == null || revision.translucentDraws() == revision.paintDraws() ? null
                        : VulkanMeshPass.wireframe(gpu, cache.handle(), target.renderPass(), materials,
                              shader("eid.vert"), shader("eid.frag"), visibility.vertexLayout(), VK_TRUE);
                  var tokens = !drawTokens ? null : VulkanMeshPass.units(gpu, cache.handle(), target.renderPass(),
                        materials, shader("unit.vert"), shader("unit.frag"));
                  var unitDepth = !dynamic ? null : VulkanMeshPass.units(gpu, cache.handle(), shadow.renderPass(),
                        materials, shader("unit-shadow.vert"), null);
                  var ghost = !dynamic ? null : VulkanMeshPass.overlay(gpu, cache.handle(), target, materials,
                        shader("ghost.vert"), shader("ghost.frag"));
                  var outlines = dynamic ? new VulkanUnitVisibility(gpu, cache.handle(), materials, camera) : null;
                  var cover = !crust && revision.cover().parameters().length == 0 && revision.reeds().empty() ? null
                        : new VulkanCover(gpu, cache.handle(), target.renderPass(), materials, revision, offsets);
                  var board = VulkanBoardRenderer.install(gpu, commands, camera, revision,
                        new VulkanBoardRenderer.Passes(
                              new VulkanBoardRenderer.Terrain(visibility, mesh, roads, cover, models, foliage,
                                    impostors, fringe, occluders),
                              new VulkanBoardRenderer.Liquids(volcanic, magma, shimmer, waves, ice, water, spray),
                              glass, edges, paneEdges, new VulkanBoardRenderer.Actors(units, tokens, ghost, unitDepth),
                              shadow, depth, background, filters, weather, effects ? combat : null, damage),
                        offsets, retain ? assets.geometry : null)) {
                board.prepareOcclusion();
                if (dynamic) { units.casualtyPass(gpu, cache.handle(), target, materials); }
                target.releaseUnusedPipelines();
                if (retain) {
                    assets.textures.commit();
                    if (ice != null) { assets.iceTextures.commit(); }
                    if (volcanic != null) { assets.lavaTextures.commit(); }
                    assets.geometry.commit();
                    // A live game owns these arrays exclusively. Map views can fork a print during a load.
                    assets.palette = new VulkanScene.Palettes(revision,
                          gameplay == null ? 0 : assets.textures.paletteCapacity());
                }
                units.outlines = outlines;
                units.wake = wake;
                // Drop the CPU mesh, masks and direct mip buffers before the event loop. The renderer retains picking.
                var picking = revision.picking();
                lava = null;
                revision = null;
                LOGGER.debug("{}, {} upload bytes, {} staging bytes", gpu.name(),
                      board.uploadBytes(), board.stagingBytes());
                var previousPicker = camera.terrainHit;
                var previousCollision = camera.flightCollision;
                camera.terrainHit = picking::hit;
                camera.flightCollision = (eye, movement) -> BoardCameraCollision.move(scene, picking.surfaces()::get,
                      eye, movement, camera.collisionRadius());
                // Retire every submission even after a failed present. Keep the original failure if a wait also fails.
                try (Closeable detach = damage::detach;
                      Closeable finish = commands::await;
                      Closeable retire = chain == null ? null : chain::await) {
                    camera.terrainChanged(scene);
                    return frames.run(new VulkanBoardSession(gpu, commands, target, board, units,
                          window, chain, input, ui, filters, assets, printer));
                } finally {
                    camera.terrainHit = previousPicker;
                    camera.flightCollision = previousCollision;
                }
            }
        }
    }

    private static VulkanMaterials materials(VulkanDevice gpu, VulkanShadow shadow, VulkanScene.Revision revision,
          VulkanMaterials.Artwork artwork, boolean dynamic, float anisotropy, VulkanMaterials detail,
          VulkanWaveField ocean, VulkanMaterials.Sky sky, VulkanMaterials.TextureCache cache) {
        var textures = revision.textures();
        var terrain = new VulkanMaterials.Terrain(revision.masks(), textures.atlas(), artwork, dynamic, detail, ocean,
              textures.surfaceData());
        return new VulkanMaterials(gpu, textures.layout(), shadow, sky, anisotropy, cache, revision.water(),
              revision.cover(), terrain);
    }

    void display(BoardDisplaySettings display) throws IOException {
        resolution(display.resolution());
        board.antiAliasing(display.antiAliasing());
        board.normalMaps(display.normalMaps());
        board.depthCues(display.depthCues());
        board.vignette(display.vignette());
    }

    /** Change only the installed unit pass. Keep the terrain, camera, pipeline cache and playback. */
    void display(UnitDisplayMode mode) {
        if (!units.display(mode)) {
            var status = units.status();
            replaceUnits(units.scene());
            units.status(status);
        }
    }

    void replaceUnits(BoardScene scene) {
        if (chain != null) { chain.await(); }
        commands.await();
        units.replace(gpu, commands, scene);
    }

    VulkanTarget sceneTarget() { return filters.fsr().scene(target); }

    /** Render the board at the requested size. Keep the camera, picking, overlays and HUD in window pixels. */
    void resolution(float fraction) throws IOException {
        var fsr = filters.fsr();
        int width = GpuAtmosphere.scaled(target.width(), fraction);
        int height = GpuAtmosphere.scaled(target.height(), fraction);
        if (fsr.matches(target, width, height)) { return; }
        if (!fsr.ready()) {
            fsr.prepare(target, shader("fov.vert"), shader("fsr-easu.frag"),
                  shader(target.hasIds() ? "fsr-rcas-ids.frag" : "fsr-rcas.frag"));
        }
        if (chain != null) { chain.await(); }
        commands.await();
        filters.shadows().releaseTargets();
        filters.smaa().releaseTargets();
        if (sceneTarget() == target) { target.releaseSnapshot(); }
        fsr.resize(target, width, height);
    }

    boolean poll() {
        boolean open = window.poll(target, chain);
        input.drainEvents();
        return open;
    }

    float update(float preference) { return update(preference, 1); }

    float update(float preference, double animationRate) {
        float elapsed = input.update(window.metrics(), preference, board);
        board.advance(elapsed, animationRate);
        return elapsed;
    }

    @Override
    public void accept(VkCommandBuffer cmd, VulkanTarget image) {
        if (board == null) {
            image.begin(cmd, .045f, .065f, .075f);
            image.end(cmd);
        } else {
            board.accept(cmd, image);
        }
        ui.draw(cmd, this, units == null ? null : units.botPulse());
    }

    boolean present() { return present(null, null); }

    boolean present(BoardSource source, BoardSource.Frame frame) {
        if (!chain.present(target, this)) {
            input.discardClick();
            return false;
        }
        input.pick(window, board, source, frame);
        return true;
    }
}
