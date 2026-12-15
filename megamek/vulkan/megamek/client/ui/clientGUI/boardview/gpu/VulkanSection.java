/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.*;

import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** The editor's orthographic side camera borrows the installed mesh arena, textures and shadow map. */
final class VulkanSection implements GpuHexSection.SideView, AutoCloseable {
    private static final int PAGE = -2, BED = -3;
    private static final int MIP = 2, SIDE = VulkanTextures.SIZE >> MIP;
    private record Layer(ByteBuffer pixels, float repeats) { }

    /** Packed per-hex lists, in draw order. Retain neither vertices nor the indirect command buffers. */
    static final class Index {
        private final int[] first, entries;
        private final String[] names;
        private final EnumMap<BoardScene.Surface, Layer> layers = new EnumMap<>(BoardScene.Surface.class);

        /** Retain one small mip, never the entire board atlas. The material alpha encodes relief, not opacity. */
        void layer(BoardScene.Surface family, VulkanTextures textures, VulkanModel.Material material, float scale) {
            int bytes = SIDE * SIDE * 4;
            int start = VulkanTextures.offset(MIP, textures.layers(), 4) + bytes * textures.layer(material);
            var pixels = ByteBuffer.allocateDirect(bytes);
            pixels.put(textures.albedo().slice(start, bytes)).flip();
            for (int i = 3; i < bytes; i += 4) { pixels.put(i, (byte) 255); }
            layers.put(family, new Layer(pixels, scale * BoardGeometry.level()));
        }

        Index(BoardScene scene, VulkanScene.Batch batch, VulkanTrees trees, int translucent, List<String> names) {
            first = new int[1 + scene.width() * scene.height()];
            this.names = names.toArray(String[]::new);
            var data = new IntArray();
            data.add(0);
            int near = VulkanLod.NEAR | VulkanLod.authored(VulkanLod.NEAR) | VulkanLod.FINE_STONES | VulkanLod.SHRUBS;
            for (int job = batch.jobs().length / JOB_WORDS - 1; job >= 0; job--) {
                int draw = job;
                if (job >= trees.firstCaster()) {
                    // Camera foliage runs are compacted and can be empty. Light runs contain every planted tree.
                    draw = trees.nearDraw(job);
                } else if (job < translucent) {
                    int mask = batch.jobs()[job * JOB_WORDS + 3];
                    if (mask != 0 && (mask & near) == 0) { continue; }
                }
                int offset = draw * COMMAND_WORDS;
                int start = batch.jobs()[job * JOB_WORDS];
                int count = batch.jobs()[job * JOB_WORDS + 2];
                for (int i = start + count - 1; i >= start; i--) {
                    int record = i * INSTANCE_FLOATS;
                    int hex = (int) batch.instances()[record + 13];
                    int object = (int) batch.instances()[record + 8];
                    batch.instances()[record + 8] = 0;
                    int head = data.size;
                    data.add(first[hex], draw, i, object);
                    data.add(batch.commands()[offset + 2], batch.commands()[offset], batch.commands()[offset + 3]);
                    first[hex] = head;
                }
            }
            entries = data.shrink();
        }
    }

    private final VulkanDevice gpu;
    private final VulkanBoardRenderer board;
    // A command slot has retired before its attachments may be resized.
    private final IdentityHashMap<VkCommandBuffer, VulkanTarget> targets = new IdentityHashMap<>();
    private final float[] view = new float[32];
    private Layer layer, uploaded;
    private String isolate;
    private int width, height, head;
    private BoardAtmosphere.Settings lighting;

    VulkanSection(VulkanDevice gpu, VulkanBoardRenderer board) {
        this.gpu = gpu;
        this.board = board;
    }

    @Override public com.badlogic.gdx.math.collision.BoundingBox roof(Coords at) { return board.roofBounds(at); }

    @Override
    public GpuTerrain.EditorSectionHit hit(Coords at, com.badlogic.gdx.math.collision.Ray ray, String isolate) {
        var picking = board.picking();
        return picking.objects().sectionHit(picking, at, ray, isolate);
    }

    @Override
    public void draw(Batch batch, OrthographicCamera camera, Coords at, String isolate, boolean changed,
          float left, float bottom, float width, float height) {
        var hud = (VulkanHudBatch) batch;
        if (changed || lighting != board.atmosphere()) {
            this.width = (int) width;
            this.height = (int) height;
            this.isolate = isolate;
            lighting = board.atmosphere();
            var index = board.picking().objects().section;
            head = index.first[VulkanScene.id(board.scene(), at)];
            layer = index.layers.get(board.scene().tile(at).surface());
            VulkanCamera.project(camera, false, view);
            hud.section = this;
        }
        hud.view(PAGE, left, bottom, width, height);
    }

    /** One continuous cut with the local rock's scale. A darker base keeps the ruler legible. */
    @Override
    public boolean bed(Batch batch, List<Vector2> cut, float left, float bottom, float margin, float pixelsPerLevel,
          float alpha) {
        if (layer == null) { return false; }
        var hud = (VulkanHudBatch) batch;
        float scale = layer.repeats() / pixelsPerLevel;
        float low = Color.toFloatBits(.32f, .34f, .36f, alpha);
        float high = Color.toFloatBits(.79f, .8f, .81f, alpha);
        for (int i = 1; i < cut.size(); i++) {
            var a = cut.get(i - 1);
            var b = cut.get(i);
            hud.strip(BED, left, bottom, a, b, margin, scale, low, high);
        }
        return true;
    }

    void capture(VkCommandBuffer cmd, VulkanSprites sprites) {
        if (layer != null && uploaded != layer) {
            sprites.upload(BED, SIDE, SIDE, VulkanSprites.Format.RGBA8, layer.pixels(), 7, true, true, true, 1);
            uploaded = layer;
        }
        var target = targets.computeIfAbsent(cmd,
              key -> new VulkanTarget(gpu, width, height, VulkanTarget.Mode.DISPLAY));
        target.resize(width, height);
        board.renderSection(cmd, target, this, view);
        sprites.capture(cmd, PAGE, target);
    }

    boolean has(int first, int end) {
        int[] words = board.picking().objects().section.entries;
        for (int i = head; i != 0; i = words[i]) {
            if (words[i + 1] >= first && words[i + 1] < end) { return true; }
        }
        return false;
    }

    /** Filter a handful of local ranges. This never changes the main camera's culling or LOD state. */
    void draw(VkCommandBuffer cmd, VulkanIndexedBatch batch, int first, int end) {
        var index = board.picking().objects().section;
        int[] words = index.entries;
        for (int i = head; i != 0; i = words[i]) {
            int draw = words[i + 1];
            if (draw < first || draw >= end) { continue; }
            int object = words[i + 3];
            if (!isolate.isEmpty() && (object == 0 || !isolate.equals(index.names[object - 1]))) { continue; }
            batch.drawSource(cmd, words[i + 4], words[i + 5], words[i + 2], words[i + 6]);
        }
    }

    @Override public void close() {
        targets.values().forEach(VulkanTarget::close);
        targets.clear();
    }
}
