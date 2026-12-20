/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardActionGeometry.*;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.*;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;
import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/** The Damage overlay uses the same presented unit, sight and draped hexes as the board. */
final class GpuBoardReach {
    /** Short, medium and long range use mint, amber and coral respectively. */
    private static final Color REACH_AMBER = new Color(1, .78f, .3f, 1);
    private static final float REACH_TINT = .3f;
    /** Weapons that reach further, artillery's map sheets, are left out of the bands. */
    private static final int REACH_LIMIT = 30;
    /** The index of each band in a record weapon's ranges (RangeType). */
    private static final int SHORT = 1;
    private static final int LONG = 3;

    /**
     * The deploying unit's weapon reach (deployment's Ranges and Damage overlays): the hex it stands on or would be
     * placed on, and the longest short, medium and long range of its usable weapons, in hexes. With its expected damage
     * by range ({@code damage}, empty for the bands alone) each hex in reach shades by what the unit would deal there,
     * on the hexes it would see only while {@code sight} computed its line of sight (an own unit's preview).
     */
    private record Reach(Coords from, int shortRange, int mediumRange, int longRange, List<Float> damage,
          BoardFieldOfView sight) { }

    /** The Damage overlay's heat: a hex's tint from its share of the unit's peak damage, low to high. */
    private static final Color DAMAGE_LOW = new Color(1, .86f, .35f, 1);
    private static final Color DAMAGE_HIGH = new Color(1, .2f, .16f, 1);
    private static final float DAMAGE_TINT_MIN = .14f;
    private static final float DAMAGE_TINT_MAX = .58f;
    private static final Color BLAST = Color.valueOf("EC9189");
    private static final float[] BLAST_TINT = { .55f, .32f, .19f, .10f };

    private final BoardSurface.Cache surfaces;
    private final Map<Coords, Vector3[]> fills = new HashMap<>();
    private BoardScene scene;
    private Reach reach;
    private List<GpuUnitConditions.Blast> blasts = List.of();
    private int revision = -1;
    private Map<Coords, Integer> damageNumbers = Map.of();

    GpuBoardReach(BoardSurface.Cache surfaces) {
        this.surfaces = surfaces;
    }

    /** Geometry and labels change together. Camera motion only reprojects the labels. */
    boolean update(BoardSource.Frame frame, GpuHudState state, int hovered) {
        var next = frame.scene();
        boolean changed = revision != BoardGeometry.revision()
              || (scene == null ? next != null : next == null || scene.tiles() != next.tiles());
        if (changed) {
            fills.clear();
            revision = BoardGeometry.revision();
        }
        scene = next;
        Reach value = reach(scene, frame.status(), state, hovered);
        List<GpuUnitConditions.Blast> shown = scene == null ? List.of()
              : GpuUnitConditions.shown(state.presentedUnits(),
                    new HashSet<>(List.of(hovered, state.focus(), state.inspected)))
                    .stream().filter(blast -> blast.boardId() == scene.boardId()).toList();
        if (Objects.equals(reach, value) && blasts.equals(shown) && (!changed || !visible())) { return false; }
        reach = value;
        blasts = shown;
        damageNumbers = Map.of();
        return true;
    }

    void invalidate() { revision = -1; }

    boolean visible() { return reach != null || !blasts.isEmpty(); }

    void draw(Triangle sink) {
        Map<Coords, Integer> numbers = new HashMap<>();
        for (var blast : blasts) {
            drawBlast(sink, blast, numbers);
        }
        if (reach != null) {
            if (reach.damage().isEmpty()) { reachBands(sink); }
            else { reachDamage(sink, numbers); }
        }
        damageNumbers = Map.copyOf(numbers);
    }

    Map<Coords, Integer> damageNumbers() { return damageNumbers; }

