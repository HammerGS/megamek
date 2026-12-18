/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;

import megamek.client.ui.gdx.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Rectangle;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.TestWindow;
import megamek.client.ui.widgets.Vector2;

/**
 * The harness for the battle HUD's components: the HUD skin, the kit and a Stage in {@link UiTestStage}'s window
 * without a renderer, 1920 x 1080 at one unit a pixel. It is the window {@link GpuHost#host} answers with meanwhile;
 * work handed to {@link GpuHost#post} is dropped, as while no scene shows. Components go into {@link #window}, a
 * group of the emulated window's size at the stage's lower left, so the stage stays full-window at every size.
 */
final class GpuHudTestStage {
    /** The test body, with the harness it receives. */
    interface Body {
        void run(GpuHudTestStage hud) throws Exception;
    }

    /** The window: its held keys, pointer, clipboard and size are the test's to set. */
    final TestWindow host;
    final GpuBoardSkin theme = new GpuBoardSkin();
    final GpuHudKit kit = new GpuHudKit(theme.skin);
    final Stage stage;
    /** The emulated window; its size is set by {@link #size}. */
    final Group window = new Group();
    /** The unit images the test's snapshots reference; each frame hands them to the kit, as GpuHud will. */
    final Set<BoardScene.Pixels> sprites = new HashSet<>();

    private GpuHudTestStage(TestWindow host) {
        this.host = host;
        stage = UiTestStage.stage(host);
        window.setTransform(false);
        stage.addActor(window);
        size(1920, 1080);
    }

    /** Runs {@code body} with a stage in a window without a renderer, then disposes the stage, kit and skin. */
    static void run(Body body) {
        try (Window window = new Window()) {
            GpuHudTestStage hud = new GpuHudTestStage(window.host);
            try {
                body.run(hud);
            } finally {
                hud.stage.dispose();
                hud.kit.dispose();
                hud.theme.dispose();
            }
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    /**
     * {@link UiTestStage.Headless} as the window {@link GpuHost#host} answers with until it is closed. {@link #run}
     * opens one; a test that builds its own HUD before each method holds its own.
     */
    static final class Window implements AutoCloseable {
        private final UiTestStage.Headless headless;
        final TestWindow host;

        Window() {
            assertTrue(!GpuHost.hosted(), "Another UI host is active");
            headless = new UiTestStage.Headless();
            host = headless.window;
            GpuHost.window = host;
        }

        @Override
        public void close() {
            GpuHost.window = null;
            headless.close();
        }
    }

    /**
     * Emulates a window of {@code width} x {@code height} units in the lower left corner, which must fit in the real
     * window.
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

    /**
     * One frame: the window runs its queued work, the stage acts, the kit takes the unit images and the stage walks
     * its widgets as it would to draw them. Fails when a label then shows a missing message key.
     */
    void draw() {
        host.frame();
        stage.act(0);
        kit.update(sprites);
        stage.draw();
        UiTestStage.assertTexts(stage.getRoot());
    }

    /**
     * Scrolls {@code actor} into view where a panel holds it, then moves the pointer to its middle, clicks the left
     * button there and draws a frame.
     */
    void click(Actor actor) {
        if (UiTestStage.scrollIntoView(actor)) {
            draw();
        }
        UiTestStage.click(stage, actor, Buttons.LEFT);
        draw();
    }

    /** Moves the pointer to the middle of {@code actor} and draws a frame, which fires its enter and exit. */
    void move(Actor actor) {
        UiTestStage.move(stage, actor);
        draw();
    }

    /** The actor's bounds in stage units, y up; the window's lower left corner is the stage's. */
    static Rectangle bounds(Actor actor) {
        return UiTestStage.bounds(actor);
    }

    /** The part two boxes share; its width or height is not positive when they are apart. */
    static Rectangle shared(Rectangle one, Rectangle other) {
        float left = Math.max(one.x, other.x), bottom = Math.max(one.y, other.y);
        return new Rectangle(left, bottom, Math.min(one.x + one.width, other.x + other.width) - left,
              Math.min(one.y + one.height, other.y + other.height) - bottom);
    }

    /** Whether the part two boxes share is wider and taller than {@code slack}. */
    static boolean overlap(Rectangle one, Rectangle other, float slack) {
        Rectangle shared = shared(one, other);
        return shared.width > slack && shared.height > slack;
    }

    /** Whether the segment touches the box, by libGDX's test: a reference the HUD's own geometry does not share. */
    static boolean crosses(Vector2 from, Vector2 to, Rectangle box) {
        return com.badlogic.gdx.math.Intersector.intersectSegmentRectangle(from.x, from.y, to.x, to.y,
              new com.badlogic.gdx.math.Rectangle(box.x, box.y, box.width, box.height));
    }

    /** Fails when a visible actor at or below {@code group} reaches past the left or right edge of {@code bounds}. */
    static void assertHorizontalBounds(Group group, Actor bounds) {
        for (Actor actor : group.getChildren()) {
            if (!actor.isVisible()) { continue; }
            Vector2 point = actor.localToAscendantCoordinates(bounds, new Vector2());
            assertTrue(point.x >= -1 && point.x + actor.getWidth() <= bounds.getWidth() + 1,
                  actor.getName() + " overflows its panel: x=" + point.x + ", width=" + actor.getWidth()
                        + ", panel=" + bounds.getWidth());
            if (actor instanceof Group child) {
                assertHorizontalBounds(child, bounds);
            }
        }
    }

    /**
     * The E rule 6 layout checks: the actor lies inside the emulated window, overlaps none of the other slots'
     * rectangles and has no child wider than itself.
     */
    void assertLayout(Actor actor, Rectangle... slots) {
        Rectangle area = bounds(actor);
        assertTrue(area.x >= -.5f && area.y >= -.5f && area.x + area.width <= width() + .5f
              && area.y + area.height <= height() + .5f, actor.getName() + " at " + area + " leaves the "
              + width() + " x " + height() + " window");
        for (Rectangle slot : slots) {
            assertTrue(!overlap(area, slot, .5f), actor.getName() + " at " + area + " overlaps " + slot);
        }
        if (actor instanceof Group group) {
            assertHorizontalBounds(group, actor);
        }
    }
}
