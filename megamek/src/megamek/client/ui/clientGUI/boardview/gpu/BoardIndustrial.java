/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;

/** Deterministic industrial scenery. */
final class BoardIndustrial {
    /**
     * A plant's family, by its asset's letter (heavy_industrial_a to _d): its compositions (#ownCompositions): a
     * reactor house and a cooling tower, process vessels and a column, a smelter and its stack, a works bay and its stack.
     */
    enum Machine { COOLER, SILO, REACTOR, FLARE }
    /**
     * A side a plant shares with a neighbouring plant, in its hex's frame: (x, y) its middle, where the halves meet at
     * the run height; {@code pair}: a seed both hexes of the side derive alike; {@code low}: this hex is the pair's first;
     * {@code pipes}: how many of the pair's bundle both halves route with. Both neighbours derive the same world-space
     * joint independently.
     */
    record Port(int direction, float x, float y, long pair, boolean low, int pipes) { }
    /**
     * {@code family}: its machines' family; {@code levels}: how many levels its tallest machine rises from where it
     * stands (#levels); {@code ports}: the sides whose halves both plants lay; {@code sides}: every side they could share
     * (#sides); {@code roof}: it stands on its hex's building, {@code vault}: on a vaulted hall; {@code px}, {@code py},
     * {@code turn}, {@code set}: where its machines stand, full size, off the hex centre and on its own top
     * (BoardIndustrial#place; set -1: nothing fits, or nothing rises above its roof); {@code top}: the top's six sides'
     * distances from the middle (model units; side k faces 30 + 60 k degrees), which its pipes keep inside.
     */
    record Layout(Machine family, int levels, List<Port> ports, boolean roof, boolean vault,
          float px, float py, int turn, int set, List<Float> top, long seed, List<Port> sides, int frame, int shade) { }

    private BoardIndustrial() { }

    static boolean supports(BoardScene.Feature feature) {
        return feature.kind() == BoardScene.FeatureKind.INDUSTRIAL
              && megamek.common.board.BoardGenerator.of(feature.asset()) == megamek.common.board.BoardGenerator.HEAVY_INDUSTRIAL;
    }

    private static Machine family(BoardScene.Feature feature) {
        return switch (feature.asset().charAt(feature.asset().length() - 1)) {
            case 'a' -> Machine.COOLER;
            case 'b' -> Machine.SILO;
            case 'c' -> Machine.REACTOR;
            default -> Machine.FLARE;
        };
    }

    /**
     * A plant's levels: from where it stands (its hex's ground, or the roof of its hex's building: the feature's
     * elevation) up to its hex's industrial level (the feature's height), the rules' height of the hex. Its tallest
     * machine tops out there exactly; 0 or less where the roof is as high, and nothing of it shows.
     */
    static int levels(BoardScene.Feature feature) { return Math.round(feature.height() - feature.elevation()); }

    /**
     * A hex's top, from the board alone (a relief of its own, as BoardGroundCut#fitted reads one): each side's distance
     * from the middle less the top's inset there (a cliff's rim, a bank, a quay; BoardRelief#topInset), model units,
     * side k facing 30 + 60 k degrees. Every hex computes any hex's top alike.
     */
    static float[] top(BoardScene scene, BoardScene.Tile tile) {
        var relief = new BoardRelief(scene, tile, BoardSurface.ramps(scene, tile));
        float unit = BoardGeometry.hexScale(), cx = BoardGeometry.centerX(tile.coords()), cy = BoardGeometry.centerY(tile.coords());
        float[] top = new float[6];
        for (int e = 0; e < 6; e++) {
            Vector3 a = BoardGeometry.corner(tile.coords(), 0, e), b = BoardGeometry.corner(tile.coords(), 0, e + 1);
            double angle = Math.toDegrees(Math.atan2((a.y + b.y) / 2 - cy, (a.x + b.x) / 2 - cx));
            top[Math.floorMod(Math.round((float) ((angle - 30) / 60)), 6)] = 36 - relief.topInset(e) / unit;
        }
        return top;
    }

    /** A roof plant keeps this far inside its roof's edge where the roof stops short of the hex side (its parapet). */
    private static final float ROOF_EDGE = 1;

    /**
     * A roof plant's top: per side (k facing 30 + 60 k degrees, model units from the hex middle) the whole side where
     * the roof runs on into the next hex, else the nearest wall of its roof's outline over the side's sector (#wall,
     * taken along the side's normal: an edge hex's inner walls need not be parallel to its sides) less ROOF_EDGE. The
     * whole hex where the building has no generated outline.
     */
    static float[] roofTop(BoardScene scene, BoardScene.Tile tile) {
        float[] top = { 36, 36, 36, 36, 36, 36 };
        List<List<float[]>> outline = roofOutline(scene, tile);
        if (outline == null) { return top; }
        for (int k = 0; k < 6; k++) {
            double angle = Math.toRadians(30 + 60 * k);
            float wall = wall(outline, angle);
            if (wall >= 35.9f) { continue; }            // the roof runs on into the next hex: the whole side
            for (int off = -30; off <= 30; off += 15) {   // the nearest wall over the side's sector, along its normal
                double ray = angle + Math.toRadians(off);
                wall = Math.min(wall, (float) (wall(outline, ray) * Math.cos(Math.toRadians(off))));
            }
            top[k] = wall - ROOF_EDGE;
        }
        return top;
    }

    /** How far from the hex middle along {@code angle} (radians) the roof's outline ends (at most 48). */
    private static float wall(List<List<float[]>> outline, double angle) {
        float wall = 0, nx = (float) Math.cos(angle), ny = (float) Math.sin(angle);
        while (wall < 48 && onRoof(outline, nx * (wall + .05f), ny * (wall + .05f))) { wall += .05f; }
        return wall;
    }

    /** Whether (x, y) stands on the roof: in any of its outline's polygons (#roofOutline). */
    static boolean onRoof(List<List<float[]>> outline, float x, float y) {
        for (List<float[]> polygon : outline) {
            boolean inside = false;
            for (int i = 0, j = polygon.size() - 1; i < polygon.size(); j = i++) {
                float[] p = polygon.get(i), q = polygon.get(j);
                if ((p[1] > y) != (q[1] > y) && x < (q[0] - p[0]) * (y - p[1]) / (q[1] - p[1]) + p[0]) { inside = !inside; }
            }
            if (inside) { return true; }
        }
        return false;
    }

    /**
     * The roof's outline on a roof plant's hex in model units about the hex middle: the hex's building's floor pieces
     * (its walls go straight up) for the sides its kit links across (GpuBuilding#outline, ConnectedKit#reach), placed as
     * BoardConcrete places them, as polygons: the outline lists them one after another, a wedge from the hex middle
     * starting at (0, 0) and a junction piece closing on its first point. Null where the building has no generated outline.
     */
    static List<List<float[]>> roofOutline(BoardScene scene, BoardScene.Tile tile) {
        for (var building : tile.features()) {
            if (building.kind() != BoardScene.FeatureKind.BUILDING) { continue; }
            // The building's outline as it is drawn (BoardConcrete#outline): each point its kit's (x, y), then turned.
            List<double[]> outline = BoardConcrete.outline(scene, tile, building);
            if (outline == null) { return null; }
            // Wedges from the hex middle, one per corner: each from an origin point, its points turning counter-clockwise
            // about the middle within a sector (61 degrees); the sidewalk's offset points after the last are no roof.
            List<List<float[]>> polygons = new ArrayList<>();
            if (Math.abs(outline.getFirst()[0]) > 1e-6 || Math.abs(outline.getFirst()[1]) > 1e-6) {
                // A lone building: one piece, its points up to the first that jumps outward (the sidewalk's).
                List<float[]> lone = new ArrayList<>();
                double farthest = 0;
                for (double[] p : outline) {
                    double r = Math.hypot(p[0], p[1]);
                    if (lone.size() >= 3 && r > farthest + 1) { break; }
                    farthest = Math.max(farthest, r);
                    lone.add(new float[] { (float) (building.x() + building.modelScale() * p[2]),
                          (float) (building.y() + building.modelScale() * p[3]) });
                }
                polygons.add(lone);
                return polygons;
            }
            List<float[]> polygon = null;
            double from = 0, last = 0;
            for (double[] p : outline) {
                boolean origin = Math.abs(p[0]) < 1e-6 && Math.abs(p[1]) < 1e-6;
                if (origin) {
                    if (polygon != null && polygon.size() >= 3) { polygons.add(polygon); }
                    polygon = new ArrayList<>();
                } else if (polygon == null) {
                    continue;                          // not a wedge: a point of the sidewalk
                } else {
                    double angle = Math.toDegrees(Math.atan2(p[1], p[0]));
                    if (polygon.size() == 1) { from = last = angle; }
                    double step = Math.floorMod(Math.round((angle - last) * 1000), 360_000) / 1000.0;
                    double span = Math.floorMod(Math.round((angle - from) * 1000), 360_000) / 1000.0;
                    if (polygon.size() > 1 && (step <= 0 || step > 61 || span > 61)) {
                        if (polygon.size() >= 3) { polygons.add(polygon); }
                        polygon = null;
                        continue;
                    }
                    last = angle;
                }
                polygon.add(new float[] { (float) (building.x() + building.modelScale() * p[2]),
                      (float) (building.y() + building.modelScale() * p[3]) });
            }
            if (polygon != null && polygon.size() >= 3) { polygons.add(polygon); }
            return polygons;
        }
        return null;
    }

    /**
     * The middles of the sides a plant shares with neighbouring plants (x, y, direction): a plant next door on the same
     * ground (both on the ground, or both on roofs at the same height, neither hidden, not both interior), the side level
     * on both tops. Every hex derives any hex's alike from the board alone.
     */
    private static List<float[]> shared(Memo memo, BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature, float[] top) {
        List<float[]> shared = new ArrayList<>();
        if (vaulted(tile)) { return shared; }      // a plant on a vaulted hall lays no pipes
        float ground = ground(tile, feature);
        for (int direction = 0; direction < 6; direction++) {
            var next = scene.tile(tile.coords().translated(direction));
            if (next == null) { continue; }
            var neighbor = next.features().stream().filter(BoardIndustrial::supports).findFirst().orElse(null);
            if (neighbor == null || levels(neighbor) < 1 || vaulted(next) || neighbor.elevation() > 0 != feature.elevation() > 0 || Math.abs(ground(next, neighbor) - ground) > .01f) { continue; }
            if (feature.elevation() > 0) {                // two interior plants share no side; a hidden one none
                int own = shade(scene, tile, feature), theirs = shade(scene, next, neighbor);
                if (own == 2 || theirs == 2 || own == 1 && theirs == 1) { continue; }
            }
            float px = (BoardGeometry.centerX(next.coords()) - BoardGeometry.centerX(tile.coords())) / BoardGeometry.hexScale() / 2;
            float py = (BoardGeometry.centerY(next.coords()) - BoardGeometry.centerY(tile.coords())) / BoardGeometry.hexScale() / 2;
            int side = Math.floorMod(Math.round(((float) Math.toDegrees(Math.atan2(py, px)) - 30) / 60), 6);
            float[] theirs = topOf(memo, scene, next, neighbor);
            if (top[side] < 35.99f || theirs[(side + 3) % 6] < 35.99f) { continue; }
            // The side's middle stands on both tops: a roof's wall next to a run-on side may pass in front of it.
            if (!within(top, px, py, side) || !within(theirs, -px, -py, (side + 3) % 6)) { continue; }
            shared.add(new float[] { px, py, direction });
        }
        return shared;
    }

    /** Whether (x, y) stands inside a top's every side but {@code side} (k facing 30 + 60 k degrees). */
    private static boolean within(float[] top, float x, float y, int side) {
        for (int k = 0; k < 6; k++) {
            double angle = Math.toRadians(30 + 60 * k);
            if (k != side && x * Math.cos(angle) + y * Math.sin(angle) > top[k] + 1e-3f) { return false; }
        }
        return true;
    }

    /**
     * A roof plant's shade: 2 hidden (all six neighbours plants on a roof at the same ground, none lower than it: below
     * their roof lines it lays no pipes and draws its courses plain), 1 interior (all six such neighbours: its pipes lie
     * below every neighbour's roof line, so only its halves to seen neighbours), else 0 (BoardIndustrial#runs, #machines).
     */
    static int shade(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        if (feature.elevation() <= 0) { return 0; }
        float ground = ground(tile, feature);
        boolean lower = false;
        for (int direction = 0; direction < 6; direction++) {
            var next = scene.tile(tile.coords().translated(direction));
            if (next == null) { return 0; }
            var neighbor = next.features().stream().filter(BoardIndustrial::supports).findFirst().orElse(null);
            if (neighbor == null || neighbor.elevation() <= 0 || levels(neighbor) < 1 || vaulted(next) || Math.abs(ground(next, neighbor) - ground) > .01f) { return 0; }
            lower |= neighbor.height() < feature.height();
        }
        return lower ? 1 : 2;
    }

    /**
     * Whether the hex's plant stands on a vaulted hall: its building draws its kit's roof that spans the hall
     * (TilesetScenery#VAULTED, TilesetScenery#roofed); two stacks through that roof, no pipes.
     */
    private static boolean vaulted(BoardScene.Tile tile) {
        return tile.features().stream().anyMatch(f -> f.kind() == BoardScene.FeatureKind.BUILDING
              && f.asset().endsWith(megamek.common.board.TilesetScenery.VAULTED));
    }

    /** A plant's ground: its hex's, or its building's roof. */
    private static float ground(BoardScene.Tile tile, BoardScene.Feature feature) {
        return (BoardGeometry.groundZ(tile) / BoardGeometry.level() + feature.elevation()) * BoardGeometry.MODEL_LEVEL_HEIGHT;
    }



    /**
     * A plant's layout. A side keeps its bundle where both its plants lay their halves with every side's bundle
     * (#laid), else takes one pipe (#thinned); of those sides, the ones both plants then lay are its ports. Each plant
     * decides it alike from the board alone, so both halves are laid with the same pipes, or neither. Where its machines
     * stand comes from its own hex alone (#place); a change reaches REACH hexes.
     */
    static Layout layout(BoardScene scene, BoardScene.Tile tile) {
        Memo memo = memo(scene);
        Layout own = thinned(memo, scene, tile.coords());
        if (own.sides().isEmpty()) { return own; }
        List<Port> ports = new ArrayList<>();
        for (Port port : own.sides()) {
            if (laid(memo, scene, tile.coords()).contains(port.direction())
                  && laid(memo, scene, tile.coords().translated(port.direction())).contains((port.direction() + 3) % 6)) {
                ports.add(port);
            }
        }
        return new Layout(own.family(), own.levels(), List.copyOf(ports), own.roof(), own.vault(), own.px(), own.py(), own.turn(), own.set(),
              own.top(), own.seed(), own.sides(), own.frame(), own.shade());
    }

    /**
     * How far a change reaches the plants' layouts, in hexes (GpuTerrain rebuilds that far round a change by a plant):
     * a change moves a plant's machines at most one hex away (its top: a relief, its building's outline) or changes a
     * roof plant's shade there; that changes its neighbours' sides and so whether they are crowded (#sides, #crowded),
     * which thins their neighbours' sides to them and so changes their routing (#thinned, #laid), which changes the
     * ports of their neighbours to them (#layout), and no further: machines stand by their own hex alone (#place). A
     * plant's removal reaches as far: a roof plant's side reads its neighbour's shade (#shared).
     */
    static final int REACH = 4;

    /**
     * One scene's plants by hex: their tops (#topOf), their sides with whole bundles (#sides) and thinned (#thinned), and
     * the sides each lays with either (#laid).
     */
    private record Memo(Map<megamek.common.board.Coords, float[]> tops, Map<megamek.common.board.Coords, Layout> placements,
          Map<megamek.common.board.Coords, Layout> sides, Map<megamek.common.board.Coords, Layout> thinned,
          Map<megamek.common.board.Coords, Set<Integer>> laidWhole, Map<megamek.common.board.Coords, Set<Integer>> laid) {
        Memo() {
            this(new java.util.concurrent.ConcurrentHashMap<>(), new java.util.concurrent.ConcurrentHashMap<>(),
                  new java.util.concurrent.ConcurrentHashMap<>(), new java.util.concurrent.ConcurrentHashMap<>(),
                  new java.util.concurrent.ConcurrentHashMap<>(), new java.util.concurrent.ConcurrentHashMap<>());
        }
    }

    /** A memo, the tiles it was made for (held weakly) and the terrain settings' revision in scope then. */
    private record MemoEntry(java.lang.ref.WeakReference<List<BoardScene.Tile>> tiles, int revision, Memo memo) { }