    /** Label each ring south of the unit, clear of its plate. Overlapping damage labels show the greater value. */
    private void drawBlast(Triangle sink, GpuUnitConditions.Blast blast, Map<Coords, Integer> numbers) {
        int radius = Math.min(blast.damage().size(), BLAST_TINT.length) - 1;
        Set<Coords> reached = within(blast.at(), radius);
        reached.removeIf(coords -> blast.damageAt(coords, scene.boardId()) <= 0);
        for (Coords coords : reached) {
            Vector3[] fill = fill(coords);
            if (fill != null) {
                int distance = blast.at().distance(coords);
                sink.fan(fill, alpha(BLAST, BLAST_TINT[distance]));
                if (distance > 0 && coords.equals(blast.at().translated(3, distance))) {
                    numbers.merge(coords, blast.damage().get(distance), Math::max);
                }
            }
        }
        if (!reached.isEmpty()) {
            outline(scene, surfaces, sink, reached, .09f, false, alpha(BLAST, 1));
        }
    }

    /**
     * Weapon reach on the board, only with the Damage overlay on: the enemy under the pointer's damage;
     * else, in the local turn, the acting unit's damage where it sees, from where it stands, the pointer's preview or
     * the hex it was placed on; else the clicked enemy's damage. A unit without a damage curve shows its range bands.
     * Null when none of them is on the board with a usable weapon.
     */
    private static Reach reach(BoardScene scene, GpuBattleStatus.Snapshot status, GpuHudState state, int hovered) {
        if (scene == null || !GpuHud.damagePhase(status)
              || state.deployOverlay != GpuHudState.DeployOverlay.DAMAGE) {
            return null;
        }
        Reach peeked = enemyReach(scene, state, hovered);
        if (peeked != null) {
            return peeked;
        }
        if (status.myTurn()) {
            Reach own = reach(scene, status.actorId(), state.presentedRecord(status.actorId()),
                  scene.fieldOfView());
            if (own != null) {
                return own;
            }
        }
        return enemyReach(scene, state, state.inspected);
    }

    /** The damage reach of {@code id} when it is a listed, uncloaked unit not the player's; null otherwise. */
    private static Reach enemyReach(BoardScene scene, GpuHudState state, int id) {
        GpuBattleStatus.UnitStatus unit = state.presented(id);
        if (unit == null || unit.side() == GpuBattleStatus.Side.OWN || unit.sensorContact()) {
            return null;
        }
        return reach(scene, id, state.peekRecord.unitId() == id ? state.peekRecord : state.presentedRecord(id), null);
    }

    private static Reach reach(BoardScene scene, int id, GpuUnitRecord.Snapshot record, BoardFieldOfView sight) {
        if (record.unitId() != id) {
            return null;
        }
        Coords from = null;
        for (BoardScene.Unit unit : scene.units()) {
            if (unit.id() == id && unit.attachment() == null && !unit.sensorContact()) {
                from = unit.location().coords();
                break;
            }
        }
        if (from == null) {
            return null;
        }
        if (!record.damage().isEmpty()) {
            return new Reach(from, 0, 0, 0, record.damage(), sight != null && sight.active() ? sight : null);
        }
        int[] bands = bands(record);
        return bands[LONG] > 0 ? new Reach(from, bands[SHORT], bands[SHORT + 1], bands[LONG], List.of(), null) : null;
    }

    /**
     * A record's short, medium and long reach in hexes (indexed SHORT to LONG): the farthest of its working direct-fire
     * weapons in each band; long is 0 without one.
     */
    private static int[] bands(GpuUnitRecord.Snapshot record) {
        int[] bands = new int[LONG + 1];
        for (GpuUnitRecord.RecordWeapon weapon : record.weapons()) {
            List<Integer> ranges = weapon.ranges();
            if (weapon.destroyed() || weapon.crippled() || ranges.size() <= LONG || ranges.get(LONG) > REACH_LIMIT) {
                continue;
            }
            for (int band = SHORT; band <= LONG; band++) {
                bands[band] = Math.max(bands[band], ranges.get(band));
            }
        }
        return bands;
    }

