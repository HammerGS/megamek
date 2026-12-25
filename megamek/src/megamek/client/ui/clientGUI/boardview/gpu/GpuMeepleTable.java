/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.annotation.Nullable;
import megamek.client.ui.toolkit.UiScene;
import megamek.client.ui.widgets.TextureRegion;
import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Plane;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector3;

/** A force on individual hexes. Reuses unchanged pieces and spreads new uploads over successive frames. */
public final class GpuMeepleTable implements UiScene.Resource {
    private static final float BASE_SHARE = .92f;
    private static final long BUILD_BUDGET_NANOS = 6_000_000;
    private static final float FRAMING_RATE = 9;

    /** The key identifies a unit between updates. A missing token leaves the hex itself visible. */
    public record Piece(Object key, @Nullable GpuMeeplePreview.Token token, Coords hex) { }

    private static final class Placed {
        Piece piece;
        final Matrix4 base = new Matrix4();
        final Matrix4 pose = new Matrix4();
        @Nullable MeepleDisplay.Visual visual;
        long appeared;
        float opacity = 1;
        boolean selected;
        float x;
        float y;

        void move(Piece next) {
            piece = next;
            x = BoardGeometry.centerX(next.hex());
            y = BoardGeometry.centerY(next.hex());
            base.setToTranslation(x, y, 0).scale(BASE_SHARE, BASE_SHARE, 1);
            if (visual != null) {
                visual.place(pose, x, y, 0);
            }
        }
    }

    private final MeepleDisplay display;
    private final Map<GpuMeeplePreview.Token, MeepleDisplay.Visual> visuals = new IdentityHashMap<>();
    private final ArrayDeque<Placed> waiting = new ArrayDeque<>();
    private Map<Object, Placed> placed = new LinkedHashMap<>();
    private final Camera camera = Camera.perspective();
    private final Plane tabletop;
    private final Vector3 point = new Vector3();
    private final Rectangle framed = new Rectangle(-1, -1, 2, 2);
    private final Rectangle framing = new Rectangle(framed);
    private long framedAt;
    private boolean cameraDirty = true;
    private boolean dirty = true;
    private boolean rising;

    /** Unlit linear RGB for each hex, including a distinct rim on selected units. */
    public GpuMeepleTable(Color ground, Color side, Color rim, Color selectedRim) {
        display = new MeepleDisplay(ground, side, rim, selectedRim, false);
        tabletop = new Plane(Vector3.Z, -display.top);
    }

    /** Centre of a hex's upper surface, in the same space as the framing rectangle. */
    public static Vector3 center(Coords hex) {
        return BoardGeometry.center(hex, GpuMeeplePreview.BASE_LEVELS);
    }

    public static float hexWidth() {
        return BoardGeometry.width();
    }

    public static float hexHeight() {
        return BoardGeometry.height();
    }

    /** New designs rise from their bases. Existing pieces keep their visibility, selection and animation. */
    public void show(List<Piece> pieces) {
        Map<Object, Placed> next = new LinkedHashMap<>();
        Set<GpuMeeplePreview.Token> used = Collections.newSetFromMap(new IdentityHashMap<>());
        waiting.clear();
        for (Piece piece : pieces) {
            Placed old = placed.remove(piece.key());
            if (old == null) {
                old = new Placed();
            } else if (old.piece.token() != piece.token()) {
                old.visual = null;
            }
            old.move(piece);
            if (piece.token() != null) {
                used.add(piece.token());
                if (old.visual == null) {
                    waiting.addLast(old);
                }
            }
            next.put(piece.key(), old);
        }
        placed = next;
        visuals.entrySet().removeIf(entry -> {
            if (used.contains(entry.getKey())) {
                return false;
            }
            entry.getValue().dispose();
            return true;
        });
        dirty = true;
    }

    /** Controls a unit and its base together. */
    public void state(Object key, float opacity, boolean selected) {
        Placed piece = placed.get(key);
        opacity = Math.clamp(opacity, 0, 1);
        if (piece != null && (piece.opacity != opacity || piece.selected != selected)) {
            piece.opacity = opacity;
            piece.selected = selected;
            dirty = true;
        }
    }

    public void frame(Rectangle rect, boolean animate) {
        if (framedAt == 0 || !framing.equals(rect) || !animate && !framed.equals(rect)) {
            framing.set(rect.x, rect.y, rect.width, rect.height);
            if (!animate || framedAt == 0) {
                framed.set(rect.x, rect.y, rect.width, rect.height);
                cameraDirty = true;
            }
            framedAt = System.nanoTime();
        }
    }

    /** The last frame that ended mid-rise must draw again even if the animation has finished since then. */
    public boolean moving() {
        return dirty || cameraDirty || !waiting.isEmpty() || rising || !framed.equals(framing);
    }

