/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.ScreenUtils;
import megamek.client.ui.gdx.GlUiTestStage;
import megamek.client.ui.gdx.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Rectangle;
import megamek.client.ui.widgets.Stage;

/**
 * {@link GpuHudTestStage} on a real OpenGL window, for the smoke tests that still read pixels; it goes with the last
 * of them. With {@link GlUiTestStage} it writes {name}.png and {name}-vs-mock.png and fails when a GL texture outlives
 * the test. All calls run on the GL thread.
 */
final class GlHudTestStage {
    /** The hud-v3 screenshots, by default from the sibling checkout; comparisons are skipped without them. */
    static final File MOCK = GlUiTestStage.MOCK;

    /** The test body; it runs on the GL thread with the harness it receives. */
    interface Body {
        void run(GlHudTestStage hud) throws Exception;
    }

    final GpuBoardSkin theme = new GpuBoardSkin();
    final GpuHudKit kit = new GpuHudKit(theme.skin);
    final Stage stage = GlUiTestStage.stage();
    /** The emulated window; its size is set by {@link #size}. */
    final Group window = new Group();
    /** The unit images the test's snapshots reference; each frame hands them to the kit, as GpuHud will. */
    final Set<BoardScene.Pixels> sprites = new HashSet<>();

    private GlHudTestStage() {
        // Units per logical pixel = back-buffer pixels per logical pixel, so one unit is one back-buffer pixel.
        float density = Gdx.graphics.getBackBufferWidth() / (float) Gdx.graphics.getWidth();
        stage.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight(), density);
        window.setTransform(false);
        stage.addActor(window);
        size(1920, 1080);
    }

    /**
     * Opens the battle window's configuration, hidden, at 1920 x 1080, runs {@code body}, disposes the stage, kit and
     * skin, and checks that every GL texture made in between was deleted.
     */
    static void run(Body body) {
        Lwjgl3ApplicationConfiguration configuration = GpuBoardWindow.configuration(false);
        configuration.setWindowedMode(1920, 1080);
        GlUiTestStage.onGl(configuration, () -> {
            GlHudTestStage hud = new GlHudTestStage();
            try {
                body.run(hud);
            } finally {
                hud.stage.dispose();
                hud.kit.dispose();
                hud.theme.dispose();
            }
        });
    }

    /**
     * Emulates a window of {@code width} x {@code height} units (back-buffer pixels) in the lower left corner, which
     * must fit in the real window.
     */
    void size(int width, int height) {
        assertTrue(width <= stage.getWidth() && height <= stage.getHeight(), "A " + width + " x " + height
              + " window does not fit in the " + stage.getWidth() + " x " + stage.getHeight() + " stage");
        window.setSize(width, height);
    }

    int width() {
        return Math.round(window.getWidth());
    }

    int height() {
        return Math.round(window.getHeight());
    }

    /** Clears to a mid-tone olive, roughly the grass behind the prototype's panels, and draws one frame. */
    void draw() {
        ScreenUtils.clear(.42f, .5f, .3f, 1, true);
        drawStage();
    }

    /** Draws one frame of the stage over whatever the back buffer holds, e.g. a board-space harness. */
    void drawStage() {
        GpuHost.windowViewport(stage);
        stage.act(0);
        kit.update(sprites);
        stage.draw();
    }

    /**
     * Writes the emulated window's area of the back buffer to {name}.png after checking that no label shows a
     * missing message key; the caller disposes the returned image.
     */
    Pixmap capture(String name) {
        UiTestStage.assertTexts(stage.getRoot());
        return GlUiTestStage.capture(name, width(), height());
    }

    /** Writes the whole back buffer, which a board-space harness fills, to {name}.png. */
    Pixmap captureBackBuffer(String name) {
        return GlUiTestStage.capture(name, Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight());
    }

    /** Writes {name}-vs-mock.png: the actor's area of {@code captured} beside the same area of the mock. */
    void compare(String name, Pixmap captured, Actor actor, String mock, int x, int y) {
        GlUiTestStage.compare(name, captured, actor, mock, x, y);
    }

    /**
     * The E rule 6 layout checks: the actor lies inside the emulated window, overlaps none of the other slots'
     * rectangles and has no child wider than itself.
     */
    void assertLayout(Actor actor, Rectangle... slots) {
        Rectangle area = GpuHudTestStage.bounds(actor);
        assertTrue(area.x >= -.5f && area.y >= -.5f && area.x + area.width <= width() + .5f
              && area.y + area.height <= height() + .5f, actor.getName() + " at " + area + " leaves the "
              + width() + " x " + height() + " window");
        for (Rectangle slot : slots) {
            assertTrue(!GpuHudTestStage.overlap(area, slot, .5f), actor.getName() + " at " + area + " overlaps " + slot);
        }
        if (actor instanceof Group group) {
            GpuHudTestStage.assertHorizontalBounds(group, actor);
        }
    }
}
