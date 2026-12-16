/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.graphics.Color;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.design.HudFonts;
import megamek.common.Configuration;
import megamek.common.board.Coords;
import megamek.logging.MMLogger;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.GlyphAtlas;
import org.megamek.render.vulkan.*;

/** The window keeps its text cache and pipeline across scene changes and swaps of the framebuffer. */
final class VulkanBoardUi implements AutoCloseable {
    private static final MMLogger LOGGER = MMLogger.create(VulkanBoardUi.class);
    private static final Color STEM = GpuColor.linear(GpuBattleView.TETHER_COLOR);
    private final VulkanDevice gpu;
    private final VulkanPipelineCache cache;
    private final VulkanTarget target;
    private final VulkanWindow window;
    // The route glow and interactive HUD share one ordered sprite pass. Skin page handles are positive.
    private static final int PULSE = -1;
    private VulkanSprites sprites;
    private boolean pulseReady;
    private VulkanHudRenderer renderer;
    private final HudFonts fonts = new HudFonts(Configuration.fontsDir());
    private VulkanLoadingPanel loading;
    private long lastLoadingFrame;
    private final BoardCamera camera;
    final VulkanAssetReload reload = new VulkanAssetReload();
    private final UnitDisplayMode initialMode;
    private VulkanUi batch;
    private VulkanShapes outline, stems, bands;
    private VulkanCellDrape fields, dashes, grid;
    private VulkanTactical mapTerrain;
    private float[] projection;
    private Coords hovered;
    private List<Coords> footprint;
    private GpuEditorPreview.Data preview;
    private GpuEditorPreview.Data work = GpuEditorPreview.Data.NONE;
    private int red, gold;
    private VulkanEditorGhosts ghosts;
    private float top = Float.NaN;
    private GlyphAtlas atlas;
    private VulkanUi.Layer projected, measurement, panel, editorText, printLayer;
    private RulerModel.Snapshot ruler = RulerModel.Snapshot.NONE;
    private final float[] rulerView = new float[16];
    private VulkanHexLabels labels;
    private VulkanMapCard map;
    private VulkanBattleHud battle;
    private Map<String, String> reported = Map.of();
    private VulkanMarks active;
    private VulkanTacticalLabels annotations;
    private String card = "";
    private int width, height;
    private float scale;

    VulkanBoardUi(VulkanDevice gpu, VulkanPipelineCache cache, VulkanTarget target, VulkanWindow window, BoardCamera camera,
          UnitDisplayMode gameplay) {
        this.window = window;
        this.gpu = gpu;
        this.cache = cache;
        this.target = target;
        this.camera = camera;
        initialMode = gameplay == null ? UnitDisplayMode.DEFAULT : gameplay;
    }

    /** Reinstall terrain with the current selection, including a launch override before the HUD opens. */
    UnitDisplayMode unitDisplayMode() { return battle == null ? initialMode : battle.tuning.unitDisplayMode(); }

    /** HUD changes precede their asynchronous preference writes and survive a terrain installation. */
    BoardSwitches switches(BoardSource.UiPreferences saved) {
        return battle == null ? saved.display().switches() : battle.tuning.switches();
    }

    boolean draggingDetail() { return battle != null && battle.tuning.draggingDetail(); }

    VulkanUi.Layer panel() { return panel; }

    void clear() {
        if (ghosts != null) { ghosts.clear(); }
        loading = null;
        lastLoadingFrame = 0;
        if (renderer != null) { renderer.clear(); }
        if (battle != null) { battle.clear(); }
        if (outline != null) { outline.clear(); }
        active = null;
        mapTerrain = null;
        hovered = null;
        footprint = null;
        preview = null;
        work = GpuEditorPreview.Data.NONE;
        projection = null;
        clearText();
    }

    private void clearText() {
        if (labels != null) { labels.clear(projected); }
        if (panel != null) {
            panel.clear();
            panel.projection(null);
            measurement.clear();
        }
        if (annotations != null) { annotations.clear(); }
        if (editorText != null) { editorText.clear(); }
        if (printLayer != null) { printLayer.clear(); }
        if (battle != null && battle.print != null) { battle.print.clear(); }
        ruler = RulerModel.Snapshot.NONE;
        card = "";
    }

