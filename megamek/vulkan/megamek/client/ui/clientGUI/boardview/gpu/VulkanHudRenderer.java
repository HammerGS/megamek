/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.nio.ByteBuffer;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.utils.viewport.ScreenViewport;
import megamek.client.ui.gdx.UiKit;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanSprites;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanWindow;

/** One Scene2D backend for the window, from the first loading frame through every HUD and board replacement. */
final class VulkanHudRenderer implements AutoCloseable {
    final VulkanHudBatch batch;
    final VulkanHudServices services;
    final GpuBoardSkin theme;
    private final VulkanTarget target;
    private final VulkanSprites sprites;
    private final VulkanHudTextures textures;
    private Stage loading;
    private GpuLoadingPanel panel;
    private long lastFrame;
    // Scene2D page handles are positive. The pulse mask is shared by all battles on this target.
    private static final int PULSE = -1;
    private boolean pulseReady;

    VulkanHudRenderer(VulkanDevice gpu, long cache, VulkanTarget target, VulkanWindow window) throws IOException {
        this.target = target;
        sprites = new VulkanSprites(gpu, cache, target);
        VulkanHudServices installed = null;
        try {
            batch = new VulkanHudBatch(sprites);
            textures = new VulkanHudTextures(sprites, batch);
            services = installed = new VulkanHudServices(window, target, textures.api());
            GpuHost.tooltipDelay();
            theme = new GpuBoardSkin();
        } catch (RuntimeException | Error failure) {
            if (installed != null) { installed.close(); }
            sprites.close();
            throw failure;
        }
    }

    void begin(float elapsed, float factor, Stage hud) {
        services.begin(elapsed);
        batch.resize(target.width(), target.height());
        theme.uiTheme().wantScale(factor);
        if (theme.uiTheme().settle()) {
            if (loading != null) { UiKit.relayout(loading.getRoot()); }
            if (hud != null) { UiKit.relayout(hud.getRoot()); }
        }
    }

    boolean loading() { return loading != null; }

    void loading(VulkanLoadProgress progress, String message, float factor, Stage hud) {
        if (loading == null) {
            loading = new Stage(new ScreenViewport(), batch);
            panel = new GpuLoadingPanel(theme.skin, message, false);
            panel.setFillParent(true);
            loading.addActor(panel);
            lastFrame = System.nanoTime();
        }
        long now = System.nanoTime();
        float elapsed = Math.min(.1f, (now - lastFrame) * 1e-9f);
        lastFrame = now;
        begin(elapsed, factor, hud);
        var viewport = (ScreenViewport) loading.getViewport();
        viewport.setUnitsPerPixel(1 / factor);
        viewport.update(target.width(), target.height(), true);
        if (progress == null) {
            panel.message(message);
        } else {
            var state = progress.snapshot();
            panel.update(state.percent(), state.sections(), state.details());
            panel.task(state.task());
        }
        loading.act(elapsed);
    }

    void clear() {
        if (loading != null) {
            loading.dispose();
            loading = null;
            panel = null;
        }
    }

    /** Project straight to output pixels, even when the 3D view uses a lower resolution. */
    private void pulse(GpuRoutePulse pulse, Camera camera) {
        int width = target.width(), height = target.height();
        int count = pulse.project(camera, width, height);
        if (count == 0) { return; }
        if (!pulseReady) {
            int side = GpuRoutePulse.GLOW_TEXELS;
            var mask = ByteBuffer.allocate(side * side);
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) { mask.put((byte) (255 * GpuRoutePulse.glowAlpha(x, y))); }
            }
            sprites.upload(PULSE, side, side, VulkanSprites.Format.LIGHT8, mask.flip(), 0, true, false, false, 1);
            pulseReady = true;
        }
        sprites.quads(PULSE, pulse.spriteVertices(), 0, count, 0, 0, width, height);
    }

    /** A pending game dialog draws over the loading panel. Submit both stages in the same sprite pass. */
    void draw(VkCommandBuffer cmd, VulkanBattleHud battle, Camera camera, GpuRoutePulse pulse, VulkanUnits tactical) {
        if (loading == null && battle == null && pulse == null && tactical == null) { return; }
        sprites.clear();
        if (loading != null) { loading.draw(); }
        else {
            if (pulse != null) { pulse(pulse, camera); }
            if (tactical != null) {
                batch.resize(target.width(), target.height());
                batch.beginPixels(camera);
                tactical.drawBadges(batch, camera);
                batch.end();
            }
        }
        if (battle != null) { battle.draw(); }
        textures.upload();
        if (batch.section != null) {
            batch.section.capture(cmd, sprites);
            batch.section = null;
        }
        sprites.draw(cmd, target);
    }

    @Override
    public void close() {
        try (sprites; services) {
            clear();
            theme.release();
        }
    }
}