    /**
     * The memos of the last MEMO_SCENES boards asked about, newest first, by the identity of the scene's tiles (a layout
     * reads the tiles alone, so scene copies over the same tiles, such as a terrain's ground scene, share one) and the
     * terrain settings' revision in scope (BoardGeometry#revision, as BoardSurface's cache keys on it: a top reads the
     * relief, whose rim follows padding, transitions and the hill outline). A closed board's memo goes with its tiles. The
     * lock guards the list alone, never a layout's routing.
     */
    private static final List<MemoEntry> MEMOS = new ArrayList<>();
    private static final int MEMO_SCENES = 8;

    private static Memo memo(BoardScene scene) {
        List<BoardScene.Tile> tiles = scene.tiles();
        int revision = BoardGeometry.revision();
        synchronized (MEMOS) {
            MEMOS.removeIf(entry -> entry.tiles().get() == null);
            for (int i = 0; i < MEMOS.size(); i++) {
                MemoEntry entry = MEMOS.get(i);
                if (entry.tiles().get() == tiles && entry.revision() == revision) {
                    MEMOS.addFirst(MEMOS.remove(i));
                    return entry.memo();
                }
            }
            Memo memo = new Memo();
            MEMOS.addFirst(new MemoEntry(new java.lang.ref.WeakReference<>(tiles), revision, memo));
            if (MEMOS.size() > MEMO_SCENES) { MEMOS.removeLast(); }
            return memo;
        }
    }

    /** A memo's value for {@code coords}, made outside any lock (two threads may both make it; they make it alike). */
    private static <T> T memo(Map<megamek.common.board.Coords, T> map, megamek.common.board.Coords coords, Supplier<T> value) {
        T found = map.get(coords);
        if (found != null) { return found; }
        found = value.get();
        T raced = map.putIfAbsent(coords, found);
        return raced != null ? raced : found;
    }

    /**
     * A plant's placement alone: its family, levels, where its machines stand (#place, from its own hex), its top and
     * its shade; no sides and no ports, so nothing routed. All its machines need (#machines), cheap enough for the render
     * thread at load; #layout adds the sides and ports on the workers that make its pipework.
     */
    static Layout placement(BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        return placement(memo(scene), scene, tile, feature);
    }

    private static Layout placement(Memo memo, BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        return memo(memo.placements(), tile.coords(), () -> {
            Machine family = family(feature);
            int levels = levels(feature);
            boolean roof = feature.elevation() > 0;
            float[] top = topOf(memo, scene, tile, feature);
            float[] place = levels < 1 ? null : place(family, top, GpuBuilding.seed(tile, feature), roof);
            List<Float> sides = new ArrayList<>();
            for (float side : top) { sides.add(side); }
            return new Layout(family, levels, List.of(), roof, vaulted(tile),
                  place == null ? 0 : place[0], place == null ? 0 : place[1], place == null ? 0 : Math.round(place[2]),
                  place == null ? -1 : Math.round(place[3]), List.copyOf(sides), GpuBuilding.seed(tile, feature), List.of(),
                  place == null ? 0 : Math.round(place[4]), roof ? shade(scene, tile, feature) : 0);
        });
    }

    /**
     * The whole layout (#layout) of the plant on {@code coords}: for the workers that route its pipework. Null where the
     * scene has no plant there (a board changed under a chunk that is still to be built again).
     */
    static Layout routed(BoardScene scene, megamek.common.board.Coords coords) {
        var tile = scene.tile(coords);
        var plant = tile == null ? null : tile.features().stream().filter(BoardIndustrial::supports).findFirst().orElse(null);
        return plant == null ? null : layout(scene, tile);
    }

    /** A plant's top: its roof's (#roofTop) or its hex's (#top). */
    private static float[] topOf(Memo memo, BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        return memo(memo.tops(), tile.coords(), () -> feature.elevation() > 0 ? roofTop(scene, tile) : top(scene, tile));
    }

    /** The plant's sides (#sides). */
    private static Layout sides(Memo memo, BoardScene scene, megamek.common.board.Coords coords) {
        return memo(memo.sides(), coords, () -> {
            var tile = scene.tile(coords);
            return sides(memo, scene, tile, tile.features().stream().filter(BoardIndustrial::supports).findFirst().orElseThrow());
        });
    }

    /** The directions of a plant's sides whose halves it lays with thinned bundles (#thinned, #laid). */
    private static Set<Integer> laid(Memo memo, BoardScene scene, megamek.common.board.Coords coords) {
        return memo(memo.laid(), coords, () -> laid(thinned(memo, scene, coords)));
    }

    /** Whether a plant leaves a side's half unlaid with whole bundles. */
    private static boolean crowded(Memo memo, BoardScene scene, megamek.common.board.Coords coords) {
        return memo(memo.laidWhole(), coords, () -> laid(sides(memo, scene, coords))).size() < sides(memo, scene, coords).sides().size();
    }

    /**
     * The plant's sides: a side keeps its bundle where both its plants lay every side of theirs with whole bundles;
     * else (one of them is crowded) it takes one pipe.
     */
    private static Layout thinned(Memo memo, BoardScene scene, megamek.common.board.Coords coords) {
        return memo(memo.thinned(), coords, () -> {
            Layout whole = sides(memo, scene, coords);
            List<Port> sides = new ArrayList<>();
            for (Port port : whole.sides()) {
                boolean both = !crowded(memo, scene, coords) && !crowded(memo, scene, coords.translated(port.direction()));
                sides.add(both ? port : new Port(port.direction(), port.x(), port.y(), port.pair(), port.low(), 1));
            }
            return new Layout(whole.family(), whole.levels(), List.copyOf(sides), whole.roof(), whole.vault(), whole.px(), whole.py(),
                  whole.turn(), whole.set(), whole.top(), whole.seed(), List.copyOf(sides), whole.frame(), whole.shade());
        });
    }

    /**
     * A plant's layout with a port on every side it could share with a neighbouring plant: the side's bundle thinned to
     * the pipes both halves route with alone (#reaches).
     */
    private static Layout sides(Memo memo, BoardScene scene, BoardScene.Tile tile, BoardScene.Feature feature) {
        Machine family = family(feature);
        int levels = levels(feature);
        // A run to each neighbouring plant on the same ground: both halves meet at the shared side's middle, a point of
        // the board, at the run height, each from its own placed machine. Both plants decide it alike from the board
        // alone: both place their machines (#place, from their own hexes), the side is level on both tops, and each
        // half routes clear in its own plant (#reaches), or neither half is laid.
        float[] top = topOf(memo, scene, tile, feature);
        long ownSeed = GpuBuilding.seed(tile, feature);
        List<float[]> shared = shared(memo, scene, tile, feature, top);
        Layout own = placement(memo, scene, tile, feature);
        float[] place = own.set() < 0 ? null : place(own);
        List<Port> ports = new ArrayList<>();
        for (float[] middle : place == null ? List.<float[]>of() : shared) {
            int direction = Math.round(middle[2]);
            float px = middle[0], py = middle[1];
            var next = scene.tile(tile.coords().translated(direction));
            var neighbor = next.features().stream().filter(BoardIndustrial::supports).findFirst().orElseThrow();
            float[] nextTop = topOf(memo, scene, next, neighbor);
            // Both hexes' standard seeds, joined as the tree joins a pair (min * 31 + max); the lower seed's hex is "low".
            long nextSeed = GpuBuilding.seed(next, neighbor), pair = Math.min(ownSeed, nextSeed) * 31 + Math.max(ownSeed, nextSeed);
            boolean low = ownSeed != nextSeed ? ownSeed < nextSeed
                  : tile.coords().getX() * 100_000L + tile.coords().getY() < next.coords().getX() * 100_000L + next.coords().getY();
            Machine nextFamily = family(neighbor);
            Layout theirs = placement(memo, scene, next, neighbor);
            if (theirs.set() < 0) { continue; }
            float[] nextPlace = place(theirs);
            // The side's bundle, thinned to the pipes both halves route with.
            int wanted = bundle(pair).size(), pipes = wanted;
            while (pipes > 0 && !(reaches(family, place, top, px, py, pair, pipes)
                  && reaches(nextFamily, nextPlace, nextTop, -px, -py, pair, pipes))) { pipes--; }
            if (pipes == 0) { continue; }
            ports.add(new Port(direction, px, py, pair, low, pipes));
        }
        return new Layout(family, levels, List.copyOf(ports), own.roof(), own.vault(), own.px(), own.py(), own.turn(), own.set(),
              own.top(), own.seed(), List.copyOf(ports), own.frame(), own.shade());
    }

    /**
     * Its levels of detail (TreeLod#PROPS): near; middle (24-80 px a hex: the near machines, the pipes as flat strips,
     * no fittings); far (under 24 px: the far machines, a run one straight strip, #farRun); farthest (under PIPES_OFF:
     * the far machines alone, #level).
     */
    static final int LODS = 4;

    /** Under this many px a hex a plant draws no pipework (a strip is under a fifth of a pixel wide). */
    static final float PIPES_OFF = 16;

    /** Near pipework the board holds at once (GpuTerrain#nearPipes): past it a near plant keeps the middle strips. */
    static final long NEAR_PIPEWORK_BYTES = 8L << 20;

    /**
     * A plant's level from the props' rule ({@code tree}: TreeLod#prop, 0 to 2), the level it has, and its hex's width
     * on screen (px): the far level splits at PIPES_OFF (10% the other way back).
     */
    static int level(int tree, int current, float pxHex) {
        return tree == 2 && pxHex < (current == 3 ? PIPES_OFF * 1.1f : PIPES_OFF) ? 3 : tree;
    }
    /** Plant detail follows the projected width of a hex, with a fourth level for the machines alone. */
    static int level(float pixelsPerUnit, int current) {
        float width = BoardGeometry.width();
        return level(TreeLod.prop(width, pixelsPerUnit, Math.min(current, KIT_FAR), false), current, width * pixelsPerUnit);
    }

    private static final float LEVEL = BoardGeometry.MODEL_LEVEL_HEIGHT;
    /** The kit: every machine's base, course (a level) and top, and the pipes' parts, at each of its three levels (lod0 near, lod1 middle, lod2 far). */
    private static final String PIECES = "buildings/industrial/plant-pieces.glb";
    private static final BoardKit<List<ModelData>> kit = new BoardKit<>(BoardIndustrial::load);

    /**
     * The pipes kit's pieces: the main pipe's axis height and radius (every pipe of a bundle rests on the same level,
     * RUN_Z - PIPE_R), a section's length, a flange's thickness.
     */
    private static final float RUN_Z = 3.2f, PIPE_R = .6f, SECTION = 12, FLANGE_T = .3f;
    /** A bundle's edge keeps CLEAR from a machine's footprint (a stand's sleeper fits), GAP from another bundle's, EDGE inside the top. */
    private static final float CLEAR = 1.4f, GAP = 1.6f, EDGE = 1.2f;
    /** A riser stands RISER_OUT out from its nozzle; a stand under every STAND_SPACING of a longer level leg. */
    private static final float RISER_OUT = 1.4f, STAND_SPACING = 10;
    /** A half's last leg runs straight and square to its side this far before its flange, past its bend's mitre: over three diameters. */
    private static final float JOINT_STRAIGHT = 3.3f;
    /** A bundle's members start (and a join's end) at a manifold this far along the first (last) level leg. */
    private static final float MANIFOLD_AT = 2.2f;
    /** A hop over a crossed run rises HOP_RISE; an expansion loop goes on a middle leg LOOP_MIN long or more. */
    private static final float HOP_RISE = 1.9f, LOOP_MIN = 20;
    /** A climb up a machine's wall clears its roof deck by this much (its pilasters' heads by .5). */
    private static final float CLIMB_OVER = 2.2f;
    /** A machine's base: its height (a course over it is a level). */
    private static final float BASE = 10;

    /** An asset reload reads the kit afresh. */
    static void reload() {
        kit.reload();
        PIPE_SHAPES.clear();
        synchronized (RUNS) { RUNS.clear(); }
    }

    private static List<ModelData> load() {
        java.io.File models = new java.io.File(megamek.common.Configuration.dataDir(), "models");
        return RigidGlb.loadLods(new FileHandle(new java.io.File(models, PIECES)), models.toPath());
    }

    /**
     * A nozzle in its machine's frame: its face, where a run starts (x, y, z), outward (dx, dy), and how far back its
     * machine's wall stands ({@code wall}, 0: the machine models it; else a spigot from the wall and a flange).
     */
    private record Nozzle(float x, float y, float z, float dx, float dy, float wall) { }

    /**
     * A machine of a plant: its pieces' name, place, turn (degrees), setback (levels), footprint (x0, y0, x1, y1 boxes),
     * nozzles; a box machine's roof deck height over its top piece's base, its inset from the walls, and the nozzles a
     * climb may start from (their landing on the deck clear of its vents and hoods; none: no climb).
     */
    private record Placed(String name, float x, float y, float turn, int setback, float[][] footprint, List<Nozzle> nozzles,
          float deck, float glacis, int... climbs) { }

    /**
     * The machines' nozzles stand where their game meshes have flat wall for a flange (measured on the game meshes): at the
     * run height, or higher with a riser (pilaster faces at 5.0, the cooling tower's shell over its air inlets at 5.5,
     * the stacks' shells at 6.0); the modelled ones (the reactor's rear header, the tower's outlet, the vessel's and
     * the column's process nozzles) at their own heights. A coded nozzle's face stands 0.6 past its machine's plinth.
     */
    private static Placed reactor(float x, float y, float turn) {
        return new Placed("reactor", x, y, turn, 0, new float[][] { { -16.8f, -13.8f, 16.8f, 13.8f }, { -8.5f, 13.8f, 8.5f, 15.1f } },
              List.of(new Nozzle(0, 15.1f, 3.2f, 0, 1, 0), new Nozzle(-8, -14.4f, RUN_Z, 0, -1, 3.4f), new Nozzle(8, -14.4f, RUN_Z, 0, -1, 3.4f),
                    new Nozzle(-11.75f, -14.4f, 5, 0, -1, 2.2f), new Nozzle(11.75f, -14.4f, 5, 0, -1, 2.2f),
                    new Nozzle(-11.75f, 14.4f, 5, 0, 1, 2.2f), new Nozzle(11.75f, 14.4f, 5, 0, 1, 2.2f),
                    new Nozzle(17.4f, -8.75f, 5, 1, 0, 2.2f), new Nozzle(17.4f, 8.75f, 5, 1, 0, 2.2f),
                    new Nozzle(-17.4f, -8.75f, 5, -1, 0, 2.2f), new Nozzle(-17.4f, 8.75f, 5, -1, 0, 2.2f)), 0, 0);
    }

    private static Placed tower(float x, float y, float turn) {
        return new Placed("tower", x, y, turn, 0, new float[][] { { -8.2f, -8.2f, 8.2f, 8.2f }, { -1.4f, 8.2f, 1.4f, 9 } },
              List.of(new Nozzle(0, 9, 1.6f, 0, 1, 0), new Nozzle(8.8f, 0, 5.5f, 1, 0, 1.55f), new Nozzle(-8.8f, 0, 5.5f, -1, 0, 1.55f),
                    new Nozzle(0, -8.8f, 5.5f, 0, -1, 1.55f)), 0, 0);
    }

    private static Placed vessel(float x, float y, float turn) {
        return new Placed("vessel", x, y, turn, 0, new float[][] { { -5.2f, -5.2f, 5.2f, 5.2f }, { -1, 5.2f, 1, 6 } },
              List.of(new Nozzle(0, 6, 1.6f, 0, 1, 0), new Nozzle(5.8f, 0, RUN_Z, 1, 0, 1.8f), new Nozzle(-5.8f, 0, RUN_Z, -1, 0, 1.8f),
                    new Nozzle(0, -5.8f, RUN_Z, 0, -1, 1.8f)), 0, 0);
    }

    private static Placed column(float x, float y, float turn) {
        return new Placed("column", x, y, turn, 0, new float[][] { { -4f, -4f, 4f, 4f }, { -1, 4f, 1, 5.65f } },
              List.of(new Nozzle(0, 5.65f, 2, 0, 1, 0), new Nozzle(4.2f, 0, RUN_Z, 1, 0, 1.8f), new Nozzle(-4.2f, 0, RUN_Z, -1, 0, 1.8f),
                    new Nozzle(0, -4.2f, RUN_Z, 0, -1, 1.8f)), 0, 0);
    }

