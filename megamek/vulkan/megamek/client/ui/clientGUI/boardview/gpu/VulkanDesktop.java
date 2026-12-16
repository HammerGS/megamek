/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.vulkan.VK11.*;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.locks.LockSupport;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.g2d.Batch;
import org.lwjgl.glfw.Callbacks;
import org.megamek.render.vulkan.*;

/** The start screen, lobby and gallery share one window, colour attachment and sprite atlas. */
final class VulkanDesktop implements GpuHost.Desktop, AutoCloseable {
    private final VulkanHudBatch batch;
    private final VulkanSprites sprites;
    private final VulkanTarget target;
    private VulkanSprites.Background battle, command;
    private VulkanSprites.Mesh chart;
    private float[] chartData;
    private final ByteBuffer camera = ByteBuffer.allocateDirect(96).order(ByteOrder.nativeOrder());
    private final ByteBuffer overlay = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
    private final int[] source = new int[1];
    private final ByteBuffer parameters = ByteBuffer.allocateDirect(16 * (1 + StartBattleEffects.MAX_BEAMS))
          .order(ByteOrder.nativeOrder());
    private final int[] pages = new int[3];
    private final VulkanHudTextures textures;
    private final VulkanSwapchain chain;
    private final VulkanPipelineCache cache;
    private VulkanLobbyPreview preview;
    private boolean visible;
    private float red, green, blue;
    private File shot;

    private VulkanDesktop(VulkanSprites sprites, VulkanSwapchain chain, VulkanPipelineCache cache,
          VulkanTarget target) {
        this.chain = chain;
        this.cache = cache;
        this.sprites = sprites;
        this.target = target;
        batch = new VulkanHudBatch(sprites);
        textures = new VulkanHudTextures(sprites, batch);
    }

    private VulkanSprites.Background effect(String shader, int pages, int bytes, boolean composite) {
        try {
            return sprites.new Background(cache.handle(), target, VulkanSpirv.shader("fov.vert"),
                  VulkanSpirv.shader(shader), pages, bytes, composite);
        } catch (IOException failure) {
            throw new UncheckedIOException("Could not load " + shader, failure);
        }
    }

    @Override
    public void stars(float[] data, float[] view, float[] projection, float near, float far, float build, float fade) {
        if (data != chartData) {
            if (chart != null) {
                chain.await();
                chart.close();
                chart = null;
            }
            try {
                chart = sprites.new Mesh(cache.handle(), target, VulkanSpirv.shader("chart.vert"),
                      VulkanSpirv.shader("chart.frag"), data, camera.capacity(), 3, 2, 1, 1, 3, 1);
                chartData = data;
            } catch (IOException failure) {
                throw new UncheckedIOException("Could not load star map", failure);
            }
        }
        // The symmetric perspective projection only needs its two scales and two depth coefficients.
        camera.asFloatBuffer().put(view).put(projection[0]).put(projection[5]).put(projection[10]).put(projection[14])
              .put(near).put(far).put(build).put(fade);
        chart.queue(camera);
    }

    @Override
    public void hologram(int art, int width, int height, float time, float reveal, float[] tint) {
        overlay.clear().putFloat(width).putFloat(height).putFloat(time).putFloat(reveal);
        overlay.putFloat(tint[0]).putFloat(tint[1]).putFloat(tint[2]).putFloat(0);
        command(art);
    }

    @Override
    public void ambience(int mask, int width, int height, float time, float strength, float lightU, float lightV, float cell) {
        overlay.clear().putFloat(width).putFloat(height).putFloat(time).putFloat(strength);
        overlay.putFloat(lightU).putFloat(lightV).putFloat(0).putFloat(cell);
        command(mask);
    }

    private void command(int texture) {
        if (command == null) { command = effect("command-menu.frag", 1, overlay.capacity(), true); }
        source[0] = texture;
        command.queue(overlay.flip(), source);
    }

    @Override public void close() {
        batch.dispose();
        if (chart != null) { chart.close(); }
        if (command != null) { command.close(); }
        if (battle != null) { battle.close(); }
    }

