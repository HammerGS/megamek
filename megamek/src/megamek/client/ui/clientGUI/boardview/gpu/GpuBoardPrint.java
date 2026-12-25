/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import megamek.client.ui.Messages;
import megamek.common.planetaryConditions.Atmosphere;
import megamek.common.planetaryConditions.AtmosphericTaint;

/** A whole-board print snapshot, rendered in bounded tiles with the board's existing 3D renderer and assets. */
final class GpuBoardPrint {
    /**
     * Official mapsheet hex: 1.5 inches corner-to-corner by 1.3 inches flat-to-flat, at 200 DPI.
     * The 18-by-22-inch map on page 2 of Catalyst's BattleForce MapPack preview has a 1.125-inch column pitch
     * and a 1.3-inch row pitch: https://d1vzi28wh99zvq.cloudfront.net/pdf_previews/114190-sample.pdf.
     * The JPEG states this density; print at 100%, without fit-to-page scaling.
     */
    static final int HEX_WIDTH_PIXELS = 300;
    static final int PIXELS_PER_HEX = 260;
    static final int DPI = 200;
    static final int TILE_SIZE = 1024;

    /** The Vulkan readback contains one top-down RGBA tile followed by its reversed-depth plane. */
    interface Tiles {
        ByteBuffer render() throws IOException;
    }

    /** Captured on the EDT. Only the render thread consumes the scene; callbacks marshal their own results. */
    record Request(BoardScene scene, Path target, Runnable completed, Consumer<Exception> failed) { }

    /** The step the print runs, as its progress bar names it, and that step's share done. */
    record Progress(String step, float done) { }

    private final Request request;
    private final BoardAtmosphere.Settings lighting;
    private final BoardCamera camera = new BoardCamera();
    private GpuPrintJpeg jpeg;
    /** One thread encodes a finished band of tile rows while the next renders, so at most two bands are in memory. */
    private ExecutorService encoder;
    private Future<BufferedImage> encoding;
    private BufferedImage band;
    private int printWidth, printHeight;
    private int x, y, tiles, total;
    private volatile Progress progress = new Progress(Messages.getString("GpuBoard.print.preparing"), 0);
    private volatile boolean finished, cancelled;

    GpuBoardPrint(Request request, BoardAtmosphere.Settings conditions) {
        this.request = request;
        lighting = lightingOnly(conditions);
    }

    BoardCamera camera() { return camera; }
    BoardAtmosphere.Settings lighting() { return lighting; }
    boolean cancelled() { return cancelled; }

    void fail(Exception error) {
        if (finished) { return; }
        finished = true;
        dispose();
        request.failed().accept(error);
    }

    /** Keep the chosen sun/moon and exposure, with clear, dry air and no animated weather or cloud shadows. */
    static BoardAtmosphere.Settings lightingOnly(BoardAtmosphere.Settings conditions) {
        return new BoardAtmosphere.Settings(conditions.hour(), 0, 0, BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT,
              0, conditions.exposure(), BoardAtmosphere.Effects.NONE, Atmosphere.STANDARD, 25,
              conditions.moonlight(), AtmosphericTaint.BREATHABLE, conditions.gravity());
    }

    /** On the print worker. Encode the preceding band while recording and copying the next tile. */
    void render(Tiles renderer, boolean space) throws IOException {
        if (cancelled) { return; }
        initialize();
        while (!cancelled && y < printHeight) {
            renderTile(renderer, space);
            progress = new Progress(Messages.getString("GpuBoard.print.rendering"), ++tiles / (float) total);
        }
        if (cancelled) { return; }
        progress = new Progress(Messages.getString("GpuBoard.print.writing"), 1);
        encoded();
        jpeg.close();
        jpeg = null;
        finished = true;
        request.completed().run();
    }

    /** The tile drawn next: its left and top edge, its size and the print's width and height, in print pixels. */
    int[] tile() {
        return new int[] { x, y, TILE_SIZE, printWidth, printHeight };
    }