    /**
     * The compact smelter: the smelter's house (its course and top pieces) on its compact base (a hopper for its
     * charging side, a short runner: all inside its plinth), its flue to its stack modelled with the house.
     */
    private static Placed smelter(float x, float y, float turn) {
        return new Placed("smelterc", x, y, turn, 0, new float[][] { { -14.8f, -12.8f, 15, 12.8f } },
              List.of(new Nozzle(15.4f, -4.5f, 5, 1, 0, 3.4f), new Nozzle(15.4f, -2, 5, 1, 0, 3.4f),
                    new Nozzle(15.4f, -8, 5, 1, 0, 2.2f), new Nozzle(-15.4f, -8, 5, -1, 0, 2.2f), new Nozzle(-15.4f, 8, 5, -1, 0, 2.2f),
                    new Nozzle(-6, 13.4f, 5, 0, 1, 3.4f), new Nozzle(-3.5f, 13.4f, 5, 0, 1, 3.4f), new Nozzle(-1, 13.4f, 5, 0, 1, 3.4f),
                    new Nozzle(-10, 13.4f, 5, 0, 1, 2.2f), new Nozzle(10, 13.4f, 5, 0, 1, 2.2f),
                    new Nozzle(-10, -13.4f, 5, 0, -1, 2.2f), new Nozzle(10, -13.4f, 5, 0, -1, 2.2f)), 5.4f, 2.6f, 0, 1, 6, 7);
    }

    private static Placed works(float x, float y, float turn) {
        return new Placed("works", x, y, turn, 0, new float[][] { { -16.3f, -11.8f, 16.5f, 11.8f } },
              List.of(new Nozzle(16.9f, -4, RUN_Z, 1, 0, 3.4f), new Nozzle(16.9f, -1.5f, RUN_Z, 1, 0, 3.4f),
                    new Nozzle(-16.9f, -3.5f, RUN_Z, -1, 0, 3.4f), new Nozzle(-7, 12.4f, RUN_Z, 0, 1, 3.4f),
                    new Nozzle(0, 12.4f, RUN_Z, 0, 1, 3.4f), new Nozzle(7, 12.4f, RUN_Z, 0, 1, 3.4f),
                    new Nozzle(-4.5f, -12.4f, RUN_Z, 0, -1, 4), new Nozzle(4.5f, -12.4f, RUN_Z, 0, -1, 4)), 5.4f, 2.6f, 0, 3, 4, 5, 6, 7);
    }

    private static Placed stack(float x, float y) { return stack(x, y, 0); }

    private static Placed stack(float x, float y, float turn) {
        return new Placed("stack", x, y, turn, 0, new float[][] { { -6, -4.5f, 4.5f, 4.5f } },
              List.of(new Nozzle(5.4f, 0, 6, 1, 0, 2.6f), new Nozzle(0, 5.4f, 6, 0, 1, 2.6f), new Nozzle(0, -5.4f, 6, 0, -1, 2.6f)), 0, 0);
    }

    /**
     * The machines of a plant of its family (the asset's letter) and the machine pairs a run joins in the
     * hex first (the smelter's and the works bay's flues to their stacks are modelled besides), arranged round a free
     * hex centre (CENTRE_CLEAR) where a unit entering the hex stands (#compositions).
     */
    private record Plant(List<Placed> machines, int[][] joins) { }

    private static Plant plant(Machine first, int set) { return compositions(first).get(set); }

    /** The small sets: one machine at full size, tried last on a top too small for the type's own sets (#place). */
    private static final List<Plant> SMALL = List.of(new Plant(List.of(vessel(0, -17, 0)), new int[0][]),
          new Plant(List.of(stack(0, -15)), new int[0][]), new Plant(List.of(column(0, -14, 0)), new int[0][]));

    /**
     * The grouped round machines: two vessels and a column close together, joined; a roof plant whose top cannot take
     * its type's whole composition takes it (#place) before its round machines alone.
     */
    private static final Plant GROUP = new Plant(List.of(vessel(-9, -24, 0), vessel(9, -24, 0), column(0, -12, 0)),
          new int[][] { { 0, 2 }, { 1, 2 } });

    /**
     * A plant type's compositions: whole ones that differ in how its machines stand to each other (a house turned
     * about, its tower or stack on another side, the round machines grouped another way), then, last, its round
     * machines alone (a roof, a narrow top). The placement draws among the whole ones by the hex's seed (#place).
     */
    private static List<Plant> compositions(Machine first) { return Placing.COMPOSITIONS.get(first); }

    /**
     * What every placement reads at each of its candidates (#place), made once (on first use, after the class's own
     * constants): each family's compositions, the side normals, and the six sides' middles in each frame.
     */
    private static final class Placing {
        static final Map<Machine, List<Plant>> COMPOSITIONS = new java.util.EnumMap<>(Machine.class);
        static final double[] SIDE_COS = new double[6], SIDE_SIN = new double[6];
        static final List<List<float[]>> FRAMED_MIDDLES = new ArrayList<>();

        static {
            for (Machine first : Machine.values()) {
                List<Plant> all = new ArrayList<>(ownCompositions(first));
                all.add(GROUP);
                all.addAll(SMALL);
                COMPOSITIONS.put(first, List.copyOf(all));
            }
            for (int k = 0; k < 6; k++) {
                double angle = Math.toRadians(30 + 60 * k);
                SIDE_COS[k] = Math.cos(angle);
                SIDE_SIN[k] = Math.sin(angle);
            }
            for (int frame = 0; frame < 6; frame++) {
                List<float[]> sides = new ArrayList<>();
                for (float[] middle : middles()) { sides.add(local(middle[0], middle[1], frame)); }
                FRAMED_MIDDLES.add(List.copyOf(sides));
            }
        }
    }

    private static List<Plant> ownCompositions(Machine first) {
        int[][] one = { { 0, 1 } };
        return switch (first) {
            case COOLER -> List.of(new Plant(List.of(reactor(0, -21.1f, 0), tower(0, 21, 0)), one),
                  new Plant(List.of(reactor(0, -21.1f, 180), tower(0, 21, 0)), one),
                  new Plant(List.of(reactor(0, -21.1f, 0), tower(-17, 16, 0)), one),
                  new Plant(List.of(reactor(0, -21.1f, 180), tower(17, 16, 0)), one),
                  new Plant(List.of(tower(0, 21, 0)), new int[0][]));
            case SILO -> List.of(new Plant(List.of(vessel(-12, -12, 180), vessel(12, -12, 180), column(0, 15, -90)),
                        new int[][] { { 0, 2 }, { 1, 2 }, { 0, 1 } }),
                  new Plant(List.of(vessel(-16, -5, 90), vessel(-5, -16, 180), column(14, 12, 0)),
                        new int[][] { { 0, 2 }, { 1, 2 }, { 0, 1 } }),
                  new Plant(List.of(vessel(-12, -12, 180), column(0, 15, -90)), one));
            // The smelter's flue closes at its stack's inlet: the stack 21, 3 off the house;
            // turned about, the house faces the centre and its stack stands on its other side.
            case REACTOR -> List.of(new Plant(List.of(smelter(0, -21, 0), stack(21, -18)), one),
                  new Plant(List.of(smelter(4, -21, 180), stack(-17, -24, 180)), one),
                  new Plant(List.of(stack(0, -20)), new int[0][]));
            // The works bay's flue likewise: the stack 22.5, 3 off the bay.
            default -> List.of(new Plant(List.of(works(0, -20.7f, 0), stack(22.5f, -17.7f)), one),
                  new Plant(List.of(works(4, -20.7f, 180), stack(-18.5f, -23.7f, 180)), one),
                  new Plant(List.of(stack(0, -20)), new int[0][]));
        };
    }

    /** A unit entering the hex stands at its centre: no machine, plinth, stand or pipe within this of it. */
    static final float CENTRE_CLEAR = 6;
    /** A plant's composition is shifted from the hex's middle by up to this much (its seeded offset). */
    private static final float SHIFT = 8;

    /**
     * Where a plant stands on its hex's top: a seeded sequence (SplittableRandom of GpuBuilding#seed, the
     * standard per-placement seed of the hex scenery and the building kits) of frames (the plant turned by one of the
     * hex's six directions, #frame), quarter turns and shifts of its composition in that frame, the shifts shrinking
     * along the sequence: its houses stand at any multiple of 30 degrees. A candidate counts when its machines all
     * stand inside the top (its sides less their insets: rims, banks, quays; 0.6 inside) and clear of the hex centre; of
     * those, the first that leaves all six sides' middles reachable (#open) wins, else the one leaving the most (the
     * first of them). When none counts, its next set (#plant). {x, y, quarter turns, set, frame}, x and y in the
     * plant's frame; null when nothing fits. It reads its own hex alone: which sides a neighbour shares never moves it.
     */
    static float[] place(Machine first, float[] top, long seed, boolean roof) {
        var random = new SplittableRandom(seed);
        // Whole compositions, then the round machines alone; a roof plant the grouped round machines between them.
        // Phases: 0 the whole compositions (seeded), 1 the round machines alone, 2 the grouped ones (roofs), 3-5 the small sets.
        int whole = ownCompositions(first).size() - 1;
        for (int phase : roof ? new int[] { 0, 2, 1, 3, 4, 5 } : new int[] { 0, 1, 3, 4, 5 }) {
            float[] best = null;
            int bestOpen = -1;
            // A whole plant tries harder before it loses machines: more candidates, the last ones barely shifted.
            int attempts = phase == 0 ? 192 : 96;
            for (int attempt = 0; attempt < attempts; attempt++) {
                int frame = random.nextInt(6), turn = random.nextInt(4), set = phase == 0 ? random.nextInt(whole) : whole + phase - 1;
                double angle = random.nextDouble(2 * Math.PI);
                double reach = SHIFT * (attempts - attempt) / attempts * Math.sqrt(random.nextDouble());
                float[] place = { (float) (reach * Math.cos(angle)), (float) (reach * Math.sin(angle)), turn, set, frame };
                List<float[]> boxes = new ArrayList<>();
                for (Placed placed : placed(first, place)) { boxes.addAll(boxes(placed)); }
                if (!fits(boxes, local(top, frame))) { continue; }
                List<float[]> sides = Placing.FRAMED_MIDDLES.get(frame);
                int open = open(boxes, sides);
                if (open == sides.size()) { return place; }
                if (open > bestOpen) { best = place; bestOpen = open; }
            }
            if (best != null) { return best; }
        }
        return null;
    }

    /** A hex's six sides' middles (x, y, direction), model units from its middle: alike for every hex. */
    private static List<float[]> middles() {
        var at = new megamek.common.board.Coords(1, 1);
        List<float[]> out = new ArrayList<>();
        for (int direction = 0; direction < 6; direction++) {
            var next = at.translated(direction);
            out.add(new float[] { (BoardGeometry.centerX(next) - BoardGeometry.centerX(at)) / BoardGeometry.hexScale() / 2,
                  (BoardGeometry.centerY(next) - BoardGeometry.centerY(at)) / BoardGeometry.hexScale() / 2, direction });
        }
        return out;
    }

    /** How long a corridor a shared side's middle needs inward for its half's straight last leg and bend. */
    private static final float CORRIDOR = 10;

    /**
     * How many of the shared sides' middles (x, y) a placement leaves reachable: a straight corridor CORRIDOR long
     * inward from each, square to its side, that keeps CLEAR plus a pipe from every machine footprint ({@code boxes})
     * and the centre.
     */
    private static int open(List<float[]> boxes, List<float[]> shared) {
        int open = 0;
        float reach = CLEAR + PIPE_R;
        for (float[] middle : shared) {
            float length = (float) Math.hypot(middle[0], middle[1]);
            float[] a = { middle[0], middle[1] }, b = { middle[0] * (1 - CORRIDOR / length), middle[1] * (1 - CORRIDOR / length) };
            boolean clear = !crosses(a, b, -CENTRE_CLEAR - reach, -CENTRE_CLEAR - reach, CENTRE_CLEAR + reach, CENTRE_CLEAR + reach);
            for (int i = 0; clear && i < boxes.size(); i++) {
                float[] box = boxes.get(i);
                clear = !crosses(a, b, box[0] - reach, box[1] - reach, box[2] + reach, box[3] + reach);
            }
            if (clear) { open++; }
        }
        return open;
    }

    /**
     * A plant's frame: its machines are laid out, kept on the top and routed axis-aligned in it (#route's compass), and
     * it stands in its hex turned by 60 degrees a frame. The hex looks the same from every frame: the top's sides and the
     * sides' middles map onto each other, so joints stay at the side middles, square to their sides.
     */
    private static float[] local(float[] top, int frame) {
        float[] out = new float[6];
        for (int i = 0; i < 6; i++) { out[i] = top[(i + frame) % 6]; }
        return out;
    }

    /** A point of the hex in the plant's frame (x, y). */
    private static float[] local(float x, float y, int frame) {
        double a = -Math.toRadians(60 * frame);
        return new float[] { (float) (x * Math.cos(a) - y * Math.sin(a)), (float) (x * Math.sin(a) + y * Math.cos(a)) };
    }

    /** A point of the plant's frame in the hex. */
    private static Vector3 hex(Vector3 v, int frame) {
        double a = Math.toRadians(60 * frame);
        return new Vector3((float) (v.x * Math.cos(a) - v.y * Math.sin(a)), (float) (v.x * Math.sin(a) + v.y * Math.cos(a)), v.z);
    }

    /** A layout's ports (or sides) in its plant's frame. */
    private static List<Port> local(List<Port> ports, int frame) {
        List<Port> out = new ArrayList<>();
        for (Port p : ports) {
            float[] at = local(p.x(), p.y(), frame);
            out.add(new Port(p.direction(), at[0], at[1], p.pair(), p.low(), p.pipes()));
        }
        return out;
    }

    /** A run of the plant's frame in the hex. */
    private static Run hex(Run run, int frame) {
        List<Vector3> path = new ArrayList<>();
        for (Vector3 v : run.path()) { path.add(hex(v, frame)); }
        return new Run(path, hex(run.from(), frame), run.to() == null ? null : hex(run.to(), frame), run.bundle(), run.sign(), run.climb(), run.seed());
    }

    private static Outlet hex(Outlet o, int frame) {
        Vector3 out = hex(new Vector3(o.dx(), o.dy(), 0), frame);
        return new Outlet(hex(o.face(), frame), hex(o.wall(), frame), out.x, out.y, o.machine());
    }

    /** Whether a placement's machine footprints ({@code boxes}) all stand inside the top and clear of the hex centre. */
    private static boolean fits(List<float[]> boxes, float[] top) {
        for (float[] box : boxes) {
            float nx = Math.max(box[0], Math.min(0, box[2])), ny = Math.max(box[1], Math.min(0, box[3]));
            if (Math.hypot(nx, ny) < CENTRE_CLEAR) { return false; }
            for (int corner = 0; corner < 4; corner++) {
                float x = corner < 2 ? box[0] : box[2], y = corner % 2 == 0 ? box[1] : box[3];
                for (int k = 0; k < 6; k++) {
                    if (x * Placing.SIDE_COS[k] + y * Placing.SIDE_SIN[k] > top[k] - .6f) { return false; }
                }
            }
        }
        return true;
    }

    /** A plant's machines as placed (#place): its set's composition turned by quarter turns about the middle, shifted. */
    private static List<Placed> placed(Machine first, float[] place) {
        int q = Math.round(place[2]);
        float cos = new float[] { 1, 0, -1, 0 }[q], sin = new float[] { 0, 1, 0, -1 }[q];
        List<Placed> out = new ArrayList<>();
        List<Placed> machines = plant(first, Math.round(place[3])).machines();
        for (int i = 0; i < machines.size(); i++) {
            Placed p = machines.get(i);
            out.add(new Placed(p.name(), place[0] + p.x() * cos - p.y() * sin, place[1] + p.x() * sin + p.y() * cos, p.turn() + 90 * q,
                  machines.size() == 1 ? 0 : setback(p, place, i), p.footprint(), p.nozzles(), p.deck(), p.glacis(), p.climbs()));
        }
        return out;
    }

    /** A tall plant's houses and vessels stand this many levels below it, drawn by its placement (frame, turn, set). */
    private static final int[] SETBACKS = { 0, 2, 3, 4, 6 };
    /** A machine set back keeps at least this many levels; a plant no taller is never set back. */
    private static final int SETBACK_FLOOR = 5;

    /** The machines a tall plant sets back (#setback). */
    private static final Set<String> SET_BACK = Set.of("reactor", "smelterc", "works", "vessel");

    private static int setback(Placed p, float[] place, int index) {
        if (!SET_BACK.contains(p.name())) { return 0; }
        long key = Math.round(place[4]) * 131L + Math.round(place[2]) * 17L + Math.round(place[3]) * 5L + index;
        return SETBACKS[(int) Math.floorMod(mix(key), (long) SETBACKS.length)];
    }

    /** A placed machine's levels in a plant of {@code levels}: less its setback, kept to the floor. */
    private static int levels(Placed placed, int levels) {
        return placed.setback() == 0 ? levels : Math.max(Math.min(levels, SETBACK_FLOOR), levels - placed.setback());
    }

