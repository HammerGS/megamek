/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.disc;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.TimeUtils;
import jakarta.annotation.Nullable;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.Triangle;
import megamek.common.board.Coords;

/**
 * The known minefields lying on their hexes in both board views. One that appears in play stamps onto its hex: the band
 * darkens in, its stripes run round the hex, the mines drop in one by one and its tag (GpuMarkers) fades in last.
 */
final class BoardMinefields {
    /** A minefield's hazard band, in hex radii from its centre, and its colours (mock 9 B). */
    private static final float BAND_OUTER = .93f;
    private static final float BAND_INNER = .80f;
    private static final int STRIPES = 7;
    private static final float STUD = .09f;
    /** Where its six mines lie, in hex radii east and north of the centre. */
    private static final float[][] STUDS = { { -.38f, .30f }, { .22f, .42f }, { .45f, -.08f }, { -.12f, -.12f },
          { -.42f, -.36f }, { .18f, -.44f } };
    private static final Color AMBER = new Color(240 / 255f, 180 / 255f, 60 / 255f, .92f);
    private static final Color INK = new Color(16 / 255f, 18 / 255f, 16 / 255f, .84f);
    private static final Color TINT = new Color(20 / 255f, 14 / 255f, 6 / 255f, .24f);
    private static final Color RIM = new Color(24 / 255f, 26 / 255f, 20 / 255f, .95f);
    private static final Color CASE = new Color(52 / 255f, 58 / 255f, 44 / 255f, 1);
    private static final Color PLATE = new Color(86 / 255f, 94 / 255f, 70 / 255f, 1);
    /** How long a stamp takes. The times below are fractions of it. */
    static final long STAMP_MILLIS = 1000;
    private static final float STRIPES_FROM = .08f;
    private static final float STRIPES_SPAN = .3f;
    private static final float MINES_FROM = .42f;
    private static final float MINE_STEP = .07f;
    private static final float MINE_DROP = .14f;
    private static final float TAG_FROM = .8f;

    private BoardScene scene;
    private int revision = -1;
    private List<Coords> mined = List.of();
    /** The minefields still landing, by hex: when the stamp started, or 0 while it waits for a replay to finish. */
    private final Map<Coords, Long> stamps = new LinkedHashMap<>();
    /** The stamps' clock; review sheets stop it. */
    LongSupplier clock = TimeUtils::millis;

    /** The scene's known minefields, by hex (BoardClientState.minefieldMarkers). */
    static List<Coords> mined(@Nullable BoardScene scene) {
        if (scene == null) { return List.of(); }
        List<Coords> mined = new ArrayList<>();
        for (BoardMarker marker : scene.markers()) {
            if (marker.kind() == BoardMarker.Kind.MINEFIELD) { mined.add(marker.coords()); }
        }
        return mined;
    }

    /**
     * Follow the shown board. A minefield that appears on it waits while a replay plays, so a mine laid at a move's end
     * lands after the unit gets there. Those known when the board first shows, or on another board, just lie there.
     * Returns whether {@link #draw} changed.
     */
    boolean update(@Nullable BoardScene next, boolean playing) {
        List<Coords> known = mined(next);
        boolean sameBoard = scene != null && next != null && scene.boardId() == next.boardId();
        boolean changed = !known.equals(mined) || !known.isEmpty()
              && (!sameBoard || scene.tiles() != next.tiles() || revision != BoardGeometry.revision());
        if (!sameBoard) {
            stamps.clear();
        } else {
            for (Coords hex : known) {
                if (!mined.contains(hex)) { stamps.putIfAbsent(hex, 0L); }
            }
            stamps.keySet().retainAll(known);
            long now = clock.getAsLong();
            changed |= stamps.values().removeIf(start -> start != 0 && now - start >= STAMP_MILLIS);
            if (!playing) { stamps.replaceAll((hex, start) -> start == 0 ? now : start); }
        }
        scene = next;
        mined = known;
        revision = BoardGeometry.revision();
        return changed;
    }

    /**
     * Whether a mine still has to settle: one stamps, {@code next} shows a new one, or the server has yet to reveal the
     * {@code expected} one. Sending a move selects the next unit before that reveal, so the HUD and the camera wait for
     * the mine to land in view.
     */
    boolean landing(@Nullable BoardScene next, @Nullable Coords expected) {
        List<Coords> known = mined(next);
        return !stamps.isEmpty() || expected != null && !known.contains(expected)
              || scene != null && next != null && scene.boardId() == next.boardId() && !mined.containsAll(known);
    }

