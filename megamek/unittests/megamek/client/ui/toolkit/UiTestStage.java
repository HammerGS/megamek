/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Layout;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.TestWindow;
import megamek.client.ui.widgets.Texture;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The toolkit's test harness, and the helpers every native view's test shares. {@link #run} gives its body a window
 * without a renderer, 1920 x 1080 at one stage unit a pixel as the prototype's CSS pixels, with a UiTheme from
 * data/fonts, a UiKit and a Stage. Nothing is drawn: a frame acts the stage and walks its widgets, so layout, input
 * and commands run as in a real window. A run fails when a texture page made in it outlives it.
 */
public final class UiTestStage {
    /** MegaMek's fonts directory, as the tests run in the game's directory. */
    public static final File FONTS = new File("data", "fonts");

    /** The test body, with the harness it receives. */
    public interface Body {
        void run(UiTestStage ui) throws Exception;
    }

    /** The window: its held keys, pointer, clipboard and size are the test's to set. */
    public final TestWindow host;
    public final UiTheme theme = new UiTheme(FONTS);
    public final UiKit kit = new UiKit(theme.skin);
    public final Stage stage;
    /** The window's area: a group of the stage's size, in which {@link #place} lays out actors from the top left. */
    public final Group window = new Group();

    private UiTestStage(TestWindow host) {
        this.host = host;
        stage = stage(host);
        window.setTransform(false);
        window.setSize(stage.getWidth(), stage.getHeight());
        stage.addActor(window);
    }

    /** Runs {@code body} with a stage in a window without a renderer, then disposes the stage and the theme. */
    public static void run(Body body) {
        try (Headless headless = new Headless()) {
            UiTestStage ui = new UiTestStage(headless.window);
            try {
                body.run(ui);
            } finally {
                ui.stage.dispose();
                ui.theme.dispose();
            }
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    /**
     * A 1920 x 1080 window without a renderer: its texture pages have no GPU copy. Closing it fails when one of them
     * was not disposed. {@link #run} opens one; a test that sets up before each method holds its own.
     */
    public static final class Headless implements AutoCloseable {
        public final TestWindow window = new TestWindow(1920, 1080);
        private final Set<Texture> pages = Collections.synchronizedSet(
              Collections.newSetFromMap(new IdentityHashMap<>()));

        public Headless() {
            UiPixels.maker((width, height, format, pixels, filter, levels, anisotropy, kept) -> {
                UiPixels.Page page = new UiPixels.Page() {
                    @Override public int getWidth() { return width; }
                    @Override public int getHeight() { return height; }
                    @Override public Filter getFilter() { return filter; }
                    @Override public void changed(int top, int rows) { }
                    @Override public void dispose() { pages.remove(this); }
                };
                pages.add(page);
                return page;
            });
        }

        @Override
        public void close() {
            UiPixels.maker(null);
            assertTrue(pages.isEmpty(), pages.size() + " texture pages left after disposal");
        }
    }

    /** A stage that covers {@code window} and draws nothing. */
    public static Stage stage(TestWindow window) {
        return new Stage(new TestBatch(window), window);
    }

    /**
     * One frame: the window runs its queued work, the stage acts and walks its widgets as it would to draw them.
     * Fails when a label then shows a missing message key.
     */
    public void draw() {
        host.frame();
        stage.act(0);
        stage.draw();
        assertTexts(stage.getRoot());
    }

    /**
     * Scrolls {@code actor} into view where a panel holds it, as a player does to reach a control below the fold, then
     * moves the pointer to its middle, clicks the left button there and draws a frame.
     */
    public void click(Actor actor) {
        assertNotNull(actor, "The control is in the view");
        if (scrollIntoView(actor)) {
            draw();
        }
        click(stage, actor, Buttons.LEFT);
        draw();
    }

    /** Types {@code text} into what has the keyboard and draws a frame. */
    public void type(String text) {
        for (char typed : text.toCharArray()) {
            stage.keyTyped(typed);
        }
        draw();
    }

    /** Presses and releases a {@link megamek.client.ui.widgets.Keys} key and draws a frame. */
    public void key(int key) {
        stage.keyDown(key);
        stage.keyUp(key);
        draw();
    }

    /** Moves the pointer to the middle of {@code actor} and draws a frame, which fires its enter and exit. */
    public void move(Actor actor) {
        move(stage, actor);
        draw();
    }

    /**
     * Moves the pointer to the middle of {@code actor}, then presses and releases {@code button} there; the window
     * reports the button as held meanwhile.
     */
    public static void click(Stage stage, Actor actor, int button) {
        Vector2 point = move(stage, actor);
        TestWindow window = stage.host() instanceof TestWindow test ? test : null;
        if (window != null) { window.buttons.add(button); }
        stage.touchDown((int) point.x, (int) point.y, 0, button);
        if (window != null) { window.buttons.remove(button); }
        stage.touchUp((int) point.x, (int) point.y, 0, button);
    }

    /**
     * Moves the pointer to the middle of {@code actor}; the stage fires enter and exit when it next acts.
     *
     * @return where that is, in the pixels of the window's pointer events, y down
     */
    public static Vector2 move(Stage stage, Actor actor) {
        assertNotNull(actor, "The control is in the view");
        Vector2 point = stage.stageToScreenCoordinates(
              actor.localToStageCoordinates(new Vector2(actor.getWidth() / 2, actor.getHeight() / 2)));
        point.set(Math.round(point.x), Math.round(point.y));
        if (stage.host() instanceof TestWindow window) {
            window.pointerX = (int) point.x;
            window.pointerY = (int) point.y;
        }
        stage.mouseMoved((int) point.x, (int) point.y);
        return point;
    }

    /**
     * Acts {@code stage} in 60 Hz frames until no UiList moves a row any more (a dropped or keyboard-moved row has
     * landed and its view heard the move), at most three seconds. A list whose row the pointer still holds stays busy.
     */
    public static void settle(Stage stage) {
        for (int frame = 0; frame < 180 && moving(stage.getRoot()); frame++) {
            stage.act(1 / 60f);
        }
    }

    private static boolean moving(Actor actor) {
        if (actor instanceof UiList list && list.busy()) {
            return true;
        }
        if (actor instanceof Group group) {
            for (Actor child : group.getChildren()) {
                if (moving(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Messages renders a missing key as "!key!". */
    public static void assertTexts(Actor actor) {
        if (actor instanceof Label label) {
            assertFalse(label.getText().toString().startsWith("!"), "Missing message key: " + label.getText());
        }
        if (actor instanceof Group group) {
            group.getChildren().forEach(UiTestStage::assertTexts);
        }
    }

    /** Whether the actor is on a stage and shown: it and every group above it are visible. */
    public static boolean shown(Actor actor) {
        for (Actor each = actor; each != null; each = each.getParent()) {
            if (!each.isVisible()) {
                return false;
            }
        }
        return actor != null && actor.getStage() != null;
    }

    /** The texts of the visible, non-empty labels at or below {@code actor}, depth first; none for null. */
    public static List<String> texts(Actor actor) {
        List<String> texts = new ArrayList<>();
        if (actor != null && actor.isVisible()) {
            if (actor instanceof Label label && label.getText().length() > 0) {
                texts.add(label.getText().toString());
            }
            if (actor instanceof Group group) {
                group.getChildren().forEach(child -> texts.addAll(texts(child)));
            }
        }
        return texts;
    }

    /**
     * Scrolls the scrolling panels that hold {@code actor} until it is in view, as a player scrolls to a control below
     * the fold; true when one of them moved. A scroll pane places its widget when it is drawn next.
     */
    public static boolean scrollIntoView(Actor actor) {
        boolean moved = false;
        for (Actor parent = actor.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollPane scroll) {
                scroll.validate();
                float x = scroll.getScrollX(), y = scroll.getScrollY();
                Vector2 position = actor.localToAscendantCoordinates(scroll.getActor(), new Vector2());
                scroll.scrollTo(position.x, position.y, actor.getWidth(), actor.getHeight(), false, true);
                scroll.updateVisualScroll();
                moved |= x != scroll.getScrollX() || y != scroll.getScrollY();
            }
        }
        return moved;
    }

    /** Whether one actor's bounds lie within another's. */
    public static boolean contains(Actor outer, Actor inner) {
        Rectangle around = bounds(outer), box = bounds(inner);
        return box.x >= around.x && box.y >= around.y && box.x + box.width <= around.x + around.width
              && box.y + box.height <= around.y + around.height;
    }

    /** The actor's bounds in stage units, y up; the window's lower left corner is the stage's. */
    public static Rectangle bounds(Actor actor) {
        Vector2 corner = actor.localToStageCoordinates(new Vector2());
        return new Rectangle(corner.x, corner.y, actor.getWidth(), actor.getHeight());
    }

    /**
     * Adds or moves the actor so that its top-left corner is at (x, y) of {@code window}, y down as in the prototype's
     * CSS; a table keeps a width set before, at its preferred height.
     */
    public static <T extends Actor> T place(Group window, T actor, float x, float y) {
        window.addActor(actor);
        if (actor instanceof Table table) {
            float width = table.getWidth();
            table.pack();
            if (width > 0) {
                table.setWidth(width);
                table.validate();
            }
        } else if (actor instanceof Layout layout) {
            layout.pack();
        }
        actor.setPosition(x, window.getHeight() - y - actor.getHeight());
        return actor;
    }
}