    /** A placed machine's footprint boxes in the hex's frame (x0, y0, x1, y1). */
    private static List<float[]> boxes(Placed placed) {
        float a = placed.turn() * MathUtils.degRad, cos = Math.round(Math.cos(a)), sin = Math.round(Math.sin(a));
        List<float[]> out = new ArrayList<>();
        for (float[] box : placed.footprint()) {
            float x0 = placed.x() + box[0] * cos - box[1] * sin, y0 = placed.y() + box[0] * sin + box[1] * cos;
            float x1 = placed.x() + box[2] * cos - box[3] * sin, y1 = placed.y() + box[2] * sin + box[3] * cos;
            out.add(new float[] { Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1) });
        }
        return out;
    }


    /**
     * A kit piece at {@code frame}, which never scales it: an instance of the kit's shared piece where the engine
     * instances such a frame (turned about z only: GpuTreeInstances#instanceable), else (a flange on a vertical leg)
     * in the plant's own mesh.
     */
    private static void put(Drawn mesh, List<ModelData> pieces, int lod, String name, Matrix4 frame) {
        if (GpuTreeInstances.instanceable(frame)) {
            mesh.pieces.add(new Piece(name, new Matrix4(frame)));
        } else {
            GeneratedKit.piece(mesh.mesh, pieces, lod, name, frame, 0);
        }
    }

    /** A kit piece a plant places: its name (without its level's suffix) and frame in the plant's model. */
    record Piece(String name, Matrix4 frame) { }

    /**
     * A plant at a level as drawn: the kit's pieces it places, drawn as instances of the kit's own (GpuAssets keeps the
     * kit once a level), and its own mesh (the pipework); {@code lod} the kit's level they take.
     */
    static final class Drawn {
        final List<Piece> pieces = new ArrayList<>();
        final GeneratedMesh mesh;
        final int lod;

        Drawn(int lod) {
            this.lod = lod;
            mesh = new GeneratedMesh(lod);
        }
    }

    /** The kit's levels as read (RigidGlb#loadLods): its pieces named {@code <piece>-lod<level>}. */
    static List<ModelData> kit() { return kit.get(); }

    /** The kit's level a plant's level takes: near, middle, and far pieces for the far and farthest levels. */
    static int kitLevel(int lod) { return Math.min(lod, KIT_FAR); }

    /** The kit's far level. The middle shells and far prisms share the close models' material atlases. */
    static final int KIT_FAR = 2;
    /** A machine's courses above its base before its light tall courses (<body>-tall) take over. */
    private static final int COURSES = 2;
    /** The kit's tallest far shaft (<body>-shaft-1 .. -16): a taller machine's far courses stay pieces. */
    private static final int SHAFT_MAX = 16;

    /** A placed nozzle: its face and wall in the hex's frame, outward, its machine. */
    record Outlet(Vector3 face, Vector3 wall, float dx, float dy, int machine) { }

    /** A pipe of a run's bundle: its offset left of the run's axis (a side run's: times the run's sign), radius, jacket. */
    record Member(float offset, float radius, boolean clad) { }

    /**
     * A pipe run: its main axis from the face of nozzle {@code from} to the face of nozzle {@code to}, or (to null) to
     * the middle of a side shared with a neighbouring plant (or, {@code climb}, up its machine's wall to a nozzle on its
     * roof deck); its bundle; {@code sign} turns its members' offsets (a side's two halves lay them on the same side
     * of their shared axis); {@code seed} picks its fittings.
     */
    record Run(List<Vector3> path, Outlet from, Outlet to, List<Member> bundle, float sign, boolean climb, long seed) { }

    /** A drawn pipe of a run: its axis, radius, jacket, and whether its end is a joint (a flange facing its partner's). */
    record Pipe(List<Vector3> path, float radius, boolean clad, boolean joint) { }

    private static long mix(long seed) { return new SplittableRandom(seed).nextLong(); }

    /**
     * A bundle by its seed: the main pipe (the kit's piece) and none, one or two smaller pipes beside it (r 0.4, 0.32,
     * generated round at their own radius, #tube), bare or jacketed.
     */
    static List<Member> bundle(long seed) {
        long bits = mix(seed);
        int count = (int) Math.floorMod(bits, 3) + 1;
        boolean clad = (bits >>> 8 & 1) == 1;
        List<Member> members = new ArrayList<>();
        members.add(new Member(0, PIPE_R, (bits >>> 9 & 3) == 0));
        if (count > 1) { members.add(new Member(1.4f, .4f, clad)); }
        if (count > 2) { members.add(new Member(-1.3f, .32f, !clad)); }
        return members;
    }

    /** How far a bundle reaches past its main pipe's side. */
    private static float width(List<Member> bundle) {
        float reach = PIPE_R;
        for (Member m : bundle) { reach = Math.max(reach, Math.abs(m.offset()) + m.radius()); }
        return reach - PIPE_R;
    }

    /** The near level: the plant's solid for picking and obstacle clearance (#triangles). */
    static RigidGlb.Data model(Layout layout) { return model(layout, 0); }

    /**
     * The plant at level of detail {@code lod} ({@link #LODS}) as one mesh, its kit pieces baked in: what its machines
     * (#machines) and pipework (#pipes) draw together.
     */
    static RigidGlb.Data model(Layout layout, int lod) {
        Drawn drawn = machines(layout, lod);
        Drawn pipes = pipes(layout, lod);
        drawn.pieces.addAll(pipes.pieces);
        drawn.mesh.parts.forEach((material, part) -> pipes.mesh.parts.computeIfAbsent(material, key -> new FloatArray()).addAll(part));
        for (Piece piece : drawn.pieces) { GeneratedKit.piece(pipes.mesh, kit.get(), drawn.lod, piece.name(), piece.frame(), 0); }
        return pipes.mesh.data("heavy-industrial", false);
    }

    /** The plant's machines at level {@code lod}: their bases, a course a level and tops, all kit pieces (cheap: no routing). */
    static Drawn machines(Layout layout, int lod) {
        if (lod < 0 || lod >= LODS) { throw new IllegalArgumentException("Invalid industrial LOD: " + lod); }
        var pieces = kit.get();
        var mesh = new Drawn(kitLevel(lod));
        int levels = layout.levels();
        if (layout.vault()) {
            // A vaulted hall's plant shows as two stacks through its roof, standing a level below it, a course more.
            machine(mesh, pieces, mesh.lod, stack(-14, 6), levels + 1, -LEVEL, COURSES);
            machine(mesh, pieces, mesh.lod, stack(12, -8), levels + 1, -LEVEL, COURSES);
            return mesh;
        }
        if (layout.set() < 0) { return mesh; }       // nothing fits its top (#place)
        for (Placed p : placed(layout.family(), place(layout))) {
            Vector3 at = hex(new Vector3(p.x(), p.y(), 0), layout.frame());
            machine(mesh, pieces, mesh.lod, new Placed(p.name(), at.x, at.y, p.turn() + 60 * layout.frame(), p.setback(), p.footprint(), p.nozzles(),
                  p.deck(), p.glacis(), p.climbs()), levels, 0, layout.shade() == 2 ? 0 : COURSES);
        }
        return mesh;
    }

    /**
     * The plant's pipework at level {@code lod}: its runs (routed from the layout, which is all a hex keeps), their
     * fittings that are kit pieces as instances, the rest in its own mesh: near round pipes with their flanges, stands,
     * manifolds and valves; middle the main pipes as box strips; far those straightened (#farRuns).
     */
    static Drawn pipes(Layout layout, int lod) { return pipes(layout, lod, true); }

    /** Px a hex from which a near plant's pipework is the fine one (12 sides); under it the coarse one (6). */
    static final float NEAR_FINE = 300;

    static boolean finePipes(float pxHex, boolean wasFine) {
        return pxHex >= (wasFine ? NEAR_FINE * .9f : NEAR_FINE);
    }

    /** As {@link #pipes(Layout, int)}; {@code fine} false: the near level's coarse pipework (the kit's far sections). */
    static Drawn pipes(Layout layout, int lod, boolean fine) {
        if (lod < 0 || lod >= LODS) { throw new IllegalArgumentException("Invalid industrial LOD: " + lod); }
        var pieces = kit.get();
        var mesh = new Drawn(lod == 0 && !fine ? KIT_FAR : kitLevel(lod));
        if (layout.vault() || layout.set() < 0 || lod == 3) { return mesh; }
        if (lod == 2) {
            farRuns(mesh, pieces, layout);
        } else if (lod == 1) {
            for (Run run : cachedRuns(layout)) {
                Member main = run.bundle().getFirst();
                strip(mesh, pieces, mesh.lod, ends(run), main.radius(), main.clad(), false);
            }
        } else {
            for (Run run : cachedRuns(layout)) { draw(mesh, pieces, mesh.lod, run); }
        }
        return mesh;
    }

    /**
     * A plant's own mesh as model data, its vertices welded (one where triangles share position, normal, colour and
     * texture coordinates: GeneratedMesh#weld) and indexed; null when it has none.
     */
    static RigidGlb.Data welded(GeneratedMesh mesh, String id) {
        if (mesh.parts.isEmpty()) { return null; }
        RigidGlb.Data data = mesh.data(id, false);
        for (var modelMesh : data.meshes) {
            var vertices = new FloatArray();
            Map<GeneratedMesh.Weld, Integer> welded = new HashMap<>();
            for (var part : modelMesh.parts) {
                for (int i = 0; i < part.indices.length; i++) {
                    int at = Short.toUnsignedInt(part.indices[i]) * RigidGlb.STRIDE;
                    part.indices[i] = (short) GeneratedMesh.weld(modelMesh.vertices, at, RigidGlb.STRIDE, vertices, welded);
                }
            }
            modelMesh.vertices = vertices.toArray();
        }
        return data;
    }

    /**
     * A machine of {@code levels} (less its setback) standing at {@code z}: its base, a course a level over the first,
     * its top, at full size: BASE, the courses and its top (8 high) end exactly {@code levels} levels over {@code z}.
     * {@code courses}: the courses above the base drawn in full before the light tall ones (0: all of them plain).
     */
    private static void machine(Drawn mesh, List<ModelData> pieces, int lod, Placed placed, int levels, float z, int courses) {
        var turn = new Quaternion().setFromAxisRad(0, 0, 1, placed.turn() * MathUtils.degRad);
        int count = levels(placed, levels);
        // The compact smelter stands on its own base; its course and top are the smelter's.
        String body = placed.name().equals("smelterc") ? "smelter" : placed.name();
        // At the far kit level two or more courses are one prism, its strip once a course (<body>-shaft-K).
        boolean shaft = lod == KIT_FAR && count - 1 >= 2 && count - 1 <= SHAFT_MAX;
        for (int i = 0; i <= count; i++) {
            String name = i == 0 ? placed.name() + "-base" : body + (i == count ? "-top" : i > courses ? "-tall" : "-course");
            if (shaft && i > 0 && i < count) {
                if (i > 1) { continue; }
                name = body + "-shaft-" + (count - 1);
            }
            float at = z + (i == 0 ? 0 : BASE + LEVEL * (i - 1));
            put(mesh, pieces, lod, name, new Matrix4(new Vector3(placed.x(), placed.y(), at), turn, new Vector3(1, 1, 1)));
        }
    }


    private static float[] place(Layout layout) {
        return new float[] { layout.px(), layout.py(), layout.turn(), layout.set(), layout.frame() };
    }

    /**
     * A plant's machines in its hex's frame as placed (#place): their nozzles (faces and walls), footprints (x0, y0, x1,
     * y1, machine; the hex centre's clear square too, machine -2, so pipes keep off it), centres, roof decks.
     */
    private record Site(Plant plant, List<Placed> machines, List<List<Outlet>> outlets, List<float[]> blocks, List<Vector3> centres,
          int levels) { }

    private static Site site(Machine first, float[] place, int levels) {
        Plant plant = plant(first, Math.round(place[3]));
        List<Placed> machines = placed(first, place);
        List<List<Outlet>> outlets = new ArrayList<>();
        List<float[]> blocks = new ArrayList<>();
        List<Vector3> centres = new ArrayList<>();
        blocks.add(new float[] { -CENTRE_CLEAR, -CENTRE_CLEAR, CENTRE_CLEAR, CENTRE_CLEAR, -2 });
        for (int m = 0; m < machines.size(); m++) {
            Placed placed = machines.get(m);
            float a = placed.turn() * MathUtils.degRad, cos = Math.round(Math.cos(a)), sin = Math.round(Math.sin(a));
            centres.add(new Vector3(placed.x(), placed.y(), 0));
            List<Outlet> own = new ArrayList<>();
            for (Nozzle n : placed.nozzles()) {
                float dx = n.dx() * cos - n.dy() * sin, dy = n.dx() * sin + n.dy() * cos;
                float x = placed.x() + n.x() * cos - n.y() * sin, y = placed.y() + n.x() * sin + n.y() * cos;
                own.add(new Outlet(new Vector3(x, y, n.z()), new Vector3(x - dx * n.wall(), y - dy * n.wall(), n.z()), dx, dy, m));
            }
            outlets.add(own);
            for (float[] box : boxes(placed)) { blocks.add(new float[] { box[0], box[1], box[2], box[3], m }); }
        }
        return new Site(plant, machines, outlets, blocks, centres, levels);
    }

    /**
     * Whether a half from a plant (its first machine, fit and top) to the side middle (x, y) routes clear among its
     * machines alone, from any nozzle, with the side's bundle's first {@code pipes}: both plants of a side ask it of both
     * halves, with fewer pipes where the whole bundle does not route (#sides).
     */
    static boolean reaches(Machine first, float[] place, float[] hexTop, float hexX, float hexY, long pair, int pipes) {
        int frame = Math.round(place[4]);
        float[] top = local(hexTop, frame), at = local(hexX, hexY, frame);
        float x = at[0], y = at[1];
        Site site = site(first, place, 1);
        float reach = (float) Math.hypot(x, y), width = width(bundle(pair).subList(0, pipes));
        for (List<Outlet> own : site.outlets()) {
            for (Outlet o : own) {
                if (route(o, new Vector3(x, y, RUN_Z), new float[] { x / reach, y / reach }, -1, site.blocks(), List.of(), top, width) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The plant's runs in its hex's frame: its joins and the halves of all its sides (#lay); then the halves of the sides
     * its layout dropped go (#layout: the neighbour cannot lay its own; taking runs away leaves the others clean), links,
     * so every machine with nozzles uses two where it can, and one climb a box machine to its roof. All seeded from the
     * hex (and a side's pair), so reloads agree.
     */
    static List<Run> runs(Layout layout) {
        List<Run> kept = cachedRuns(layout);
        List<Run> copy = new ArrayList<>(kept.size());
        for (Run run : kept) { copy.add(hex(run, 0)); }
        return copy;
    }

    /** Shared read-only across workers at every level. Callers that may change a vector use #runs. */
    private static List<Run> cachedRuns(Layout layout) {
        List<Run> kept;
        synchronized (RUNS) { kept = RUNS.get(layout); }
        if (kept == null) {
            kept = route(layout);
            synchronized (RUNS) { RUNS.put(layout, kept); }
        }
        return kept;
    }

    /** The last RUNS_KEPT layouts' runs (#runs), least recently asked first out; cleared with the kit (#reload). */
    private static final int RUNS_KEPT = 4096;
    private static final Map<Layout, List<Run>> RUNS = new java.util.LinkedHashMap<>(256, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Layout, List<Run>> eldest) { return size() > RUNS_KEPT; }
    };

    private static List<Run> route(Layout layout) {
        if (layout.vault() || layout.shade() == 2 || layout.set() < 0) { return new ArrayList<>(); }
        float[] top = top(layout);
        Site site = site(layout);
        List<Port> ports = local(layout.ports(), layout.frame());
        List<Run> runs = new ArrayList<>(lay(site, local(layout.sides(), layout.frame()), top, layout.seed(), layout.shade()));
        runs.removeIf(run -> run.to() == null && !run.climb() && ports.stream().noneMatch(port -> ends(run, port)));
        if (layout.shade() == 1) {                     // interior: its halves to seen neighbours alone
            runs.replaceAll(run -> hex(run, layout.frame()));
            return runs;
        }
        links(site, runs, top, layout.seed());
        loops(site, runs, top);
        climbs(site, runs, top, layout.seed());
        runs.replaceAll(run -> hex(run, layout.frame()));
        return runs;
    }

    /**
     * The directions of a layout's sides whose halves its plant lays (#lay): a side is kept where both its plants lay
     * theirs (#layout), each deciding it alike from the board alone.
     */
    static Set<Integer> laid(Layout layout) {
        Set<Integer> laid = new HashSet<>();
        if (layout.vault() || layout.set() < 0) { return laid; }
        List<Run> runs = lay(site(layout), local(layout.sides(), layout.frame()), top(layout), layout.seed(), layout.shade());
        for (Port port : local(layout.sides(), layout.frame())) {
            if (runs.stream().anyMatch(run -> run.to() == null && !run.climb() && ends(run, port))) { laid.add(port.direction()); }
        }
        return laid;
    }

    /**
     * The joins (#Plant), then a half to each side's middle from the nozzle of the machine nearest it that routes
     * cleanly (#route); when a side then finds no way, the halves first and the joins after; the try that lays more
     * halves stands (joins first on a tie). Joins already laid are not laid again. {@code shade} 1 (an interior roof
     * plant): the sides' halves alone, no joins (#runs).
     */
    private static List<Run> lay(Site site, List<Port> sides, float[] top, long seed, int shade) {
        if (shade == 1) { return ports(site, sides, new ArrayList<>(), top).runs(); }
        Laid laid = ports(site, sides, joins(site, new ArrayList<>(), top, seed), top);
        if (laid.missing() > 0) {
            Laid halves = ports(site, sides, new ArrayList<>(), top);
            if (halves.missing() < laid.missing()) { laid = halves; }
        }
        return joins(site, laid.runs(), top, seed);
    }

    private static boolean ends(Run run, Port port) {
        Vector3 last = run.path().getLast();
        return Math.abs(last.x - port.x()) < 1e-3f && Math.abs(last.y - port.y()) < 1e-3f;
    }

    /** A layout's top in its plant's frame. */
    private static float[] top(Layout layout) {
        float[] top = new float[6];
        for (int k = 0; k < 6; k++) {
            float side = layout.top().get(k);
            top[k] = layout.roof() && side < 35.99f ? Math.min(36, side + PIPE_STRIP) : side;
        }
        return local(top, layout.frame());
    }

    /** How much nearer a roof's wall line a roof plant's pipes may run than its machines stand (the parapet's strip). */
    private static final float PIPE_STRIP = 1;

    private static Site site(Layout layout) {
        return site(layout.family(), place(layout), layout.levels());
    }

    /** Runs laid, and how many ports found no way. */
    private record Laid(List<Run> runs, int missing) { }

    /**
     * The ports' halves over {@code base} in turn; when one finds no clean route, it goes first and all are laid again (a
     * run laid earlier may have closed its way), as many times as there are ports; the try that lays the most stands.
     */
    private static Laid ports(Site site, List<Port> ports, List<Run> base, float[] top) {
        List<Port> order = new ArrayList<>(ports);
        Laid best = new Laid(base, Integer.MAX_VALUE);
        for (int attempt = 0; attempt <= order.size() && best.missing() > 0; attempt++) {
            List<Run> laid = new ArrayList<>(base);
            Set<Outlet> taken = used(base);
            List<Port> failed = new ArrayList<>();
            for (Port port : order) {
                Run run = side(port, site, laid, taken, top);
                if (run == null) { failed.add(port); continue; }
                laid.add(run);
                taken.add(run.from());
            }
            if (failed.size() < best.missing()) { best = new Laid(laid, failed.size()); }
            order.removeAll(failed);
            order.addAll(0, failed);
        }
        return best;
    }

    /** {@code laid} and the plant's joins that route among it (those not joined already), each the shortest of its free nozzle pairs. */
    private static List<Run> joins(Site site, List<Run> laid, float[] top, long seed) {
        List<Run> runs = new ArrayList<>(laid);
        int[][] joins = site.plant().joins();
        for (int i = 0; i < joins.length; i++) {
            int[] join = joins[i];
            if (runs.stream().anyMatch(run -> run.to() != null && run.from().machine() == join[0] && run.to().machine() == join[1])) {
                continue;                          // joined already
            }
            Run run = link(site, runs, top, join[0], join[1], mix(seed * 31 + i));
            if (run != null) { runs.add(run); }
        }
        return runs;
    }


    /**
     * The shortest clean run between free nozzles of machines a and b, its bundle by its seed (its main pipe alone where
     * the bundle finds no way); null if none routes.
     */
    private static Run link(Site site, List<Run> laid, float[] top, int a, int b, long seed) {
        Set<Outlet> used = used(laid);
        List<Member> seeded = bundle(seed);
        for (List<Member> bundle : List.of(seeded, seeded.subList(0, 1))) {
            Run best = null;
            for (Outlet from : site.outlets().get(a)) {
                for (Outlet to : site.outlets().get(b)) {
                    if (used.contains(from) || used.contains(to)) { continue; }
                    List<Vector3> path = route(from, to.face(), new float[] { -to.dx(), -to.dy() }, to.machine(), site.blocks(), laid, top,
                          width(bundle));
                    if (path != null && (best == null || length(path) < length(best.path()))) {
                        best = new Run(path, from, to, List.copyOf(bundle), 1, false, seed);
                    }
                }
            }
            if (best != null) { return best; }
        }
        return null;
    }

    /** More runs in the hex: every machine with nozzles uses two where it can, linked to the nearest machine with a free one. */
    private static void links(Site site, List<Run> runs, float[] top, long seed) {
        int machines = site.machines().size();
        for (int round = 0; round < 2; round++) {
            for (int m = 0; m < machines; m++) {
                if (inUse(runs, m) >= 2 || site.outlets().get(m).isEmpty()) { continue; }
                int mine = m;
                List<Integer> others = new ArrayList<>();
                for (int o = 0; o < machines; o++) { if (o != m && !site.outlets().get(o).isEmpty()) { others.add(o); } }
                others.sort(Comparator.comparingDouble(o -> site.centres().get(o).dst(site.centres().get(mine))));
                for (int o : others) {
                    Run run = link(site, runs, top, m, o, mix(seed * 131 + m * 7 + o + round * 17));
                    if (run != null) { runs.add(run); break; }
                }
            }
        }
    }

    /**
     * Expansion loops, once the runs are laid: a square U to one side on each middle level leg LOOP_MIN long or more
     * (not a bundle's first or last level leg) that no other run comes near (nor hops over), where the U keeps CLEAR
     * from the machines, EDGE inside the top and GAP from the other runs and from its own other legs.
     */
    private static void loops(Site site, List<Run> runs, float[] top) {
        for (int r = 0; r < runs.size(); r++) {
            Run run = runs.get(r);
            if (run.climb()) { continue; }
            List<Vector3> path = new ArrayList<>(run.path());
            List<Run> others = new ArrayList<>(runs);
            others.remove(r);
            float width = width(run.bundle());
            int first = -1, last = -1;
            for (int k = 0; k < path.size(); k++) { if (Math.abs(path.get(k).z - RUN_Z) < .01f) { if (first < 0) { first = k; } last = k; } }
            for (int i = last - 1; i >= first + 2; i--) {
                Vector3 a = path.get(i - 1), b = path.get(i);
                float length = a.dst(b);
                if (Math.abs(a.z - RUN_Z) > .01f || Math.abs(b.z - RUN_Z) > .01f || length < LOOP_MIN || near(others, a, b, width)) { continue; }
                float dx = (b.x - a.x) / length, dy = (b.y - a.y) / length, room = 2 * (PIPE_R + width) + .9f;
                float half = Math.max(2.5f, room), deep = Math.max(4, room), mx = (a.x + b.x) / 2, my = (a.y + b.y) / 2;
                for (int sign : new int[] { 1, -1 }) {
                    float nx = -dy * sign * deep, ny = dx * sign * deep;
                    float[][] loop = { { mx - dx * half, my - dy * half }, { mx - dx * half + nx, my - dy * half + ny },
                          { mx + dx * half + nx, my + dy * half + ny }, { mx + dx * half, my + dy * half } };
                    List<float[]> hops = clean(loop, Integer.MAX_VALUE, Integer.MAX_VALUE, site.blocks(), others, top, width);
                    boolean clear = hops != null && hops.isEmpty();
                    for (int k = 1; k < path.size() && clear; k++) {
                        if (k == i) { continue; }
                        float[] c = { path.get(k - 1).x, path.get(k - 1).y }, d = { path.get(k).x, path.get(k).y };
                        for (int j = 0; j < 3 && clear; j++) { clear = distance(loop[j], loop[j + 1], c, d) >= GAP + 2 * width; }
                    }
                    if (!clear) { continue; }
                    for (int j = 3; j >= 0; j--) { path.add(i, new Vector3(loop[j][0], loop[j][1], RUN_Z)); }
                    break;
                }
            }
            runs.set(r, new Run(path, run.from(), run.to(), run.bundle(), run.sign(), run.climb(), run.seed()));
        }
    }

    /** Whether one of the runs comes nearer leg a-b in the plan than GAP past both bundles. */
    private static boolean near(List<Run> runs, Vector3 a, Vector3 b, float width) {
        float[] a2 = { a.x, a.y }, b2 = { b.x, b.y };
        for (Run run : runs) {
            for (int i = 1; i < run.path().size(); i++) {
                Vector3 c = run.path().get(i - 1), d = run.path().get(i);
                if (distance(a2, b2, new float[] { c.x, c.y }, new float[] { d.x, d.y }) < GAP + width + width(run.bundle())) { return true; }
            }
        }
        return false;
    }

    private static int inUse(List<Run> runs, int machine) {
        int count = 0;
        for (Run run : runs) {
            if (run.from().machine() == machine) { count++; }
            if (run.to() != null && run.to().machine() == machine) { count++; }
        }
        return count;
    }

    /**
     * A climb: one pipe from a free nozzle of each box machine's wall (of its climbs, by the hex's seed) up the wall,
     * over its pilasters and glacis and down onto its roof deck to a flanged roof nozzle. Where it rises it keeps GAP
     * from the runs laid and EDGE inside the top.
     */
    private static void climbs(Site site, List<Run> runs, float[] top, long seed) {
        for (int m = 0; m < site.machines().size(); m++) {
            Placed placed = site.machines().get(m);
            Set<Outlet> used = used(runs);
            List<Outlet> free = new ArrayList<>();
            for (int index : placed.climbs()) { if (!used.contains(site.outlets().get(m).get(index))) { free.add(site.outlets().get(m).get(index)); } }
            if (free.isEmpty()) { continue; }
            Outlet o = free.get((int) Math.floorMod(mix(seed * 977 + m), free.size()));
            float[] out = { o.dx(), o.dy() };
            float deck = BASE + LEVEL * (levels(placed, site.levels()) - 1) + placed.deck();
            float high = deck + CLIMB_OVER, in = o.face().dst(o.wall()) + placed.glacis() + 1.6f;
            // Nothing of a plant rises over its height (its levels): a climb that would is not laid.
            if (high + PIPE_R + JOINT_RIM > site.levels() * LEVEL) { continue; }
            Vector3 up = new Vector3(o.face()).add(out[0] * RISER_OUT, out[1] * RISER_OUT, 0);
            Vector3 over = new Vector3(o.face().x - out[0] * in, o.face().y - out[1] * in, high);
            List<Vector3> path = List.of(o.face().cpy(), up, new Vector3(up.x, up.y, high), over, new Vector3(over.x, over.y, deck + FLANGE_T));
            // Its nozzle's flange and its riser keep off the hex centre (a unit's place).
            boolean clear = o.face().len() - 1 >= CENTRE_CLEAR && Math.hypot(up.x, up.y) - PIPE_R >= CENTRE_CLEAR;
            for (int side = 0; side < 6; side++) {
                clear &= up.x * Placing.SIDE_COS[side] + up.y * Placing.SIDE_SIN[side] <= top[side] - EDGE - PIPE_R;
            }
            for (Run run : runs) {
                for (int i = 1; i < run.path().size() && clear; i++) {
                    Vector3 c = run.path().get(i - 1), d = run.path().get(i);
                    clear = pointSegment(new float[] { up.x, up.y }, new float[] { c.x, c.y }, new float[] { d.x, d.y })
                          >= GAP + 2 * PIPE_R + width(run.bundle());
                }
            }
            if (clear) { runs.add(new Run(path, o, null, List.of(new Member(0, PIPE_R, (mix(seed + m) & 1) == 1)), 1, true, mix(seed * 13 + m))); }
        }
    }

    /** The half to a port's side middle from the nozzle of the machine nearest it that routes cleanly; null if none does. */
    private static Run side(Port port, Site site, List<Run> laid, Set<Outlet> taken, float[] top) {
        float reach = (float) Math.hypot(port.x(), port.y());
        Vector3 middle = new Vector3(port.x(), port.y(), RUN_Z);
        float[] out = { port.x() / reach, port.y() / reach };
        List<Member> bundle = List.copyOf(bundle(port.pair()).subList(0, port.pipes()));
        List<Outlet> candidates = new ArrayList<>();
        site.outlets().forEach(candidates::addAll);
        // The machine nearest the side first, then its nozzle facing the side most.
        candidates.sort(Comparator.comparingDouble((Outlet o) -> Math.round(site.centres().get(o.machine()).dst(middle.x, middle.y, 0)))
              .thenComparingDouble(o -> -(o.dx() * out[0] + o.dy() * out[1])));
        for (Outlet o : candidates) {
            if (taken.contains(o)) { continue; }
            List<Vector3> path = route(o, middle, out, -1, site.blocks(), laid, top, width(bundle));
            if (path != null) { return new Run(path, o, null, bundle, port.low() ? 1 : -1, false, port.pair()); }
        }
        return null;
    }

    private static Set<Outlet> used(List<Run> runs) {
        Set<Outlet> used = new HashSet<>();
        for (Run run : runs) {
            used.add(run.from());
            if (run.to() != null) { used.add(run.to()); }
        }
        return used;
    }


    private static float length(List<Vector3> path) {
        float sum = 0;
        for (int i = 1; i < path.size(); i++) { sum += path.get(i).dst(path.get(i - 1)); }
        return sum;
    }

    /**
     * The one routing rule: from nozzle {@code from} to {@code goal}, arriving along {@code in} (into a nozzle of
     * machine {@code goalMachine}, or with -1 square to a side at its middle). It leaves the nozzle straight, rises or
     * drops to the run height only there (RISER_OUT out: straight up or down, or a slope where the step is less than the
     * pipe is wide), runs level in up to four legs along the compass's eight points with 45 or 90 degree bends; a half's
     * last leg is square to its side and straight JOINT_STRAIGHT past its bend (that bend takes whatever angle it needs),
     * a bundle's first (and a join's last) leg holds its manifold. The bundle ({@code width} past its main pipe) keeps
     * CLEAR from every machine footprint, GAP from every laid run (or hops over one it crosses square, away from bends)
     * and EDGE inside the hex's top ({@code top}: its six sides' distances from the middle). Of the clean routes, the
     * shortest, bends and hops counted. Null when none.
     */
    private static List<Vector3> route(Outlet from, Vector3 goal, float[] in, int goalMachine, List<float[]> blocks, List<Run> laid,
          float[] top, float width) {
        float[] out = { from.dx(), from.dy() };
        boolean riseFrom = Math.abs(from.face().z - RUN_Z) > .01f, riseTo = Math.abs(goal.z - RUN_Z) > .01f;
        float liftFrom = riseFrom ? RISER_OUT + slope(from.face().z) : 0, liftTo = riseTo ? RISER_OUT + slope(goal.z) : 0;
        float[] s = { from.face().x + out[0] * liftFrom, from.face().y + out[1] * liftFrom };
        float[] e = { goal.x - in[0] * liftTo, goal.y - in[1] * liftTo };
        float manifold = width > 0 ? MANIFOLD_AT + 1 : 0;
        float first = (riseFrom ? PIPE_R + .4f : 1.2f) + manifold;
        float last = goalMachine < 0 ? JOINT_STRAIGHT + FLANGE_T : (riseTo ? PIPE_R + .4f : 1.2f) + manifold;
        float[][] best = null;
        List<float[]> bestHops = null;
        float bestCost = Float.MAX_VALUE;
        float along = (e[0] - s[0]) * out[0] + (e[1] - s[1]) * out[1];
        if (out[0] * in[0] + out[1] * in[1] > .9999f && Math.abs((e[0] - s[0]) * out[1] - (e[1] - s[1]) * out[0]) < .01f
              && along >= first + last + .3f) {
            float[][] points = { s, e };
            List<float[]> hops = clean(points, from.machine(), goalMachine, blocks, laid, top, width);
            if (hops != null) { best = points; bestHops = hops; bestCost = along + 8 * hops.size(); }
        }
        for (int k = 0; k <= 2; k++) {
            int combos = 1 << (3 * k);
            float[][] legs = new float[k + 2][];
            legs[0] = out;
            legs[k + 1] = in;
            float[] minimum = new float[legs.length], extra = new float[legs.length], lengths = new float[legs.length];
            // Reuse the trial coordinates until a route wins. Only the winner's points must survive the next trial.
            float[][] points = new float[legs.length + 1][2];
            for (int c = 0; c < combos; c++) {
                for (int j = 0, code = c; j < k; j++, code /= 8) { legs[j + 1] = COMPASS[code % 8]; }
                if (!turns(legs, goalMachine < 0)) { continue; }
                // Bend clearances and turn costs are the same for all 121 length pairs on these headings.
                float start = 0;
                for (int j = 0; j < legs.length; j++) {
                    float end = bend(legs, j + 1, width);
                    minimum[j] = (j == 0 ? first : j == legs.length - 1 ? last : 0) + start + end + .3f;
                    extra[j] = j > 0 && !compassTurn(legs[j - 1], legs[j]) ? 2 : 0;
                    start = end;
                }
                for (int a = 0; a < (k == 0 ? 1 : 11); a++) {
                    float firstLength = first + a * 1.5f;
                    if (k > 0 && firstLength < minimum[0]) { continue; }
                    for (int b = 0; b < (k == 2 ? 11 : 1); b++) {
                        float lastLength = last + b * 1.5f;
                        if (k == 2 && lastLength < minimum[3]) { continue; }
                        if (!solve(legs, s, e, firstLength, lastLength, k, lengths)) { continue; }
                        float cost = 0;
                        boolean ok = true;
                        for (int j = 0; j < legs.length && ok; j++) {
                            ok = lengths[j] >= minimum[j];
                            cost += lengths[j] + (j > 0 ? 4 : 0) + extra[j];
                        }
                        if (!ok || cost >= bestCost) { continue; }
                        points[0] = s;
                        for (int j = 0; j < legs.length; j++) {
                            points[j + 1][0] = points[j][0] + legs[j][0] * lengths[j];
                            points[j + 1][1] = points[j][1] + legs[j][1] * lengths[j];
                        }
                        List<float[]> hops = clean(points, from.machine(), goalMachine, blocks, laid, top, width);
                        if (hops == null || cost + 8 * hops.size() >= bestCost) { continue; }
                        best = points;
                        points = new float[legs.length + 1][2];
                        bestHops = hops;
                        bestCost = cost + 8 * hops.size();
                    }
                }
            }
        }
        if (best == null) { return null; }
        List<Vector3> path = new ArrayList<>();
        path.add(from.face().cpy());
        if (riseFrom) { path.add(new Vector3(from.face()).add(out[0] * RISER_OUT, out[1] * RISER_OUT, 0)); }
        for (int j = 0; j < best.length; j++) {
            path.add(new Vector3(best[j][0], best[j][1], RUN_Z));
            if (j + 1 == best.length) { continue; }
            // Hops on this leg, in order along it: up, over the crossed run, down.
            float[] a = best[j], b = best[j + 1];
            float length = (float) Math.hypot(b[0] - a[0], b[1] - a[1]), dx = (b[0] - a[0]) / length, dy = (b[1] - a[1]) / length;
            List<float[]> mine = new ArrayList<>();
            for (float[] hop : bestHops) { if (hop[0] == j) { mine.add(hop); } }
            mine.sort(Comparator.comparingDouble(hop -> hop[1]));
            for (float[] hop : mine) {
                float t0 = hop[1] - hop[2], t1 = hop[1] + hop[2];
                path.add(new Vector3(a[0] + dx * t0, a[1] + dy * t0, RUN_Z));
                path.add(new Vector3(a[0] + dx * t0, a[1] + dy * t0, RUN_Z + HOP_RISE));
                path.add(new Vector3(a[0] + dx * t1, a[1] + dy * t1, RUN_Z + HOP_RISE));
                path.add(new Vector3(a[0] + dx * t1, a[1] + dy * t1, RUN_Z));
            }
        }
        if (riseTo) { path.add(new Vector3(goal).sub(in[0] * RISER_OUT, in[1] * RISER_OUT, 0)); }
        path.add(goal.cpy());
        // Merge points a leg of no length left (a riser's own point is the leg's end).
        for (int i = path.size() - 1; i > 0; i--) { if (path.get(i).dst(path.get(i - 1)) < .01f) { path.remove(i); } }
        return path;
    }

    private static final float DIAGONAL = (float) Math.sqrt(.5);
    private static final float[][] COMPASS = { { 1, 0 }, { DIAGONAL, DIAGONAL }, { 0, 1 }, { -DIAGONAL, DIAGONAL },
          { -1, 0 }, { -DIAGONAL, -DIAGONAL }, { 0, -1 }, { DIAGONAL, -DIAGONAL } };

    /** Whether each bend turns by more than nothing and at most 90 degrees, by 45 or 90 unless it is the last into a side. */
    private static boolean turns(float[][] legs, boolean side) {
        for (int j = 1; j < legs.length; j++) {
            float dot = legs[j - 1][0] * legs[j][0] + legs[j - 1][1] * legs[j][1];
            if (dot < -1e-4f || dot > .9999f) { return false; }
            if (!compassTurn(legs[j - 1], legs[j]) && !(side && j == legs.length - 1)) { return false; }
        }
        return true;
    }

    private static boolean compassTurn(float[] a, float[] b) {
        float dot = a[0] * b[0] + a[1] * b[1];
        return Math.abs(dot) < 1e-3f || Math.abs(dot - DIAGONAL) < 1e-3f;
    }

    /** What a bend at leg j's start (j > 0) takes from each leg beside it, for a bundle {@code width} wide: its mitre's reach. */
    private static float bend(float[][] legs, int j, float width) {
        if (j <= 0 || j >= legs.length) { return 0; }
        float dot = Math.max(-1, Math.min(1, legs[j - 1][0] * legs[j][0] + legs[j - 1][1] * legs[j][1]));
        return (PIPE_R + width) * (float) Math.tan(Math.acos(dot) / 2);
    }

    /**
     * Leg lengths for directions {@code legs} from s to e: the first leg {@code a} long when k > 0, the last {@code b}
     * when k == 2, the two others solved into {@code lengths}; false when they would run backwards.
     */
    private static boolean solve(float[][] legs, float[] s, float[] e, float a, float b, int k, float[] lengths) {
        float rx = e[0] - s[0], ry = e[1] - s[1];
        int p, q;
        if (k == 0) {
            p = 0; q = 1;
        } else if (k == 1) {
            lengths[0] = a; rx -= legs[0][0] * a; ry -= legs[0][1] * a; p = 1; q = 2;
        } else {
            lengths[0] = a; lengths[3] = b;
            rx -= legs[0][0] * a + legs[3][0] * b; ry -= legs[0][1] * a + legs[3][1] * b; p = 1; q = 2;
        }
        float det = legs[p][0] * legs[q][1] - legs[p][1] * legs[q][0];
        if (Math.abs(det) < 1e-4f) { return false; }
        lengths[p] = (rx * legs[q][1] - ry * legs[q][0]) / det;
        lengths[q] = (legs[p][0] * ry - legs[p][1] * rx) / det;
        return lengths[p] > 0 && lengths[q] > 0;
    }

    /** How far a riser to the run height from a nozzle at height z runs level: none when it can stand straight (two mitres
     *  need a pipe's width of rise between them), else a slope of at most 45 degrees and at least 1 long. */
    private static float slope(float z) {
        float rise = Math.abs(RUN_Z - z);
        return rise >= 2 * PIPE_R ? 0 : Math.max(rise, 1);
    }

    /**
     * Whether a route's legs are clean, and the hops it needs: each leg keeps the bundle CLEAR from the footprints (not
     * the first from its own machine, nor the last from its goal's), EDGE inside the hex's top, GAP from each laid run's
     * bundle and from its own other legs. A level leg may cross a laid run's level leg nearly square (within 15
     * degrees), away from both legs' ends and from its other hops: it hops over it. Null when not clean, else the hops
     * as {leg, distance along it, half length}.
     */
    private static List<float[]> clean(float[][] points, int fromMachine, int goalMachine, List<float[]> blocks, List<Run> laid,
          float[] top, float width) {
        List<float[]> hops = null;
        int legs = points.length - 1;
        // Check each point once. A shared run's last point is on the hex side.
        int inside = goalMachine < 0 ? legs : points.length;
        for (int i = 0; i < inside; i++) {
            float[] p = points[i];
            for (int side = 0; side < 6; side++) {
                if (p[0] * Placing.SIDE_COS[side] + p[1] * Placing.SIDE_SIN[side] > top[side] - EDGE - width) { return null; }
            }
        }
        for (int j = 0; j < legs; j++) {
            float[] a = points[j], b = points[j + 1];
            float length = (float) Math.hypot(b[0] - a[0], b[1] - a[1]);
            float reach = CLEAR + width;
            for (float[] box : blocks) {
                if (j == 0 && box[4] == fromMachine || j == legs - 1 && box[4] == goalMachine) { continue; }
                if (crosses(a, b, box[0] - reach, box[1] - reach, box[2] + reach, box[3] + reach)) { return null; }
            }
            for (Run run : laid) {
                float gap = GAP + width + width(run.bundle());
                for (int i = 1; i < run.path().size(); i++) {
                    Vector3 c = run.path().get(i - 1), d = run.path().get(i);
                    float[] c2 = { c.x, c.y }, d2 = { d.x, d.y };
                    if (distance(a, b, c2, d2) >= gap) { continue; }
                    if (j == 0 || j == legs - 1) { return null; }
                    float[] hop = hop(a, b, c, d, j, length, width, width(run.bundle()), fitting(run, i));
                    if (hop == null) { return null; }
                    if (hops == null) { hops = new ArrayList<>(); }
                    for (float[] other : hops) {
                        if (other[0] == j && Math.abs(other[1] - hop[1]) < other[2] + hop[2] + 1) { return null; }
                    }
                    hops.add(hop);
                }
            }
            for (int i = 0; i < j - 1; i++) {
                if (distance(a, b, points[i], points[i + 1]) < GAP + 2 * width) { return null; }
            }
        }
        return hops == null ? List.of() : hops;
    }

    /**
     * A hop of leg a-b (index j, its length) over laid segment c-d: {j, distance along the leg, half length} when both
     * are level, cross within 15 degrees of square, and the crossing stands clear of both segments' ends and of the
     * crossed segment's fitting ({@code fitting} along it, or -1); else null.
     */
    private static float[] hop(float[] a, float[] b, Vector3 c, Vector3 d, int j, float length, float width, float crossed, float fitting) {
        if (Math.abs(c.z - RUN_Z) > .01f || Math.abs(d.z - RUN_Z) > .01f || !properCross(a, b, new float[] { c.x, c.y }, new float[] { d.x, d.y })) {
            return null;
        }
        float ux = (b[0] - a[0]) / length, uy = (b[1] - a[1]) / length, other = c.dst(d);
        float vx = (d.x - c.x) / other, vy = (d.y - c.y) / other;
        if (Math.abs(ux * vx + uy * vy) > .26f) { return null; }
        float det = ux * vy - uy * vx;
        float t = ((c.x - a[0]) * vy - (c.y - a[1]) * vx) / det, u = ((c.x - a[0]) * uy - (c.y - a[1]) * ux) / det;
        float half = crossed + width + 2 * PIPE_R + 1.4f;
        float room = half + (PIPE_R + width) + .6f;
        if (t < room || t > length - room || u < crossed + 2.4f || u > other - crossed - 2.4f) { return null; }
        if (fitting >= 0 && Math.abs(u - fitting) < width + PIPE_R + 2.5f) { return null; }      // not over a valve's wheel
        return new float[] { j, t, half };
    }

    /** Whether segment a-b meets the box (x0, y0)-(x1, y1) (Liang-Barsky). */
    private static boolean crosses(float[] a, float[] b, float x0, float y0, float x1, float y1) {
        float t0 = 0, t1 = 1;
        for (int axis = 0; axis < 2; axis++) {
            float start = a[axis], delta = b[axis] - start;
            float low = axis == 0 ? x0 : y0, high = axis == 0 ? x1 : y1;
            if (Math.abs(delta) < 1e-9f) {
                if (start < low || start > high) { return false; }
                continue;
            }
            float enter = delta > 0 ? low : high, exit = delta > 0 ? high : low;
            t0 = Math.max(t0, (enter - start) / delta);
            t1 = Math.min(t1, (exit - start) / delta);
            if (t0 > t1) { return false; }
        }
        return true;
    }

    /** The least distance between segments a-b and c-d in the plan. */
    private static float distance(float[] a, float[] b, float[] c, float[] d) {
        if (properCross(a, b, c, d)) { return 0; }
        return Math.min(Math.min(pointSegment(a, c, d), pointSegment(b, c, d)), Math.min(pointSegment(c, a, b), pointSegment(d, a, b)));
    }

    private static boolean properCross(float[] a, float[] b, float[] c, float[] d) {
        float d1 = cross(c, d, a), d2 = cross(c, d, b), d3 = cross(a, b, c), d4 = cross(a, b, d);
        return d1 * d2 < 0 && d3 * d4 < 0;
    }

    private static float cross(float[] o, float[] a, float[] b) { return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]); }

    private static float pointSegment(float[] p, float[] a, float[] b) {
        float dx = b[0] - a[0], dy = b[1] - a[1], len2 = dx * dx + dy * dy;
        float t = len2 < 1e-12f ? 0 : Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len2));
        return (float) Math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy);
    }

    /**
     * A run's pipes: its main pipe along its whole path, and each other member of its bundle beside it, from the
     * manifold on its first level leg to the joint (a half; offset by the run's sign, so both halves' members meet one
     * to one) or to the manifold on its last level leg (a join). A member keeps its offset across bends (mitred), hops
     * and loops, and rests on the main pipe's level (its axis RUN_Z - PIPE_R + its radius over the main's level).
     */
    static List<Pipe> pipes(Run run) {
        List<Vector3> path = run.path();
        List<Pipe> pipes = new ArrayList<>();
        Member main = run.bundle().getFirst();
        pipes.add(new Pipe(path, main.radius(), main.clad(), !run.climb() && run.to() == null));
        if (run.bundle().size() < 2) { return pipes; }
        int first = -1, last = -1;
        for (int i = 0; i < path.size(); i++) {
            if (Math.abs(path.get(i).z - RUN_Z) < .01f) { if (first < 0) { first = i; } last = i; }
        }
        boolean joint = run.to() == null;
        for (Member member : run.bundle().subList(1, run.bundle().size())) {
            float offset = member.offset() * run.sign(), lift = member.radius() - PIPE_R;
            List<Vector3> own = new ArrayList<>();
            Vector3 d0 = plan(path, first, 1);
            own.add(beside(new Vector3(path.get(first)).mulAdd(d0, MANIFOLD_AT), d0, d0, offset, lift));
            int end = joint ? path.size() - 1 : last;
            for (int i = first + 1; i < end; i++) { own.add(beside(path.get(i), plan(path, i, -1), plan(path, i, 1), offset, lift)); }
            Vector3 dn = plan(path, end, -1);
            own.add(beside(joint ? path.get(end) : new Vector3(path.get(end)).mulAdd(dn, -MANIFOLD_AT), dn, dn, offset, lift));
            pipes.add(new Pipe(own, member.radius(), member.clad(), joint));
        }
        return pipes;
    }

    /** The plan direction from point i to the next (+1) or from the previous (-1) point at another plan place. */
    private static Vector3 plan(List<Vector3> path, int i, int step) {
        for (int pass = 0; pass < 2; pass++, step = -step) {
            for (int j = i + step; j >= 0 && j < path.size(); j += step) {
                Vector3 d = step > 0 ? new Vector3(path.get(j)).sub(path.get(i)) : new Vector3(path.get(i)).sub(path.get(j));
                d.z = 0;
                if (d.len2() > 1e-6f) { return d.nor(); }
            }
        }
        return new Vector3(1, 0, 0);
    }

    /** Point p moved {@code offset} to the left of the bend from {@code in} to {@code out} (mitred), and up by {@code lift}. */
    private static Vector3 beside(Vector3 p, Vector3 in, Vector3 out, float offset, float lift) {
        Vector3 left = new Vector3(-in.y, in.x, 0).add(-out.y, out.x, 0).nor();
        float cos = left.x * -in.y + left.y * in.x;
        return new Vector3(p).mulAdd(left, offset / cos).add(0, 0, lift);
    }

    /**
     * A run drawn: its pipes, each in legs of sections cut at the planes at its bends (mitres) and ends; a coded
     * nozzle's spigot and flange at either nozzle end; a flange on every pipe ending at a joint, its face on the joint
     * (its partner's touches it); a manifold header where its members start (and end), with blind flanges; a roof
     * nozzle's flange under a climb's end; stands under the level legs longer than a stand's spacing, as wide as the
     * bundle; a valve or a flange pair on long legs.
     */
    private static void draw(Drawn mesh, List<ModelData> pieces, int lod, Run run) {
        List<Pipe> pipes = pipes(run);
        for (Pipe pipe : pipes) {
            List<Vector3> path = pipe.path();
            if (pipe.joint()) {
                Vector3 end = path.getLast(), along = new Vector3(end).sub(path.get(path.size() - 2)).nor();
                Vector3 joint = new Vector3(end).mulAdd(along, -FLANGE_T);
                ring(mesh, pieces, lod, joint, along, pipe.radius(), pipe.radius() + JOINT_RIM, FLANGE_T);
                // Only a joint shortens its leg. Keep the shared path and its points intact.
                path = new ArrayList<>(path);
                path.set(path.size() - 1, joint);
            }
            if (pipe.radius() == PIPE_R) { legs(mesh, pieces, lod, path, pipe.clad()); } else { tube(mesh, pieces, lod, path, pipe.radius(), pipe.clad()); }
        }
        for (Outlet outlet : run.to() == null ? List.of(run.from()) : List.of(run.from(), run.to())) {
            if (outlet.wall().epsilonEquals(outlet.face(), .001f)) { continue; }
            Vector3 out = new Vector3(outlet.dx(), outlet.dy(), 0);
            Vector3 flangeAt = new Vector3(outlet.face()).mulAdd(out, -FLANGE_T);
            flange(mesh, pieces, lod, flangeAt, out);
            legs(mesh, pieces, lod, List.of(outlet.wall(), flangeAt), false);
        }
        List<Vector3> path = run.path();
        if (run.climb()) {                      // the roof nozzle: a flange on the deck under the climb's end
            Vector3 end = path.getLast();
            flange(mesh, pieces, lod, new Vector3(end.x, end.y, end.z - FLANGE_T), new Vector3(0, 0, 1));
        }
        if (lod == 0 && run.bundle().size() > 1) {
            // The manifold spans the bundle's lateral reach (left of the run, signed).
            float lo = -PIPE_R, hi = PIPE_R;
            for (Member member : run.bundle()) {
                lo = Math.min(lo, member.offset() * run.sign() - member.radius());
                hi = Math.max(hi, member.offset() * run.sign() + member.radius());
            }
            int first = -1, last = -1;
            for (int i = 0; i < path.size(); i++) { if (Math.abs(path.get(i).z - RUN_Z) < .01f) { if (first < 0) { first = i; } last = i; } }
            Vector3 d0 = plan(path, first, 1);
            manifold(mesh, pieces, lod, new Vector3(path.get(first)).mulAdd(d0, MANIFOLD_AT), d0, lo, hi);
            if (run.to() != null) {
                Vector3 dn = plan(path, last, -1);
                manifold(mesh, pieces, lod, new Vector3(path.get(last)).mulAdd(dn, -MANIFOLD_AT), dn, lo, hi);
            }
        }
        for (int i = 1; i < path.size(); i++) {
            Vector3 a = path.get(i - 1), b = path.get(i);
            boolean level = Math.abs(a.z - b.z) < .01f;
            float length = a.dst(b);
            if (!level || length < 1e-3f || run.climb()) { continue; }
            if (a.z - RUN_Z > .01f) { continue; }      // a hop's raised span rests on its risers
            float fitting = lod == 0 ? fitting(run, i) : -1;
            if (length <= STAND_SPACING && fitting < 0) { continue; }
            Vector3 d = new Vector3(b).sub(a).nor();
            if (length > STAND_SPACING) {
                float heading = (float) Math.atan2(b.y - a.y, b.x - a.x);
                Vector3 left = new Vector3(-d.y, d.x, 0);
                int count = (int) (length / STAND_SPACING);
                for (int j = 1; j <= count; j++) {
                    for (int m = 0; m < run.bundle().size(); m++) {
                        Member member = run.bundle().get(m);
                        stand(mesh, pieces, lod, new Vector3(a).lerp(b, j / (count + 1f)).mulAdd(left, member.offset() * run.sign())
                              .mulAdd(d, m == 0 ? 0 : m == 1 ? 1.2f : -1.2f), heading);
                    }
                }
            }
            if (fitting >= 0) {         // a valve or a flange pair on the main pipe
                Vector3 at = new Vector3(a).mulAdd(d, fitting);
                if ((mix(run.seed() * 7 + i) >>> 4 & 1) == 0) { valve(mesh, pieces, lod, at, d); }
                else {
                    ring(mesh, pieces, lod, new Vector3(at).mulAdd(d, -FLANGE_T), d, PIPE_R, PIPE_R + JOINT_RIM, FLANGE_T);
                    ring(mesh, pieces, lod, at, d, PIPE_R, PIPE_R + JOINT_RIM, FLANGE_T);
                }
            }
        }
    }

    /**
     * Where a flange pair stands on segment i of a run's path (from point i - 1), its distance along it, or -1:
     * on level segments at the run height 9 or longer, not on a half's last (it runs plain into its joint); clear of the
     * bends and manifolds at its ends and of its stands. Drawing and the hop rule (#clean) read it alike.
     */
    static float fitting(Run run, int i) {
        List<Vector3> path = run.path();
        Vector3 a = path.get(i - 1), b = path.get(i);
        float length = a.dst(b);
        if (run.climb() || length < 9 || Math.abs(a.z - RUN_Z) > .01f || Math.abs(b.z - RUN_Z) > .01f
              || run.to() == null && i == path.size() - 1) { return -1; }
        int first = -1, last = -1;
        for (int k = 0; k < path.size(); k++) { if (Math.abs(path.get(k).z - RUN_Z) < .01f) { if (first < 0) { first = k; } last = k; } }
        boolean manifolds = run.bundle().size() > 1;
        float from = manifolds && i - 1 == first ? MANIFOLD_AT + 1.1f : 2.5f, to = manifolds && run.to() != null && i == last ? MANIFOLD_AT + 1.1f : 2.5f;
        int stands = length > STAND_SPACING ? (int) (length / STAND_SPACING) : 0;
        float[] fractions = { .5f, .4f, .6f, .35f, .65f, .3f, .7f };
        for (float fraction : fractions) {
            float at = length * fraction;
            boolean clear = at - 1 >= from && at + 1 <= length - to;
            for (int j = 1; j <= stands && clear; j++) { clear = Math.abs(at - length * j / (stands + 1f)) >= 1.3f; }
            if (clear) { return at; }
        }
        return -1;
    }

    /** A stand under a bundle at {@code at} (its main pipe's axis), turned to {@code heading}. */
    private static void stand(Drawn mesh, List<ModelData> pieces, int lod, Vector3 at, float heading) {
        put(mesh, pieces, lod, "stand", new Matrix4(new Vector3(at.x, at.y, 0),
              new Quaternion().setFromAxisRad(0, 0, 1, heading), new Vector3(1, 1, 1)));
    }

    /** A manifold: a header across the run at {@code at} spanning the bundle (lo to hi), blind flanges at its ends. */
    private static void manifold(Drawn mesh, List<ModelData> pieces, int lod, Vector3 at, Vector3 along, float lo, float hi) {
        Vector3 left = new Vector3(-along.y, along.x, 0);
        Vector3 a = new Vector3(at).mulAdd(left, lo - .3f), b = new Vector3(at).mulAdd(left, hi + .3f);
        legs(mesh, pieces, lod, List.of(a, b), false);
        flange(mesh, pieces, lod, b, left);
        flange(mesh, pieces, lod, a, new Vector3(left).scl(-1));
    }

    /** A joint ring's rim past its pipe: two such rings face to face read as one joint. */
    private static final float JOINT_RIM = .16f;
    /** Sides of a generated round part (as the kit's near pipe). */
    private static final int ROUND = 12;

    /**
     * The kit pipe's texture round its section, at this level: the material, a vertex to copy, and for each of its
     * ring's angles (from the bottom, counterclockwise about +x seen from +x) the u values the kit gives it (two at
     * its seam), v at its section's start, v per unit along. A generated part takes its colours from here.
     */
    private record Wrap(String material, float[] template, float[] angles, float[][] us, float v0, float vPer) { }

    /** The pipe pieces' wraps and strips (#wrap, #strip), by kit, level and name: read once a kit (#reload clears them). */
    private static final Map<List<Object>, Object> PIPE_SHAPES = new java.util.concurrent.ConcurrentHashMap<>();

    private static Wrap wrap(List<ModelData> pieces, int lod, String name) {
        return (Wrap) PIPE_SHAPES.computeIfAbsent(List.of(pieces, lod, name), key -> readWrap(pieces, lod, name));
    }

    private static Wrap readWrap(List<ModelData> pieces, int lod, String name) {
        var piece = new GeneratedMesh(lod);
        GeneratedKit.piece(piece, pieces, lod, name, new Matrix4().setToTranslation(0, 0, -RUN_Z), 0);
        String material = piece.parts.keySet().iterator().next();
        float[] items = piece.parts.get(material).toArray();
        TreeMap<Integer, TreeSet<Float>> ring = new TreeMap<>();
        float[] template = null, far = null;
        for (int at = 0; at < items.length; at += RigidGlb.STRIDE) {
            float[] v = Arrays.copyOfRange(items, at, at + RigidGlb.STRIDE);
            if (v[0] > SECTION - .01f) { far = v; continue; }
            if (v[0] > .01f || Math.hypot(v[1], v[2]) < .3f) { continue; }
            template = v;
            int degrees = Math.floorMod(Math.round((float) Math.toDegrees(Math.atan2(v[2], v[1])) + 90), 360);
            ring.computeIfAbsent(degrees, k -> new TreeSet<>()).add(v[10]);
        }
        float[] angles = new float[ring.size()];
        float[][] us = new float[ring.size()][];
        int k = 0;
        for (var entry : ring.entrySet()) {
            angles[k] = entry.getKey();
            us[k++] = toArray(entry.getValue());
        }
        return new Wrap(material, template, angles, us, template[11], (far[11] - template[11]) / SECTION);
    }

    private static float[] toArray(Set<Float> values) {
        float[] out = new float[values.size()];
        int i = 0;
        for (float value : values) { out[i++] = value; }
        return out;
    }

    /**
     * (x, y, z) turned by the unit quaternion {@code q}, in plain arithmetic: Vector3#mul(Quaternion) goes through
     * Quaternion#transform, which writes libGDX's static scratch, and plants are built on workers.
     */
    static Vector3 rotated(Quaternion q, float x, float y, float z) {
        float tx = 2 * (q.y * z - q.z * y), ty = 2 * (q.z * x - q.x * z), tz = 2 * (q.x * y - q.y * x);
        return new Vector3(x + q.w * tx + q.y * tz - q.z * ty, y + q.w * ty + q.z * tx - q.x * tz, z + q.w * tz + q.x * ty - q.y * tx);
    }

    /**
     * A pipe of radius {@code radius} generated round at that radius along a path's legs (as #legs: sections cut at the
     * planes at its ends), coloured as the kit's pipe (#wrap): its ring at the kit's angles, each taking the kit's u.
     */
    private static void tube(Drawn mesh, List<ModelData> pieces, int lod, List<Vector3> path, float radius, boolean clad) {
        Wrap wrap = wrap(pieces, lod, clad ? "pipe-clad" : "pipe");
        for (int i = 1; i < path.size(); i++) {
            Vector3 a = path.get(i - 1), b = path.get(i), along = new Vector3(b).sub(a).nor();
            Vector3 startPlane = i == 1 ? new Vector3(along) : new Vector3(a).sub(path.get(i - 2)).nor().add(along).nor();
            Vector3 endPlane = i == path.size() - 1 ? new Vector3(along) : new Vector3(path.get(i + 1)).sub(b).nor().add(along).nor();
            Vector3 level = Math.abs(along.z) < .999f ? along : plan(path, i, 1);
            float heading = (float) Math.atan2(level.y, level.x), pitch = (float) Math.asin(Math.max(-1, Math.min(1, along.z)));
            var turn = new Quaternion().setFromAxisRad(0, 0, 1, heading)
                  .mul(new Quaternion().setFromAxisRad(0, 1, 0, -pitch));
            float total = a.dst(b) + 2 * radius;
            Vector3 origin = new Vector3(a).mulAdd(along, -radius);
            for (float s = 0; s < total; s += SECTION) {
                float length = Math.min(SECTION, total - s);
                for (int k = 0; k < wrap.angles().length; k++) {
                    int n = (k + 1) % wrap.angles().length;
                    float t0 = (float) Math.toRadians(wrap.angles()[k] - 90), t1 = (float) Math.toRadians(wrap.angles()[n] - 90 + (n == 0 ? 360 : 0));
                    // The u pair nearest each other (the kit's seam has two).
                    float u0 = wrap.us()[k][0], u1 = wrap.us()[n][0], gap = Float.MAX_VALUE;
                    for (float x : wrap.us()[k]) { for (float y : wrap.us()[n]) { if (Math.abs(x - y) < gap) { gap = Math.abs(x - y); u0 = x; u1 = y; } } }
                    float[][] quad = new float[4][];
                    float[][] corners = { { 0, t0, u0 }, { 0, t1, u1 }, { length, t1, u1 }, { length, t0, u0 } };   // wound outward
                    for (int c = 0; c < 4; c++) {
                        float x = corners[c][0], angle = corners[c][1];
                        Vector3 radial = rotated(turn, 0, (float) Math.cos(angle), (float) Math.sin(angle));
                        Vector3 p = new Vector3(origin).mulAdd(along, s + x).mulAdd(radial, radius);
                        quad[c] = vertex(wrap.template(), p, radial, corners[c][2], wrap.v0() + wrap.vPer() * x);
                    }
                    List<float[]> polygon = List.of(quad[0], quad[1], quad[2], quad[3]);
                    polygon = GeneratedMesh.clipBy(polygon, q -> (q[0] - a.x) * startPlane.x + (q[1] - a.y) * startPlane.y + (q[2] - a.z) * startPlane.z);
                    polygon = GeneratedMesh.clipBy(polygon, q -> (b.x - q[0]) * endPlane.x + (b.y - q[1]) * endPlane.y + (b.z - q[2]) * endPlane.z);
                    if (polygon.size() >= 3) { mesh.mesh.polygon(wrap.material(), polygon); }
                }
            }
        }
    }

    /**
     * A ring from {@code at} along {@code along}, {@code length} long, between radii {@code inner} and {@code outer},
     * generated at its size: its outer face and both annular faces, in the jacket's light steel (#wrap).
     */
    private static void ring(Drawn mesh, List<ModelData> pieces, int lod, Vector3 at, Vector3 along, float inner, float outer, float length) {
        Wrap wrap = wrap(pieces, lod, "pipe-clad");
        float u = wrap.us()[wrap.us().length / 2][0], v = wrap.v0();
        Vector3 side = Math.abs(along.z) > .999f ? new Vector3(1, 0, 0) : new Vector3(-along.y, along.x, 0).nor();
        Vector3 up = new Vector3(along).crs(side).nor();
        Vector3 back = new Vector3(along).scl(-1), end = new Vector3(at).mulAdd(along, length);
        int round = lod == 0 ? ROUND : ROUND / 2;
        for (int k = 0; k < round; k++) {
            double a0 = 2 * Math.PI * k / round - Math.PI / 2, a1 = 2 * Math.PI * (k + 1) / round - Math.PI / 2;
            Vector3 r0 = new Vector3(side).scl((float) Math.cos(a0)).mulAdd(up, (float) Math.sin(a0));
            Vector3 r1 = new Vector3(side).scl((float) Math.cos(a1)).mulAdd(up, (float) Math.sin(a1));
            Vector3 o0 = new Vector3(at).mulAdd(r0, outer), o1 = new Vector3(at).mulAdd(r1, outer);
            Vector3 e0 = new Vector3(end).mulAdd(r0, outer), e1 = new Vector3(end).mulAdd(r1, outer);
            mesh.mesh.polygon(wrap.material(), List.of(vertex(wrap.template(), o0, r0, u, v), vertex(wrap.template(), o1, r1, u, v),
                  vertex(wrap.template(), e1, r1, u, v + .002f), vertex(wrap.template(), e0, r0, u, v + .002f)));
            for (int face = 0; face < 2; face++) {
                Vector3 base = face == 0 ? at : end, n = face == 0 ? back : along;
                Vector3 i0 = new Vector3(base).mulAdd(r0, inner), i1 = new Vector3(base).mulAdd(r1, inner);
                Vector3 p0 = new Vector3(base).mulAdd(r0, outer), p1 = new Vector3(base).mulAdd(r1, outer);
                List<float[]> annulus = face == 0
                      ? List.of(vertex(wrap.template(), i0, n, u, v), vertex(wrap.template(), i1, n, u, v), vertex(wrap.template(), p1, n, u, v),
                            vertex(wrap.template(), p0, n, u, v))
                      : List.of(vertex(wrap.template(), i0, n, u, v), vertex(wrap.template(), p0, n, u, v), vertex(wrap.template(), p1, n, u, v),
                            vertex(wrap.template(), i1, n, u, v));
                mesh.mesh.polygon(wrap.material(), annulus);
            }
        }
    }

    /**
     * A gate valve at real size on a main pipe at {@code at}: its body (r 0.95, 1.2 long) between steel rings, its
     * stem and hand wheel (r 0.6, its rim r 0.06), each generated at its size.
     */
    private static void valve(Drawn mesh, List<ModelData> pieces, int lod, Vector3 at, Vector3 along) {
        Vector3 a = new Vector3(at).mulAdd(along, -.6f), b = new Vector3(at).mulAdd(along, .6f);
        tube(mesh, pieces, lod, List.of(a, b), .95f, false);
        ring(mesh, pieces, lod, new Vector3(a).mulAdd(along, -.18f), along, PIPE_R, 1.08f, .18f);
        ring(mesh, pieces, lod, b, along, PIPE_R, 1.08f, .18f);
        Vector3 top = new Vector3(at).add(0, 0, .95f + 1.1f);
        tube(mesh, pieces, lod, List.of(new Vector3(at).add(0, 0, .9f), top), .07f, true);
        // The wheel: a rim of short round segments about the stem's top, level.
        int round = lod == 0 ? ROUND : ROUND / 2;
        for (int k = 0; k < round; k++) {
            double a0 = 2 * Math.PI * k / round, a1 = 2 * Math.PI * (k + 1) / round;
            Vector3 p0 = new Vector3(top).add(.6f * (float) Math.cos(a0), .6f * (float) Math.sin(a0), 0);
            Vector3 p1 = new Vector3(top).add(.6f * (float) Math.cos(a1), .6f * (float) Math.sin(a1), 0);
            tube(mesh, pieces, lod, List.of(p0, p1), .06f, true);
        }
        tube(mesh, pieces, lod, List.of(new Vector3(top).add(-.6f, 0, 0), new Vector3(top).add(.6f, 0, 0)), .04f, true);
        tube(mesh, pieces, lod, List.of(new Vector3(top).add(0, -.6f, 0), new Vector3(top).add(0, .6f, 0)), .04f, true);
    }

    /** The kit's flange from {@code at} along {@code along} (level or vertical), its axis at {@code at}. */
    private static void flange(Drawn mesh, List<ModelData> pieces, int lod, Vector3 at, Vector3 along) {
        float heading = Math.abs(along.z) > .999f ? 0 : (float) Math.atan2(along.y, along.x);
        float pitch = (float) Math.asin(Math.max(-1, Math.min(1, along.z)));
        var turn = new Quaternion().setFromAxisRad(0, 0, 1, heading)
              .mul(new Quaternion().setFromAxisRad(0, 1, 0, -pitch));
        put(mesh, pieces, lod, "flange", new Matrix4(at, turn, new Vector3(1, 1, 1))
              .mul(new Matrix4().setToTranslation(0, 0, -RUN_Z)));
    }

    /**
     * The kit's pipe sections (bare or jacketed) along a path's legs, each leg's sections cut (not scaled) at the planes
     * at its ends (square, or the bend's mitre), their texture cut with them. The sections' rings keep one phase: a
     * vertical leg takes the heading of the level leg beside it.
     */
    private static void legs(Drawn mesh, List<ModelData> pieces, int lod, List<Vector3> path, boolean clad) {
        float radius = PIPE_R;
        for (int i = 1; i < path.size(); i++) {
            Vector3 a = path.get(i - 1), b = path.get(i), along = new Vector3(b).sub(a).nor();
            Vector3 startPlane = i == 1 ? new Vector3(along) : new Vector3(a).sub(path.get(i - 2)).nor().add(along).nor();
            Vector3 endPlane = i == path.size() - 1 ? new Vector3(along) : new Vector3(path.get(i + 1)).sub(b).nor().add(along).nor();
            Vector3 level = Math.abs(along.z) < .999f ? along : plan(path, i, 1);
            float heading = (float) Math.atan2(level.y, level.x), pitch = (float) Math.asin(Math.max(-1, Math.min(1, along.z)));
            var turn = new Quaternion().setFromAxisRad(0, 0, 1, heading)
                  .mul(new Quaternion().setFromAxisRad(0, 1, 0, -pitch));
            float total = a.dst(b) + 2 * radius;
            Vector3 origin = new Vector3(a).mulAdd(along, -radius);
            var whole = new GeneratedMesh(lod);
            for (float s = 0; s < total; s += SECTION) {
                var frame = new Matrix4(new Vector3(origin).mulAdd(along, s), turn, new Vector3(1, 1, 1))
                      .mul(new Matrix4().setToTranslation(0, 0, -RUN_Z));
                GeneratedKit.piece(whole, pieces, lod, clad ? "pipe-clad" : "pipe", frame, 0);
            }
            whole.parts.forEach((material, part) -> {
                for (int at = 0; at < part.size; at += 3 * RigidGlb.STRIDE) {
                    List<float[]> triangle = new ArrayList<>(3);
                    for (int t = 0; t < 3; t++) {
                        triangle.add(Arrays.copyOfRange(part.items, at + t * RigidGlb.STRIDE, at + (t + 1) * RigidGlb.STRIDE));
                    }
                    triangle = GeneratedMesh.clipBy(triangle, p -> (p[0] - a.x) * startPlane.x + (p[1] - a.y) * startPlane.y + (p[2] - a.z) * startPlane.z);
                    triangle = GeneratedMesh.clipBy(triangle, p -> (b.x - p[0]) * endPlane.x + (b.y - p[1]) * endPlane.y + (b.z - p[2]) * endPlane.z);
                    mesh.mesh.polygon(material, triangle);
                }
            });
        }
    }

    /** A pipe piece's material and its strip's vertices: the top, left and right of its ring at x = 0, one at x = SECTION. */
    private record Strip(String material, float[] top, float[] left, float[] right, float[] far) { }

    private static Strip strip(List<ModelData> pieces, int lod, boolean clad) {
        return (Strip) PIPE_SHAPES.computeIfAbsent(List.of(pieces, lod, clad ? "strip clad" : "strip"), key -> readStrip(pieces, lod, clad));
    }

    private static Strip readStrip(List<ModelData> pieces, int lod, boolean clad) {
        // The piece's strip: its ring at x = 0 and x = SECTION, axis at z = 0.
        var piece = new GeneratedMesh(lod);
        GeneratedKit.piece(piece, pieces, lod, clad ? "pipe-clad" : "pipe", new Matrix4().setToTranslation(0, 0, -RUN_Z), 0);
        String material = piece.parts.keySet().iterator().next();
        float[] items = piece.parts.get(material).toArray();
        float[] top = null, left = null, right = null, far = null;
        for (int at = 0; at < items.length; at += RigidGlb.STRIDE) {
            float[] v = Arrays.copyOfRange(items, at, at + RigidGlb.STRIDE);
            if (v[0] > SECTION - .01f) { far = v; continue; }
            if (v[0] > .01f) { continue; }
            if (top == null || v[2] > top[2]) { top = v; }
            if (v[2] > -.01f && (left == null || v[1] > left[1])) { left = v; }
            if (v[2] > -.01f && (right == null || v[1] < right[1])) { right = v; }
        }
        return new Strip(material, top, left, right, far);
    }

    /** A run at the far level is no shorter in the plan than this (model units, as its path): 3 px at the level's 24 px a hex. */
    private static final float FAR_MIN = BoardGeometry.TILE_WIDTH * 3 / 24;

    /**
     * A run at the far level (under 24 px a hex a pipe is under half a pixel wide, so its jogs, risers,
     * stands, fittings and the bundle's own pipes cannot be seen): the middle level's strip of its main pipe (#strip:
     * top and sides; a flat ribbon, and a strip as wide as the bundle, read brighter at the
     * switch), laid straight from its first nozzle's wall to its joint or last wall, bent only where the straight line
     * would cross a machine (#straight), a leg one piece of one texel row. A climb, and a run shorter than FAR_MIN in
     * the plan, are left out.
     * {@code footprints}: the machines' boxes in the plant's frame.
     */
    private static void farRuns(Drawn mesh, List<ModelData> pieces, Layout layout) {
        List<Run> runs = cachedRuns(layout);
        if (runs.isEmpty()) { return; }
        List<float[]> footprints = new ArrayList<>();
        for (Placed p : placed(layout.family(), place(layout))) { footprints.addAll(boxes(p)); }
        // Keep each straightened path for drawing once we know the total length lost at this level.
        List<Pipe> strips = new ArrayList<>(runs.size());
        float middle = 0, far = 0;
        for (Run run : runs) {
            List<Vector3> path = ends(run);
            middle += length(path);
            if (run.climb()) { continue; }
            path = straight(path, footprints, layout.frame());
            float length = length(path);
            if (length < FAR_MIN) { continue; }
            far += length;
            Member main = run.bundle().getFirst();
            strips.add(new Pipe(path, main.radius(), main.clad(), false));
        }
        if (far == 0) { return; }
        float widen = Math.min(3, middle / far);
        for (Pipe pipe : strips) { strip(mesh, pieces, 0, pipe.path(), pipe.radius() * widen, pipe.clad(), true); }
    }

    /** A run's path with its nozzles' walls at its ends (where the far and middle strips start and end). */
    private static List<Vector3> ends(Run run) {
        List<Vector3> path = new ArrayList<>(run.path());
        if (!run.from().wall().epsilonEquals(run.from().face(), .001f)) { path.addFirst(run.from().wall().cpy()); }
        if (run.to() != null && !run.to().wall().epsilonEquals(run.to().face(), .001f)) { path.add(run.to().wall().cpy()); }
        return path;
    }

    /**
     * The fewest points of {@code path} (hex frame) whose legs keep clear of the machines' boxes (the plant's frame):
     * from each kept point the farthest later one a straight leg reaches. A leg's end inside a box (a nozzle's wall)
     * is tested from 1.5 along the leg, so a leg leaving its own machine passes, one back through it does not.
     */
    private static List<Vector3> straight(List<Vector3> path, List<float[]> footprints, int frame) {
        List<Vector3> out = new ArrayList<>(List.of(path.getFirst()));
        for (int i = 0; i < path.size() - 1; ) {
            int j = path.size() - 1;
            while (j > i + 1 && blocked(path.get(i), path.get(j), footprints, frame)) { j--; }
            out.add(path.get(j));
            i = j;
        }
        return out;
    }

    private static boolean blocked(Vector3 from, Vector3 to, List<float[]> footprints, int frame) {
        float[] a = local(from.x, from.y, frame), b = local(to.x, to.y, frame);
        float length = (float) Math.hypot(b[0] - a[0], b[1] - a[1]);
        if (length < 3) { return false; }
        float[] a2 = a, b2 = b;
        for (float[] box : footprints) {
            if (inside(a, box)) { a2 = new float[] { a[0] + (b[0] - a[0]) * 1.5f / length, a[1] + (b[1] - a[1]) * 1.5f / length }; }
            if (inside(b, box)) { b2 = new float[] { b[0] + (a[0] - b[0]) * 1.5f / length, b[1] + (a[1] - b[1]) * 1.5f / length }; }
        }
        for (float[] box : footprints) {
            if (crosses(a2, b2, box[0], box[1], box[2], box[3])) { return true; }
        }
        return false;
    }

    private static boolean inside(float[] p, float[] box) { return p[0] > box[0] && p[0] < box[2] && p[1] > box[1] && p[1] < box[3]; }

    /**
     * A pipe at the far level as flat quads coloured from its piece's own texture strip at that level: its top and two
     * sides (a square of the pipe's cross-section's area, no bottom), mitred at its bends; vertical legs as two crossed
     * quads, both faces.
     */
    private static void strip(Drawn mesh, List<ModelData> pieces, int lod, List<Vector3> path, float radius, boolean clad,
          boolean whole) {
        Strip shape = strip(pieces, lod, clad);
        String material = shape.material();
        float[] top = shape.top(), left = shape.left(), right = shape.right(), far = shape.far();
        float vPer = (far[11] - top[11]) / SECTION, h = radius * .886f;
        float[] template = top;
        for (int i = 1; i < path.size(); i++) {
            Vector3 a = path.get(i - 1), b = path.get(i), d = new Vector3(b).sub(a);
            float length = d.len();
            if (length < 1e-4f) { continue; }
            d.scl(1 / length);
            int pieces2 = whole ? 1 : (int) Math.ceil(length / SECTION);
            if (Math.abs(d.z) > .7f) {
                for (int s = 0; s < pieces2; s++) {
                    Vector3 p = new Vector3(a).mulAdd(d, length * s / pieces2), q = new Vector3(a).mulAdd(d, length * (s + 1) / pieces2);
                    float span = length / pieces2;
                    for (Vector3 e : new Vector3[] { new Vector3(1, 0, 0), new Vector3(0, 1, 0), new Vector3(-1, 0, 0), new Vector3(0, -1, 0) }) {
                        Vector3 n = d.z > 0 ? new Vector3(e.y, -e.x, 0) : new Vector3(-e.y, e.x, 0);   // the wound face's normal
                        mesh.mesh.polygon(material, List.of(vertex(template, new Vector3(p).mulAdd(e, -h), n, left[10], top[11]),
                              vertex(template, new Vector3(p).mulAdd(e, h), n, right[10], top[11]),
                              vertex(template, new Vector3(q).mulAdd(e, h), n, right[10], top[11] + (whole ? far[11] - top[11] : vPer * span)),
                              vertex(template, new Vector3(q).mulAdd(e, -h), n, left[10], top[11] + (whole ? far[11] - top[11] : vPer * span))));
                    }
                }
                continue;
            }
            // Mitre planes at a and b: a bend into a level leg before, out of one after; square otherwise.
            Vector3 in = i > 1 && Math.abs(path.get(i - 2).z - a.z) < .01f ? new Vector3(a).sub(path.get(i - 2)).nor() : d;
            Vector3 out = i + 1 < path.size() && Math.abs(path.get(i + 1).z - b.z) < .01f ? new Vector3(path.get(i + 1)).sub(b).nor() : d;
            Vector3 aL = beside(a, in, d, h, 0), aR = beside(a, in, d, -h, 0), bL = beside(b, d, out, h, 0), bR = beside(b, d, out, -h, 0);
            Vector3 up = new Vector3(0, 0, 1), leftN = new Vector3(-d.y, d.x, 0);
            for (int s = 0; s < pieces2; s++) {
                // A whole leg (#farRuns) spans the pipe's whole strip: its mean colour at that size.
                float t0 = (float) s / pieces2, t1 = (float) (s + 1) / pieces2, v0 = top[11],
                      v1 = whole ? far[11] : top[11] + vPer * length / pieces2;
                Vector3 l0 = new Vector3(aL).lerp(bL, t0), l1 = new Vector3(aL).lerp(bL, t1), r0 = new Vector3(aR).lerp(bR, t0), r1 = new Vector3(aR).lerp(bR, t1);
                mesh.mesh.polygon(material, List.of(vertex(template, new Vector3(r0).add(0, 0, h), up, right[10], v0),
                      vertex(template, new Vector3(r1).add(0, 0, h), up, right[10], v1),
                      vertex(template, new Vector3(l1).add(0, 0, h), up, left[10], v1),
                      vertex(template, new Vector3(l0).add(0, 0, h), up, left[10], v0)));
                float lowL = 2 * left[10] - top[10], lowR = 2 * right[10] - top[10];     // the strip's lower sides
                mesh.mesh.polygon(material, List.of(vertex(template, new Vector3(l0).add(0, 0, -h), leftN, lowL, v0),
                      vertex(template, new Vector3(l0).add(0, 0, h), leftN, left[10], v0),
                      vertex(template, new Vector3(l1).add(0, 0, h), leftN, left[10], v1),
                      vertex(template, new Vector3(l1).add(0, 0, -h), leftN, lowL, v1)));
                Vector3 rightN = new Vector3(leftN).scl(-1);
                mesh.mesh.polygon(material, List.of(vertex(template, new Vector3(r0).add(0, 0, -h), rightN, lowR, v0),
                      vertex(template, new Vector3(r1).add(0, 0, -h), rightN, lowR, v1),
                      vertex(template, new Vector3(r1).add(0, 0, h), rightN, right[10], v1),
                      vertex(template, new Vector3(r0).add(0, 0, h), rightN, right[10], v0)));
            }
        }
    }

    private static float[] vertex(float[] template, Vector3 p, Vector3 n, float u, float v) {
        float[] out = template.clone();
        Vector3 unit = new Vector3(n).nor();
        out[0] = p.x; out[1] = p.y; out[2] = p.z; out[3] = unit.x; out[4] = unit.y; out[5] = unit.z; out[10] = u; out[11] = v;
        return out;
    }

    static List<Vector3> triangles(Layout layout) { return points(model(layout)); }

    /** The near machines' triangles alone (#machines: no routing), as #triangles gives them. */
    static List<Vector3> machineTriangles(Layout layout) {
        Drawn drawn = machines(layout, 0);
        var positions = drawn.mesh.opaquePositions();
        var level = kit.get().getFirst();
        for (Piece piece : drawn.pieces) {
            drawn.mesh.piece(level, GeneratedKit.pieceId(level, piece.name()), piece.frame(), 0, positions);
        }
        var points = new ArrayList<Vector3>(positions.values().stream().mapToInt(List::size).sum());
        positions.values().forEach(points::addAll);
        return points;
    }

    private static List<Vector3> points(RigidGlb.Data data) {
        List<Vector3> points = new ArrayList<>();
        for (var mesh : data.meshes) {
            for (int i = 0; i < mesh.vertices.length; i += RigidGlb.STRIDE) {
                points.add(new Vector3(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2]));
            }
        }
        return points;
    }
}