    private void initialize() throws IOException {
        BoardScene scene = request.scene();
        long width = ((long) scene.width() * 3 + 1) * HEX_WIDTH_PIXELS / 4;
        long height = ((long) scene.height() * 2 + 1) * PIXELS_PER_HEX / 2;
        if (width > GpuPrintJpeg.MAX_SIDE || height > GpuPrintJpeg.MAX_SIDE) {
            throw new IllegalArgumentException(Messages.getString("GpuBoard.print.tooLarge", width, height,
                  GpuPrintJpeg.MAX_SIDE));
        }
        printWidth = (int) width;
        printHeight = (int) height;
        total = Math.ceilDiv(printWidth, TILE_SIZE) * Math.ceilDiv(printHeight, TILE_SIZE);
        jpeg = new GpuPrintJpeg(request.target(), printWidth, printHeight, DPI, DPI);
        encoder = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("board-print-jpeg").factory());
    }

    private void camera(float zoomX, float zoomY) {
        var view = camera.camera;
        view.perspective = false;
        // The board's regular hex and the printed mapsheet's 1.5-by-1.3-inch hex differ slightly in aspect ratio.
        view.viewportWidth = TILE_SIZE * zoomX / zoomY;
        view.viewportHeight = TILE_SIZE;
        view.zoom = zoomY;
        // Keep ground in the middle of the print camera's depth range, including the tighter top-down projection.
        view.position.set((x + TILE_SIZE / 2f) * zoomX, -(y + TILE_SIZE / 2f) * zoomY, view.far * .5f);
        view.direction.set(0, 0, -1);
        view.up.set(0, 1, 0);
        view.update();
    }

    private void renderTile(Tiles renderer, boolean space) throws IOException {
        // Use the completed build's geometry even if tuning was changed while that build was pending.
        camera(BoardGeometry.width() / HEX_WIDTH_PIXELS, BoardGeometry.height() / PIXELS_PER_HEX);
        int width = Math.min(TILE_SIZE, printWidth - x);
        int height = Math.min(TILE_SIZE, printHeight - y);
        if (band == null) {
            try {
                band = new BufferedImage(printWidth, height, BufferedImage.TYPE_3BYTE_BGR);
            } catch (OutOfMemoryError failure) {
                throw new IllegalStateException(Messages.getString("GpuBoard.print.memory",
                      2L * printWidth * TILE_SIZE * 3 >> 20), failure);
            }
        }
        if (band.getHeight() > height) { band = band.getSubimage(0, 0, printWidth, height); }
        copy(renderer.render(), width, height, space);
        x += width;
        if (x == printWidth) {
            drawGrid();
            x = 0;
            y += height;
            // Only recycle rows after their encoder has finished. The last band may be shorter.
            var rows = band;
            band = encoding == null ? null : encoded();
            encoding = encoder.submit(() -> {
                jpeg.write(rows);
                return rows;
            });
        }
    }

    /** Draw a single continuous grid across the whole strip, including hexes split between render targets. */
    private void drawGrid() {
        float shade = BoardGeometry.gridShade();
        if (shade >= 1) { return; }
        int w = HEX_WIDTH_PIXELS, h = PIXELS_PER_HEX;
        var cell = new java.awt.Polygon(new int[] { 0, w / 4, 3 * w / 4, w, 3 * w / 4, w / 4 },
              new int[] { h / 2, 0, 0, h / 2, h, h }, 6);
        var paint = band.createGraphics();
        try {
            paint.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            // Neighbours stroke each inner edge twice.
            paint.setColor(new java.awt.Color(0f, 0f, 0f, 1 - (float) Math.sqrt(shade)));
            paint.setStroke(new java.awt.BasicStroke(1.5f));
            for (int col = 0; col < request.scene().width(); col++) {
                int left = col * 3 * w / 4, offset = (col & 1) * h / 2;
                int first = Math.max(0, (y - offset) / h - 1);
                for (int row = first; row < request.scene().height(); row++) {
                    int top = offset + row * h - y;
                    if (top > band.getHeight()) { break; }
                    paint.translate(left, top);
                    paint.draw(cell);
                    paint.translate(-left, -top);
                }
            }
        } finally { paint.dispose(); }
    }

    /** Crop while compositing. Empty ground prints white, while a space map keeps its sky even at zero depth. */
    private void copy(ByteBuffer readback, int width, int height, boolean space) {
        ByteBuffer rgba = readback.duplicate().order(ByteOrder.BIG_ENDIAN);
        byte[] bgr = ((DataBufferByte) band.getRaster().getDataBuffer()).getData();
        int depthOffset = TILE_SIZE * TILE_SIZE * 4;
        for (int line = 0; line < height; line++) {
            int from = line * TILE_SIZE * 4, to = (line * printWidth + x) * 3;
            for (int col = 0; col < width; col++, from += 4, to += 3) {
                int pixel = space || rgba.getInt(depthOffset + from) != 0 ? rgba.getInt(from) : 0xffffffff;
                int alpha = pixel & 0xff;
                if (alpha == 255) {
                    bgr[to] = (byte) (pixel >>> 8);
                    bgr[to + 1] = (byte) (pixel >>> 16);
                    bgr[to + 2] = (byte) (pixel >>> 24);
                } else {
                    bgr[to] = paper((byte) (pixel >>> 8), alpha);
                    bgr[to + 1] = paper((byte) (pixel >>> 16), alpha);
                    bgr[to + 2] = paper((byte) (pixel >>> 24), alpha);
                }
            }
        }
    }

    /** The running step and its share done, for the view's progress bar. */
    Progress progress() { return progress; }

    /** Stops before the next tile. Disposal deletes an unfinished file and reports cancellation. */
    void cancel() { cancelled = true; }

    private static byte paper(byte channel, int alpha) {
        return (byte) (((channel & 0xFF) * alpha + 255 * (255 - alpha) + 127) / 255);
    }

    /** Rethrows the last band's encoding failure on the render thread. */
    private BufferedImage encoded() {
        try {
            return encoding.get();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        } catch (ExecutionException failure) {
            throw failure.getCause() instanceof RuntimeException runtime ? runtime
                  : new IllegalStateException(failure.getCause().getMessage(), failure.getCause());
        }
    }

    /** Let the encoder finish its current rows before closing an incomplete file. */
    void dispose() {
        band = null;
        encoding = null;
        if (encoder != null) {
            encoder.close();
            encoder = null;
        }
        if (jpeg != null) {
            try { jpeg.close(); } catch (IOException ignored) { }
            jpeg = null;
        }
        if (!finished) {
            finished = true;
            request.failed().accept(new CancellationException("Board print cancelled"));
        }
    }
}
