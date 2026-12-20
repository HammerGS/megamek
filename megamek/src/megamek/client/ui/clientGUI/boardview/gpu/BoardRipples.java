/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

/** Fading board-space bands, shared by an arrival's additive flash and a minefield's closing stamp. */
final class BoardRipples {
    private BoardRipples() { }

    @FunctionalInterface
    interface Vertex {
        void vertex(float x, float y, float z, Color color, float opacity);
    }

    /** When a stamping minefield's ripple starts, as its band closes, and the ripple's colour. */
    private static final float STAMP_RIPPLE_SECONDS = .22f;
    private static final Color MINE_FLASH = new Color(240 / 255f, 180 / 255f, 60 / 255f, 1);
    /** Another player's arrival: its side's colour, enemies coral and allies blue. */
    private static final Color ARRIVAL_ENEMY = new Color(1f, .42f, .36f, 1);
    private static final Color ARRIVAL_ALLY = new Color(.45f, .72f, 1f, 1);
    /** The landing repeats while the notice lasts: the route pulse's landing (GpuRoutePulse) every cycle. */
    private static final float ARRIVAL_CYCLE = 1.5f;
    private static final float ARRIVAL_FLASH = .5f;
    private static final float ARRIVAL_RING_SECONDS = .75f;
    private static final float ARRIVAL_RING_START = .9f;
    private static final float ARRIVAL_RING_RADIUS = 1.65f;
    private static final float ARRIVAL_ECHO = .14f;
    private static final float ARRIVAL_ECHO_STRENGTH = .35f;

    static void stamps(BoardScene scene, BoardMinefields minefields, List<Coords> stamping, Vertex sink) {
        for (var hex : stamping) {
            if (scene.tile(hex) == null) { continue; }
            float time = minefields.stamped(hex) * BoardMinefields.STAMP_MILLIS / 1000f;
            arrivalRipple(sink, hex, BoardGeometry.center(hex, 0), BoardTacticalGeometry.floatingZ(scene, hex),
                  MINE_FLASH, time - STAMP_RIPPLE_SECONDS, .8f);
        }
    }

    static void arrivals(BoardScene scene, List<GpuArrivalCues.Arrival> arrivals, int boardId, long now, Vertex sink) {
        for (GpuArrivalCues.Arrival arrival : arrivals) {
            if (arrival.boardId() != boardId || scene.tile(arrival.hex()) == null) {
                continue;
            }
            float life = 1 - (now - arrival.start()) / (float) GpuArrivalCues.ARRIVAL_NOTICE_MILLIS;
            if (life <= 0) {
                continue;
            }
            Color color = arrival.side() == GpuBattleStatus.Side.ENEMY ? ARRIVAL_ENEMY : ARRIVAL_ALLY;
            Coords hex = arrival.hex();
            Vector3 center = BoardGeometry.center(hex, 0);
            float z = BoardTacticalGeometry.floatingZ(scene, hex);
            float fade = Math.min(1, life * 4);
            float since = ((now - arrival.start()) / 1000f) % ARRIVAL_CYCLE;
            // The hex's own ring stays lit between the landings.
            hexGlow(sink, hex, center, z, .84f, 1, color, 0, .55f * fade);
            hexGlow(sink, hex, center, z, 1, 1.08f, color, .55f * fade, 0);
            if (since < ARRIVAL_FLASH) {
                float rise = .06f;
                float lit = since < rise ? since / rise : 1 - (since - rise) / (ARRIVAL_FLASH - rise);
                lit *= lit * fade;
                hexGlow(sink, hex, center, z, 0, 1.1f, color, .45f * lit, 0);
            }
            arrivalRipple(sink, hex, center, z, color, since, fade);
            arrivalRipple(sink, hex, center, z, color, since - ARRIVAL_ECHO, fade * ARRIVAL_ECHO_STRENGTH);
        }
    }

    /** GpuRoutePulse#ripple about a hex: a bright edge with a soft fringe ahead and a fading wake behind. */
    private static void arrivalRipple(Vertex sink, Coords hex, Vector3 center, float z, Color color,
          float since, float strength) {
        if (since < 0 || since >= ARRIVAL_RING_SECONDS || strength <= 0) {
            return;
        }
        float progress = since / ARRIVAL_RING_SECONDS;
        float left = 1 - progress;
        float at = ARRIVAL_RING_START + (ARRIVAL_RING_RADIUS - ARRIVAL_RING_START) * (1 - left * left * left);
        float fade = strength * (1 - progress * progress * (3 - 2 * progress));
        float edge = .05f;
        float wake = 6 * edge * (.5f + progress);
        hexGlow(sink, hex, center, z, at - wake, at, color, 0, .65f * fade);
        hexGlow(sink, hex, center, z, at, at + 2 * edge, color, .7f * fade, 0);
        hexGlow(sink, hex, center, z, at - edge, at, color, fade, fade);
    }

    /**
     * A hexagonal band around {@code hex} between {@code inner} and {@code outer} times its corners' distance, its
     * opacity running from {@code alphaIn} at the inner edge to {@code alphaOut} at the outer.
     */
    private static void hexGlow(Vertex sink, Coords hex, Vector3 center, float z, float inner, float outer, Color color,
          float alphaIn, float alphaOut) {
        for (int corner = 0; corner < 6; corner++) {
            Vector3 a = BoardGeometry.corner(hex, 0, corner).sub(center);
            Vector3 b = BoardGeometry.corner(hex, 0, (corner + 1) % 6).sub(center);
            float ax = center.x + a.x * outer;
            float ay = center.y + a.y * outer;
            float bx = center.x + b.x * outer;
            float by = center.y + b.y * outer;
            float cx = center.x + b.x * inner;
            float cy = center.y + b.y * inner;
            float dx = center.x + a.x * inner;
            float dy = center.y + a.y * inner;
            sink.vertex(ax, ay, z, color, alphaOut);
            sink.vertex(bx, by, z, color, alphaOut);
            sink.vertex(cx, cy, z, color, alphaIn);
            sink.vertex(ax, ay, z, color, alphaOut);
            sink.vertex(cx, cy, z, color, alphaIn);
            sink.vertex(dx, dy, z, color, alphaIn);
        }
    }
}
