/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Drawable;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.TextField;
import megamek.client.ui.widgets.Vector2;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.planetaryConditions.PlanetaryConditions;
import org.junit.jupiter.api.Test;

/**
 * The lobby's board inspection on the desktop renderer, whose inset draws and picks the board
 * ({@link GpuHost.Desktop#preview}): the panel turns the pointer and keys into its camera, the hover card, the hex
 * menu's line of sight and measuring. The inset is a stand-in that reports where it was asked to pick; the boards are
 * 6 x 5 map previews with light woods on one hex.
 */
class LobbyBoardPreviewTest {
    private static final Coords WOODS = new Coords(2, 2), FAR = new Coords(5, 3);

    private final List<StandIn> insets = new ArrayList<>();
    /** Whether the insets have their board built, as the desktop's own one reports after its background build. */
    private boolean ready = true;

    @Test
    void theInsetsPicksDriveTheHexCardTheLineOfSightAndMeasuring() {
        run((hud, kit, preview) -> {
            GpuMapSource source = open(hud, preview, board(2));
            StandIn inset = insets.getLast();
            Image image = preview.findActor("map-inspection-image");

            // The inset's target counts its rows from the top, the image its units from the bottom
            inset.next = new LobbyBoardPreview.Pick(WOODS, Float.NaN);
            Vector2 at = hud.stage.stageToScreenCoordinates(image.localToStageCoordinates(
                  new Vector2(40, image.getHeight() - 150)));
            hud.stage.mouseMoved(Math.round(at.x), Math.round(at.y));
            assertEquals(40, inset.pickedX, 1);
            assertEquals(150, inset.pickedY, 1, "a point near the image's top is a row near the target's top");
            refresh(hud, source);
            assertTrue(UiTestStage.texts(preview.findActor("map-hex")).contains("HEX " + WOODS.getBoardNum()),
                  "the hovered hex's card shows");
            hud.stage.mouseMoved(1500, 100);
            hud.draw();
            refresh(hud, source);
            assertNull(preview.findActor("map-hex"), "leaving the board clears its card");

            // A right click offers the line of sight from the picked surface; a left click then ends it
            inset.next = new LobbyBoardPreview.Pick(WOODS, 3 * BoardGeometry.level());
            UiTestStage.click(hud.stage, image, Buttons.RIGHT);
            refresh(hud, source);
            hud.click(hud.stage.getRoot().findActor("map-line-of-sight"));
            refresh(hud, source);
            var los = source.takeFrame().panels().los();
            assertTrue(los.open());
            assertEquals(WOODS, los.start().coords());
            assertEquals(1, los.start().height(), "the floor picked a level above the woods' ground");
            inset.next = new LobbyBoardPreview.Pick(FAR, Float.NaN);
            UiTestStage.click(hud.stage, image, Buttons.LEFT);
            refresh(hud, source);
            assertEquals(FAR, source.takeFrame().panels().los().end().coords());
            assertTrue(UiTestStage.shown(preview.findActor("los-panel")));
        });
    }

