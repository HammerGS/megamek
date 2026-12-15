/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BiConsumer;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** One render thread keeps the device, window and frame slots through any number of scene installations. */
record VulkanBoardSession(VulkanDevice gpu, VulkanCommands commands, VulkanTarget target, VulkanBoardRenderer board,
      VulkanUnits units, VulkanWindow window, VulkanSwapchain chain, VulkanInput input, VulkanBoardUi ui, Filters filters)
      implements BiConsumer<VkCommandBuffer, VulkanTarget> {
    record Filters(VulkanSmaa smaa, VulkanFsr fsr, long cache) { }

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
        int width = (int) camera.camera.viewportWidth, height = (int) camera.camera.viewportHeight;
        try (var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, width, height, mode);
              var background = new VulkanBackdrop(gpu, cache.handle(), target);
              var smaa = new VulkanSmaa(gpu, cache.handle());
              var fsr = new VulkanFsr(gpu, cache.handle());
              var volumes = new VulkanVolumes(gpu, cache.handle(), target,
                    shader("ground-weather.vert"), shader("ground-weather.frag"), shader("depth-focus"));
              var clouds = new VulkanCloudField(gpu, cache.handle(), volumes, shader("cloud-field"), BoardClouds.SIZE);
              var horizons = new Horizons();
              var textures = new VulkanMaterials.TextureCache();
              var iceTextures = new VulkanMaterials.TextureCache();
              var geometry = new VulkanGeometry.Cache();
              var precipitation = new VulkanPrecipitation(gpu, cache.handle(), target);
              var combat = new VulkanCombat();
              var damage = new VulkanDamage(gpu);
              var ui = new VulkanBoardUi(gpu, cache, target, window, camera, gameplay);
              var chain = window == null ? null : new VulkanSwapchain(gpu);
              var input = window == null ? null : new VulkanInput(window, camera)) {
            if (chain != null) { chain.vsync(GpuBoardWindow.DEFAULT_VSYNC); }
            var host = new Host(gpu, cache, commands, target, window, chain, input, camera, ui, background,
                  new Filters(smaa, fsr, cache.handle()), new VulkanWeather(volumes, clouds, precipitation), combat,
                  damage, horizons, textures, iceTextures, geometry);
            var empty = host.empty();
            while (host.install(prepare.load(empty), wireframe, offsets, gameplay, frames)) {
                ui.clear();
                if (input != null) { input.retireBoard(); }
            }
        }
    }

    /** Keep one board's horizon across revisions with unchanged relief, including changes to weather or units. */
    private static final class Horizons implements AutoCloseable {
        private long signature;
        private VulkanMaterials.Sky sky;

        VulkanMaterials.Sky install(VulkanDevice gpu, long cache, VulkanScene.Revision revision) throws IOException {
            try (var ignored = TerrainSettings.use(revision.picking().settings())) {
                return install(gpu, cache, revision.sky(), revision.picking().scene());
            }
        }

        private VulkanMaterials.Sky install(VulkanDevice gpu, long cache, BoardSkyVisibility.Field field,
              BoardScene scene) throws IOException {
            long key = field == null ? 0 : BoardSkyVisibility.signature(scene);
            if (sky != null && key == signature) { return sky; }
            // Previous commands have retired. Release the old image before allocating another large board.
            close();
            signature = key;
            if (field == null) {
                sky = new VulkanMaterials.Sky(new VulkanSkyVisibility(gpu), new float[8]);
            } else {
                float cell = field.cell(), layer = field.layer();
                float[] mapping = { field.x() - .5f * cell, field.y() - .5f * cell, field.z() - .5f * layer,
                      BoardSkyVisibility.STRENGTH, 1 / (field.width() * cell), 1 / (field.height() * cell),
                      1 / (field.layers() * layer), cell };
                var volume = new VulkanSkyVisibility(gpu, cache, shader("sky-volume"), field.width(), field.height(),
                      field.layers(), field.z(), layer, field.heights(), field.floors(), field.rays());
                sky = new VulkanMaterials.Sky(volume, mapping);
            }
            return sky;
        }

        @Override
        public void close() {
            if (sky != null) { sky.volume().close(); }
            sky = null;
        }
    }

    private record Host(VulkanDevice gpu, VulkanPipelineCache cache, VulkanCommands commands, VulkanTarget target,
          VulkanWindow window, VulkanSwapchain chain, VulkanInput input, BoardCamera camera, VulkanBoardUi ui,
          VulkanBackdrop background, Filters filters, VulkanWeather weather, VulkanCombat combat, VulkanDamage damage,
          Horizons horizons, VulkanMaterials.TextureCache textures, VulkanMaterials.TextureCache iceTextures,
          VulkanGeometry.Cache geometry) {
        VulkanBoardSession empty() {
            return new VulkanBoardSession(gpu, commands, target, null, null, window, chain, input, ui, filters);
        }

        boolean install(VulkanScene.Revision revision, boolean wireframe, boolean offsets, UnitDisplayMode gameplay,
              Frames frames) throws IOException {
            // Prior submissions retired in the previous install's finally block. Keep the copies across wet reloads.
            if (revision == null || !revision.editing()) {
                textures.close();
                geometry.close();
            }
            if (revision == null || !revision.editing() || revision.ice() == null) { iceTextures.close(); }
            boolean refractive = revision != null && revision.water() != null && revision.water().hasField();
            var sceneTarget = filters.fsr().scene(target);
            boolean frozen = revision != null && revision.ice() != null
                  && revision.ice().firstSheet() < revision.opaqueDraws();
            var lava = revision == null ? null : revision.magma();
            boolean heat = lava != null && !lava.heat().plumes.isEmpty();
            if (!refractive && !frozen && !heat) { sceneTarget.releaseSnapshot(); }
            if (revision == null) {
                horizons.close();
                combat.clearTerrain();
                damage.reset();
                return frames.run(empty());
            }
            var scene = revision.picking().scene();
            boolean dynamic = gameplay != null || scene.units().stream().anyMatch(VulkanUnits::drawable);
            boolean drawTokens = dynamic || scene.markers().stream().anyMatch(marker -> GpuMarkers.hasCoin(marker.kind()));
            boolean effects = combat.install(gpu, cache.handle(), target, weather.volumes, revision, dynamic);
            var vertex = shader("mesh.vert");
            boolean crystals = revision.textures().crystals();
            var modelVertex = crystals ? shader("crystal.vert") : vertex;
            var fragment = shader(crystals ? "crystal.frag" : "mesh.frag");
            boolean crust = revision.hasCrust();
            float anisotropy = revision.picking().settings().switches().get(BoardSwitch.TERRAIN_ANISOTROPY);
            var sky = horizons.install(gpu, cache.handle(), revision);
            if (revision.editing()) {
                var pixels = revision.textures();
                textures.prepare(gpu, pixels.albedo(), pixels.finish(), pixels.metal(), pixels.atlas(), revision.water());
            }
            try (var ignored = TerrainSettings.use(revision.picking().settings());
                  var visibility = new VulkanInstancePass(gpu.handle(), cache.handle(), 3 + revision.batch().wire().pages(),
                        shader("compact"), shader("cull"));
                  var wake = refractive && dynamic ? new VulkanWake(gpu, cache.handle(), revision) : null;
                  var units = new VulkanUnits(revision.picking(), ui.unitDisplayMode());
                  var shadow = new VulkanShadow(gpu, 2048, dynamic || revision.flags() != null || revision.trees().sways());
                  var volcanic = lava == null ? null : new VulkanMaterials(gpu, lava.size(), lava.levels(),
                        lava.layers(), 3 * lava.layers(), 0, shadow, 0, 0, 0, lava.field(), null, null, false, null,
                        anisotropy, null, null, sky, null);
                  var ocean = refractive ? new VulkanWaveField(gpu, cache.handle(), shader("ocean-seed"),
                        shader("ocean-fft"), shader("ocean-finish"), GpuOcean.SIZE, GpuOcean.deviates()) : null;
                  var materials = materials(gpu, shadow, revision, units.artwork(), dynamic, anisotropy,
                        crust ? volcanic : null, ocean, sky, revision.editing() ? textures : null);
                  var waves = lava == null || lava.field() == null ? null
                        : new VulkanWaveField(gpu, cache.handle(), shader("lava-fft"), GpuOcean.SIZE, GpuOcean.lavaSpectrum());
                  var ice = revision.ice() == null ? null : new VulkanIcePass(gpu, cache.handle(), sceneTarget,
                        revision, shadow, anisotropy, sky, revision.editing() ? iceTextures : null);
                  var magma = waves == null ? null : VulkanMeshPass.coverage(gpu, cache.handle(), target.renderPass(),
                        volcanic, shader("magma.vert"), shader("magma.frag"), waves.layout());
                  var shimmer = heat ? new VulkanAirPass(gpu, cache.handle(), sceneTarget, null, weather.volumes,
                        lava.heat().plumes.toArray(), shader("lava-heat.vert"), shader("lava-heat.frag")) : null;
                  var mesh = new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                        modelVertex, fragment, false);
                  var foliage = revision.trees().firstDraw() == revision.meshDraws() ? null
                        : VulkanMeshPass.specialized(gpu, cache.handle(), target.renderPass(), materials, modelVertex, fragment, 1);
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
                  var fringe = revision.fading().isEmpty() ? null : VulkanMeshPass.fringe(gpu, cache.handle(),
                        target, materials, shader("fade.vert"), shader("fade.frag"));
                  var glass = revision.translucentDraws() == 0 ? null : VulkanMeshPass.translucent(gpu, cache.handle(),
                        target, materials, vertex, shader("glass.frag"));
                  var edges = !wireframe && !dynamic ? null : VulkanMeshPass.wireframe(gpu, cache.handle(),
                        target.renderPass(), materials, shader("eid.vert"), shader("eid.frag"), visibility.vertexLayout());
                  var tokens = !drawTokens ? null : VulkanMeshPass.units(gpu, cache.handle(), target.renderPass(),
                        materials, shader("unit.vert"), shader("unit.frag"));
                  var unitDepth = !dynamic ? null : VulkanMeshPass.units(gpu, cache.handle(), shadow.renderPass(),
                        materials, shader("unit-shadow.vert"), null);
                  var ghost = !dynamic ? null : VulkanMeshPass.overlay(gpu, cache.handle(), target, materials,
                        shader("ghost.vert"), shader("ghost.frag"));
                  var outlines = dynamic ? new VulkanUnitVisibility(gpu, cache.handle(), materials, camera) : null;
                  var cover = !crust && revision.cover().parameters().length == 0 && revision.reeds().empty() ? null
                        : new VulkanCover(gpu, cache.handle(), target.renderPass(), materials, revision, offsets);
                  var board = VulkanBoardRenderer.install(gpu, commands, camera, revision, visibility, mesh, roads,
                        foliage, shadow, depth, impostors, volcanic, magma, shimmer, waves, ice, water, spray, fringe, glass,
                        edges, tokens, unitDepth, ghost, units, cover, background, filters, weather,
                        effects ? combat : null, damage, offsets,
                        revision.editing() ? geometry : null)) {
                if (revision.editing()) {
                    textures.commit();
                    if (ice != null) { iceTextures.commit(); }
                    geometry.commit();
                }
                units.outlines = outlines;
                units.wake = wake;
                // Drop the CPU mesh, masks and direct mip buffers before the event loop. The renderer retains picking.
                var picking = revision.picking();
                revision = null;
                System.out.printf("%s, %d upload bytes, %d staging bytes%n", gpu.name(),
                      board.uploadBytes(), board.stagingBytes());
                var previousPicker = camera.terrainHit;
                var previousCollision = camera.flightCollision;
                camera.terrainHit = picking::hit;
                camera.flightCollision = (eye, movement) -> BoardCameraCollision.move(scene, picking.surfaces()::get,
                      eye, movement, camera.collisionRadius());
                try {
                    camera.terrainChanged(scene);
                    return frames.run(new VulkanBoardSession(gpu, commands, target, board, units,
                          window, chain, input, ui, filters));
                } finally {
                    camera.terrainHit = previousPicker;
                    camera.flightCollision = previousCollision;
                    // Even an out-of-date present can have submitted commands referencing this revision.
                    if (chain != null) { chain.await(); }
                    commands.await();
                    damage.detach();
                }
            }
        }
    }

    private static VulkanMaterials materials(VulkanDevice gpu, VulkanShadow shadow, VulkanScene.Revision revision,
          VulkanMaterials.Artwork artwork, boolean dynamic, float anisotropy, VulkanMaterials detail,
          VulkanWaveField ocean, VulkanMaterials.Sky sky, VulkanMaterials.TextureCache cache) {
        var masks = revision.masks();
        var textures = revision.textures();
        return new VulkanMaterials(gpu, textures.size(), textures.levels(), textures.layers(),
              textures.layers(), textures.metalLayers(), shadow, masks == null ? 0 : masks.width(),
              masks == null ? 0 : masks.height(), masks == null ? 0 : masks.layers(),
              revision.water(), revision.textures().atlas(), artwork, dynamic, revision.cover(), anisotropy, detail, ocean,
              sky, textures.surfaceData(), cache);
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
        if (board != null) { board.releaseOcclusionTargets(); }
        filters.smaa().releaseTargets();
        if (sceneTarget() == target) { target.releaseSnapshot(); }
        fsr.resize(target, width, height);
    }

    boolean poll() { return window.poll(target, chain); }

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
        ui.draw(cmd, units == null ? null : units.botPulse());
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
