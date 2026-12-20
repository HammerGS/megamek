/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.client.ui.design.HudFonts;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.widgets.Stage;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanSprites;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanWindow;

/** Window resources for the interactive HUD. The loading screen can run before any HUD resources exist. */
final class VulkanHudRenderer implements AutoCloseable {
    final VulkanHudBatch batch;
    final VulkanHudServices services;
    final GpuBoardSkin theme;
    private final VulkanTarget target;
    private final VulkanSprites sprites;
    private final VulkanHudTextures textures;
    private boolean loading;

    VulkanHudRenderer(VulkanSprites sprites, VulkanTarget target, VulkanWindow window, HudFonts fonts) {
        this.target = target;
        this.sprites = sprites;
        VulkanHudServices installed = null;
        try {
            batch = new VulkanHudBatch(sprites);
            textures = new VulkanHudTextures(sprites);
            services = installed = new VulkanHudServices(window, target, textures);
            GpuHost.tooltipDelay();
            theme = new GpuBoardSkin(false, fonts);
        } catch (RuntimeException | Error failure) {
            if (installed != null) { installed.close(); }
            throw failure;
        }
    }

    void begin(float elapsed, float factor, Stage hud) {
        services.begin(elapsed);
        batch.resize(target.width(), target.height());
        theme.uiTheme().wantScale(factor);
        if (theme.uiTheme().settle() && hud != null) { UiKit.relayout(hud.getRoot()); }
    }

    boolean loading() { return loading; }

    void loading(float elapsed, float factor, Stage hud) {
        loading = true;
        begin(elapsed, factor, hud);
    }

    void clear() { loading = false; }

    /** A pending game dialog can still draw over the native loading panel. */
    void append(VkCommandBuffer cmd, VulkanBattleHud battle, Camera camera, VulkanUnits tactical) {
        batch.tooltips.begin();
        if (tactical != null) {
            batch.resize(target.width(), target.height());
            batch.beginPixels(camera);
            tactical.drawBadges(batch, camera);
            batch.end();
        }
        if (battle != null) { battle.draw(); }
        textures.upload();
        if (batch.section != null) {
            batch.section.capture(cmd, sprites);
            batch.section = null;
        }
    }

    @Override
    public void close() {
        try (services; var tooltips = batch.tooltips) {
            clear();
            theme.release();
        }
    }
}
