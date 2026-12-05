/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.profiling.GLProfiler;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Actual full-size geometry, picking, atlases and both camera views; no reduced-resolution fixture. */
@Tag("on-demand")
class GpuLargeMapSmokeTest {
    @Test
    void rendersTheEntire200By200Board() throws Exception {
        File output = new File(System.getProperty("megamek.gpu.screenshots", "build/gpu-board-review"));
        assertTrue(output.isDirectory() || output.mkdirs());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (GpuBoardFixture fixture = GpuBoardFixture.create(GpuLargeMapTest.largeBoard())) {
            new Lwjgl3Application(new GpuBattleView(fixture.source) {
                private long started;
                private long last;
                private long peakHeap;
                private double overviewMillis;
                private double closeupMillis;
                private GLProfiler profiler;
                private int overviewDraws;
                private int chunksDrawn;
                private int overviewChunks;

                @Override
                public void create() {
                    super.create();
                    boardCamera.setIsometric(false);
                    profiler = new GLProfiler(Gdx.graphics);
                }

                @Override
                public void render() {
                    try {
                        if (started == 0) {
                            started = System.nanoTime();
                        }
                        // GLProfiler checks each GL call. Keep it outside the measured timing windows.
                        if (frames() == 89 || frames() == 164) {
                            profiler.reset();
                            profiler.enable();
                            // Culling is read from the chunks that submit parts, not from the GL draw count: draw
                            // buckets issue one call for a material's parts across the board, so an overview's draws
                            // no longer grow with its chunks and fall below a full-detail close-up's.
                            try (var audit = new GpuDrawCallAudit(this)) {
                                super.render();
                                chunksDrawn = audit.chunksDrawn();
                            }
                        } else {
                            super.render();
                        }
                        var runtime = Runtime.getRuntime();
                        peakHeap = Math.max(peakHeap, runtime.totalMemory() - runtime.freeMemory());
                        assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
                        long now = System.nanoTime();
                        if (frames() >= 35 && frames() < 85) {
                            overviewMillis += (now - last) / 1e6;
                        } else if (frames() >= 110 && frames() < 160) {
                            closeupMillis += (now - last) / 1e6;
                        }
                        last = now;
                        if (frames() == 20) {
                            GpuBoardTestUi.capture(new File(output, "large-map-top.png"));
                            boardCamera.setIsometric(true);
                            boardCamera.fit(fixture.source.takeFrame().scene());
                        }
                        if (frames() == 90) {
                            overviewDraws = profiler.getDrawCalls();
                            overviewChunks = chunksDrawn;
                            profiler.disable();
                            GpuBoardTestUi.capture(new File(output, "large-map-isometric.png"));
                            boardCamera.center(BoardGeometry.center(new megamek.common.board.Coords(100, 100), 0));
                            boardCamera.zoom(0.03f);
                        }
                        if (frames() == 165) {
                            int closeupDraws = profiler.getDrawCalls();
                            profiler.disable();
                            assertTrue(overviewChunks > 0 && chunksDrawn > 0 && chunksDrawn < overviewChunks / 4,
                                  "Closeups must cull offscreen chunks: " + chunksDrawn + " chunks drawn vs "
                                        + overviewChunks + " in the overview");
                            GpuBoardTestUi.capture(new File(output, "large-map-closeup.png"));
                            System.out.printf("200x200 native: %.2fs total, "
                                        + "overview %.1fms/frame (%d chunks, %d GL draws), "
                                        + "closeup %.1fms/frame (%d chunks, %d GL draws), "
                                        + "peak sampled heap %.1f / %.0f MiB, %s%n",
                                  (now - started) / 1e9, overviewMillis / 50, overviewChunks, overviewDraws,
                                  closeupMillis / 50, chunksDrawn, closeupDraws,
                                  peakHeap / 1048576.0, runtime.maxMemory() / 1048576.0,
                                  Gdx.gl.glGetString(GL20.GL_RENDERER));
                            // Outside the timing windows: distinguish retained data from temporary build garbage.
                            System.gc();
                            System.out.printf("200x200 post-GC heap: %.1f MiB%n",
                                  (runtime.totalMemory() - runtime.freeMemory()) / 1048576.0);
                            Gdx.app.exit();
                        }
                    } catch (Throwable error) {
                        failure.set(error);
                        profiler.disable();
                        Gdx.app.exit();
                    }
                }
            }, GpuBoardWindow.configuration(false));
        }
        if (failure.get() != null) {
            throw new AssertionError("Full-size GPU board failed", failure.get());
        }
    }
}