    void update(VulkanBoardRenderer board, boolean types, boolean outlines, String text, float factor,
          RulerModel.Snapshot los) throws IOException {
        update(board, null, types, outlines, text, factor, los);
    }

    void update(VulkanBoardRenderer board, BoardScene preview, boolean types, boolean outlines, String text,
          float factor, RulerModel.Snapshot los) throws IOException {
        // The preview's captured tiles carry the current Hex Coords and Hex Types selections.
        BoardScene scene = preview == null && camera.tactical() ? board.scene() : preview;
        if (batch == null && scene == null && text.isEmpty() && !los.open() && this.preview == null) { return; }
        initialize();
        try {
            layout(board, scene, types, outlines, text, factor, los);
        } catch (GlyphAtlas.Full full) {
            clearText();
            atlas.reset();
            layout(board, scene, types, outlines, text, factor, los);
        }
    }

    private void initialize() throws IOException {
        if (batch != null) { return; }
        atlas = fonts.atlas();
        batch = new VulkanUi(gpu, cache.handle(), target, atlas);
        projected = batch.addLayer();
        annotations = new VulkanTacticalLabels(batch.addLayer());
        measurement = batch.addLayer();
        panel = batch.addLayer();
    }

    private VulkanSprites sprites() {
        if (sprites == null) {
            try {
                sprites = new VulkanSprites(gpu, cache.handle(), target);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        return sprites;
    }

    private VulkanHudRenderer renderer() {
        if (renderer == null) {
            renderer = new VulkanHudRenderer(sprites(), target, window);
            if (loading != null) { renderer.loading(0, loading.scale, null); }
        }
        return renderer;
    }

    void loading(VulkanLoadProgress progress, String message, float factor) throws IOException {
        initialize();
        if (loading == null || loading.scale != factor) {
            panel.projection(null);
            loading = new VulkanLoadingPanel(panel, atlas, fonts, factor);
        }
        long now = System.nanoTime();
        float elapsed = lastLoadingFrame == 0 ? 0 : Math.min(.1f, (now - lastLoadingFrame) * 1e-9f);
        lastLoadingFrame = now;
        if (renderer != null) { renderer.loading(elapsed, factor, battle == null ? null : battle.stage()); }
        var state = progress == null ? null : progress.snapshot();
        if (state == null && message == null) { message = Messages.getString("GpuBoard.previewLoading"); }
        try {
            loading.update(target.width(), target.height(), elapsed, message, state);
        } catch (GlyphAtlas.Full full) {
            clearText();
            atlas.reset();
            loading.update(target.width(), target.height(), 0, message, state);
        }
    }

    private void layout(VulkanBoardRenderer board, BoardScene scene, boolean types, boolean outlines, String text,
          float factor, RulerModel.Snapshot los) throws IOException {
        if (scene != null) {
            if (labels == null) { labels = new VulkanHexLabels(fonts); }
            labels.update(projected, atlas, board, camera, scene, types, outlines);
        } else if (labels != null && !projected.empty()) {
            labels.clear(projected);
        }
        board.ink().labels(batch, target, !projected.empty() && !camera.tactical());
        int w = target.width(), h = target.height();
        if (printLayer != null) { printLayer.clear(); }
        if (battle != null && battle.print != null && battle.ui instanceof GpuMapHud hud) {
            if (printLayer == null) { printLayer = batch.addLayer(); }
            float center = hud.framingLeft() + hud.framingWidth() / 2;
            float bottom = h - hud.framingBottom() - GpuBoardHud.GAP * hud.displayScale();
            battle.print.draw(printLayer, atlas, fonts, center, bottom, hud.displayScale());
        }
        if (editorText != null) { editorText.clear(); }
        var editor = battle == null ? null : battle.editor;
        if (editor != null || preview != null && !preview.label().isEmpty()) {
            if (editorText == null) { editorText = batch.addLayer(); }
            if (labels == null) { labels = new VulkanHexLabels(fonts); }
            labels.editor(editorText, atlas, camera, scene == null ? board.scene() : scene, w, h, factor,
                  editor == null ? List.of() : editor.prepare(), preview);
        }
        boolean same = los.equals(ruler);
        GpuCardPlacement.Line line = null;
        boolean moved = false;
        float[] view = camera.camera.combined.val;
        if (los.open()) {
            if (!same || width != w || height != h || scale != factor || !Arrays.equals(view, rulerView)) {
                measurement.clear();
                prepareOutline();
                line = VulkanRuler.draw(measurement, camera, los, h, factor);
                moved = true;
                System.arraycopy(view, 0, rulerView, 0, view.length);
            }
            if (battle == null) { text = same ? card : VulkanRuler.card(los); }
        } else if (ruler.open()) {
            measurement.clear();
            panel.projection(null);
        }
        ruler = los;
        if (battle != null) { line = null; }
        if (card.equals(text) && (text.isEmpty() || (width == w && height == h && scale == factor))) {
            if (moved && !text.isEmpty()) { map.avoid(panel, line, w, h); }
            return;
        }
        panel.clear();
        if (!text.isEmpty()) {
            if (map == null) { map = new VulkanMapCard(fonts, battle != null); }
            map.draw(panel, atlas, text, w, h, factor);
            map.avoid(panel, line, w, h);
        }
        card = text;
        width = w;
        height = h;
        scale = factor;
    }

    VulkanBattleHud battle(VulkanBoardSession view, BoardSource source, GpuPlaybackHistory history,
          GpuBoardWindow host) throws IOException {
        var window = view.window();
        var chain = view.chain();
        if (battle == null) {
            // A standalone ruler may have populated the compact card before the interactive HUD attached.
            if (map != null) {
                if (!card.isEmpty()) { panel.clear(); }
                card = "";
                map = null;
            }
            battle = new VulkanBattleHud(gpu, cache, target, renderer(), camera, source, history);
            if (source.isEditor()) {
                prepareGhosts();
                battle.editor = new VulkanEditorOverlay(renderer, camera, view.input(), source, outline.retained(2));
            }
            battle.tuning.setUnitDisplayMode(initialMode);
            if (window != null) {
                battle.tuning.onDisplayMode(window::fullscreen);
                battle.tuning.onVsync(enabled -> {
                    chain.vsync(enabled);
                    battle.services.frameRate.reset();
                });
            }
            if (host != null) {
                host.gameHud(battle.ui, battle::cameraCommand);
                battle.tuning.conditionsEditor(host::cards);
            }
        }
        if (view.board() != null) { installed(view.board()); }
        if (window != null) {
            battle.tuning.showFullscreen(window.fullscreen());
            battle.tuning.showVsync(chain.vsync(), chain.vsyncAdjustable());
        }
        return battle;
    }

    private void installed(VulkanBoardRenderer board) {
        if (battle.editor != null) { battle.editor.install(board); }
        var missing = board.picking().missing();
        if (missing == reported) { return; }
        var added = new HashSet<>(missing.keySet());
        added.removeAll(reported.keySet());
        for (var name : added) { LOGGER.warn("Board model {} draws as a marked box: {}", name, missing.get(name)); }
        battle.ui.reportMissing(added);
        reported = missing;
    }

    void mapMarks(VulkanBoardRenderer board, BoardSource.Frame frame, BoardSource.UiPreferences.Overlays overlays,
          float elapsed) throws IOException {
        annotations(frame.scene());
        if (mapTerrain == null) { mapTerrain = tactical(board.picking()); }
        mapTerrain.update(frame.scene(), hovered, false, camera.tactical(), frame.status().arc(), overlays.levelShading());
        mapTerrain.advance(elapsed);
    }

    private void annotations(BoardScene scene) throws IOException {
        initialize();
        try {
            annotations.update(atlas, camera, scene, target.width(), target.height());
        } catch (GlyphAtlas.Full full) {
            clearText();
            atlas.reset();
            annotations.update(atlas, camera, scene, target.width(), target.height());
        }
    }

    GpuMoveRoute.Ghost route(BoardSource.Frame frame, GpuEditorPreview.Data engineering,
          Map<GpuMovePlan.Band, Integer> colors) throws IOException {
        annotations(frame.scene());
        work = engineering;
        if (work != GpuEditorPreview.Data.NONE) { prepareGhosts(); }
        return active.route(colors);
    }

    GpuRoutePulse plottedPulse() {
        return active == null ? null : active.plottedPulse();
    }

    private void prepareGhosts() throws IOException {
        if (ghosts != null) { return; }
        prepareOutline();
        ghosts = new VulkanEditorGhosts(bands(), outline.retained(1), gpu, cache.handle());
    }

    /** One depth-tested world batch survives board replacements. The installed unit renderer borrows it. */
    VulkanShapes bands() throws IOException {
        if (bands == null) { bands = VulkanShapes.triangles(gpu, cache.handle(), target); }
        return bands;
    }

    private VulkanCellDrape drape(String shader) throws IOException {
        return new VulkanCellDrape(gpu, cache.handle(), target, VulkanSpirv.shader(shader + ".vert"),
              VulkanSpirv.shader(shader + ".frag"));
    }

    private VulkanTactical tactical(VulkanScene.Picking ground) throws IOException {
        if (grid == null) { grid = drape("hex-grid"); }
        if (dashes == null) { dashes = drape("wall-dash"); }
        return new VulkanTactical(bands().retained(0), ground, dashes, grid);
    }

    /** The window owns the pipelines and the skin. Each board gets fresh marks for its own terrain. */
    VulkanMarks marks(VulkanScene.Picking ground) throws IOException {
        if (fields == null) { fields = drape("ecm-field"); }
        active = new VulkanMarks(bands(), fields, ground, tactical(ground), camera, renderer().theme.skin);
        return active;
    }

    void prepareOutline() throws IOException {
        if (outline == null) {
            outline = new VulkanShapes(gpu, cache.handle(), target);
            stems = outline.retained(0);
        }
    }

    void hover(VulkanBoardRenderer board, GpuBoardClicks.Pick pick) {
        var scene = board.scene();
        var at = pick.coords();
        boolean wasBrush = footprint != null;
        footprint = null;
        preview = null;
        if (at == null || scene.tile(at) == null) {
            if (hovered != null) { outline.clear(); }
            hovered = null;
            projection = null;
            return;
        }
        float height = GpuHexHover.top(scene, at, pick.floorZ());
        if (!wasBrush && at.equals(hovered) && Float.compare(top, height) == 0) { return; }
        hovered = at;
        top = height;
        projection = board.projection();
        outline.clear();
        GpuHexHover.outline(scene, at, top, outline::line);
    }

    /** Apply only ready editor previews. A stale pointer or an unfinished brush leaves the installed route intact. */
    void editor(VulkanBoardRenderer board, BoardScene published) {
        var objects = board.picking().objects();
        if (objects == null) { return; }
        objects.preview(board.picking(), published);
        objects.pinned = battle != null && battle.ui instanceof GpuMapHud hud ? hud.editorPinnedObjects() : Set.of();
        objects.instances.routes(ghosts != null && projection != null && footprint != null
              ? ghosts.prepare(target) : Set.of());
    }

    /** Reuse the editor's published footprint. A delayed preview must never mark the previous pointer. */
    void brush(VulkanBoardRenderer board, Coords center, List<Coords> cells, GpuEditorPreview.Data data) {
        if (!center.equals(data.at())) { data = GpuEditorPreview.Data.NONE; }
        if (ghosts != null) { ghosts.update(board.picking(), data); }
        if (center.equals(hovered) && data == preview && cells.equals(footprint)) { return; }
        var scene = board.scene();
        hovered = center;
        footprint = cells;
        preview = data;
        projection = board.projection();
        outline.clear();
        float alpha = data.hexes().isEmpty() ? 1 : .35f;
        if (cells.isEmpty()) { ring(scene, center, alpha); }
        for (Coords cell : cells) { ring(scene, cell, alpha); }
        if (!data.erase()) {
            for (Coords cell : data.hexes()) { ring(scene, cell, 1); }
        }
        red = outline.lineCount();
        if (data.erase()) {
            for (Coords cell : data.hexes()) { ring(scene, cell, 1); }
        }
        for (Coords cell : data.stubs()) {
            if (scene.tile(cell) == null) { continue; }
            ring(scene, cell, 1);
            ring(cell, BoardTacticalGeometry.floatingZ(scene, cell), GpuBattleView.HOVER_HEX_INSET + .05f, 1);
        }
        decks(data, true);
        gold = outline.lineCount();
        decks(data, false);
    }

    private void decks(GpuEditorPreview.Data data, boolean removed) {
        for (var deck : data.decks()) {
            if (removed == deck.removed()) {
                ring(deck.at(), (deck.level() + .06f) * BoardGeometry.level(), GpuBattleView.HOVER_HEX_INSET, 1);
            }
        }
    }

    private void ring(BoardScene scene, Coords cell, float alpha) {
        if (scene.tile(cell) != null) {
            ring(cell, BoardTacticalGeometry.floatingZ(scene, cell), GpuBattleView.HOVER_HEX_INSET, alpha);
        }
    }

    private void ring(Coords at, float z, float inset, float alpha) {
        var center = BoardGeometry.center(at, 0);
        var first = BoardGeometry.inset(BoardGeometry.corner(at, 0, 0), center, inset);
        var a = first;
        for (int edge = 1; edge <= 6; edge++) {
            var b = edge == 6 ? first : BoardGeometry.inset(BoardGeometry.corner(at, 0, edge), center, inset);
            outline.line(a.x, a.y, z, b.x, b.y, z, alpha);
            a = b;
        }
    }

    /** Project straight to output pixels, even when the 3D view uses a lower resolution. */
    private void drawPulse(GpuRoutePulse pulse) {
        int width = target.width(), height = target.height();
        int count = pulse.project(camera.camera, width, height);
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

    void draw(VkCommandBuffer cmd, VulkanBoardSession view, GpuRoutePulse pulse) {
        if (mapTerrain != null && view.board() != null) {
            mapTerrain.draw(cmd, target, view.board().camera(), camera.tactical());
        }
        // World-space lines let the terrain and units hide both kinds of stem. The ruler itself stays on top.
        if (stems != null && view.board() != null) {
            stems.clear();
            if (battle != null && battle.editor != null) { battle.editor.world(cmd, target, stems); }
            view.units().stems(stems);
            BoardRulerGeometry.stems(view.board().scene(), ruler.ruler(), (top, ground) ->
                  stems.line(top.x, top.y, top.z, top.x, top.y, ground, 1));
            stems.draw(cmd, target, view.board().projection(), STEM.r, STEM.g, STEM.b, 0);
        }
        if (work != GpuEditorPreview.Data.NONE && view.board() != null) {
            ghosts.update(view.board().picking(), work);
            ghosts.prepare(target);
            ghosts.draw(cmd, target, view.board().projection());
        }
        if (projection != null && footprint != null) {
            if (ghosts != null) { ghosts.draw(cmd, target, projection); }
            float faded = GpuBattleView.HOVER_OCCLUDED_ALPHA;
            try (var pass = outline.begin(cmd, target)) {
                pass.lines(outline, projection, 0, red, 1, 1, 1, faded);
                pass.lines(outline, projection, red, gold - red, 1, .33f, .3f, faded);
                pass.lines(outline, projection, gold, outline.lineCount() - gold, 1, .65f, .12f, faded);
            }
        } else if (projection != null) {
            outline.draw(cmd, target, projection, 1, 1, 1, GpuBattleView.HOVER_OCCLUDED_ALPHA);
        }
        if (batch != null) { batch.draw(cmd, target, view.board() == null ? null : view.board().ink().inverse()); }
        if (battle != null && battle.ui instanceof GpuMapHud hud && battle.editor == null) {
            if (card.isEmpty()) { hud.previewCard(0, 0, 0, 0); }
            else { hud.previewCard(map.left(), target.height() - map.bottom(), map.width(), map.height()); }
        }
        VulkanUnits badges = null;
        if (loading == null) {
            if (pulse == null) { pulse = plottedPulse(); }
            if (renderer != null && camera.tactical()) { badges = view.units(); }
        } else {
            pulse = null;
        }
        if (pulse == null && battle == null && badges == null) { return; }
        sprites().clear();
        if (pulse != null) { drawPulse(pulse); }
        if (renderer != null) { renderer.append(cmd, battle, camera.camera, badges); }
        sprites.draw(cmd, target);
        if (renderer != null) { renderer.batch.tooltips.draw(cmd, gpu, cache.handle(), target); }
    }

    @Override
    public void close() {
        // Release the shared Scene2D host even if a dialog fails to dispose.
        try (var text = batch; var hover = outline; var ranges = bands; var ecm = fields; var previews = ghosts;
              var overlay = sprites; var hud = renderer; var gridLayer = grid; var walls = dashes; reload) {
            if (battle != null) { battle.close(); }
        }
    }
}
