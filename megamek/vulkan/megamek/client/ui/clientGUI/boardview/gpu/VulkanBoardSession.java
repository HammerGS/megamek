/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.nio.file.Path;

import org.megamek.render.vulkan.*;

/** Borrowed only during the frame loop. One thread owns the device, frame slots, input and installed revision. */
record VulkanBoardSession(VulkanDevice gpu, VulkanCommands commands, VulkanTarget target, VulkanBoardRenderer board,
      VulkanUnits units, VulkanWindow window, VulkanSwapchain chain, VulkanInput input) {
    @FunctionalInterface
    interface Frames {
        void run(VulkanBoardSession session) throws IOException;
    }

    static void run(String filter, VulkanWindow window, BoardCamera camera, VulkanScene.Revision revision,
          boolean wireframe, boolean offsets, Frames frames) throws IOException {
        var scene = revision.picking().scene();
        int width = (int) camera.camera.viewportWidth, height = (int) camera.camera.viewportHeight;
        var vertex = shader("mesh.vert");
        try (var ignored = TerrainSettings.use(revision.picking().settings());
              var gpu = window == null ? VulkanDevice.open(filter) : window.openDevice(filter);
              var cache = new VulkanPipelineCache(gpu, Path.of("cache"));
              var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, width, height);
              var visibility = new VulkanInstancePass(gpu.handle(), cache.handle(), 3 + revision.batch().wire().pages(),
                    shader("compact"), shader("cull"));
              var units = new VulkanUnits(revision.picking());
              var shadow = new VulkanShadow(gpu, 2048, !units.empty());
              var materials = materials(gpu, shadow, revision, units.artwork());
              var mesh = new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                    vertex, shader("mesh.frag"), false);
              var depth = new VulkanMeshPass(gpu, cache.handle(), shadow.renderPass(), materials,
                    shader("shadow.vert"), shader("shadow.frag"), true);
              var impostors = revision.opaqueDraws() == revision.meshDraws() ? null
                    : new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                          shader("impostor.vert"), shader("impostor.frag"), false);
              var water = revision.water() == null ? null : new VulkanMeshPass(gpu, cache.handle(), target.renderPass(),
                    materials, vertex, shader("water.frag"), false, target.snapshotLayout());
              var edges = !wireframe && units.empty() ? null : VulkanMeshPass.wireframe(gpu, cache.handle(), target.renderPass(),
                    materials, shader("eid.vert"), shader("eid.frag"), visibility.vertexLayout());
              var tokens = units.empty() ? null : VulkanMeshPass.units(gpu, cache.handle(), target.renderPass(),
                    materials, shader("unit.vert"), shader("unit.frag"));
              var unitDepth = units.empty() ? null : VulkanMeshPass.units(gpu, cache.handle(), shadow.renderPass(),
                    materials, shader("unit-shadow.vert"), null);
              var board = VulkanBoardRenderer.install(gpu, commands, camera, revision, materials, visibility, mesh, shadow,
                    depth, impostors, water, edges, tokens, unitDepth, units, offsets);
              var chain = window == null ? null : new VulkanSwapchain(gpu);
              var input = window == null ? null : new VulkanInput(window.handle(), scene, camera,
                    (x, y) -> pick(window, board, x, y))) {
            // Drop the CPU mesh, masks and direct mip buffers before the event loop. The renderer retains picking.
            var picking = revision.picking();
            revision = null;
            System.out.printf("%s, %d upload bytes, %d staging bytes, pipeline cache loaded %s saved %s%n", gpu.name(),
                  board.uploadBytes(), board.stagingBytes(), cache.loaded(), cache.save());
            var previousPicker = camera.terrainHit;
            var previousCollision = camera.flightCollision;
            camera.terrainHit = picking::hit;
            camera.flightCollision = (eye, movement) -> BoardCameraCollision.move(scene, picking.surfaces()::get,
                  eye, movement, camera.collisionRadius());
            try {
                camera.constrainFlight();
                frames.run(new VulkanBoardSession(gpu, commands, target, board, units, window, chain, input));
            } finally {
                camera.terrainHit = previousPicker;
                camera.flightCollision = previousCollision;
            }
        }
    }

    private static VulkanMaterials materials(VulkanDevice gpu, VulkanShadow shadow, VulkanScene.Revision revision,
          VulkanMaterials.Artwork artwork) {
        var masks = revision.masks();
        return new VulkanMaterials(gpu, VulkanTextures.SIZE, VulkanTextures.LEVELS, revision.textures().layers(), shadow,
              masks == null ? 0 : masks.width(), masks == null ? 0 : masks.height(), masks == null ? 0 : masks.layers(),
              revision.water(), revision.textures().atlas(), artwork);
    }

    private static void pick(VulkanWindow window, VulkanBoardRenderer board, int x, int y) {
        var unit = board.pickUnit(x, y, window.width(), window.height());
        if (unit != null) {
            window.title("MegaMek - " + unit.name());
            return;
        }
        var hit = board.pick(x, y, window.width(), window.height());
        window.title(hit == null ? "MegaMek" : "MegaMek - " + hit.coords().getBoardNum());
    }

    boolean poll() { return window.poll(target, chain); }

    float update() {
        float elapsed = input.update(target.width(), target.height(), board);
        board.advance(elapsed);
        return elapsed;
    }

    boolean present() { return chain.present(target, board); }
}