    /**
     * The Damage overlay: each hex in reach, but the unit's own, tinted from pale amber to red and more opaque by the
     * unit's expected damage at its distance against the most it deals anywhere; a hex it would not see stays clear.
     * The farthest reach has its border.
     */
    private void reachDamage(Triangle sink, Map<Coords, Integer> numbers) {
        List<Float> curve = reach.damage();
        float peak = 0;
        for (float value : curve) {
            peak = Math.max(peak, value);
        }
        if (peak <= 0) {
            return;
        }
        Set<Coords> reached = new HashSet<>();
        Color tint = new Color();
        for (Coords coords : within(reach.from(), curve.size() - 1)) {
            int distance = reach.from().distance(coords);
            float value = distance == 0 ? 0 : curve.get(distance);
            if (value <= 0) {
                continue;
            }
            reached.add(coords);
            if (!sees(reach.sight(), coords)) {
                continue;
            }
            Vector3[] fill = fill(coords);
            if (fill != null) {
                numbers.merge(coords, Math.round(value), Math::max);
                // Squared, so the falloff from the peak reads: most loadouts stay near it over the short ranges.
                float share = (value / peak) * (value / peak);
                tint.set(DAMAGE_LOW).lerp(DAMAGE_HIGH, share);
                tint.a = MathUtils.lerp(DAMAGE_TINT_MIN, DAMAGE_TINT_MAX, share);
                sink.fan(fill, tint.cpy());
            }
        }
        if (!reached.isEmpty()) {
            outline(scene, surfaces, sink, reached, .09f, true, alpha(DAMAGE_HIGH, 1));
        }
    }

    /** Whether a line of sight reaches {@code coords}: always without a computed one ({@code sight} null). */
    private static boolean sees(BoardFieldOfView sight, Coords coords) {
        if (sight == null) {
            return true;
        }
        int x = coords.getX();
        int y = coords.getY();
        if (x < 0 || y < 0 || x >= sight.width() || y >= sight.height()) {
            return false;
        }
        return sight.hexes().get(x * sight.height() + y).hasLineOfSight();
    }

    /** The reach bands as tinted hexes, nearest first, each band with its border. */
    private void reachBands(Triangle sink) {
        Set<Coords> near = within(reach.from(), reach.shortRange());
        Set<Coords> middle = within(reach.from(), reach.mediumRange());
        Set<Coords> far = within(reach.from(), reach.longRange());
        Color[] colors = { MINT, REACH_AMBER, CORAL };
        List<Set<Coords>> sets = List.of(near, middle, far);
        for (int band = 0; band < sets.size(); band++) {
            Color tint = alpha(colors[band], REACH_TINT);
            for (Coords coords : sets.get(band)) {
                if (band == 0 || !sets.get(band - 1).contains(coords)) {
                    Vector3[] fill = fill(coords);
                    if (fill != null) {
                        sink.fan(fill, tint);
                    }
                }
            }
            if (!sets.get(band).isEmpty()) {
                outline(scene, surfaces, sink, sets.get(band), .09f, band == sets.size() - 1, alpha(colors[band], 1));
            }
        }
    }

    /** A hex's fill over its surface, the centre then the six corners, or null off the board. */
    Vector3[] fill(Coords coords) {
        Vector3[] fill = fills.get(coords);
        if (fill == null) {
            BoardScene.Tile tile = scene.tile(coords);
            if (tile == null) {
                return null;
            }
            fill = new Vector3[7];
            fill[0] = GpuMoveRoute.on(scene, surfaces, tile, BoardGeometry.center(coords, 0), .015f);
            System.arraycopy(corners(scene, surfaces, tile, 1, .015f, Float.NaN), 0, fill, 1, 6);
            fills.put(coords, fill);
        }
        return fill;
    }

    /** The hexes at most {@code range} from {@code from}, on the board or off it. */
    private static Set<Coords> within(Coords from, int range) {
        Set<Coords> set = new HashSet<>();
        for (int x = from.getX() - range; x <= from.getX() + range; x++) {
            for (int y = from.getY() - range; y <= from.getY() + range; y++) {
                Coords coords = new Coords(x, y);
                if (from.distance(coords) <= range) {
                    set.add(coords);
                }
            }
        }
        return set;
    }
}
