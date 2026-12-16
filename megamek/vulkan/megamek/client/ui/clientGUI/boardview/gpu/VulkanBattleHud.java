/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.scenes.scene2d.Stage;
import megamek.client.ui.util.KeyCommandBind;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanPipelineCache;
import org.megamek.render.vulkan.VulkanTarget;

/** One instance of the client HUD, with Scene2D drawing directly into the Vulkan UI pass. */
final class VulkanBattleHud implements AutoCloseable {
    private final VulkanTarget target;
    final BoardCamera camera;
    private final BoardSource source;
    private final GpuBoardSource game;
    private final GpuBattleCues cues;
    final GpuBoardKeys keys;
    private final VulkanHudRenderer renderer;
    private final VulkanHudBatch batch;
    private final GpuMarkers.Labels labels = new GpuMarkers.Labels(MeepleVisual.HEIGHT);
    private final Matrix4 pixels = new Matrix4();
    final VulkanHudServices services;
    final GpuBoardHud ui;
    final GpuHud hud;
    final GpuBoardTuning tuning;
    final VulkanFieldOfView fieldOfView;
    VulkanEditorOverlay editor;
    GpuEditorPreview.Data preview;
    private BoardSource.Frame frame;
    private VulkanUnits units;
    private GpuBoardClicks.Pick pick;
    private int hovered;
    private boolean busy;
    private float scale;
    private int width, height;

    VulkanBattleHud(VulkanDevice gpu, VulkanPipelineCache cache, VulkanTarget target, VulkanHudRenderer renderer, BoardCamera camera,
          BoardSource source, GpuPlaybackHistory history) throws IOException {
        this.target = target;
        this.camera = camera;
        this.source = source;
        game = source instanceof GpuBoardSource client ? client : null;
        cues = game == null ? null : new GpuBattleCues(history);
        keys = new GpuBoardKeys(camera);
        fieldOfView = game == null ? null : new VulkanFieldOfView(gpu, cache.handle(), target);
        this.renderer = renderer;
        batch = renderer.batch;
        services = renderer.services;
        var skin = renderer.theme.skin;
        try {
            tuning = new GpuBoardTuning(skin, source, camera, true, gpu.apiVersion(), gpu.name(), services.frameRate);
            tuning.useScenario(source.scenarioAtmosphere(), true);
            hud = game == null ? null : new GpuHud(game, skin, batch, camera, tuning, history);
            ui = hud != null ? hud : new GpuMapHud(source, skin, batch, camera, tuning, history, () -> null);
            if (source.isEditor() && ui instanceof GpuMapHud map) {
                map.previews(new VulkanEditorPreviews(gpu, cache));
            }
        } catch (RuntimeException | Error failure) {
            if (fieldOfView != null) { fieldOfView.close(); }
            throw failure;
        }
    }

    Stage stage() { return ui.stage(); }

    void key(int code, boolean down, int modifiers, boolean cameraOnly) {
        if (down) {
            keys.down(code, modifiers, source, frame == null ? null : frame.scene(), ui, cameraOnly, false);
        } else {
            keys.up(code, source, ui);
        }
    }

    void cameraCommand(KeyCommandBind command) {
        if (frame != null) { keys.cameraCommand(-1, command, frame.scene(), ui); }
    }

    void focusLost() {
        keys.cancel(source);
        ui.focusLost();
        services.reset();
    }

    void clear() {
        services.frameRate.reset();
        frame = null;
        units = null;
        focusLost();
    }

