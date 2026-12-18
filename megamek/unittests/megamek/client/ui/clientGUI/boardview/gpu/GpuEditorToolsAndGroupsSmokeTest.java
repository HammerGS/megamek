/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Vector2;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Box selection through the real input processor: objects on a roof and on a bridge deck by their installed anchors,
 * and the hexes instead of the objects an overview zoom hides.
 */
@Tag("on-demand")
class GpuEditorToolsAndGroupsSmokeTest {
    private static final File OUTPUT = new File(System.getProperty("megamek.gpu.screenshots", "build/gpu-board-review"));

    /** A box drawn by a plain drag selects objects by their installed anchors: on a roof and on a bridge deck. */
    @Test
    void boxSelectsObjectsOnARoofAndOnABridgeDeck() throws Exception {
        Coords roof = new Coords(3, 4), deck = new Coords(6, 4);
        var setup = new FutureTask<GpuMapSource>(() -> {
            var editor = new BoardEditorSession();
            Board board = Board.createEmptyBoard(10, 9);
            board.setHex(roof, new Hex(0, "building:2;bldg_elev:4;bldg_cf:40", ""));
            board.setHex(deck, new Hex(0, "bridge:1:9;bridge_cf:40;bridge_elev:4", ""));
            board.getHex(roof).setDecorations(List.of(on("vent", -.2, "building", "roof"), on("tank", .2, "building", "roof")));
            board.getHex(deck).setDecorations(List.of(on("cart", -.2, "bridge", "deck"), on("crate", .2, "bridge", "deck")));
            editor.game().setBoard(board);
            return new GpuMapSource(editor.game(), null, editor);
        });
        run(setup, 1600, 1000, (view, source) -> {
            GpuTerrain terrain = terrain(view);
            view.boardCamera.setIsometric(true); view.boardCamera.fit(source.takeFrame().scene());
            long deadline = System.nanoTime() + 60_000_000_000L;
            while (terrain.editorObjects(roof).size() < 2 || terrain.editorObjects(deck).size() < 2 || terrain.busy()) {
                assertTrue(System.nanoTime() < deadline, "Object models must load");
                view.render();
            }
            settle(view, source);
            for (var target : List.of(new Object[] { roof, List.of("tank", "vent"), "editor-box-roof.png" },
                  new Object[] { deck, List.of("cart", "crate"), "editor-box-deck.png" })) {
                Coords owner = (Coords) target[0];
                var installed = terrain.editorObjects(owner);
                assertTrue(installed.stream().allMatch(object -> object.anchorLevel() >= 3.5f), "The objects stand on the raised support");
                float left = Float.MAX_VALUE, right = -Float.MAX_VALUE, top = Float.MAX_VALUE, bottom = -Float.MAX_VALUE;
                for (var object : installed) {
                    Vector2 anchor = project(view, object.bounds().getCenter(new Vector3()).x, object.bounds().getCenter(new Vector3()).y,
                          object.anchorLevel() * BoardGeometry.level());
                    left = Math.min(left, anchor.x); right = Math.max(right, anchor.x); top = Math.min(top, anchor.y); bottom = Math.max(bottom, anchor.y);
                }
                int x0 = Math.round(left) - 24, y0 = Math.round(top) - 24, x1 = Math.round(right) + 24, y1 = Math.round(bottom) + 24;
                // The same anchors at ground level fall outside this box, so only the installed height selects them.
                for (var object : installed) {
                    Vector2 ground = project(view, object.bounds().getCenter(new Vector3()).x, object.bounds().getCenter(new Vector3()).y, 0);
                    assertFalse(ground.y >= y0 && ground.y <= y1, "The support must lift the anchors out of a ground-level box");
                }
                var input = Gdx.input.getInputProcessor();
                GpuBoardTestUi.withModifiers(0, () -> input.touchDown(x0, y0, 0, Buttons.LEFT));
                input.touchDragged((x0 + x1) / 2, (y0 + y1) / 2, 0);
                input.touchDragged(x1, y1, 0); settle(view, source);
                GpuBoardTestUi.capture(new File(OUTPUT, (String) target[2]));
                input.touchUp(x1, y1, 0, Buttons.LEFT); settle(view, source);
                assertEquals(target[1], objects(source), "The box selects the objects on the " + owner);
            }
        });
    }