    @Test
    void cameraKeysDragsAndTheWheelMoveTheCameraOnlyWhileThePreviewHasFocus() {
        run((hud, kit, preview) -> {
            GpuMapSource source = open(hud, preview, board(0));
            BoardCamera camera = insets.getLast().camera;
            Image image = preview.findActor("map-inspection-image");
            float bearing = camera.azimuth();
            assertTrue(hud.stage.keyDown(Keys.E));
            hud.stage.act(.05f);
            hud.stage.keyUp(Keys.E);
            assertNotEquals(bearing, camera.azimuth(), "camera keys work before a click inside a newly opened preview");

            // Right drags pan and middle drags orbit, Shift at the press swaps them; a left drag leaves the camera
            for (int button : new int[] { Buttons.LEFT, Buttons.RIGHT, Buttons.MIDDLE }) {
                for (boolean shift : new boolean[] { false, true }) {
                    camera.reset(source.takeFrame().scene());
                    float azimuth = camera.azimuth();
                    Vector3 focus = camera.focus.cpy();
                    if (shift) { hud.host.held.add(Keys.SHIFT_LEFT); }
                    drag(hud, image, button);
                    hud.host.held.remove(Keys.SHIFT_LEFT);
                    String gesture = (shift ? "Shift+" : "") + "button " + button;
                    boolean orbit = button != Buttons.LEFT && (button == Buttons.MIDDLE) != shift;
                    boolean pan = button != Buttons.LEFT && !orbit;
                    assertEquals(orbit, Math.abs(camera.azimuth() - azimuth) > .001f, gesture + " orbits");
                    if (!orbit) {
                        assertEquals(pan, !focus.epsilonEquals(camera.focus, .001f), gesture + " pans");
                    }
                }
            }

            // A field the player clicks takes the keys, and the one held meanwhile is forgotten
            TextField search = kit.input("", true);
            search.setBounds(1200, 100, 220, 35);
            hud.window.addActor(search);
            assertTrue(hud.stage.keyDown(Keys.E));
            hud.click(search);
            bearing = camera.azimuth();
            Vector3 still = camera.focus.cpy();
            hud.stage.keyDown(Keys.W);
            hud.stage.keyTyped('w');
            hud.stage.keyDown(Keys.E);
            hud.stage.keyTyped('e');
            hud.stage.act(.1f);
            assertEquals("we", search.getText());
            assertEquals(bearing, camera.azimuth(), .001f);
            assertTrue(still.epsilonEquals(camera.focus, .001f), "typing in another field must not move the camera");

            // The wheel zooms at once and gives the camera keys back
            Vector2 over = UiTestStage.move(hud.stage, image);
            UiKit.focusScrollAt(hud.stage, Math.round(over.x), Math.round(over.y));
            float zoom = camera.camera.zoom;
            assertTrue(hud.stage.scrolled(0, -1));
            assertNotEquals(zoom, camera.camera.zoom, "the first wheel tick zooms without a click");
            assertSame(image, hud.stage.getKeyboardFocus());
            hud.stage.act(.05f);
            assertEquals(bearing, camera.azimuth(), .001f, "the key held when the field took the focus stays released");
            assertTrue(hud.stage.keyDown(Keys.E));
            hud.stage.act(.05f);
            hud.stage.keyUp(Keys.E);
            assertNotEquals(bearing, camera.azimuth());

            // A click outside releases the keys even where nothing takes them
            Actor outside = new Actor();
            outside.setBounds(1200, 300, 200, 50);
            hud.window.addActor(outside);
            hud.click(outside);
            assertNull(hud.stage.getKeyboardFocus());
        });
    }

    @Test
    void anotherBoardReleasesTheFirstAndOpensFittedOnceItsInsetIsReadyWithoutTakingTheKeyboard() {
        run((hud, kit, preview) -> {
            GpuMapSource first = open(hud, preview, board(0));
            StandIn shown = insets.getLast();
            BoardCamera camera = shown.camera;
            Image image = preview.findActor("map-inspection-image");
            camera.orbit(30, 10);
            assertSame(shown, image.getDrawable());

            preview.loading("Another board");
            SwingUtilities.invokeAndWait(() -> { });
            assertTrue(shown.disposed, "the first board's inset is released");
            assertTrue(first.isClosed(), "and its source");
            assertNull(image.getDrawable(), "the first board disappears as soon as another is asked for");
            TextField search = kit.input("", true);
            search.setBounds(1200, 100, 220, 35);
            hud.window.addActor(search);
            hud.click(search);

            ready = false;
            GpuMapSource second = source(board(3));
            preview.show(second);
            hud.draw();
            hud.draw();
            assertEquals(3, insets.getLast().frame.scene().tile(WOODS).elevation(), "a new inset has the new board");
            assertTrue(preview.findActor("board-loading-panel").isVisible(), "loading shows until the inset is built");
            ready = true;
            hud.draw();
            assertSame(insets.getLast(), image.getDrawable());
            assertEquals(45, camera.azimuth(), .001f, "a new board opens at the isometric bearing");
            assertEquals(BoardCamera.ISOMETRIC_TILT, camera.tilt(), .001f);
            assertSame(search, hud.stage.getKeyboardFocus(), "finishing a load leaves the field the player clicked");

            // Other ground, such as the board now in vacuum, needs a new build under the player's camera.
            StandIn built = insets.getLast();
            camera.orbit(30, 10);
            float azimuth = camera.azimuth();
            built.outdated = true;
            hud.draw();
            assertTrue(built.disposed, "an inset built for other ground is released");
            assertNotSame(built, insets.getLast(), "and another is built");
            assertSame(insets.getLast(), image.getDrawable());
            assertEquals(azimuth, camera.azimuth(), .001f, "the camera stays where the player left it");

            preview.dispose();
            SwingUtilities.invokeAndWait(() -> { });
            assertTrue(insets.getLast().disposed);
            assertTrue(second.isClosed());
        });
    }