    @Override
    public void battle(int art, int mask, int blasts, float time, float strength, int count, float[] ends, float[] colours) {
        if (battle == null) { battle = effect("battle-menu.frag", pages.length, parameters.capacity(), false); }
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

    static void run(GpuHost.Root root, VulkanWindow window, VulkanDevice gpu, VulkanPipelineCache cache) {
        // A board can return to the menu while the shared window is minimized at 0 x 0.
        try (var target = new VulkanTarget(gpu, Math.max(1, window.width()), Math.max(1, window.height()),
                    VulkanTarget.Mode.COLOR);
              var sprites = new VulkanSprites(gpu, cache.handle(), target);
              var chain = new VulkanSwapchain(gpu)) {
            var desktop = new VulkanDesktop(sprites, chain, cache, target);
            // Retire submissions before disposing the listener. Cleanup failures stay suppressed on
            // the original submit, allocation or presentation failure, including after device loss.
            try (desktop; var services = new VulkanHudServices(window, target, desktop.textures.api());
                  Closeable scene = root::releaseDesktop;
                  Closeable retire = chain::await;
                  Closeable callbacks = () -> Callbacks.glfwFreeCallbacks(window.handle())) {
                GpuHost.desktop = desktop;
                input(window.handle(), services);
                chain.vsync(GpuBoardWindow.DEFAULT_VSYNC);
                root.create();
                desktop.loop(root, window, gpu, target, sprites, services, null);
            }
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
                try {
                    VulkanBoardSession.run(gpu, cache, null, VulkanTarget.Mode.DISPLAY, inset.camera,
                          ignored -> inset.install(), true, false, null, view -> {
                              inset.attach(view);
                              try (Closeable detach = () -> inset.detach(sprites)) {
                                  loop(root, window, gpu, target, sprites, services, inset);
                              }
                              return false;
                          });
                } catch (IOException | RuntimeException failure) {
                    if (!inset.previewFailure(failure)) { throw failure; }
                }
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
                root.advanceScene(false);
                if (!services.exiting) { glfwWaitEventsTimeout(.05); }
                continue;
            }
            batch.resize(target.width(), target.height());
            if (size != window.metrics()) { root.resize(target.width(), target.height()); }
            sprites.clear();
            batch.tooltips.begin();
            root.render();
            if (services.exiting) { break; }
            textures.upload();
            boolean presented = chain.present(target, (cmd, image) -> {
                if (active != null) { active.render(cmd, sprites); }
                image.begin(cmd, red, green, blue);
                image.end(cmd);
                sprites.draw(cmd, image);
                batch.tooltips.draw(cmd, gpu, cache.handle(), image);
            });
            if (presented) {
                services.frameRate.presented(System.nanoTime());
                if (!visible) {
                    window.show();
                    // Quit can exit the JVM directly from Swing without closing this long-lived desktop.
                    if (!GpuHost.everOpened() && !cache.loaded()) { cache.save(); }
                    GpuHost.windowOpened();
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

    static void input(long window, VulkanHudServices services) {
        glfwSetCursorPosCallback(window, (handle, sx, sy) -> services.input(() -> {
            pointer(services, sx, sy);
            var listener = Gdx.input.getInputProcessor();
            if (listener == null) { return; }
            if (Gdx.input.isTouched()) { listener.touchDragged(Gdx.input.getX(), Gdx.input.getY(), 0); }
            else { listener.mouseMoved(Gdx.input.getX(), Gdx.input.getY()); }
        }));
        double[] x = new double[1], y = new double[1];
        glfwSetMouseButtonCallback(window, (handle, button, action, mods) -> {
            // Preserve the position at the event even when more clicks arrive before the next frame.
            glfwGetCursorPos(handle, x, y);
            double sx = x[0], sy = y[0];
            services.input(() -> {
                pointer(services, sx, sy);
                services.button(button, action == GLFW_PRESS);
                var listener = Gdx.input.getInputProcessor();
                if (listener == null) { return; }
                if (action == GLFW_PRESS) { listener.touchDown(Gdx.input.getX(), Gdx.input.getY(), 0, button); }
                else { listener.touchUp(Gdx.input.getX(), Gdx.input.getY(), 0, button); }
            });
        });
        glfwSetScrollCallback(window, (handle, horizontal, vertical) -> services.input(() -> {
            var listener = Gdx.input.getInputProcessor();
            if (listener != null) { listener.scrolled((float) -horizontal, (float) -vertical); }
        }));
        glfwSetKeyCallback(window, (handle, key, scan, action, mods) ->
              services.input(() -> services.key(null, key, action, 0, false)));
        glfwSetCharCallback(window, (handle, codepoint) -> services.input(() -> {
            var listener = Gdx.input.getInputProcessor();
            if (listener != null) {
                for (char c : Character.toChars(codepoint)) { listener.keyTyped(c); }
            }
        }));
        glfwSetWindowFocusCallback(window, (handle, focused) -> {
            if (!focused) { services.input(services::reset); }
        });
    }

    private static void pointer(VulkanHudServices services, double x, double y) {
        var size = services.metrics();
        services.pointer((int) Math.floor(x * size.ratioX()), (int) Math.floor(y * size.ratioY()));
    }
}
