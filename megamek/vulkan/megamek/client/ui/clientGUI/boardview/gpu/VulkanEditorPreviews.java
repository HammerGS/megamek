/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.lwjgl.vulkan.VK11.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import com.badlogic.gdx.math.Vector3;
import megamek.common.Configuration;
import megamek.common.board.BoardFlag;
import megamek.common.board.RailRoute;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** One offscreen worker shares the board device and driver cache. Fence waits stay off the UI thread. */
final class VulkanEditorPreviews implements GpuEditorPreviews {
    private final VulkanDevice gpu;
    private final VulkanPipelineCache cache;
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(work -> {
        var thread = new Thread(work, "Vulkan editor previews");
        thread.setDaemon(true);
        return thread;
    });
    private VulkanCommands commands;
    private VulkanTarget target;
    private VulkanShadow shadow;
    private VulkanSkyVisibility sky;
    private VulkanInstancePass visibility;
    private VulkanMaterials materials;
    private VulkanMeshPass mesh, depth;
    private int layers, metals;
    private boolean crystals;
    private float[] surfaces;

    VulkanEditorPreviews(VulkanDevice gpu, VulkanPipelineCache cache) {
        this.gpu = gpu;
        this.cache = cache;
    }

    /** Draw the shipped editor palette on the same offscreen worker used for missing live cards. */
    public static void main(String[] args) throws Exception {
        String data = System.getProperty("megamek.vulkan.data");
        if (data != null) { Configuration.setDataDir(new File(data)); }
        String device = System.getProperty(GpuGraphicsCard.VULKAN_DEVICE, "");
        try (var gpu = VulkanDevice.open(device); var cache = new VulkanPipelineCache(gpu, Path.of("cache"))) {
            var previews = new VulkanEditorPreviews(gpu, cache);
            try {
                GpuEditorThumbnail.bake(previews, args.length == 0 ? GpuEditorThumbnail.shipped() : new File(args[0]));
            } finally { previews.dispose(); }
        }
    }

    @Override
    public void cache(String id, byte[] rgba, int width, int height) {
        worker.execute(GpuEditorThumbnail.save(id, rgba, width, height));
    }

    @Override public void reload() {
        // Finish an in-flight draw before replacing its shader pipelines on their owning thread.
        worker.execute(() -> {
            releaseMaterials();
            if (visibility != null) { visibility.close(); visibility = null; }
        });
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
            return model(model, textures, top);
        });
    }

    /** The flag's flat preview uses the same two-sided cloth as the installed, animated model. */
    static RigidGlb.Data flag() {
        var source = GpuFlag.data();
        var mesh = source.meshes.first();
        var cloth = mesh.vertices;
        mesh.vertices = new float[cloth.length / 8 * RigidGlb.STRIDE];
        mesh.attributes = RigidGlb.attributes();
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
        prepare(textures, width, height);
        try (var uploads = new VulkanUploads(gpu, commands, data.uploadBytes(gpu) + materials.uploadBytes())) {
            materials.parameters(new float[0], BoardGeometry.width(), BoardGeometry.level(),
                  VulkanCamera.illumination(light, BoardAtmosphere.DEFAULTS), BoardRelief.metres(1), -1, null);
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

    /** One finished card at a time. Reuse the attachment set and at most one model texture allocation. */
    private void prepare(VulkanTextures textures, int width, int height) throws IOException {
        if (commands == null) { commands = new VulkanCommands(gpu); }
        if (target == null) { target = new VulkanTarget(gpu, width, height, VulkanTarget.Mode.DISPLAY); }
        if (shadow == null) { shadow = new VulkanShadow(gpu, 512); }
        if (sky == null) { sky = new VulkanSkyVisibility(gpu); }
        if (visibility == null) {
            visibility = new VulkanInstancePass(gpu.handle(), cache.handle(), 1, shader("compact"), shader("cull"));
        }
        // Equal layer counts can still refer to different paint and emission records.
        var parameters = textures.surfaceData();
        if (materials == null || layers != textures.layers() || metals != textures.metalLayers()
              || crystals != textures.crystals() || !Arrays.equals(surfaces, parameters)) {
            releaseMaterials();
            crystals = textures.crystals();
            layers = textures.layers();
            metals = textures.metalLayers();
            surfaces = parameters;
            materials = new VulkanMaterials(gpu, textures.layout(), shadow, new VulkanMaterials.Sky(sky, new float[8]),
                  surfaces);
        }
        if (mesh == null) {
            // Ruby facets share the board's optical path. Keep cutout coverage in the card's PNG alpha.
            String stage = crystals ? "crystal" : "mesh";
            mesh = VulkanMeshPass.specialized(gpu, cache.handle(), target.renderPass(), materials,
                  shader(stage + ".vert"), shader(stage + ".frag"), VK_FALSE, VK_TRUE);
        }
        if (depth == null) {
            depth = new VulkanMeshPass(gpu, cache.handle(), shadow.renderPass(), materials,
                  shader("shadow.vert"), shader("shadow.frag"), true);
        }
    }

    private void releaseMaterials() {
        if (depth != null) { depth.close(); depth = null; }
        if (mesh != null) { mesh.close(); mesh = null; }
        if (materials != null) { materials.close(); materials = null; }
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
        worker.close();
        releaseMaterials();
        if (visibility != null) { visibility.close(); }
        if (sky != null) { sky.close(); }
        if (shadow != null) { shadow.close(); }
        if (target != null) { target.close(); }
        if (commands != null) { commands.close(); }
    }
}