    /**
     * At an overview zoom (a 10 px hex) the cars are hidden (Object LoD): a box over them takes the hexes, as a click would;
     * selecting a car through Layers draws it again and makes it pickable.
     */
    @Test
    void aBoxAtAnOverviewZoomTakesHexesNotHiddenObjects() throws Exception {
        Coords lot = new Coords(4, 4);
        var setup = new FutureTask<GpuMapSource>(() -> {
            var editor = new BoardEditorSession();
            Board board = Board.createEmptyBoard(9, 9);
            board.getHex(lot).setDecorations(List.of(car("left", -.25), car("right", .25)));
            editor.game().setBoard(board);
            return new GpuMapSource(editor.game(), null, editor);
        });
        run(setup, 1600, 1000, (view, source) -> {
            GpuTerrain terrain = terrain(view);
            long deadline = System.nanoTime() + 60_000_000_000L;
            while (terrain.editorObjects(lot).size() < 2 || terrain.busy()) {
                assertTrue(System.nanoTime() < deadline, "Object models must load");
                view.render();
            }
            float hex = BoardGeometry.width() * Gdx.graphics.getBackBufferHeight() / Gdx.graphics.getHeight() / 10;
            view.boardCamera.zoom(hex / view.boardCamera.camera.zoom);
            view.boardCamera.center(BoardGeometry.center(lot, 0)); settle(view, source);
            assertTrue(terrain.editorObjects(lot).stream().noneMatch(BoardEditorGeometry.ObjectShape::shown), "A 10 px hex hides the cars");
            Vector2 left = anchor(view, lot, -.25), right = anchor(view, lot, .25);
            // Around the cars and the hex centre between them, clear of the neighbours' centres (7.5 px away and more).
            int x0 = Math.round(left.x) - 3, y0 = Math.round(Math.min(left.y, right.y)) - 3;
            int x1 = Math.round(right.x) + 3, y1 = Math.round(Math.max(left.y, right.y)) + 3;
            var input = Gdx.input.getInputProcessor();
            GpuBoardTestUi.withModifiers(0, () -> input.touchDown(x0, y0, 0, Buttons.LEFT));
            input.touchDragged((x0 + x1) / 2, (y0 + y1) / 2, 0);
            input.touchDragged(x1, y1, 0); settle(view, source);
            input.touchUp(x1, y1, 0, Buttons.LEFT); settle(view, source);
            assertEquals(List.of(new BoardEditorSession.Selection(lot, "")), source.editorState().selection(),
                  "The box takes the hex, not the cars the zoom hides");
            GpuBoardTestUi.click("editor-content-left"); settle(view, source);
            assertEquals(List.of("left"), objects(source));
            var selected = terrain.editorObjects(lot).stream().filter(o -> o.id().equals("left")).findFirst().orElseThrow();
            assertTrue(selected.shown(), "The selected car draws at every zoom");
            assertFalse(terrain.editorObjects(lot).stream().filter(o -> o.id().equals("right")).findFirst().orElseThrow().shown());
            GpuBoardTestUi.capture(new File(OUTPUT, "editor-overview-selected-car.png"));
        });
    }

    private static BoardDecoration on(String id, double x, String support, String surface) {
        return car(id, x).transform(x, 0, 0, false, 1, BoardDecoration.Placement.surface(support, surface, 0));
    }

    private static Vector2 project(GpuBattleView view, float x, float y, float z) {
        Vector3 point = view.boardCamera.camera.project(new Vector3(x, y, z), 0, 0,
              view.boardCamera.camera.viewportWidth, view.boardCamera.camera.viewportHeight);
        return new Vector2(point.x, Gdx.graphics.getHeight() - point.y);
    }

    private interface Steps { void run(GpuBattleView view, GpuMapSource source) throws Exception; }

    private static void run(FutureTask<GpuMapSource> setup, int width, int height, Steps steps) throws Exception {
        SwingUtilities.invokeAndWait(setup);
        GpuMapSource source = setup.get();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var configuration = GpuBoardWindow.configuration(false);
        configuration.setWindowedMode(width, height);
        try {
            new Lwjgl3Application(new ApplicationAdapter() {
                @Override public void create() {
                    var view = new GpuBattleView(source);
                    try {
                        view.create(); GpuBoardTestUi.present(view);
                        view.boardCamera.setIsometric(false);
                        view.boardCamera.fit(source.takeFrame().scene());
                        settle(view, source);
                        steps.run(view, source);
                    } catch (Throwable error) { failure.set(error); }
                    finally { view.dispose(); Gdx.app.exit(); }
                }
            }, configuration);
        } finally { SwingUtilities.invokeAndWait(source::close); }
        if (failure.get() != null) { throw new AssertionError("Editor tools and groups", failure.get()); }
    }

    private static BoardDecoration car(String id, double x) {
        return new BoardDecoration(id, "prop", "scenery/vehicles/car", null, x, 0, 0, false, 1,
              BoardDecoration.Placement.ground(), 0);
    }

    private static List<String> objects(GpuMapSource source) {
        return source.editorState().selection().stream().map(BoardEditorSession.Selection::object).sorted().toList();
    }

    private static GpuTerrain terrain(GpuBattleView view) throws Exception {
        var field = GpuBattleView.class.getDeclaredField("terrain"); field.setAccessible(true); return (GpuTerrain) field.get(view);
    }

    /** An object's ground anchor in input coordinates, as the view's box selection projects it. */
    private static Vector2 anchor(GpuBattleView view, Coords owner, double x) {
        Vector3 point = view.boardCamera.camera.project(new Vector3(BoardGeometry.centerX(owner) + (float) x * BoardGeometry.width(),
              BoardGeometry.centerY(owner), 0), 0, 0, view.boardCamera.camera.viewportWidth, view.boardCamera.camera.viewportHeight);
        return new Vector2(point.x, Gdx.graphics.getHeight() - point.y);
    }

    private static void settle(GpuBattleView view, GpuMapSource source) throws Exception {
        SwingUtilities.invokeAndWait(source::refresh);
        for (int frame = 0; frame < 3; frame++) { view.render(); }
    }
}
