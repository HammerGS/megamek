/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;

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

    VulkanHudRenderer(VulkanDevice gpu, long cache, VulkanTarget target, VulkanWindow window) throws IOException {
        this.target = target;
        sprites = new VulkanSprites(gpu, cache, target);
        VulkanHudServices installed = null;
        try {
            batch = new VulkanHudBatch(sprites);
            textures = new VulkanHudTextures(sprites, batch);
            services = installed = new VulkanHudServices(window, target, textures.api());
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

    /** A pending game dialog draws over the loading panel. Submit both stages in the same sprite pass. */
    void draw(VkCommandBuffer cmd, VulkanBattleHud battle) {
        if (loading == null && battle == null) { return; }
        sprites.clear();
        if (loading != null) { loading.draw(); }
        if (battle != null) { battle.draw(); }
        textures.upload();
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