    /** The retained, transparent picture is borrowed until the table is changed or disposed. */
    public TextureRegion render(int width, int height) {
        width = Math.max(1, width);
        height = Math.max(1, height);
        boolean resized = !display.matches(width, height);
        if (!resized && !moving()) {
            return display.picture();
        }
        upload();
        if (resized || cameraDirty || !framed.equals(framing)) {
            ease();
            fit(camera, framed, width, height, display.top + hexWidth() * .55f, point);
            cameraDirty = false;
        }
        rising = false;
        display.begin(camera, width, height);
        try {
            // The board's masked fade writes depth only at the surviving pixels, so draw order is immaterial.
            for (Placed piece : placed.values()) {
                if (piece.opacity <= 0) {
                    continue;
                }
                display.base(piece.base, piece.selected, piece.opacity);
                if (piece.visual != null) {
                    float built = UnitPlayback.materialized(piece.appeared);
                    rising |= built < 1;
                    piece.visual.draw(piece.pose, piece.opacity, built);
                }
            }
        } finally {
            display.end();
        }
        dirty = false;
        return display.picture();
    }

    /** World position in the last picture's pixels from the bottom left, or null before the first frame. */
    public @Nullable Vector3 project(Vector3 world) {
        return display.picture() == null ? null
              : camera.project(new Vector3(world), 0, 0, camera.viewportWidth, camera.viewportHeight);
    }

    /** Hit the actual hex including its corners, leaving the gaps between the bases unselectable. */
    public @Nullable Object pick(float x, float y) {
        if (display.picture() == null) {
            return null;
        }
        var ray = camera.pickRay(x, y, camera.viewportWidth, camera.viewportHeight);
        if (!Intersector.intersectRayPlane(ray, tabletop, point)) {
            return null;
        }
        for (Placed piece : placed.values()) {
            float localX = piece.x + (point.x - piece.x) / BASE_SHARE;
            float localY = piece.y + (point.y - piece.y) / BASE_SHARE;
            if (piece.opacity > 0 && BoardGeometry.contains(piece.piece.hex(), localX, localY)) {
                return piece.piece.key();
            }
        }
        return null;
    }

    private void upload() {
        long start = System.nanoTime();
        while (!waiting.isEmpty()) {
            Placed piece = waiting.removeFirst();
            piece.visual = visuals.computeIfAbsent(piece.piece.token(), token -> display.new Visual(token));
            piece.visual.place(piece.pose, piece.x, piece.y, 0);
            piece.appeared = System.currentTimeMillis();
            if (System.nanoTime() - start >= BUILD_BUDGET_NANOS) {
                break;
            }
        }
    }

    private void ease() {
        if (framed.equals(framing)) {
            return;
        }
        long now = System.nanoTime();
        float seconds = Math.min(.1f, (now - framedAt) / 1e9f);
        framedAt = now;
        float share = 1 - (float) Math.exp(-FRAMING_RATE * seconds);
        framed.x += (framing.x - framed.x) * share;
        framed.y += (framing.y - framed.y) * share;
        framed.width += (framing.width - framed.width) * share;
        framed.height += (framing.height - framed.height) * share;
        float close = hexWidth() * .002f;
        if (Math.abs(framing.x - framed.x) < close && Math.abs(framing.y - framed.y) < close
              && Math.abs(framing.width - framed.width) < close && Math.abs(framing.height - framed.height) < close) {
            framed.set(framing.x, framing.y, framing.width, framing.height);
        }
    }

    /** Fit the eight corners analytically using the fixed south-facing view. */
    static void fit(Camera camera, Rectangle rect, int width, int height, float tall, Vector3 target) {
        var view = GpuMeeplePreview.VIEW;
        float tangent = GpuMeeplePreview.TANGENT;
        float y = rect.height * .5f;
        float z = tall * .5f;
        // The nearest edge limits the width. The far upper and near lower edges limit the height.
        float closest = z * view.z - y * view.y;
        float halfHeight = y * view.z - z * view.y;
        float across = closest + rect.width * .5f * height / (tangent * width);
        float distance = Math.max(across, halfHeight / tangent);
        // Their depths differ by twice this amount. Offset the aim so their projections straddle the centre.
        float depth = z * view.z + y * view.y;
        float shift = halfHeight * depth / distance;
        target.set(rect.x + rect.width * .5f, rect.y + y + view.z * shift, z - view.y * shift);
        GpuMeeplePreview.aim(camera, width, height, target, distance, true);
    }

    @Override
    public void dispose() {
        visuals.values().forEach(MeepleDisplay.Visual::dispose);
        visuals.clear();
        waiting.clear();
        placed.clear();
        display.dispose();
    }
}
