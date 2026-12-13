/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.scenes.scene2d.Stage;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.util.KeyCommandBind;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanSprites;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanWindow;

/** One instance of the client HUD, with Scene2D drawing directly into the Vulkan UI pass. */
final class VulkanBattleHud implements AutoCloseable {
    private final VulkanTarget target;
    final BoardCamera camera;
    private final GpuBoardSource source;
    private final GpuBattleCues cues;
    final GpuBoardKeys keys;
    private final VulkanSprites sprites;
    private final VulkanHudBatch batch;
    private final VulkanHudTextures textures;
    private final GpuMarkers.Labels labels = new GpuMarkers.Labels(MeepleVisual.HEIGHT);
    private final Matrix4 pixels = new Matrix4();
    final VulkanHudServices services;
    private final GpuBoardSkin theme;
    final GpuHud hud;
    final GpuBoardTuning tuning;
    final VulkanFieldOfView fieldOfView;
    private BoardSource.Frame frame;
    private VulkanUnits units;
    private GpuBoardClicks.Pick pick;
    private int hovered;
    private boolean busy;
    private float scale;
    private int width, height;

    VulkanBattleHud(VulkanDevice gpu, long cache, VulkanTarget target, VulkanWindow window, BoardCamera camera,
          GpuBoardSource source, GpuPlaybackHistory history) throws IOException {
        this.target = target;
        this.camera = camera;
        this.source = source;
        cues = new GpuBattleCues(history);
        keys = new GpuBoardKeys(camera);
        fieldOfView = new VulkanFieldOfView(gpu, cache, target);
        sprites = new VulkanSprites(gpu, cache, target);
        VulkanHudServices installed = null;
        GpuBoardSkin created = null;
        try {
            batch = new VulkanHudBatch(sprites);
            textures = new VulkanHudTextures(sprites, batch);
            installed = new VulkanHudServices(window, textures.api());
            created = new GpuBoardSkin();
            tuning = new GpuBoardTuning(created.skin, source, camera, true);
            tuning.useScenario(source.scenarioAtmosphere(), true);
            hud = new GpuHud(source, created.skin, batch, camera, tuning, history);
            services = installed;
            theme = created;
        } catch (RuntimeException | Error failure) {
            if (created != null) { created.release(); }
            if (installed != null) { installed.close(); }
            sprites.close();
            throw failure;
        }
    }

    Stage stage() { return hud.stage(); }

    void key(int code, boolean down, int modifiers) {
        if (down) {
            keys.down(code, modifiers, source, frame == null ? null : frame.scene(), hud, false, false);
        } else {
            keys.up(code, source, hud);
        }
    }

    void cameraCommand(KeyCommandBind command) {
        if (frame != null) { keys.cameraCommand(-1, command, frame.scene(), hud); }
    }

    void focusLost() {
        keys.cancel(source);
        hud.focusLost();
        services.reset();
    }

    void clear() {
        frame = null;
        units = null;
        focusLost();
    }

    void prepare(BoardSource.Frame next, VulkanUnits models, GpuBoardClicks.Pick pointer, boolean playing,
          float elapsed, float factor) {
        services.begin(elapsed);
        tuning.saveUiScale();
        if (width != target.width() || height != target.height() || scale != factor) {
            width = target.width();
            height = target.height();
            scale = factor;
            batch.resize(width, height);
            theme.uiTheme().wantScale(factor);
            hud.resize(width, height, factor);
        }
        if (theme.uiTheme().settle()) { UiKit.relayout(stage().getRoot()); }
        if (frame != null && frame != next) {
            var was = frame.status();
            var now = next.status();
            boolean changedTurn = !GpuBoardClicks.sameTurn(frame, next);
            // Placement can redraw the controls between two clicks on the same deployment hex.
            if (changedTurn || placementChanged(was, now)) { stage().cancelTouchFocus(); }
            if (changedTurn) { hud.clicks.cancelClick(); }
        }
        frame = next;
        units = models;
        busy = playing;
        pick = pointer;
        // Normal frames have already applied this state before playback and camera framing.
        if (models == null) { hud.updateState(next, playing, source.dialog()); }
        else { cues.track(next.boardGeneration(), next.status(), playing); }
        hovered = hud.clicks.clickedUnit(next, pick.coords(), pick.entityId());
    }

    private static boolean placementChanged(GpuBattleStatus.Snapshot was, GpuBattleStatus.Snapshot now) {
        if (!now.phase().isDeployment()) { return false; }
        var before = GpuHudState.unit(was, was.actorId());
        var after = GpuHudState.unit(now, now.actorId());
        if (before == null || after == null) { return before != after; }
        return before.facing() != after.facing() || !Objects.equals(before.position(), after.position());
    }

    int hovered() { return hovered; }

    Coords placingHex() { return units == null ? null : units.placingHex(); }

    private void markerLabels() {
        if (units == null || !units.labels(labels)) { return; }
        batch.setProjectionMatrix(pixels.setToOrtho2D(0, 0, camera.camera.viewportWidth, camera.camera.viewportHeight));
        batch.setTransformMatrix(pixels.idt());
        batch.setColor(Color.WHITE);
        batch.begin();
        var occupied = labels.obstacles(camera.camera);
        hud.addNameplateBounds(occupied);
        labels.draw(batch, camera.camera, scale, occupied);
        batch.end();
    }

    /** The just-recorded unit pass owns this frame's poses. Place labels and controls against those same poses. */
    void draw(VkCommandBuffer cmd) {
        if (frame == null) { return; }
        var view = units == null ? GpuHud.HudView.EMPTY
              : units.hudView(camera, stage().getWidth(), scale, busy, pick, hovered, frame.panels().fire());
        sprites.clear();
        cues.project(hud, units == null ? null : units.scene(), frame.status(), camera);
        try (TerrainSettings.Scope ignored = TerrainSettings.use(null)) {
            hud.boardTags(units == null ? null : units.scene(), camera,
                  units == null ? Map.of() : units.damageNumbers(), List.of());
            hud.routeRolls(GpuBoardTagProjection.routeRolls(units == null ? null : units.scene(), frame, hud.state,
                  camera, stage(), scale));
            hud.update(frame, view, source.dialog(), source.uiPreferences());
            markerLabels();
            if (hud.isModal()) { keys.cancel(source); }
            hud.draw();
        }
        textures.upload();
        sprites.draw(cmd, target);
    }

    @Override
    public void close() {
        try (sprites; services; fieldOfView) {
            keys.cancel(source);
            try {
                labels.dispose();
                hud.dispose();
            } finally {
                theme.release();
            }
        }
    }
}
