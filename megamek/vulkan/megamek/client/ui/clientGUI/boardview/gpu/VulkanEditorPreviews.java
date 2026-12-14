/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK11.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.BoardFlag;
import megamek.common.board.RailRoute;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** Lazy, serialized offscreen work. No preview submission or readback blocks the interactive board's queue. */
final class VulkanEditorPreviews implements GpuEditorPreviews {
    private final String device;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(work -> {
        var thread = new Thread(work, "Vulkan editor previews");
        thread.setDaemon(true);
        return thread;
    });
    private VulkanDevice gpu;
    private VulkanPipelineCache cache;

    VulkanEditorPreviews(String device) { this.device = device; }

    private void open() {
        if (gpu == null) { gpu = VulkanDevice.open(device); }
        if (cache == null) { cache = new VulkanPipelineCache(gpu, Path.of("cache")); }
    }

    @Override
    public Future<byte[]> terrain(Supplier<BoardScene> capture, boolean theme) {
        return worker.submit(() -> {
            var scene = capture.get();
            var camera = new BoardCamera();
            camera.resize(GpuEditorTerrainPreviews.WIDTH, GpuEditorTerrainPreviews.HEIGHT);
            GpuEditorTerrainPreviews.frame(camera, scene, theme);
            var load = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS);
            var revision = load.sample(theme);
            open();
            var pixels = new byte[GpuEditorTerrainPreviews.WIDTH * GpuEditorTerrainPreviews.HEIGHT * 4];
            VulkanBoardSession.run(gpu, cache, null, VulkanTarget.Mode.DISPLAY, camera,
                  empty -> revision, false, false, null, view -> {
                      var cmd = view.commands().begin();
                      view.board().accept(cmd, view.target());
                      read(cmd, view.commands(), view.target(), pixels);
                      return false;
                  });
            return pixels;
        });
    }

    @Override
    public Future<byte[]> model(String asset, int sides, int tracks, boolean top) {
        return worker.submit(() -> {
            var route = RailRoute.Kind.of(asset);
            var data = route != null ? VulkanRails.model(BoardRail.flat(route, sides, tracks))
                  : BoardFlag.ASSET.equals(asset) ? flag() : GpuEditorModelPreviews.model(asset);
            if (data == null) { throw new IllegalArgumentException("Empty preview for " + asset); }
            var model = VulkanModel.from(data);
            var textures = VulkanTextures.pack(model);
            open();
            return model(model, textures, top);
        });
    }

    /** The flag's flat preview uses the same two-sided cloth as the installed, animated model. */
    private static RigidGlb.Data flag() {
        var source = GpuFlag.data();
        var mesh = source.meshes.first();
        var cloth = mesh.vertices;
        mesh.vertices = new float[cloth.length / 8 * RigidGlb.STRIDE];
        mesh.attributes = new VertexAttribute[] { VertexAttribute.Position(), VertexAttribute.Normal(),
              VertexAttribute.ColorUnpacked(), VertexAttribute.TexCoords(0) };
        for (int i = 0, j = 0; i < cloth.length; i += 8, j += RigidGlb.STRIDE) {
            System.arraycopy(cloth, i, mesh.vertices, j, 6);
            java.util.Arrays.fill(mesh.vertices, j + 6, j + 10, 1);
            System.arraycopy(cloth, i + 6, mesh.vertices, j + 10, 2);
        }
        var data = new RigidGlb.Data();
        data.id = "flag";
        data.meshes.add(mesh);
        data.nodes.addAll(source.nodes);
        data.materials.addAll(source.materials);
        data.surfaces.put("flag", new RigidGlb.Surface(.95f, 0, null));
        return data;
    }

    private byte[] model(VulkanModel model, VulkanTextures textures, boolean top) throws IOException {
        var camera = GpuEditorModelPreviews.camera(model.box(), top);
        var light = BoardAtmosphere.lighting(BoardAtmosphere.DEFAULTS);
        var view = new VulkanCamera();
        VulkanCamera.project(camera, true, view.camera);
        view.light(model.box().getCenter(new Vector3()), Math.max(2, model.bounds()[3] * 2.1f),
              new Vector3(light.direction()).scl(-1));
        var pose = new float[] { 0, 0, 0, 1, 1, 0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 0 };
        var data = new VulkanScene.Batch(model.pack(textures), model.indices(), pose,
              new int[] { 0, 0, 1, 0 }, new int[] { 0, 1, 0, 0 }, model.bounds(),
              new int[] { model.indices().length, 1, 0, 0, 0 }, null);
        int width = GpuEditorModelPreviews.WIDTH, height = GpuEditorModelPreviews.HEIGHT;
        try (var commands = new VulkanCommands(gpu);
              var target = new VulkanTarget(gpu, width, height, VulkanTarget.Mode.DISPLAY);
              var shadow = new VulkanShadow(gpu, 512);
              var sky = new VulkanSkyVisibility(gpu);
              var materials = new VulkanMaterials(gpu, textures.size(), textures.levels(), textures.layers(),
                    textures.metalLayers(), shadow, new VulkanMaterials.Sky(sky, new float[8]));
              var visibility = new VulkanInstancePass(gpu.handle(), cache.handle(), 1, shader("compact"), shader("cull"));
              var mesh = new VulkanMeshPass(gpu, cache.handle(), target.renderPass(), materials,
                    shader("mesh.vert"), shader("mesh.frag"), false);
              var depth = new VulkanMeshPass(gpu, cache.handle(), shadow.renderPass(), materials,
                    shader("shadow.vert"), shader("shadow.frag"), true);
              var uploads = new VulkanUploads(gpu, commands, data.uploadBytes(gpu) + materials.uploadBytes())) {
            materials.parameters(new float[0], BoardGeometry.width(), BoardGeometry.level(),
                  VulkanCamera.illumination(light, BoardAtmosphere.DEFAULTS));
            var cmd = uploads.begin();
            try (var batch = data.upload(gpu, visibility, uploads, false)) {
                materials.upload(uploads, textures.albedo(), textures.finish(), textures.metal());
                uploads.finish();
                shadow.begin(cmd);
                depth.bind(cmd, shadow.size(), shadow.size(), view.camera);
                batch.drawSource(cmd, 0, model.indices().length, 0, 0);
                shadow.end(cmd);
                target.begin(cmd, .045f, .06f, .065f);
                mesh.bind(cmd, width, height, view.camera);
                batch.drawSource(cmd, 0, model.indices().length, 0, 0);
                target.end(cmd);
                var pixels = new byte[width * height * 4];
                read(cmd, commands, target, pixels);
                return pixels;
            }
        }
    }

    private void read(VkCommandBuffer cmd, VulkanCommands commands, VulkanTarget target, byte[] destination) {
        try (var pixels = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            target.copyTo(cmd, pixels.handle(), 0);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            commands.submit();
            commands.await();
            pixels.mapped().get(0, destination);
        }
    }

    @Override public void dispose() {
        worker.execute(() -> {
            if (cache != null) { cache.close(); }
            if (gpu != null) { gpu.close(); }
        });
        worker.shutdown();
    }
}
