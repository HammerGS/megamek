/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardActionGeometry.outline;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.Triangle;
import megamek.common.board.Coords;

/**
 * The self-destruct blasts on the board: each known blast's hexes out to 3 tinted coral, strongest at the unit, with
 * the outer edge outlined, and the damage of each ring on one hex south of the unit. The board's numbers show them.
 */
final class GpuBoardBlasts {
    private static final Color BLAST = Color.valueOf("EC9189");
    /** The tint of the hexes at distance 0 to 3. */
    private static final float[] TINT = { .55f, .32f, .19f, .10f };
    /** The hex direction from the unit along which each ring's damage is written: south, clear of its plate. */
    private static final int NUMBER_DIRECTION = 3;

    private final BoardSurface.Cache surfaces;
    private List<GpuUnitConditions.Blast> blasts = List.of();
    private BoardScene scene;
    private int revision = -1;
    private Map<Coords, Integer> numbers = Map.of();

    GpuBoardBlasts(BoardSurface.Cache surfaces) {
        this.surfaces = surfaces;
    }

    /**
     * Takes the blasts to show on the scene's board: every announced one, and an own secret one only while its unit
     * is {@code revealed}. True when the mesh must be rebuilt.
     */
    boolean update(BoardScene next, List<GpuBattleStatus.UnitStatus> units, Set<Integer> revealed) {
        List<GpuUnitConditions.Blast> value = next == null ? List.of()
              : GpuUnitConditions.shown(units, revealed).stream()
                    .filter(blast -> blast.boardId() == next.boardId()).toList();
        boolean terrain = revision != BoardGeometry.revision()
              || (scene == null ? next != null : next == null || scene.tiles() != next.tiles());
        scene = next;
        revision = BoardGeometry.revision();
        if (value.equals(blasts) && (!terrain || value.isEmpty())) {
            return false;
        }
        blasts = value;
        return true;
    }

    void invalidate() {
        revision = -1;
    }

    boolean visible() {
        return !blasts.isEmpty();
    }

    /** Each ring's damage on its labelled hex; where two blasts label one hex, the greater. */
    Map<Coords, Integer> numbers() {
        return numbers;
    }

    /** Draws the blasts with {@code fills} giving each hex's fill (the reach's cache, on the same scene). */
    void draw(Triangle sink, GpuBoardReach fills) {
        Map<Coords, Integer> labels = new HashMap<>();
        for (GpuUnitConditions.Blast blast : blasts) {
            int reach = Math.min(blast.damage().size(), TINT.length) - 1;
            Set<Coords> reached = new HashSet<>();
            for (int x = blast.at().getX() - reach; x <= blast.at().getX() + reach; x++) {
                for (int y = blast.at().getY() - reach; y <= blast.at().getY() + reach; y++) {
                    Coords coords = new Coords(x, y);
                    int distance = blast.at().distance(coords);
                    if (distance > reach || blast.damage().get(distance) <= 0) {
                        continue;
                    }
                    reached.add(coords);
                    Vector3[] fill = fills.fill(coords);
                    if (fill != null) {
                        sink.fan(fill, alpha(BLAST, TINT[distance]));
                    }
                }
            }
            for (int distance = 1; distance <= reach; distance++) {
                int damage = blast.damage().get(distance);
                if (damage > 0) {
                    labels.merge(blast.at().translated(NUMBER_DIRECTION, distance), damage, Math::max);
                }
            }
            if (!reached.isEmpty()) {
                outline(scene, surfaces, sink, reached, .09f, false, alpha(BLAST, 1));
            }
        }
        numbers = Map.copyOf(labels);
    }

    /** Forgets the drawn numbers, when no blast is left to draw. */
    void clear() {
        numbers = Map.of();
    }
}