    /** How far a minefield's stamp has come, from 0 to 1; 1 for one that is not stamping. */
    float stamped(Coords hex) {
        Long start = stamps.get(hex);
        if (start == null) { return 1; }
        return start == 0 ? 0 : MathUtils.clamp((clock.getAsLong() - start) / (float) STAMP_MILLIS, 0, 1);
    }

    /** The opacity of a minefield's tag, which fades in as its stamp ends. */
    float tagOpacity(Coords hex) {
        return phase(stamped(hex), TAG_FROM, 1 - TAG_FROM);
    }

    /** The hexes being stamped now. {@link #drawStamps} needs a new frame while there are any. */
    List<Coords> stamping() {
        return stamps.entrySet().stream().filter(stamp -> stamp.getValue() != 0).map(Map.Entry::getKey).toList();
    }

    /** The minefields at rest. */
    void draw(Triangle sink) {
        for (Coords hex : mined) {
            if (!stamps.containsKey(hex)) { minefield(sink, hex, 1); }
        }
    }

    void drawStamps(Triangle sink) {
        for (Coords hex : stamping()) { minefield(sink, hex, stamped(hex)); }
    }

    /** How far a part of an animation that starts at {@code from} and lasts {@code length} has come, from 0 to 1. */
    private static float phase(float progress, float from, float length) {
        return MathUtils.clamp((progress - from) / length, 0, 1);
    }

    /**
     * A dark band round the hex inside its edge, slanted amber hazard stripes over it, the ground inside faintly
     * darkened and six anti-tank mines seen from above. It lies flat on the hex's annotation plane, as the tactical
     * fills do: draped on the ground, its rim ran down a cliff's sloped edge and its stripes sank under it.
     */
    private void minefield(Triangle sink, Coords hex, float progress) {
        if (scene.tile(hex) == null) { return; }
        Vector3 center = BoardGeometry.center(hex, 0);
        center.z = BoardTacticalGeometry.floatingZ(scene, hex);
        float band = phase(progress, 0, STRIPES_FROM + STRIPES_SPAN);
        for (int corner = 0; corner < 6; corner++) {
            Vector3 a = corner(hex, center, corner, BAND_OUTER), b = corner(hex, center, corner + 1, BAND_OUTER);
            Vector3 c = corner(hex, center, corner, BAND_INNER), d = corner(hex, center, corner + 1, BAND_INNER);
            sink.triangle(center, c, d, TINT, TINT.a * band);
            sink.quad(a, b, d, c, INK, INK.a * band);
            // All stripes are alike: parallel to the next corner's mitre, as wide as the gaps between them. The wedge
            // left at each corner is that wide halfway across the band, so the pattern runs evenly round the hex.
            Vector3 mitre = b.cpy().sub(d);
            for (int stripe = 0; stripe < STRIPES; stripe++) {
                float shown = phase(progress, STRIPES_FROM
                      + STRIPES_SPAN * (corner * STRIPES + stripe) / (6 * STRIPES), STRIPES_SPAN / 6);
                if (shown <= 0) { continue; }
                Vector3 from = c.cpy().lerp(d, 2 * stripe / (2 * STRIPES - 1f));
                Vector3 to = c.cpy().lerp(d, (2 * stripe + 1) / (2 * STRIPES - 1f));
                sink.quad(from.cpy().add(mitre), to.cpy().add(mitre), to, from, AMBER, AMBER.a * shown);
            }
        }
        float radius = BoardGeometry.WIDTH / 2;
        for (int mine = 0; mine < STUDS.length; mine++) {
            float dropped = phase(progress, MINES_FROM + mine * MINE_STEP, MINE_DROP);
            if (dropped <= 0) { continue; }
            // Each mine lands from a little larger, as if set down from above.
            float size = STUD * (1 + .7f * (1 - dropped) * (1 - dropped));
            Vector3 stud = center.cpy().add(STUDS[mine][0] * radius, STUDS[mine][1] * radius, 0);
            disc(sink, stud, size, 14, alpha(RIM, RIM.a * dropped));
            disc(sink, stud, size * .85f, 14, alpha(CASE, CASE.a * dropped));
            disc(sink, stud, size * .55f, 12, alpha(PLATE, PLATE.a * dropped));
            disc(sink, stud, size * .18f, 8, alpha(AMBER, AMBER.a * dropped));
        }
    }

    private static Vector3 corner(Coords hex, Vector3 center, int corner, float fraction) {
        Vector3 point = BoardGeometry.inset(BoardGeometry.corner(hex, 0, corner), center, 1 - fraction);
        point.z = center.z;
        return point;
    }
}
