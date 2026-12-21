/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.*;

import java.io.IOException;
import java.nio.ByteBuffer;

import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.toolkit.UiScene;
import megamek.client.ui.toolkit.UiScene.Blend;
import megamek.client.ui.toolkit.UiScene.Depth;
import megamek.client.ui.toolkit.UiScene.Mesh;
import megamek.client.ui.toolkit.UiSignalFeed;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.TextureRegion;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanSprites;
import org.megamek.render.vulkan.VulkanTarget;

/** Exercise the desktop without a window, with real shaders and otherwise solid colours for exact checks. */
final class VulkanSceneCheck {
    private static final int SIZE = 64;

    private VulkanSceneCheck() { }

    static void verify(VulkanDevice gpu) throws IOException {
        try (var target = new VulkanTarget(gpu, SIZE, SIZE, VulkanTarget.Mode.COLOR);
              var sprites = new VulkanSprites(gpu, 0, target);
              var read = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
              var commands = new VulkanCommands(gpu)) {
            var batch = new VulkanHudBatch(sprites);
            var pages = new VulkanHudTextures(sprites);
            try (var scene = new VulkanHudScene(gpu, 0, target, sprites, pages, batch)) {
                UiScene.renderer(scene);
                batch.resize(SIZE, SIZE);
                var program = UiScene.program(GpuMeeplePreview.class, "meeple-base");
                var mesh = new Mesh(3, 3, 1).indices(new short[] { 0, 1, 2, 2, 3, 0 });
                var inset = UiScene.target(32, 32);
                var backdrop = UiScene.snapshot(16, 16);
                try {
                    var identity = new Matrix4();
                    program.uniform("u_view", identity);
                    program.uniform("u_model", identity);
                    program.uniform("u_exposure", 1);
                    program.uniform("u_opacity", 1);
                    program.prepare(mesh, Blend.OPAQUE, Depth.WRITE);
                    for (int frame = 0; frame < 4; frame++) {
                        sprites.clear();
                        pages.beginFrame();
                        scene.begin();
                        var pixels = ByteBuffer.allocate(12).putInt(4, -1).position(4).limit(8);
                        var white = pages.page(1, 1, UiPixels.Format.RGBA, pixels, Texture.Filter.NEAREST, 0, 1, false);
                        pixels.clear(); // A deferred upload must retain the range the caller handed it.
                        if (frame == 0) {
                            inset.begin();
                            mesh.vertices(quad(-1, 1, 0));
                            program.uniform("u_ground", 0, 1, 0);
                            program.draw(mesh, Blend.OPAQUE, Depth.WRITE);
                            inset.end();
                        } else if (frame == 2) {
                            inset.begin();
                            inset.end();
                        }
                        batch.begin();
                        batch.draw(white, 0, 0, SIZE, SIZE);
                        // Preserve the near red half even though the same mesh and uniforms change before submission.
                        mesh.vertices(quad(-1, 0, -.5f));
                        program.uniform("u_ground", 1, 0, 0);
                        program.draw(mesh, Blend.OPAQUE, Depth.WRITE);
                        mesh.vertices(quad(-1, 1, .5f));
                        program.uniform("u_ground", 0, 0, 1);
                        program.draw(mesh, Blend.OPAQUE, Depth.WRITE);
                        backdrop.capture();
                        batch.draw(white, 24, 0, 16, 16);
                        batch.draw(backdrop, 0, 0, 16, 16);
                        batch.draw(inset, 24, 48, 16, 16);
                        batch.end();
                        // Switching a campaign sector can dispose a widget's page before this frame is submitted.
                        white.dispose();
                        pages.upload();
                        var cmd = commands.begin();
                        target.begin(cmd);
                        target.end(cmd);
                        scene.render(cmd, target);
                        pages.endFrame();
                        target.copyTo(cmd, read.handle(), 0);
                        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                        commands.submit();
                        commands.await();
                        ByteBuffer image = read.mapped();
                        expect(image, 8, 32, 1);
                        expect(image, 56, 32, 4);
                        expect(image, 36, 8, frame < 2 ? 2 : 4);
                        expect(image, 32, 56, 7);
                        expect(image, 4, 56, 1);
                        expect(image, 12, 56, 4);
                    }
                    signals(batch, pages, sprites, commands, target, read);
                } finally {
                    commands.await();
                    inset.dispose();
                    backdrop.dispose();
                    mesh.dispose();
                    program.dispose();
                }
            } finally {
                UiScene.renderer(null);
                batch.close();
            }
        }
        System.out.println("Verified retained scenes, depth, sprite order and same-frame disposal");
    }

