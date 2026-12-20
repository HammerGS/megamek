/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;

import java.awt.event.InputEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;

import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.lobby.LobbyGameMaster;
import megamek.client.ui.clientGUI.boardview.BoardElectronicWarfare;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.toolkit.UiTip;
import megamek.common.ManeuverType;
import megamek.common.ToHitData;
import megamek.common.board.Coords;
import megamek.common.enums.MoveStepType;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import org.megamek.render.math.Color;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;

/** Compare the live corner card against the identical board at a fixed clock, including both picking planes. */
record VulkanUiCheck(VulkanBoardSession view, VulkanBuffer readback, ByteBuffer clean) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, Path output, String card) throws IOException {
        int width = view.target().width(), height = view.target().height();
        int bytes = width * height * 4;
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        // Every submission reuses the mapped buffer.
        var clean = ByteBuffer.allocate(3 * bytes).order(pixels.order()).put(0, pixels, 0, 3 * bytes);
        var check = new VulkanUiCheck(view, readback, clean);
        check.loading();
        check.hover(output);
        var beforePulse = GpuHost.window;
        check.pulse();
        if (GpuHost.window != beforePulse) { throw new AssertionError("Route pulse started a HUD host"); }
        view.ui().update(view.board(), false, false, card, 1, RulerModel.Snapshot.NONE);
        var first = check.draw();
        VulkanBoardPreview.save(first, output);
        int normal = check.coverage(first, 1);
        var colors = ByteBuffer.allocate(bytes).put(0, first, 0, bytes);
        if (!colors.equals(check.draw().slice(0, bytes))) {
            throw new AssertionError("Unchanged card flickered on redraw");
        }
        view.ui().update(view.board(), false, false, card, 1.5f, RulerModel.Snapshot.NONE);
        int large = check.coverage(check.draw(), 1.5f);
        if (large <= normal) { throw new AssertionError("Increasing UI scale did not enlarge the card"); }
        // Every glyph of this title is new to the atlas the earlier frames uploaded. Only a fresh upload inks it.
        view.ui().update(view.board(), false, false, "ΩΨЖЯĦŊ", 1, RulerModel.Snapshot.NONE);
        check.coverage(check.draw(), 1);
        view.ui().update(view.board(), false, false, "", 1, RulerModel.Snapshot.NONE);
        if (!clean.equals(check.draw())) { throw new AssertionError("Dismissing the card changed the board"); }
        check.blend();
        System.out.printf("Verified hex card at 1x and 1.5x (%d and %d pixels), glyphs added after the atlas upload, "
              + "stable picks and sRGB blending%n", normal, large);
    }

    private void hover(Path output) throws IOException {
        int w = view.target().width(), h = view.target().height();
        var board = view.board();
        var pick = board.selection(w / 2, h / 2, w, h);
        if (pick.coords() == null) { throw new AssertionError("Missing center hex for hover"); }
        view.ui().prepareOutline();
        view.ui().hover(board, pick);
        var pixels = draw();
        VulkanBoardPreview.save(pixels, output.resolveSibling(output.getFileName().toString()
              .replace("-card.png", "-hover.png")));
        int bytes = w * h * Integer.BYTES;
        var normal = ByteBuffer.allocate(bytes).order(clean.order()).put(0, pixels, 0, bytes);
        if (!normal.equals(draw().slice(0, bytes))) { throw new AssertionError("Hover flickered on redraw"); }

        float above = BoardTacticalGeometry.floatingZ(board.scene(), pick.coords()) + 3 * BoardGeometry.level();
        view.ui().hover(board, new GpuBoardClicks.Pick(pick.coords(), pick.entityId(), above, true));
        var raised = draw();
        int changed = 0, shifted = 0;
        for (int p = 0; p < bytes; p += 4) {
            if (normal.getInt(p) != clean.getInt(p)) { changed++; }
            if (normal.getInt(p) != raised.getInt(p)) { shifted++; }
        }
        if (changed < 6 || shifted < 6 || changed > w * h / 8) {
            throw new AssertionError("Unexpected hover coverage " + changed + ", changed floor " + shifted);
        }
        var at = pick.coords();
        var adjacent = at.allAdjacent().stream().filter(c -> board.scene().tile(c) != null).findFirst().orElseThrow();
        var cells = List.of(at, adjacent);
        view.ui().brush(board, at, cells, GpuEditorPreview.Data.NONE);
        var white = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        if (white.equals(normal)) { throw new AssertionError("Brush lost its second hex"); }
        var deck = new GpuEditorPreview.DeckOutline(adjacent, board.scene().tile(adjacent).elevation() + 1, false);
        var preview = new GpuEditorPreview.Data(at, true, List.of(at), Map.of(), List.of(), 0, "",
              List.of(adjacent), List.of(deck), Map.of(), true);
        view.ui().brush(board, at, cells, preview);
        var marked = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        if (marked.equals(white) || !marked.equals(draw().slice(0, bytes))) {
            throw new AssertionError("Unstable editor erase and route outlines");
        }
        var labelled = new GpuEditorPreview.Data(at, true, List.of(at), Map.of(), List.of(), 0, "Erase ⌃",
              List.of(adjacent), List.of(deck), Map.of(), true);
        view.ui().brush(board, at, cells, labelled);
        view.ui().update(board, false, false, "", 1, RulerModel.Snapshot.NONE);
        var caption = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        if (marked.equals(caption) || !caption.equals(draw().slice(0, bytes))) {
            throw new AssertionError("Missing or unstable native brush label");
        }
        view.ui().update(board, false, false, "", 1.5f, RulerModel.Snapshot.NONE);
        if (caption.equals(draw().slice(0, bytes))) { throw new AssertionError("Brush label ignored UI scale"); }
        view.ui().brush(board, adjacent, cells, preview);
        view.ui().update(board, false, false, "", 1, RulerModel.Snapshot.NONE);
        if (!white.equals(draw().slice(0, bytes))) { throw new AssertionError("Stale editor preview"); }
        view.ui().hover(board, pick);
        if (!normal.equals(draw().slice(0, bytes))) { throw new AssertionError("Brush survived tool change"); }
        int buried = buried(board);
        view.ui().hover(board, GpuBoardClicks.Pick.NONE);
        if (!clean.equals(draw())) { throw new AssertionError("Hover survived pointer exit"); }
        System.out.printf("Verified hover (%d pixels), raised floor (%d changed pixels), brush outlines and all six "
              + "edges of a ring with %d of 18 samples behind the scene%n", changed, shifted, buried);
    }

    /** Hover a hex whose ring the scene partly hides. Its hidden stretches still draw, faded, on every edge. */
    private int buried(VulkanBoardRenderer board) {
        var scene = board.scene();
        int w = view.target().width(), h = view.target().height();
        for (var tile : scene.tiles()) {
            var at = tile.coords();
            var center = BoardGeometry.center(at, 0);
            float z = BoardTacticalGeometry.floatingZ(scene, at);
            var samples = new ArrayList<Vector3>();
            for (int edge = 0; edge < 6; edge++) {
                var a = BoardGeometry.inset(BoardGeometry.corner(at, 0, edge), center, GpuHexHover.HOVER_HEX_INSET);
                var b = BoardGeometry.inset(BoardGeometry.corner(at, 0, (edge + 1) % 6), center,
                      GpuHexHover.HOVER_HEX_INSET);
                for (float t : new float[] { .25f, .5f, .75f }) {
                    var point = a.cpy().lerp(b, t);
                    point.z = z;
                    samples.add(pixel(point));
                }
            }
            if (samples.stream().anyMatch(p -> p.x < 3 || p.y < 3 || p.x >= w - 3 || p.y >= h - 3)) { continue; }
            int hidden = (int) samples.stream().filter(this::behind).count();
            if (hidden < 3 || hidden > samples.size() - 3) { continue; }
            view.ui().hover(board, new GpuBoardClicks.Pick(at, Entity.NONE, Float.NaN, true));
            var pixels = draw();
            for (var p : samples) {
                if (!changedNear(pixels, p, 2)) { throw new AssertionError("Hover ring lost an edge at " + at); }
            }
            return hidden;
        }
        throw new AssertionError("No hover ring crosses the scene's depth");
    }

    /** A world point's output pixel, rows from the top, with its reversed depth. */
    private Vector3 pixel(Vector3 world) {
        var p = world.cpy().prj(new Matrix4(view.board().projection()));
        return p.set((1 + p.x) * view.target().width() / 2, (1 - p.y) * view.target().height() / 2, p.z);
    }

    /** Whether the clean scene is nearer than the point at its pixel. */
    private boolean behind(Vector3 pixel) {
        int w = view.target().width(), bytes = w * view.target().height() * 4;
        return clean.getFloat(2 * bytes + 4 * ((int) pixel.y * w + (int) pixel.x)) > pixel.z * 1.001f;
    }

    private boolean changedNear(ByteBuffer pixels, Vector3 pixel, int reach) {
        int w = view.target().width();
        for (int y = (int) pixel.y - reach; y <= (int) pixel.y + reach; y++) {
            for (int x = (int) pixel.x - reach; x <= (int) pixel.x + reach; x++) {
                if (pixels.getInt(4 * (y * w + x)) != clean.getInt(4 * (y * w + x))) { return true; }
            }
        }
        return false;
    }

    private void loading() throws IOException {
        var host = GpuHost.window;
        int w = view.target().width(), h = view.target().height();
        int bytes = w * h * Integer.BYTES;
        var progress = new VulkanLoadProgress(4, 3);
        progress.task.begin("sections", progress.count());
        progress.start().begin("models", 64);
        var nextJob = progress.start();
        nextJob.begin("masks", 3);
        nextJob.advance();
        view.ui().loading(progress, null, 1);
        var first = ByteBuffer.allocate(bytes).order(clean.order()).put(0, draw(), 0, bytes);
        if (GpuHost.window != host) { throw new AssertionError("Loading the board started a HUD host"); }
        progress.finish();
        var state = progress.snapshot();
        var status = state.details().getFirst();
        if (state.percent() != 8 || state.sections().states().getFirst() != TerrainLoadProgress.SectionState.READY
              || state.sections().states().get(1) != TerrainLoadProgress.SectionState.LOADING
              || status.section() != 2 || state.sections().number(1) != status.section()
              || status.step().completed() != 1 || !status.step().task().equals("masks")) {
            throw new AssertionError("Section tasks disagree with the grid " + state);
        }
        view.ui().loading(progress, null, 1);
        var next = draw();
        int ready = tinted(next, GpuLoadingGrid.READY, 4);
        // The 1/12 meter fill adds only 140 pixels. Require a filled hexagon as well.
        if (ready - tinted(first, GpuLoadingGrid.READY, 4) < Math.min(w, 520)) {
            throw new AssertionError("Finished map section did not turn mint");
        }
        int changed = 0;
        for (int p = 0; p < bytes; p += 4) {
            if (first.getInt(p) != next.getInt(p)) { changed++; }
        }
        if (changed < Math.min(w, 520) || changed > w * h / 3) {
            throw new AssertionError("Unexpected loading region " + changed + " pixels");
        }
        // The last cell in column one and the first in column two must have consecutive task numbers.
        progress.start();
        progress.finish();
        progress.start();
        var boundary = progress.snapshot();
        if (boundary.details().getFirst().section() != 3 || boundary.details().getLast().section() != 4
              || boundary.sections().number(boundary.sections().rows()) != 4) {
            throw new AssertionError("Section numbers skipped at the column boundary " + boundary);
        }
        var replacement = new VulkanLoadProgress(1, 1);
        view.ui().loading(replacement, null, 1);
        // The ready legend stays mint even when there are no finished cells.
        if (tinted(draw(), GpuLoadingGrid.READY, 4) >= ready) {
            throw new AssertionError("Stale ready section on reload");
        }
        view.ui().clear();
        if (!clean.equals(draw())) { throw new AssertionError("Loading overlay survived the first board frame"); }
        System.out.printf("Verified loading progress (%d changed pixels) and a clean first board frame%n", changed);
    }

    /** Drive two real source publications and read the overlay at both endpoints and along the segment. */
    static void ruler(VulkanBoardSession view, BoardCamera camera, GpuMapSource source, VulkanBuffer readback, Path output)
          throws IOException {
        var board = view.board();
        int w = view.target().width(), h = view.target().height();
        int bytes = 12 * w * h;
        var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
        var clean = ByteBuffer.allocate(bytes).order(pixels.order()).put(0, pixels, 0, bytes);
        var check = new VulkanUiCheck(view, readback, clean);
        int x = w * 3 / 8, y = h * 2 / 5;
        var a = board.pick(x, y, w, h);
        var b = board.pick(w - x, h - y, w, h);
        if (a == null || b == null || a.coords().equals(b.coords())) { throw new AssertionError("Need two ruler picks"); }
        var initial = source.takeFrame();
        var ray = VulkanCamera.ray(camera, x, y, w, h);
        if (VulkanInput.measure(source, initial, board, null, 0, ray)) {
            throw new AssertionError("Stole plain click");
        }
        VulkanInput.measure(source, initial, board, null, InputEvent.ALT_DOWN_MASK, ray);
        var pending = published(source);
        var first = pending.panels().los();
        if (!first.open() || first.pending() == 0 || !a.coords().equals(first.start().coords())) {
            throw new AssertionError("First ruler pick did not start a measurement");
        }
        view.ui().update(board, false, false, "", 1, first);
        check.draw();
        VulkanInput.measure(source, pending, board, null, 0, VulkanCamera.ray(camera, w - x, h - y, w, h));
        var frame = published(source);
        var los = frame.panels().los();
        if (los.pending() != 0 || !b.coords().equals(los.end().coords())
              || los.distance() != a.coords().distance(b.coords()) || frame.scene().tiles() != initial.scene().tiles()) {
            throw new AssertionError("Ruler lost the range or replaced the terrain");
        }
        view.ui().update(board, false, false, "", 1, los);
        var measured = check.draw();
        VulkanBoardPreview.save(measured, output);
        var from = BoardGeometry.center(a.coords(), los.start().absoluteHeight());
        var to = BoardGeometry.center(b.coords(), los.end().absoluteHeight());
        // Project before sampling. An elevated ruler's screen-space midpoint can differ from its world midpoint.
        var start = BoardCamera.project(camera.camera, from);
        var end = BoardCamera.project(camera.camera, to);
        float length = start.dst(end);
        float yellow = start.dst(BoardCamera.project(camera.camera,
              from.cpy().lerp(to, BoardRulerGeometry.modifierFrom(los.ruler()))));
        float red = start.dst(BoardCamera.project(camera.camera,
              from.cpy().lerp(to, BoardRulerGeometry.blockedFrom(los.ruler()))));
        for (var p : List.of(start, end)) {
            int at = 4 * ((int) (h - p.y) * w + (int) p.x);
            if (measured.getInt(at) == clean.getInt(at)) { throw new AssertionError("Missing ruler endpoint"); }
        }
        if (yellow > 30) {
            check.rulerPixel(measured, start.cpy().lerp(end, yellow * .5f / length), BoardRulerGeometry.CLEAR);
        }
        if (red - yellow > 30) {
            var middle = start.cpy().lerp(end, (yellow + red) * .5f / length);
            check.rulerPixel(measured, middle, BoardRulerGeometry.MODIFIED);
        }
        for (float d = red + 5; d + 23 < length; d += 16) {
            if (d < 15) { continue; }
            check.rulerPixel(measured, start.cpy().lerp(end, d / length), BoardRulerGeometry.BLOCKED);
            check.rulerPixel(measured, start.cpy().lerp(end, (d + 8) / length), 0);
        }
        var frozen = ByteBuffer.allocate(bytes / 3).put(0, measured, 0, bytes / 3);
        view.ui().update(board, false, false, "unrelated hover", 1, los);
        if (!frozen.equals(check.draw().slice(0, bytes / 3))) { throw new AssertionError("Unstable ruler"); }
        // Pan the endpoint under the default panel. The panel moves while the measured hex stays visible.
        var focus = camera.focus.cpy();
        var corner = VulkanCamera.ray(camera, w - 80, h - 74, w, h);
        var under = corner.getEndPoint(new Vector3(), (to.z - corner.origin.z) / corner.direction.z);
        camera.center(focus.cpy().add(to).sub(under));
        view.ui().update(board, false, false, "", 1, los);
        var moved = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
        var plain = ByteBuffer.allocate(bytes).order(moved.order()).put(0, moved, 0, bytes);
        var shifted = new VulkanUiCheck(view, readback, plain).draw();
        int left = 4 * ((h - 40) * w + 20), right = 4 * ((h - 40) * w + w - 20);
        if (shifted.getInt(left) == plain.getInt(left) || shifted.getInt(right) != plain.getInt(right)) {
            throw new AssertionError("Ruler panel obscured its endpoint");
        }
        camera.center(focus);
        view.ui().update(board, false, false, "", 1, los);
        if (!frozen.equals(check.draw().slice(0, bytes / 3))) { throw new AssertionError("Ruler did not follow camera"); }
        source.changeRuler(frame.boardGeneration(), RulerModel::clear);
        var cleared = published(source).panels().los();
        view.ui().update(board, false, false, "", 1, cleared);
        if (cleared.open() || !check.draw().equals(clean)) { throw new AssertionError("Ruler lingered after closing"); }
        System.out.printf("Verified %s from %s to %s, stable ruler and dismissal%n", GpuLosResult.range(los),
              a.coords().getBoardNum(), b.coords().getBoardNum());
        check.mapPreview(source, a.coords());
    }

    private void mapPreview(GpuMapSource source, Coords hex) throws IOException {
        var ui = view.ui();
        var hud = ui.battle(view, source, new GpuPlaybackHistory(new UnitPlayback()), null);
        int w = view.target().width(), h = view.target().height();
        source.inspect(hex);
        var frame = published(source);
        if (frame.tooltip().isEmpty()) { throw new AssertionError("No data for inspected hex"); }
        for (float scale : new float[] { 1, 1.5f }) {
            hud.prepare(frame, view.units(), GpuBoardClicks.Pick.NONE, false, 0, scale);
            ui.update(view.board(), false, false, frame.tooltip(), scale, RulerModel.Snapshot.NONE);
            var pixels = draw();
            if (ui.panel().empty() || hud.stage().getRoot().findActor("map-hex") != null) {
                throw new AssertionError("Map preview must draw one native card");
            }
            int gap = Math.round(GpuBoardHud.GAP * scale);
            int corner = 4 * ((h - gap - 1) * w + w - gap - 1);
            for (int c = 0; c < 3; c++) {
                if ((pixels.get(corner + c) & 255) < 220) {
                    throw new AssertionError("Missing map card corner at " + scale + "x, pixel "
                          + Integer.toHexString(pixels.getInt(corner)));
                }
            }
            print(hud, frame, scale);
            tooltip(hud);
        }
        source.inspect(null);
        ui.clear();
        System.out.println("Verified a single native hex card in the interactive map HUD at 1x and 1.5x");
        System.out.println("Verified native print cancellation, dragging out and losing focus at both scales");
        System.out.println("Verified Vulkan text in the Game Master tooltip and macOS fallback at both scales");
    }

    private void tooltip(VulkanBattleHud hud) {
        var stage = hud.stage();
        var seat = new LobbyGameMasterSeat(hud.ui.uiKit(), new LobbyGameMasterSeat.SeatActions() {
            @Override public void claim() { }
            @Override public void vote(boolean allow) { }
            @Override public void withdraw() { }
        }, false);
        seat.show(new LobbyGameMaster(LobbyGameMaster.Seat.HELD, "Alex⌃\uE000", "", List.of(), false));
        stage.addActor(seat);
        seat.pack();
        seat.setPosition((stage.getWidth() - seat.getWidth()) / 2, stage.getHeight() / 2);
        var button = seat.button();
        UiTip tip = null;
        for (var listener : button.getListeners()) {
            if (listener instanceof UiTip help) { tip = help; }
        }
        if (tip == null) { throw new AssertionError("Missing Game Master tooltip"); }
        tip.setInstant(true);
        var point = button.localToScreenCoordinates(new Vector2(button.getWidth() / 2, button.getHeight() / 2));
        stage.mouseMoved(Math.round(point.x), Math.round(point.y));
        stage.act(0);
        stage.act(1);
        if (!tip.getContainer().hasParent() || !(tip.getActor() instanceof VulkanTooltips.Body)) {
            throw new AssertionError("Hover did not create native tooltip text");
        }
        int bytes = view.target().width() * view.target().height() * 4;
        var nativeText = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        tip.setText(tip.text().replace("⌃\uE000", "^?"));
        if (!nativeText.equals(draw().slice(0, bytes))) { throw new AssertionError("Tooltip fallback changed the text"); }
        tip.getActor().setVisible(false);
        if (nativeText.equals(draw().slice(0, bytes))) { throw new AssertionError("Tooltip frame was empty"); }
        tip.hide();
        seat.remove();
        stage.act(1);
    }

    private void print(VulkanBattleHud hud, BoardSource.Frame frame, float scale) throws IOException {
        int w = view.target().width(), h = view.target().height(), bytes = w * h * 4;
        int x = w / 2 + Math.round(115 * scale), y = h - Math.round(103 * scale);
        var request = new GpuBoardPrint.Request(frame.scene(), Path.of("unused.jpg"),
              () -> { throw new AssertionError("Unexpected print completion"); }, failure -> { });
        var job = new GpuBoardPrint(request, BoardAtmosphere.DEFAULTS);
        try {
            hud.print(job);
            view.ui().update(view.board(), false, false, "", scale, RulerModel.Snapshot.NONE);
            var before = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
            if (!hud.hit(x, y) || !hud.press(w / 2, y, 0)) { throw new AssertionError("Print card let a click through"); }
            hud.release(x, y, 0);
            hud.movePointer(x, y);
            view.ui().update(view.board(), false, false, "", scale, RulerModel.Snapshot.NONE);
            if (before.equals(draw().slice(0, bytes))) { throw new AssertionError("No highlight on Cancel"); }
            if (!hud.press(x, y, 0)) { throw new AssertionError("Could not press Cancel"); }
            hud.release(0, 0, 0);
            hud.press(x, y, 0);
            hud.focusLost();
            hud.release(x, y, 0);
            if (job.cancelled()) { throw new AssertionError("Cancelled an interrupted click"); }
            hud.press(x, y, 0);
            hud.release(x, y, 0);
            if (!job.cancelled()) { throw new AssertionError("Cancel did not reach the print job"); }
        } finally {
            hud.print(null);
            job.dispose();
        }
        view.ui().update(view.board(), false, false, "", scale, RulerModel.Snapshot.NONE);
        draw();
        if (hud.hit(x, y)) { throw new AssertionError("Dismissed print card still intercepts the board"); }
    }

    /** Sample the center of a stroke or the undisturbed board between two dashes. */
    private void rulerPixel(ByteBuffer pixels, org.megamek.render.math.Vector2 p, int rgba) {
        int at = 4 * ((int) (view.target().height() - p.y) * view.target().width() + (int) p.x);
        if (rgba == 0) {
            if (pixels.getInt(at) != clean.getInt(at)) { throw new AssertionError("Solid blocked line"); }
            return;
        }
        for (int c = 0; c < 3; c++) {
            if (Math.abs((pixels.get(at + c) & 255) - (rgba >>> (24 - c * 8) & 255)) > 2) {
                throw new AssertionError("Wrong ruler color at " + p);
            }
        }
    }

    private static BoardSource.Frame published(GpuMapSource source) throws IOException {
        onSwing(() -> { });
        return source.takeFrame();
    }

    static void onSwing(Runnable task) throws IOException {
        try {
            SwingUtilities.invokeAndWait(task);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } catch (InvocationTargetException error) {
            throw new IOException(error.getCause());
        }
    }

    static void tactical(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path output)
          throws IOException {
        var board = view.board();
        var scene = board.scene();
        for (int turn = 0; turn < 2; turn++) {
            if (turn == 1) { camera.orbit(60, 0); }
            var plain = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            int bytes = plain.remaining();
            var original = ByteBuffer.allocate(bytes).order(plain.order()).put(0, plain, 0, bytes);
            var check = new VulkanUiCheck(view, readback, original);
            view.ui().update(board, false, true, "", 1, RulerModel.Snapshot.NONE);
            var pixels = check.draw();
            if (turn == 0) { VulkanBoardPreview.save(pixels, output); }
            int chips = check.depthChips(camera, pixels);
            var outlined = ByteBuffer.allocate(bytes / 3).put(0, pixels, 0, bytes / 3);
            view.ui().update(board, false, false, "", 1, RulerModel.Snapshot.NONE);
            if (chips > 0 && outlined.equals(check.draw().slice(0, bytes / 3))) {
                throw new AssertionError("Disabling label outlines left identical pixels");
            }
            view.ui().update(board, false, true, "", 1, RulerModel.Snapshot.NONE);
            if (!outlined.equals(check.draw().slice(0, bytes / 3))) {
                throw new AssertionError("Tactical label redraw was not stable");
            }
            System.out.printf("Verified tactical text at %d degrees with %d water labels%n", turn * 60, chips);
            if (turn == 0) {
                view.ui().clear();
                check.ground(scene);
                view.ui().clear();
            }
        }
        camera.orbit(-60, 0);
        camera.fit(scene);
        view.ui().clear();
    }

    /** A water chip must be centered on the projected hex even when rotated. */
    private int depthChips(BoardCamera camera, ByteBuffer pixels) {
        int width = view.target().width(), height = view.target().height(), count = 0;
        for (var tile : view.board().scene().tiles()) {
            if (!tile.liquid().present() || tile.waterDepth() <= 0 || tile.frozen()) { continue; }
            var center = new Vector3(BoardGeometry.centerX(tile.coords()), BoardGeometry.centerY(tile.coords()),
                  tile.elevation() * BoardGeometry.level()).prj(camera.camera.combined);
            int cx = Math.round((1 + center.x) * width * .5f), cy = Math.round((1 - center.y) * height * .5f);
            int half = Math.round(12 / camera.camera.zoom);
            if (half < 3 || cx < half || cy < half || cx + half >= width || cy + half >= height) { continue; }
            int changed = 0;
            for (int y = cy - half; y <= cy + half; y++) {
                for (int x = cx - half; x <= cx + half; x++) {
                    int p = 4 * (y * width + x);
                    if (pixels.getInt(p) != clean.getInt(p)) { changed++; }
                }
            }
            if (changed < 3) { throw new AssertionError("Missing tactical depth at " + tile.coords()); }
            count++;
        }
        return count;
    }

    /** Real ground shaders, changing only board commands. draw() also checks the two unchanged picking planes. */
    private void ground(BoardScene scene) throws IOException {
        var hex = new Coords(scene.width() / 2, scene.height() / 2);
        var tile = scene.tile(hex);
        if (tile == null || scene.tiles().size() < 7) { return; }
        var ui = view.ui();
        var board = view.board();
        var plain = new BoardSource.Frame(scene, List.of(), null, List.of(), "", null, 0, "", board.atmosphere());
        var overlays = BoardSource.UiPreferences.Overlays.DEFAULTS;
        int bytes = clean.remaining() / 3;
        ui.mapMarks(board, plain, overlays, 0);
        var grid = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        if (!grid.equals(draw().slice(0, bytes))) { throw new AssertionError("Tactical grid changed on redraw"); }
        int lowest = scene.tiles().stream().mapToInt(BoardScene.Tile::elevation).min().orElseThrow();
        if (scene.tiles().stream().anyMatch(t -> !t.liquid().present() && t.elevation() > lowest)) {
            ui.mapMarks(board, plain, new BoardSource.UiPreferences.Overlays(true, true, true, true, true, true,
                  false, false, true, true), 0);
            if (grid.equals(draw().slice(0, bytes))) { throw new AssertionError("No tactical level shading"); }
        }
        var arc = new GpuBattleStatus.Arc(1, hex, Map.of(hex.translated(0), ToHitData.SIDE_REAR,
              hex.translated(1), ToHitData.SIDE_LEFT, hex.translated(2), ToHitData.SIDE_FRONT));
        var status = new GpuBattleStatus.Snapshot(1, plain.status().phase(), true, 1, 1, List.of(), -1,
              List.of(), List.of(), false, List.of(), arc, List.of());
        var sides = new BoardSource.Frame(scene, List.of(), null, List.of(), "", null, 0, "", board.atmosphere(),
              plain.reports(), status, plain.panels());
        ui.mapMarks(board, sides, overlays, 0);
        if (grid.equals(draw().slice(0, bytes))) { throw new AssertionError("No rear or side arc shading"); }
        ui.mapMarks(board, plain, overlays, 0);
        if (!grid.equals(draw().slice(0, bytes))) { throw new AssertionError("Stale rear arc"); }

        var center = BoardTacticalGeometry.centre(hex);
        var fill = BoardTacticalGeometry.fill(BoardTacticalGeometry.ring(0, 2), center, 0xffd0c048,
              BoardTactical.Playback.HIDE_DURING_MOVEMENT, new BoardTactical.HexBorder(center, 0, 2, 1, true), center);
        var zone = plain.withScene(new BoardScene(scene.boardId(), scene.width(), scene.height(), scene.tiles(),
              scene.units(), scene.plannedPath(), scene.selectedId(), scene.phase(), scene.commands(), scene.light(),
              List.of(), List.of(), List.of(), new BoardTactical(List.of(fill), List.of())));
        ui.mapMarks(board, zone, overlays, 0);
        var first = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        ui.mapMarks(board, zone, overlays, .5f);
        if (first.equals(draw().slice(0, bytes))) { throw new AssertionError("Static deployment dashes"); }
        ui.mapMarks(board, plain, overlays, 0);
        if (!grid.equals(draw().slice(0, bytes))) { throw new AssertionError("Stale deployment border"); }
        System.out.println("Verified ground marks, level shading, arcs, scrolling deployment dashes and clear");
    }

    /** Vary only the board drawing commands over the same settled actors, lighting, camera and clock. */
    void firing(BoardSource.Frame frame, VulkanPlayback timeline, BoardScene.Combat shot) throws IOException {
        var units = view.units();
        int uploads = units.uploadedRuns(), shadows = units.shadowPasses();
        var state = new GpuHudState(timeline.history);
        var from = shot.attacker().location();
        var to = shot.target().location();
        var border = new BoardScene.RangeBorder(from.coords(), 63, Color.rgb888(Color.MAGENTA), "S");
        var line = new BoardScene.FiringLine(new BoardScene.Waypoint(from.coords(), from.elevation() + 1, 0),
              new BoardScene.Waypoint(to.coords(), to.elevation() + 1, 0), Color.rgb888(Color.YELLOW),
              false, shot.attacker().id(), TargetKey.unit(shot.target().id()));
        var declared = fireCommands(frame, List.of(line), List.of());
        var clear = fireCommands(frame, List.of(), List.of());
        try {
            marks(fireCommands(frame, List.of(), List.of(border)), state);
            // At 85% opacity the top rail can retain up to 108 sRGB levels from a white background.
            int walls = tinted(draw(), Color.MAGENTA, 112);
            marks(clear, state);
            if (walls < 64 || !clean.equals(draw())) { throw new AssertionError("Range wall pixels " + walls); }
            botOrders(clear, state, shot);
            arrivals(clear, state, to.coords());
            minefield(clear, state, timeline.playback.minefields, to.coords());
            flight(clear, state, shot.attacker());
            field(clear, state, shot.attacker());
            physical(clear, state, shot.attacker());

            marks(declared, state);
            int arrows = tinted(draw(), UiTheme.MINT, 3);
            if (arrows < 32) { throw new AssertionError("Firing arrow pixels " + arrows); }
            timeline.playback.review(shot);
            marks(declared, state);
            if (!clean.equals(draw())) { throw new AssertionError("Declared arrow remained during combat"); }
            timeline.playback.review(null);
            marks(declared, state);
            if (arrows != tinted(draw(), UiTheme.MINT, 3)) {
                throw new AssertionError("Arrow did not return");
            }
            marks(clear, state);
            if (!clean.equals(draw()) || uploads != units.uploadedRuns() || shadows != units.shadowPasses()) {
                throw new AssertionError("Firing overlays changed the board, unit uploads or shadows");
            }
            System.out.printf("Verified %d range wall and %d firing arrow pixels, including combat suppression%n",
                  walls, arrows);
            plotted(clear, state, shot.attacker());
            links(frame, timeline, shot);
            illumination(frame, timeline, to.coords());
        } finally {
            timeline.playback.review(null);
            units.clearMarks();
        }
    }

    private static BoardSource.Frame effects(BoardSource.Frame frame, List<BoardScene.Designation> tags,
          List<BoardScene.StarShell> shells) {
        var s = frame.scene();
        return frame.withScene(new BoardScene(s.boardId(), s.width(), s.height(), s.tiles(), s.units(),
              s.plannedPath(), s.selectedId(), s.phase(), s.commands(), s.light(), s.firingLines(), s.rangeBorders(),
              s.markers(), s.tactical(), s.rangeLabels(), s.fieldOfView(), s.electronicWarfare(), tags, shells,
              s.ground()));
    }

    /** A master link and a peer network both follow the visibility switch. TAG remains until the scene drops it. */
    private void links(BoardSource.Frame frame, VulkanPlayback timeline, BoardScene.Combat shot) {
        var board = view.board();
        var a = shot.attacker();
        var b = shot.target();
        var ally = frame.scene().units().stream().filter(unit -> unit.id() != a.id() && unit.id() != b.id())
              .findFirst().orElseThrow();
        var status = frame.status();
        for (var kind : List.of(GpuBattleStatus.Link.Kind.C3, GpuBattleStatus.Link.Kind.C3_NETWORK)) {
            var links = List.of(new GpuBattleStatus.Link(a.id(), ally.id(), kind));
            board.status(new GpuBattleStatus.Snapshot(status.round(), status.phase(), status.myTurn(),
                  status.localPlayerId(), status.actorId(), status.turns(), status.turnIndex(), status.units(),
                  status.initiative(), status.turnOrderHidden(), links, status.arc(), status.incoming(),
                  status.emplacementsOnly()));
            board.unitLinks(true);
            if (clean.equals(draw()) || board.combatDraws() == 0) { throw new AssertionError("Invisible " + kind); }
            board.unitLinks(false);
            if (!clean.equals(draw()) || board.combatDraws() != 0) { throw new AssertionError("Stale " + kind); }
        }
        board.status(status);
        var tag = new BoardScene.Designation(a.id(), a.location(), b.id(), b.location());
        var tagged = effects(frame, List.of(tag), frame.scene().starShells());
        for (int hold = 0; hold < 2; hold++) {
            timeline.accept(tagged, 0, false);
            if (!timeline.apply(board, false) || clean.equals(draw()) || board.combatDraws() == 0) {
                throw new AssertionError("Missing held designation");
            }
        }
        timeline.accept(frame, 0, false);
        board.unitLinks(true);
        if (!timeline.apply(board, false) || !clean.equals(draw())) { throw new AssertionError("Stale designation"); }
        System.out.println("Verified C3 and peer network links and persistent TAG with unit links off");
    }

    /** No new unit pose accompanies a flare appearing, then burning out. Both changes must reach the renderer. */
    private void illumination(BoardSource.Frame frame, VulkanPlayback timeline, Coords hex) {
        var lit = effects(frame, frame.scene().designations(), List.of(new BoardScene.StarShell(hex, 1, 3, true)));
        var board = view.board();
        timeline.accept(frame, 0, false);
        timeline.apply(board, false);
        timeline.accept(lit, 0, false);
        if (!timeline.apply(board, false)) { throw new AssertionError("Flare replaced the roster"); }
        var pixels = draw();
        int tile = VulkanScene.id(frame.scene(), hex), brighter = 0;
        int bytes = view.target().width() * view.target().height() * 4;
        for (int p = 0; p < bytes; p += 4) {
            if (pixels.getInt(p + bytes) == tile && (pixels.get(p) & 255) > (clean.get(p) & 255)) { brighter++; }
        }
        if (brighter < 64 || board.combatDraws() < 3) {
            throw new AssertionError("Missing flare, canopy or light pool on a stationary board");
        }
        timeline.accept(frame, 0, false);
        timeline.apply(board, false);
        VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 2);
        if (board.combatDraws() != 0 || !clean.equals(draw())) { throw new AssertionError("Stale flare"); }
        System.out.printf("Verified flare, canopy, %d illuminated ground pixels and burnout%n", brighter);
    }

    private static BoardSource.Frame jammed(BoardSource.Frame frame, BoardScene.Unit unit) {
        var s = frame.scene();
        var hex = unit.location().coords();
        var source = new BoardElectronicWarfare.Source(unit.id(), hex, false, true, false, false, Set.of(hex));
        var cells = new ArrayList<>(java.util.Collections.nCopies(s.width() * s.height(), 0));
        cells.set(hex.getX() * s.height() + hex.getY(), BoardElectronicWarfare.ENEMY_ECM
              | BoardElectronicWarfare.JAMMED | (1 << BoardElectronicWarfare.COUNT_SHIFT));
        var field = new BoardElectronicWarfare(s.width(), s.height(), cells, List.of(source), 128);
        return frame.withScene(new BoardScene(s.boardId(), s.width(), s.height(), s.tiles(), s.units(),
              s.plannedPath(), s.selectedId(), s.phase(), s.commands(), s.light(), s.firingLines(), s.rangeBorders(),
              s.markers(), s.tactical(), s.rangeLabels(), s.fieldOfView(), field));
    }

    /** Hover opens a field on the same terrain. Removing the field must leave no draped geometry. */
    private void field(BoardSource.Frame frame, GpuHudState state, BoardScene.Unit unit) throws IOException {
        var active = jammed(frame, unit);
        var hex = unit.location().coords();
        marks(active, state);
        int bytes = view.target().width() * view.target().height() * 4;
        var closed = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        view.units().marks(view.ui(), active, state, unit.id(), hex, BoardSource.UiPreferences.Overlays.DEFAULTS);
        var opened = draw();
        if (clean.equals(opened) || closed.equals(opened.slice(0, bytes))) {
            throw new AssertionError("Missing hovered E(C)CM field");
        }
        marks(frame, state);
        if (!clean.equals(draw())) { throw new AssertionError("Stale E(C)CM field"); }
        System.out.println("Verified E(C)CM field hover and removal with unchanged picks and depth");
    }

    /** Change one tactical setting at a time. Every draw also compares both picking planes against the base frame. */
    void tacticalOverlays(BoardSource.Frame frame, GpuHudState state, ByteBuffer image) throws IOException {
        int bytes = view.target().width() * view.target().height() * 4;
        var badges = ByteBuffer.allocate(bytes).put(0, image, 0, bytes);
        var units = view.units();
        units.marks(view.ui(), frame, state, Entity.NONE, null,
              new BoardSource.UiPreferences.Overlays(false, true, true, true, false, true, false, false, true, true));
        if (badges.equals(draw().slice(0, bytes))) { throw new AssertionError("Status badges switch ignored"); }
        marks(frame, state);
        if (!badges.equals(draw().slice(0, bytes))) { throw new AssertionError("Status badges did not return"); }

        var active = jammed(frame, frame.scene().units().getFirst());
        marks(active, state);
        var hatched = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        units.marks(view.ui(), active, state, Entity.NONE, null,
              new BoardSource.UiPreferences.Overlays(true, true, true, false, false, true, false, false, true, true));
        var border = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        if (hatched.equals(border) || badges.equals(border)) { throw new AssertionError("Missing ECM hatch or edge"); }
        units.marks(view.ui(), active, state, Entity.NONE, null,
              new BoardSource.UiPreferences.Overlays(true, true, false, false, false, true, false, false, true, true));
        if (border.equals(draw().slice(0, bytes))) { throw new AssertionError("ECM fields switch ignored"); }
        marks(frame, state);
        if (!badges.equals(draw().slice(0, bytes))) { throw new AssertionError("Stale tactical ECM field"); }
        System.out.println("Verified tactical status badges, ECM outlines and jamming hatch with unchanged picks");
    }

    /** A physical attack rings the six hexes around the attacker and nothing further out. */
    private void physical(BoardSource.Frame frame, GpuHudState state, BoardScene.Unit attacker) throws IOException {
        var p = frame.panels();
        var options = new GpuPhysicalOptions.Snapshot(true, attacker.id(), Entity.NONE, List.of(), List.of());
        marks(withPanels(frame, new GpuHudData(p.phase(), p.move(), p.fire(), options, p.record(), p.preview(),
              p.chat(), p.toasts(), p.los(), p.players(), p.ownRecord(), p.bots(), p.botRoutes(), p.botGround())),
              state);
        var pixels = draw();
        int w = view.target().width(), h = view.target().height(), bytes = w * h * 4;
        // Rings leave the picking depth untouched. On a cliff, the ground behind a raised edge can be
        // several hexes away. Check each triangle's footprint in world space and its coverage on screen.
        var hex = attacker.location().coords();
        var scene = frame.scene();
        var surfaces = new BoardSurface.Cache();
        surfaces.installed(view.board().picking().surfaces()::get);
        record Face(int side, Vector3 a, Vector3 b, Vector3 c) {
            boolean covers(float x, float y) {
                return Intersector.isPointInTriangle(x, y, a.x, a.y, b.x, b.y, c.x, c.y);
            }
        }
        var faces = new ArrayList<Face>();
        GpuBoardMarks.Triangle check = (a, b, c, color, alpha) -> {
            var tile = BoardGeometry.tile(scene, a.x, a.y);
            if (tile == null || hex.distance(tile.coords()) != 1 || !BoardGeometry.contains(tile.coords(), b.x, b.y)
                  || !BoardGeometry.contains(tile.coords(), c.x, c.y)) {
                throw new AssertionError("Physical ring outside a single neighbour of " + hex);
            }
            faces.add(new Face(hex.direction(tile.coords()), pixel(a), pixel(b), pixel(c)));
        };
        BoardActionGeometry.draw(scene, surfaces, GpuFireOrders.Snapshot.EMPTY, options, false, check);
        var ringed = new int[6];
        int elsewhere = 0;
        for (int i = 0; i < bytes; i += 4) {
            if (pixels.getInt(i) == clean.getInt(i)) { continue; }
            float x = i / 4 % w + .5f, y = i / 4 / w + .5f;
            int face = 0;
            while (face < faces.size() && !faces.get(face).covers(x, y)) { face++; }
            if (face < faces.size()) { ringed[faces.get(face).side()]++; } else { elsewhere++; }
        }
        int fewest = Integer.MAX_VALUE, around = 0;
        for (int side = 0; side < 6; side++) {
            if (scene.tile(hex.translated(side)) == null) { continue; }
            fewest = Math.min(fewest, ringed[side]);
            around += ringed[side];
        }
        // GPU subpixel rounding can admit a pixel just outside a projected edge.
        if (fewest < 16 || elsewhere * 100 > around) {
            throw new AssertionError("Physical rings: " + fewest + " pixels on the faintest neighbour, " + elsewhere
                  + " outside the projected rings");
        }
        marks(frame, state);
        if (!clean.equals(draw())) { throw new AssertionError("Stale physical attack rings"); }
        System.out.printf("Verified physical attack rings on the six neighbours (%d pixels, at least %d each, %d "
              + "beyond)%n", around, fewest, elsewhere);
    }

    /** A route and a planned mission are independent overlays. Both must disappear on the next clear snapshot. */
    private void botOrders(BoardSource.Frame frame, GpuHudState state, BoardScene.Combat shot) throws IOException {
        var units = view.units();
        var from = shot.attacker().location().coords();
        var to = shot.target().location().coords();
        var ids = List.of(shot.attacker().id());
        var route = new BotRouteSpriteHandler.RouteLine(frame.scene().boardId(), 0, ids, List.of(from, to), true,
              List.of(to));
        var p = frame.panels();
        var routed = new GpuHudData(p.phase(), p.move(), p.fire(), p.physical(), p.record(), p.preview(), p.chat(),
              p.toasts(), p.los(), p.players(), p.ownRecord(), p.bots(), List.of(route));
        marks(withPanels(frame, routed), state);
        if (clean.equals(draw())) { throw new AssertionError("Bot route missing"); }
        state.plannedFire = new GpuBotOrderMarks.Aim(0xFF4060, ids, ArtilleryOrder.BARRAGE, List.of(to), List.of(3),
              true);
        marks(frame, state);
        if (clean.equals(draw()) || units.botTags().size() != 1 || units.botTags().getFirst().number() != 3) {
            throw new AssertionError("Planned bot mission missing");
        }
        state.plannedFire = null;
        marks(frame, state);
        if (!clean.equals(draw()) || !units.botTags().isEmpty()) { throw new AssertionError("Stale bot orders"); }
    }

    private void arrivals(BoardSource.Frame frame, GpuHudState state, Coords hex) throws IOException {
        var cues = new GpuBattleCues(new GpuPlaybackHistory(new UnitPlayback()));
        view.units().arrivals(cues, frame.panels().move());
        marks(frame, state);
        var arrival = new GpuArrivalCues.Arrival(1, GpuBattleStatus.Side.ENEMY, "Arrival", hex,
              frame.scene().boardId(), System.currentTimeMillis() - 110);
        cues.notices().add(arrival);
        if (clean.equals(draw())) { throw new AssertionError("Missing arrival flash"); }
        cues.notices().clear();
        if (!clean.equals(draw())) { throw new AssertionError("Stale arrival flash"); }
        System.out.println("Verified an arrival ripple over the board and removal with unchanged picks and depth");
    }

    /** A minefield that appears in play stamps onto its hex, then lies there until it is gone. */
    private void minefield(BoardSource.Frame frame, GpuHudState state, BoardMinefields minefields, Coords hex)
          throws IOException {
        var s = frame.scene();
        var kind = BoardMarker.Kind.MINEFIELD;
        var mined = frame.withScene(new BoardScene(s.boardId(), s.width(), s.height(), s.tiles(), s.units(),
              s.plannedPath(), s.selectedId(), s.phase(), s.commands(), s.light(), s.firingLines(), s.rangeBorders(),
              List.of(new BoardMarker(kind, hex, s.tile(hex).elevation(), kind.rgb(), "Conv (10)", 10)), s.tactical(),
              s.rangeLabels(), s.fieldOfView()));
        var amber = new Color(240 / 255f, 180 / 255f, 60 / 255f, 1);
        var live = minefields.clock;
        long[] now = { 1 };
        minefields.clock = () -> now[0];
        try {
            marks(mined, state);
            if (!clean.equals(draw()) || !minefields.landing(mined.scene(), null)) {
                throw new AssertionError("A new minefield showed before its stamp");
            }
            now[0] += BoardMinefields.STAMP_MILLIS / 2;
            int stamping = tinted(draw(), amber, 40);
            now[0] += BoardMinefields.STAMP_MILLIS;
            marks(mined, state);
            int resting = tinted(draw(), amber, 40);
            // At half time the amber ripple has run beyond the decal. Its coverage must shrink as it fades.
            if (resting < 64 || stamping <= resting || minefields.landing(mined.scene(), null)) {
                throw new AssertionError("Minefield pixels " + stamping + " stamping, " + resting + " at rest");
            }
            marks(frame, state);
            if (!clean.equals(draw())) { throw new AssertionError("Stale minefield"); }
            System.out.printf("Verified a minefield's ripple and decal, %d and %d amber pixels%n", stamping, resting);
        } finally {
            minefields.clock = live;
        }
    }

    /** The hexes a flight still owes lie ahead of it, until it arms a landing: then only its landing strip shows. */
    private void flight(BoardSource.Frame frame, GpuHudState state, BoardScene.Unit unit) throws IOException {
        var scene = frame.scene();
        var hexes = new ArrayList<Coords>();
        for (var hex = unit.location().coords().translated(0); hexes.size() < 3 && scene.tile(hex) != null;
              hex = hex.translated(0)) {
            hexes.add(hex);
        }
        var turn = GpuFlight.Mark.THRUST;
        var owed = hexes.stream().map(hex -> new GpuFlight.Owed(hex, scene.boardId(), 0, turn)).toList();
        var flying = new GpuFlight(3, 3, 3, 0, 5, 8, 3, 1, 0, GpuFlight.Turn.NONE, GpuFlight.Turn.NONE, owed, null,
              List.of(), -1, -1);
        var strip = new GpuFlightActions.Approach(7, hexes, hexes.size(), null, -1, null);
        var landing = flying.withActions(new GpuFlightActions(List.of(), ManeuverType.MAN_NONE,
              GpuFlightActions.Evade.NONE, new GpuFlightActions.Landing(1, true, false, false, false, strip,
              GpuFlightActions.Approach.NONE, MoveStepType.LAND), false, 0));
        marks(planned(frame, unit.id(), flying), state);
        int turns = tinted(draw(), BoardFlightGeometry.AMBER, 3);
        marks(planned(frame, unit.id(), landing), state);
        var armed = draw();
        int outline = tinted(armed, GpuBoardMarks.MINT, 24), stale = tinted(armed, BoardFlightGeometry.AMBER, 3);
        if (turns < 64 || outline < 64 || stale != 0) {
            throw new AssertionError("Flight pixels " + turns + " owed, " + outline + " landing, " + stale + " stale");
        }
        marks(frame, state);
        if (!clean.equals(draw())) { throw new AssertionError("Stale landing strip"); }
        System.out.printf("Verified a flight's owed hexes and landing strip, %d amber and %d mint pixels%n", turns,
              outline);
    }

    /** Advance only the route clock. The board without its HUD then isolates the ghost's landing surge. */
    private void plotted(BoardSource.Frame frame, GpuHudState state, BoardScene.Unit unit) throws IOException {
        var scene = frame.scene();
        var at = unit.location().coords().translated(0);
        var band = GpuMovePlan.Band.WALK;
        var route = planned(frame, walk(scene, unit, at, band));
        var colors = Map.of(band, Color.rgb888(Color.GREEN));
        marks(route, state);
        var ui = view.ui();
        var ghost = ui.route(route, GpuEditorPreview.Data.NONE, colors);
        var pulse = ui.plottedPulse();
        if (ghost == null || ghost.arrival().facing() != 2 || pulse == null || pulse.length() <= 0) {
            throw new AssertionError("Missing plotted destination, facing or pulse");
        }
        view.units().route(ghost);
        int bytes = view.target().width() * view.target().height() * 4;
        var start = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        pulse.advance(.1f);
        if (start.equals(draw().slice(0, bytes))) { throw new AssertionError("Stationary plotted pulse"); }
        var quiet = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        start.put(0, quiet, 0, bytes);
        for (int i = 0; i < 20 && pulse.surge() < .9f; i++) { pulse.advance(.1f); }
        var peak = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        if (pulse.surge() < .9f || start.equals(peak.slice(0, bytes))) {
            throw new AssertionError("No ghost surge on arrival");
        }
        // A route ending where the scene hides the ground still draws its destination over the cover.
        var cover = covered(scene, unit);
        var hidden = planned(frame, walk(scene, unit, cover, band));
        marks(hidden, state);
        ui.route(hidden, GpuEditorPreview.Data.NONE, colors);
        view.units().route(null);
        var end = pixel(GpuMoveRoute.on(scene, new BoardSurface.Cache(), scene.tile(cover),
              BoardGeometry.center(cover, 0), GpuMoveRoute.LIFT));
        if (!changedNear(draw(), end, 1)) { throw new AssertionError("Covered destination " + cover + " hid its route"); }
        marks(frame, state);
        view.units().route(ui.route(frame, GpuEditorPreview.Data.NONE, colors));
        if (ui.plottedPulse() != null || !clean.equals(draw())) { throw new AssertionError("Stale plotted route"); }
        System.out.println("Verified plotted route pulse, facing override, ghost surge, a destination drawn over the "
              + "scene that covers it, and clearing");
    }

    /** A plotted walk to {@code to} whose plan turns its end to facing 2. */
    private static GpuMovePlan.Snapshot walk(BoardScene scene, BoardScene.Unit unit, Coords to, GpuMovePlan.Band band) {
        var step = new GpuMovePlan.Step(to, scene.boardId(), scene.tile(to).elevation(), 0, band, false);
        return new GpuMovePlan.Snapshot(true, true, false, unit.id(), GpuMovePlan.Mode.AUTO, false, "",
              List.of(step), List.of(), List.of(), to, 2, 1, 1, EntityMovementType.MOVE_WALK, "", true, 0, 0, true,
              List.of(), true, true, true, Map.of(), Set.of(), 0, false);
    }

    /** A ground hex other than the unit's own whose route dot, and the pixels around it, lie behind the scene. */
    private Coords covered(BoardScene scene, BoardScene.Unit unit) {
        int w = view.target().width(), h = view.target().height();
        var surfaces = new BoardSurface.Cache();
        for (var tile : scene.tiles()) {
            var at = tile.coords();
            if (at.equals(unit.location().coords())) { continue; }
            var dot = pixel(GpuMoveRoute.on(scene, surfaces, tile, BoardGeometry.center(at, 0), GpuMoveRoute.LIFT));
            if (dot.x < 3 || dot.y < 3 || dot.x >= w - 3 || dot.y >= h - 3) { continue; }
            boolean hidden = true;
            for (int dy = -2; dy <= 2 && hidden; dy++) {
                for (int dx = -2; dx <= 2 && hidden; dx++) { hidden = behind(dot.cpy().add(dx, dy, 0)); }
            }
            if (hidden) { return at; }
        }
        throw new AssertionError("No route destination lies behind the scene");
    }

    /** The battle loop's marks update, with no pointer and the default Overlays settings. */
    private void marks(BoardSource.Frame frame, GpuHudState state) throws IOException {
        view.units().marks(view.ui(), frame, state, Entity.NONE, null, BoardSource.UiPreferences.Overlays.DEFAULTS);
    }

    private static BoardSource.Frame planned(BoardSource.Frame frame, int unit, GpuFlight flight) {
        var move = new GpuMovePlan.Snapshot(true, false, false, unit, GpuMovePlan.Mode.AUTO, false, "", List.of(),
              List.of(), List.of(), null, -1, 0, 0, EntityMovementType.MOVE_SAFE_THRUST, "", true, 0, 0, true,
              List.of(), true, false, true, Map.of(), Set.of(), 0, false, false,
              new GpuMovePlan.Traits(false, false, false, 0, false, flight));
        return planned(frame, move);
    }

    private static BoardSource.Frame planned(BoardSource.Frame frame, GpuMovePlan.Snapshot move) {
        var p = frame.panels();
        return withPanels(frame, new GpuHudData(p.phase(), move, p.fire(), p.physical(), p.record(), p.preview(),
              p.chat(), p.toasts(), p.los(), p.players(), p.ownRecord(), p.bots()));
    }

    private static BoardSource.Frame withPanels(BoardSource.Frame frame, GpuHudData panels) {
        return new BoardSource.Frame(frame.scene(), frame.timeline(), frame.context(), frame.globalCommands(),
              frame.tooltip(), frame.centerRequest(), frame.boardGeneration(), frame.actorName(),
              frame.scenarioAtmosphere(), frame.reports(), frame.status(), panels);
    }

    private static BoardSource.Frame fireCommands(BoardSource.Frame frame, List<BoardScene.FiringLine> lines,
          List<BoardScene.RangeBorder> borders) {
        var scene = frame.scene();
        return frame.withScene(new BoardScene(scene.boardId(), scene.width(), scene.height(), scene.tiles(),
              scene.units(), scene.plannedPath(), scene.selectedId(), scene.phase(), scene.commands(), scene.light(),
              lines, borders));
    }

    private int tinted(ByteBuffer image, Color tint, int tolerance) {
        int pixels = 0;
        int bytes = view.target().width() * view.target().height() * 4;
        for (int i = 0; i < bytes; i += 4) {
            if (image.getInt(i) != clean.getInt(i) && Math.abs((image.get(i) & 255) - tint.r * 255) < tolerance
                  && Math.abs((image.get(i + 1) & 255) - tint.g * 255) < tolerance
                  && Math.abs((image.get(i + 2) & 255) - tint.b * 255) < tolerance) { pixels++; }
        }
        return pixels;
    }

    /** The strongest band is fully opaque. A normal side ring cannot produce its full mint or coral. */
    void glow(BoardSource.Frame frame, GpuHudState state, boolean acting, Path path) throws IOException {
        var units = view.units();
        int uploads = units.uploadedRuns(), shadows = units.shadowPasses();
        frame = state.presented(frame.withScene(view.board().scene()));
        marks(frame, state);
        var image = draw();
        VulkanBoardPreview.save(image, path);
        var tint = acting ? GpuBoardMarks.MINT : GpuBoardMarks.CORAL;
        int pixels = tinted(image, tint, 3);
        int bytes = view.target().width() * view.target().height() * 4;
        var saved = ByteBuffer.allocate(bytes).put(0, image, 0, bytes);
        marks(frame, state);
        if (pixels < 64 || !saved.equals(draw().slice(0, bytes))) {
            throw new AssertionError("Missing or unstable " + (acting ? "actor" : "focus") + " glow, pixels " + pixels);
        }
        units.clearMarks();
        if (!clean.equals(draw()) || units.uploadedRuns() != uploads || units.shadowPasses() != shadows) {
            throw new AssertionError("Selection changed the underlying board, instances or shadows");
        }
        System.out.printf("Verified %d %s pixels, stable depth, IDs and unit uploads%n", pixels, acting ? "mint" : "coral");
    }

    /** A stale inspection must have no visible effect on a hidden unit or on an anonymous contact. */
    void noFocus(BoardSource.Frame frame, GpuHudState state, int enemy) throws IOException {
        var units = view.units();
        state.inspected = enemy;
        frame = frame.withScene(view.board().scene());
        marks(state.presented(frame), state);
        int bytes = view.target().width() * view.target().height() * 4;
        var inspected = ByteBuffer.allocate(bytes).put(0, draw(), 0, bytes);
        state.inspected = Entity.NONE;
        marks(state.presented(frame), state);
        if (!inspected.equals(draw().slice(0, bytes))) { throw new AssertionError("Concealed target retained focus"); }
        units.clearMarks();
    }

    /** Exercise the real selected route over the scene at two phases without moving the camera. */
    private void pulse() {
        int w = view.target().width(), h = view.target().height();
        var scene = view.board().scene();
        var from = view.board().selection(w / 2, h / 2, w, h).coords();
        var to = from.translated(from.getX() < scene.width() / 2 ? 2 : 5);
        if (scene.tile(to) == null) { return; }
        var surfaces = new BoardSurface.Cache();
        var orders = new BoardOrderGeometry(surfaces, new GpuBoardReach(surfaces));
        var line = new BotRouteSpriteHandler.RouteLine(scene.boardId(), 0, List.of(1), List.of(from, to), true,
              List.of(to));
        orders.update(scene, false, List.of(line), GpuBotOrderMarks.Ground.EMPTY, Set.of(1));
        orders.draw((a, b, c, tint, strength) -> { });
        orders.advance(.1f);
        var start = draw(orders.pulse);
        if (clean.equals(start)) { throw new AssertionError("Missing selected route pulse"); }
        int bytes = w * h * Integer.BYTES;
        var frozen = ByteBuffer.allocate(bytes).put(0, start, 0, bytes);
        orders.advance(.2f);
        if (frozen.equals(draw(orders.pulse).slice(0, bytes))) { throw new AssertionError("Stationary route pulse"); }
        if (!clean.equals(draw())) { throw new AssertionError("Route pulse remained after deselection"); }
        System.out.println("Verified selected route pulse, animation and clear with stable picks");
    }

    ByteBuffer draw() { return draw(null); }

    private ByteBuffer draw(GpuRoutePulse pulse) {
        var commands = view.commands();
        var target = view.target();
        var cmd = commands.begin();
        view.board().render(cmd, target, 0, null);
        view.ui().draw(cmd, view, pulse);
        target.copyTo(cmd, readback.handle(), 0);
        VulkanCommands.beforeHostRead(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        commands.submit();
        commands.await();
        var pixels = readback.mapped();
        int bytes = target.width() * target.height() * 4;
        if (!clean.slice(bytes, bytes * 2).equals(pixels.slice(bytes, bytes * 2))) {
            throw new AssertionError("UI changed object IDs or depth");
        }
        return pixels;
    }

    private int coverage(ByteBuffer pixels, float scale) {
        int width = view.target().width(), height = view.target().height();
        int bytes = width * height * 4;
        int gap = Math.round(GpuBoardHud.GAP * scale);
        int right = width - gap, left = right - Math.round(GpuMapHexCard.WIDTH * scale);
        int changed = 0, text = 0;
        for (int i = 0; i < bytes; i += 4) {
            if (pixels.getInt(i) == clean.getInt(i)) { continue; }
            int x = i / 4 % width, y = i / 4 / width;
            if (x < left || x >= right || y >= height - gap) {
                throw new AssertionError("Card changed board outside its bounds at " + x + "," + y);
            }
            changed++;
            // The panel and rule are dark. Require actual bright glyphs clear of its edges.
            if (x > left + gap && x < right - gap && (pixels.get(i + 1) & 255) > 180) { text++; }
        }
        if (changed < 1000 || text < 16) {
            throw new AssertionError("Missing card or text at scale " + scale + " (" + changed
                  + " pixels, " + text + " bright)");
        }
        return changed;
    }

    private void blend() throws IOException {
        var batch = view.ui().panel();
        try {
            batch.rectangle(0, 0, 4, 4, 0xff000000);
            batch.rectangle(0, 0, 4, 4, 0x80ffffff);
            var pixels = draw();
            for (int i = 0; i < 3; i++) {
                int value = pixels.get(i) & 255;
                if (Math.abs(value - 188) > 2) {
                    throw new AssertionError("Expected half-white over black near sRGB 188, got " + value);
                }
            }
        } finally {
            batch.clear();
        }
    }
}
