/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.vulkan.VK11.*;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.concurrent.locks.LockSupport;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.g2d.Batch;
import org.lwjgl.glfw.Callbacks;
import org.megamek.render.vulkan.*;

/** The start screen, lobby and gallery share one window, colour attachment and sprite atlas. */
final class VulkanDesktop implements GpuHost.Desktop {
    private final VulkanHudBatch batch;
    private final VulkanSprites.Background battle;
    private final ByteBuffer parameters = ByteBuffer.allocateDirect(16 * (1 + StartBattleEffects.MAX_BEAMS))
          .order(ByteOrder.nativeOrder());
    private final int[] pages = new int[3];
    private final VulkanHudTextures textures;
    private final VulkanSwapchain chain;
    private final VulkanPipelineCache cache;
    private VulkanLobbyPreview preview;
    private boolean visible;
    private final double[] x = new double[1], y = new double[1];
    private float red, green, blue;
    private File shot;

    private VulkanDesktop(VulkanSprites sprites, VulkanSwapchain chain, VulkanPipelineCache cache,
          VulkanTarget target) throws IOException {
        this.chain = chain;
        this.cache = cache;
        battle = sprites.new Background(cache.handle(), target, VulkanSpirv.shader("fov.vert"),
              VulkanSpirv.shader("battle-menu.frag"), pages.length, parameters.capacity());
        batch = new VulkanHudBatch(sprites);
        textures = new VulkanHudTextures(sprites, batch);
    }

    @Override
    public void battle(int art, int mask, int blasts, float time, float strength, int count, float[] ends, float[] colours) {
        pages[0] = art;
        pages[1] = mask;
        pages[2] = blasts;
        // Four pairs of normalized 16-bit values per beam keep the whole block under Vulkan's 128-byte guarantee.
        parameters.clear().putFloat(time).putFloat(strength).putInt(count).putInt(0);
        for (int i = 0; i < count * 4; i += 4) {
            parameters.putInt(pair(ends, i)).putInt(pair(ends, i + 2));
            parameters.putInt(pair(colours, i)).putInt(pair(colours, i + 2));
        }
        battle.queue(parameters.rewind(), pages);
    }

    private static int pair(float[] values, int offset) {
        return Math.round(values[offset] * 65535) | Math.round(values[offset + 1] * 65535) << 16;
    }

    @Override public Batch batch() { return batch; }
    @Override public void clear(float r, float g, float b) { red = r; green = g; blue = b; }
    @Override public void capture(File destination) { shot = destination; }

    @Override
    public LobbyBoardPreview.Inset preview(BoardCamera camera, BoardSource.Frame frame, BoardSource.UiPreferences preferences) {
        preview = new VulkanLobbyPreview(camera, frame, preferences, chain);
        return preview;
    }

    static void run(GpuHost.Root root, VulkanWindow window) {
        try (var gpu = window.openDevice(System.getProperty("megamek.vulkan.device", ""));
              var cache = new VulkanPipelineCache(gpu, Path.of("cache"));
              var target = new VulkanTarget(gpu, window.width(), window.height(), VulkanTarget.Mode.COLOR);
              var sprites = new VulkanSprites(gpu, cache.handle(), target);
              var chain = new VulkanSwapchain(gpu)) {
            var desktop = new VulkanDesktop(sprites, chain, cache, target);
            try (var battle = desktop.battle; var services = new VulkanHudServices(window, target, desktop.textures.api())) {
                GpuHost.desktop = desktop;
                desktop.input(window.handle(), services);
                chain.vsync(GpuBoardWindow.DEFAULT_VSYNC);
                System.out.println("Vulkan desktop on " + gpu.name());
                try {
                    root.create();
                    desktop.loop(root, window, gpu, target, sprites, services, null);
                } finally {
                    Callbacks.glfwFreeCallbacks(window.handle());
                    chain.await();
                    root.dispose();
                }
            }
            cache.save();
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not load desktop shaders", failure);
        }
    }