    void prepare(BoardSource.Frame next, VulkanUnits models, GpuBoardClicks.Pick pointer, boolean playing,
          float elapsed, float factor) {
        if (!renderer.loading()) { renderer.begin(elapsed, factor, stage()); }
        tuning.saveUiScale();
        if (width != target.width() || height != target.height() || scale != factor) {
            width = target.width();
            height = target.height();
            scale = factor;
            ui.resize(width, height, factor);
            tuning.windowPixels(width, height);
        }
        if (hud != null && frame != null && frame != next) {
            var was = frame.status();
            var now = next.status();
            boolean changedTurn = !GpuBoardClicks.sameTurn(frame, next);
            // Placement can redraw the controls between two clicks on the same deployment hex.
            if (changedTurn || placementChanged(was, now)) { stage().cancelTouchFocus(); }
            if (changedTurn) { hud.clicks.cancelClick(); }
        }
        frame = next;
        pick = pointer;
        if (hud == null) { return; }
        units = models;
        busy = playing;
        // Normal frames have already applied this state before playback and camera framing.
        if (models == null) { hud.updateState(next, playing, game.dialog()); }
        else {
            cues.track(next.boardGeneration(), next.status(), playing);
            models.arrivals(cues, next.panels().move());
        }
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

    private void previewLabel() {
        var at = preview.at();
        var tile = frame.scene().tile(at);
        if (tile == null) { return; }
        float top = tile.elevation();
        for (var volume : preview.standIns()) {
            if (at.equals(volume.coords())) { top = volume.high(); break; }
        }
        var p = camera.camera.project(BoardGeometry.center(at, top + .5f), 0, 0, width, height);
        if (p.z < 0 || p.z > 1) { return; }
        var font = renderer.theme.skin.getFont("default-font");
        int center = com.badlogic.gdx.utils.Align.center;
        var saved = new Color(font.getColor());
        batch.setProjectionMatrix(pixels.setToOrtho2D(0, 0, width, height));
        batch.setTransformMatrix(pixels.idt());
        batch.begin();
        font.setColor(0, 0, 0, .85f);
        font.draw(batch, preview.label(), p.x + scale, p.y - scale, 0, center, false);
        font.setColor(preview.erase() ? Color.CORAL : Color.WHITE);
        font.draw(batch, preview.label(), p.x, p.y, 0, center, false);
        font.setColor(saved);
        batch.end();
    }

    private void markerLabels() {
        if (units == null || !units.labels(labels)) { return; }
        batch.beginPixels(camera.camera);
        var occupied = labels.obstacles(camera.camera);
        hud.addNameplateBounds(occupied);
        labels.draw(batch, camera.camera, scale, occupied, units::tagOpacity);
        batch.end();
    }

    /** The just-recorded unit pass owns this frame's poses. Place labels and controls against those same poses. */
    void draw() {
        if (frame == null) { return; }
        var view = units == null ? GpuHud.HudView.EMPTY
              : units.hudView(camera, stage().getWidth(), scale, busy, pick, hovered, frame.panels().fire());
        try (TerrainSettings.Scope ignored = TerrainSettings.use(null)) {
            if (hud != null) {
                cues.project(hud, units == null ? null : units.scene(), frame.status(), camera);
                hud.boardTags(units == null ? null : units.scene(), camera,
                      units == null ? Map.of() : units.damageNumbers(), units == null ? List.of() : units.botTags());
                hud.routeRolls(GpuBoardTagProjection.routeRolls(units == null ? null : units.scene(), frame, hud.state,
                      camera, stage(), scale));
            }
            ui.update(frame, view, game == null ? null : game.dialog(), source.uiPreferences());
            if (editor != null) { editor.draw(source, (GpuMapHud) ui, scale, width, height, pick.coords()); }
            if (hud != null) { markerLabels(); }
            if (preview != null && !preview.label().isEmpty()) { previewLabel(); }
            if (ui.isModal()) { keys.cancel(source); }
            float opacity = camera.entranceOpacity();
            if (!renderer.loading() && opacity < 1) {
                batch.beginPixels(camera.camera);
                batch.setColor(.035f, .055f, .075f, 1 - opacity);
                batch.draw(renderer.theme.skin.getRegion("white"), 0, 0, width, height);
                batch.setColor(Color.WHITE);
                batch.end();
            }
            ui.draw();
        }
    }

    @Override
    public void close() {
        try (fieldOfView) {
            keys.cancel(source);
            if (editor != null) { editor.dispose(); }
            labels.dispose();
            ui.dispose();
        }
    }
}