    /** The test body, with the panel in the harness's window and the kit it was built with. */
    private interface Body {
        void run(GpuHudTestStage hud, UiKit kit, LobbyBoardPreview preview) throws Exception;
    }

    /** Runs {@code body} with a 960 x 720 panel whose desktop hands out stand-in insets. */
    private void run(Body body) {
        GpuHost.Desktop desktop = mock(GpuHost.Desktop.class);
        when(desktop.preview(any(), any(), any())).thenAnswer(call -> {
            StandIn inset = new StandIn(call.getArgument(0), call.getArgument(1));
            insets.add(inset);
            return inset;
        });
        GpuHost.desktop = desktop;
        try {
            GpuHudTestStage.run(hud -> {
                UiKit kit = new UiKit(hud.theme.skin);
                LobbyBoardPreview preview = new LobbyBoardPreview(kit, () -> { });
                hud.window.addActor(preview);
                preview.setBounds(0, 0, 960, 720);
                try {
                    body.run(hud, kit, preview);
                } finally {
                    preview.dispose();
                    SwingUtilities.invokeAndWait(() -> { });
                }
            });
        } finally {
            GpuHost.desktop = null;
        }
    }

    /** Opens {@code board} as the lobby does: the loading screen reaches the window, then the inset shows the board. */
    private static GpuMapSource open(GpuHudTestStage hud, LobbyBoardPreview preview, Board board) throws Exception {
        preview.loading("Board");
        GpuMapSource source = source(board);
        preview.show(source);
        hud.draw();
        hud.draw();
        return source;
    }

    private static Board board(int woodsLevel) {
        Board board = Board.createEmptyBoard(6, 5);
        board.setHex(WOODS, new Hex(woodsLevel, "woods:1", "", WOODS));
        return board;
    }

    private static GpuMapSource source(Board board) throws Exception {
        var created = new FutureTask<>(() -> new GpuMapSource(
              GpuBoardWindow.previewGame(board, new PlanetaryConditions()), null, null));
        SwingUtilities.invokeAndWait(created);
        return created.get();
    }

    /** Lets the source take in what the panel sent it, then draws the frame that shows it. */
    private static void refresh(GpuHudTestStage hud, GpuMapSource source) throws Exception {
        SwingUtilities.invokeAndWait(source::refresh);
        hud.draw();
    }

    /** Presses {@code button} over the middle of {@code actor}, moves the pointer 60 x 20 pixels and releases it. */
    private static void drag(GpuHudTestStage hud, Actor actor, int button) {
        Vector2 at = UiTestStage.move(hud.stage, actor);
        int x = Math.round(at.x), y = Math.round(at.y);
        hud.host.buttons.add(button);
        hud.stage.touchDown(x, y, 0, button);
        hud.stage.touchDragged(x + 60, y + 20, 0);
        hud.host.buttons.remove(button);
        hud.stage.touchUp(x + 60, y + 20, 0, button);
    }

    /** The desktop's inset as the panel sees it: it reports where it was asked to pick and answers {@link #next}. */
    private final class StandIn extends Drawable implements LobbyBoardPreview.Inset {
        final BoardCamera camera;
        final BoardSource.Frame frame;
        LobbyBoardPreview.Pick next;
        int pickedX = -1, pickedY = -1;
        boolean disposed, outdated;

        StandIn(BoardCamera camera, BoardSource.Frame frame) {
            this.camera = camera;
            this.frame = frame;
        }

        @Override
        public LobbyBoardPreview.Pick pick(int x, int y) {
            pickedX = x;
            pickedY = y;
            return next;
        }

        @Override
        public boolean update(BoardSource.Frame frame, BoardSource.UiPreferences preferences, float scale, float delta,
              Coords hovered, float height, GpuLoadingPanel loading, Image image) {
            if (ready && image.getDrawable() != this) { image.setDrawable(this); }
            return ready;
        }

        @Override
        public boolean outdated(BoardSource.Frame frame) { return outdated; }

        @Override
        public void draw(Batch batch, float x, float y, float width, float height) { }

        @Override
        public void dispose() { disposed = true; }
    }
}