    private void loop(GpuHost.Root root, VulkanWindow window, VulkanDevice gpu, VulkanTarget target,
          VulkanSprites sprites, VulkanHudServices services, VulkanLobbyPreview active) throws IOException {
        long previous = System.nanoTime();
        while (!services.exiting) {
            if (active != null && (active.closed || active != preview)) { return; }
            if (active == null && preview != null && preview.closed) { preview = null; }
            if (active == null && preview != null && preview.ready()) {
                // Retain the map's pipelines only for the frames in which the inspection is open.
                var inset = preview;
                VulkanBoardSession.run(gpu, cache, null, VulkanTarget.Mode.DISPLAY, inset.camera,
                      ignored -> inset.install(), true, false, null, view -> {
                          inset.attach(view);
                          try {
                              loop(root, window, gpu, target, sprites, services, inset);
                          } finally {
                              inset.detach(sprites);
                          }
                          return false;
                      });
                previous = System.nanoTime();
                continue;
            }
            long now = System.nanoTime();
            if (!window.pollEvents()) {
                if (root.closeRequested()) { services.exiting = true; break; }
                glfwSetWindowShouldClose(window.handle(), false);
            }
            GpuHost.standaloneEvents();
            var size = window.metrics();
            boolean drawable = window.updateTarget(target, chain);
            services.begin(Math.min(.1f, (now - previous) * 1e-9f));
            previous = now;
            if (!drawable) {
                glfwWaitEventsTimeout(.05);
                continue;
            }
            batch.resize(target.width(), target.height());
            if (size != window.metrics()) { root.resize(target.width(), target.height()); }
            sprites.clear();
            root.render();
            if (services.exiting) { break; }
            textures.upload();
            boolean presented = chain.present(target, (cmd, image) -> {
                if (active != null) { active.render(cmd, sprites); }
                image.begin(cmd, red, green, blue);
                image.end(cmd);
                sprites.draw(cmd, image);
            });
            if (presented) {
                services.frameRate.presented(System.nanoTime());
                if (!visible) {
                    window.show();
                    root.shown();
                    chain.invalidate();
                    visible = true;
                }
                if (shot != null) {
                    capture(gpu, target);
                    shot = null;
                }
            }
            int fps = services.foregroundFps;
            if (fps > 0) { LockSupport.parkNanos(1_000_000_000L / fps - (System.nanoTime() - now)); }
        }
    }

    /** Developer screenshots are the only desktop frames that need a CPU copy. */
    private void capture(VulkanDevice gpu, VulkanTarget target) {
        try (var buffer = new VulkanBuffer(gpu, target.readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
              var commands = new VulkanCommands(gpu)) {
            var cmd = commands.begin();
            target.copyTo(cmd, buffer.handle(), 0);
            VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
            commands.submit();
            commands.await();
            GpuStartScreen.savePixels(shot, target.width(), target.height(), buffer.mapped(), false);
        }
    }

    private void input(long window, VulkanHudServices services) {
        glfwSetCursorPosCallback(window, (handle, sx, sy) -> {
            pointer(services, sx, sy);
            var listener = Gdx.input.getInputProcessor();
            if (listener == null) { return; }
            if (Gdx.input.isTouched()) { listener.touchDragged(Gdx.input.getX(), Gdx.input.getY(), 0); }
            else { listener.mouseMoved(Gdx.input.getX(), Gdx.input.getY()); }
        });
        glfwSetMouseButtonCallback(window, (handle, button, action, mods) -> {
            glfwGetCursorPos(handle, x, y);
            pointer(services, x[0], y[0]);
            services.button(button, action == GLFW_PRESS);
            var listener = Gdx.input.getInputProcessor();
            if (listener == null) { return; }
            if (action == GLFW_PRESS) { listener.touchDown(Gdx.input.getX(), Gdx.input.getY(), 0, button); }
            else { listener.touchUp(Gdx.input.getX(), Gdx.input.getY(), 0, button); }
        });
        glfwSetScrollCallback(window, (handle, horizontal, vertical) -> {
            var listener = Gdx.input.getInputProcessor();
            if (listener != null) { listener.scrolled((float) -horizontal, (float) -vertical); }
        });
        glfwSetKeyCallback(window, (handle, key, scan, action, mods) -> services.key(null, key, action, 0));
        glfwSetCharCallback(window, (handle, codepoint) -> {
            var listener = Gdx.input.getInputProcessor();
            if (listener != null) {
                for (char c : Character.toChars(codepoint)) { listener.keyTyped(c); }
            }
        });
        glfwSetWindowFocusCallback(window, (handle, focused) -> { if (!focused) { services.reset(); } });
    }

    private static void pointer(VulkanHudServices services, double x, double y) {
        var size = services.metrics();
        services.pointer((int) Math.floor(x * size.ratioX()), (int) Math.floor(y * size.ratioY()));
    }
}
