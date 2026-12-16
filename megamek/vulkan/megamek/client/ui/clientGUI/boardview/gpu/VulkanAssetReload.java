/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

import megamek.common.Configuration;
import megamek.logging.MMLogger;

/** A window owns the file transfer. Swing captures the artwork, then the device owner rebuilds the board. */
final class VulkanAssetReload implements AutoCloseable {
    private static final MMLogger LOGGER = MMLogger.create(VulkanAssetReload.class);
    private final AtomicReference<GpuAssetSync.Progress> progress = new AtomicReference<>();
    private FutureTask<Void> task;
    private boolean capturing, installing;

    boolean running() { return task != null; }

    /** Poll before checking for a terrain change. Return true once when a full reinstall is required. */
    boolean poll(BoardSource source, VulkanBattleHud battle) {
        var tuning = battle.tuning;
        if (tuning.takeAssetReloadRequest()) {
            var data = Configuration.dataDir().toPath();
            capturing = false;
            task = new FutureTask<>(() -> {
                var result = GpuAssetSync.sync(data, state -> {
                    if (Thread.currentThread().isInterrupted()) { throw new CancellationException(); }
                    progress.set(state);
                });
                if (result.source() != null) {
                    LOGGER.info("Asset reload copied {} changed files from {} to {}", result.copied(), result.source(), data);
                }
                return null;
            });
            Thread.ofVirtual().name("vulkan-asset-sync").start(task);
        }
        if (task == null) { return false; }
        var state = progress.getAndSet(null);
        if (state != null) { tuning.assetSyncProgress(state); }
        if (!task.isDone()) { return false; }
        try {
            task.get();
            if (!capturing) {
                capturing = true;
                tuning.assetReloadStage("Reloading artwork");
                task = new FutureTask<>(() -> {
                    if (!source.isClosed()) { GpuAssetSync.capture(source); }
                    return null;
                });
                SwingUtilities.invokeLater(task);
                return false;
            }
            task = null;
            GpuAssetSync.refreshTerrain();
            VulkanSpirv.reload();
            if (battle.ui instanceof GpuMapHud map) { map.reloadCards(); }
            tuning.assetReloadStage("Rebuilding board assets");
            installing = true;
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | RuntimeException failure) {
            LOGGER.error("Cannot reload Vulkan board assets", failure);
        }
        task = null;
        tuning.assetReloadFinished(false);
        return false;
    }

    void installed(GpuBoardTuning tuning) {
        if (!installing) { return; }
        installing = false;
        tuning.assetReloadFinished(true);
    }

    @Override public void close() {
        // An in-flight Swing capture must finish on its owner, never interrupt the event thread.
        if (task != null) { task.cancel(!capturing); }
    }
}
