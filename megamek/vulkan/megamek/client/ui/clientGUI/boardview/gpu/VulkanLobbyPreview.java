/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.CompletableFuture;

import megamek.client.ui.clientGUI.BoardGraphics;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Drawable;
import megamek.client.ui.widgets.Image;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.*;

/** The lobby inspection is a second render target on the desktop device. Only the scene build runs off-thread. */
final class VulkanLobbyPreview extends Drawable implements LobbyBoardPreview.Inset {
    private static final int PAGE = -1;
    final BoardCamera camera;
    private final VulkanScene.Load load;
    private final GpuGroundDamage.Dressing dressing = new GpuGroundDamage.Dressing();
    private BoardScene.Landscape landscape;
    /** The ground the inset was built for. */
    private final BoardScene.Environment ground;
    private CompletableFuture<VulkanScene.Revision> pending;
    private VulkanBoardSession session;
    private final VulkanSwapchain chain;
    private float resolution = 1;
    private boolean drawn;
    boolean closed;

    VulkanLobbyPreview(BoardCamera camera, BoardSource.Frame frame, BoardSource.UiPreferences preferences, VulkanSwapchain chain) {
        // Image invalidates a previously empty layout when the drawable has an intrinsic size.
        setMinWidth(1);
        setMinHeight(1);
        this.camera = camera;
        this.chain = chain;
        landscape = BoardScene.Landscape.of(dressing.apply(frame.scene(), null), frame.scenarioAtmosphere(), null);
        ground = BoardScene.Environment.of(frame.scenarioAtmosphere());
        load = new VulkanScene.Load(landscape, camera, frame.scenarioAtmosphere(), frame.boardState(), false,
              preferences.display().switches(), preferences.graphics() == BoardGraphics.CLASSIC);
        pending = CompletableFuture.supplyAsync(load::build);
    }

    boolean ready() { return pending != null && pending.isDone() && !pending.isCompletedExceptionally() && !closed; }

    VulkanScene.Revision install() { return pending.join(); }

    void attach(VulkanBoardSession view) {
        pending = null;
        session = view;
    }

    /** The nested desktop loop can also fail outside the inset, e.g. during presentation. Only
     * installation and inset recording errors belong to the lobby's embedded-preview handler. */
    boolean previewFailure(Throwable failure) {
        if (pending == null) { return false; }
        pending = CompletableFuture.failedFuture(failure);
        return true;
    }

    @Override
    public boolean outdated(BoardSource.Frame frame) {
        return BoardScene.Environment.of(frame.scenarioAtmosphere()) != ground;
    }

    @Override
    public LobbyBoardPreview.Pick pick(int x, int y) {
        if (session == null) { return null; }
        var target = session.target();
        var board = session.board();
        var hit = board.pick(x, y, target.width(), target.height());
        if (hit == null) { return null; }
        var floor = board.boardPoint(x, y, target.width(), target.height());
        return new LobbyBoardPreview.Pick(hit.coords(), floor == null ? Float.NaN : floor.z);
    }

    @Override
    public boolean update(BoardSource.Frame frame, BoardSource.UiPreferences preferences, float scale, float delta,
          Coords hovered, float height, GpuLoadingPanel loading, Image image) {
        if (session == null) {
            // Report a failed preparation through the lobby's embedded-preview error handler.
            if (pending != null && pending.isCompletedExceptionally()) { pending.join(); }
            var progress = load.progress.snapshot();
            loading.update(progress.percent(), progress.sections(), progress.details());
            loading.task(progress.task());
            return false;
        }
        var target = session.target();
        int w = (int) camera.camera.viewportWidth, h = (int) camera.camera.viewportHeight;
        var display = preferences.display();
        boolean resize = target.width() != w || target.height() != h;
        if (resize || resolution != display.resolution()) {
            // Only the desktop swapchain knows when the previous frame finished sampling the inset.
            chain.await();
            resolution = display.resolution();
        }
        if (resize) {
            session.filters().shadows().releaseTargets();
            target.resize(w, h);
        }
        var board = session.board();
        board.advance(delta);
        var overlays = preferences.overlays();
        try {
            board.switches(display.switches());
            // The lobby's planetary conditions can change while the inset stays open.
            board.atmosphere(frame.scenarioAtmosphere());
            session.display(display);
            // A label toggle can recapture the same terrain while this inset stays open.
            landscape = BoardScene.Landscape.of(dressing.apply(frame.scene(), null), board.atmosphere(), landscape);
            session.ui().update(board, landscape.shown(), overlays.hexTypes(), overlays.hexLabelOutline(), "", scale,
                  frame.panels().los());
            session.ui().hover(board, new GpuBoardClicks.Pick(hovered, Entity.NONE, height, hovered != null));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        if (image.getDrawable() != this) { image.setDrawable(this); }
        return true;
    }

    @Override
    public void draw(Batch batch, float x, float y, float width, float height) {
        ((VulkanHudBatch) batch).view(PAGE, x, y, width, height);
        drawn = true;
    }

    void render(VkCommandBuffer cmd, VulkanSprites sprites) {
        if (!drawn || closed) { return; }
        drawn = false;
        try {
            session.accept(cmd, session.target());
            sprites.capture(cmd, PAGE, session.target());
        } catch (RuntimeException failure) {
            pending = CompletableFuture.failedFuture(failure);
            // The swapchain must discard this partial recording before the lobby can present again.
            throw failure;
        }
    }

    void detach(VulkanSprites sprites) {
        session = null;
        chain.await();
        sprites.remove(PAGE);
    }

    @Override
    public void dispose() {
        closed = true;
        if (pending != null) { load.cancel(); }
    }
}