    /** Two speakers share an atlas. Bright green neighbours must stay outside the picture even at full split. */
    private static void signals(VulkanHudBatch batch, VulkanHudTextures pages, VulkanSprites sprites,
          VulkanCommands commands, VulkanTarget target, VulkanBuffer read) {
        var pixels = ByteBuffer.allocate(34 * SIZE * 4);
        for (int y = 0; y < SIZE; y++) {
            pixels.putInt(0x00ff00ff);
            for (int x = 0; x < 32; x++) {
                pixels.putInt(y >= 18 && y < 22 ? -1 : x < 16 ? 0x404040ff : 0xc0c0c0ff);
            }
            pixels.putInt(0x00ff00ff);
        }
        var page = pages.page(34, SIZE, UiPixels.Format.RGBA, pixels.flip(), Texture.Filter.LINEAR, 0, 1, false);
        var tile = pages.page(1, 1, UiPixels.Format.RGBA, ByteBuffer.allocate(4).putInt(-1).flip(),
              Texture.Filter.NEAREST, 0, 1, false);
        try {
            var art = new TextureRegion(page, 1, 0, 32, SIZE);
            var white = new TextureRegion(tile);
            var rough = new UiSignalFeed.Signal(0, 4, 0, .15f, 0, 0, 1, 1, 0, 1, 1, 0);
            var still = new UiSignalFeed(art, white, 32, SIZE, Color.BLACK, Color.WHITE, rough, false);
            var live = new UiSignalFeed(art, white, 32, SIZE, Color.BLACK, Color.WHITE, rough, true);
            still.setBounds(0, 0, 32, SIZE);
            live.setBounds(32, 0, 32, SIZE);
            ByteBuffer settled = ByteBuffer.allocate(SIZE * SIZE * 4);
            int quiet = 0;
            for (int frame = 0; frame < 5; frame++) {
                sprites.clear();
                pages.beginFrame();
                batch.begin();
                if (frame == 1) { live.act(.53f); }
                if (frame == 2) { live.settle(); }
                still.act(.2f);
                still.voice(frame == 3 ? 1 : 0);
                live.voice(frame == 3 ? 1 : 0);
                still.draw(batch, 1);
                batch.clip(32, 0, 28, SIZE);
                live.draw(batch, 1);
                batch.unclip();
                // A normal sprite immediately afterwards must have its own pipeline and full clip.
                batch.setColor(1, 0, 0, 1);
                batch.draw(white, 60, 0, 4, 4);
                batch.setColor(Color.WHITE);
                batch.end();
                pages.upload();
                var cmd = commands.begin();
                target.begin(cmd);
                target.end(cmd);
                sprites.draw(cmd, target);
                pages.endFrame();
                target.copyTo(cmd, read.handle(), 0);
                VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                commands.submit();
                commands.await();
                ByteBuffer image = read.mapped();
                expect(image, 62, 62, 1);
                expect(image, 62, 32, 0);
                if (channel(image, 15, 32, 0) - channel(image, 15, 32, 2) < 100) {
                    throw new AssertionError("Transmission lost RGB separation");
                }
                if (channel(image, 1, 32, 2) < 55 || channel(image, 30, 32, 0) < 170
                      || channel(image, 26, 32, 0) - channel(image, 26, 3, 0) < 12) {
                    throw new AssertionError("Transmission lost its edge shading or bled into adjacent artwork");
                }
                int voice = channel(image, 54, 32, 0);
                if (frame == 0) {
                    if (image.slice(4 * (32 * SIZE + 4), 80).equals(image.slice(4 * (32 * SIZE + 36), 80))) {
                        throw new AssertionError("Tuning showed the settled portrait");
                    }
                } else if (frame == 1) {
                    // The bright stripe starting at row 18 has rolled up by nearly two pixels.
                    if (channel(image, 39, 17, 1) - channel(image, 39, 12, 1) < 40
                          || channel(image, 7, 17, 1) > 80) {
                        throw new AssertionError("Tuning roll moved the wrong portrait or skipped the stripe");
                    }
                } else if (frame == 2) {
                    settled.put(image.slice(0, settled.capacity())).flip();
                    quiet = voice;
                } else if (frame == 3) {
                    if (voice - quiet < 20 || channel(image, 22, 32, 0) != quiet) {
                        throw new AssertionError("Voice glow leaked across speakers or ignored reduced motion");
                    }
                } else if (!settled.equals(image.slice(0, settled.capacity()))) {
                    throw new AssertionError("Settled transmission changed on replay");
                }
            }
        } finally {
            page.dispose();
            tile.dispose();
        }
        System.out.println("Verified transmission static, tuning roll, RGB separation, vignette, clipping, voice and reduced motion");
    }

    private static int channel(ByteBuffer image, int x, int y, int channel) {
        return Byte.toUnsignedInt(image.get(4 * (y * SIZE + x) + channel));
    }

    private static float[] quad(float left, float right, float z) {
        return new float[] { left, -1, z, 0, 0, 1, 0, right, -1, z, 0, 0, 1, 0,
              right, 1, z, 0, 0, 1, 0, left, 1, z, 0, 0, 1, 0 };
    }

    private static void expect(ByteBuffer image, int x, int y, int channels) {
        int offset = 4 * (y * SIZE + x);
        for (int i = 0; i < 3; i++) {
            int value = Byte.toUnsignedInt(image.get(offset + i));
            if (((channels & (1 << i)) != 0) ? value < 150 : value > 32) {
                throw new AssertionError("Wrong scene colour at " + x + "," + y + " channel " + i + " = " + value);
            }
        }
    }
}
