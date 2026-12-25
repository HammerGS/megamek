/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.common.board;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import megamek.common.Hex;
import megamek.common.units.Terrains;

/**
 * The fitted concrete outline: where pavement meets water, other ground or another level, its edges become straight
 * sides and square or mitred corners instead of hex steps. The 3D board's {@code BoardConcrete} (terrain, water,
 * artwork and picking in every view) and the legacy board conversion read this one fit. Plain Java over one {@link Cell}
 * per hex, in board units (a hex {@link HexTile#MODEL_WIDTH} by {@link HexTile#HEIGHT} at scale 1). Immutable once
 * built.
 */
public final class ConcreteFit {
    /** How far a separated side stays from a hex's centre, at scale 1: past the gap each side of it draws, and a little more. */
    private static final float SEPARATED_MARGIN = 10;

    /**
     * What the fit reads of one hex. {@code fixed}: the hex keeps its outline (a structure, ground drawn without the
     * fitted relief, or a pin); {@code wayExits}: its road and ground-rail sides; {@code ramps}: the sides whose road
     * edge changes level (the 3D board's road ramps); {@code separated}: the sides parted from the pavement beside them
     * ({@link HexAppearance#separated}).
     */
    public record Cell(Coords coords, int level, boolean concrete, boolean liquid, boolean molten, boolean frozen,
          boolean ultraSublevel, boolean fixed, int wayExits, int ramps, int separated) { }

    /** A move on the board plane: how far a lattice corner moved, or how far an object must move ({@link #clearance}). */
    public record Shift(float x, float y, boolean retaining) {
        public Shift(float x, float y) { this(x, y, false); }
        public static final Shift ZERO = new Shift(0, 0);
    }

    /** A point on the board plane (x east, y north). */
    public record Point(float x, float y) {
        Point add(Point o) { return new Point(x + o.x, y + o.y); }

        Point sub(Point o) { return new Point(x - o.x, y - o.y); }

        Point scl(float s) { return new Point(x * s, y * s); }

        float dot(Point o) { return x * o.x + y * o.y; }

        float len2() { return x * x + y * y; }

        float dst2(Point o) {
            float a = o.x - x, b = o.y - y;
            return a * a + b * b;
        }

        float dst(Point o) { return (float) Math.sqrt(dst2(o)); }

        Point nor() {
            float len2 = len2();
            if (len2 == 0f || len2 == 1f) { return this; }
            return scl(1f / (float) Math.sqrt(len2));
        }

        Point lerp(Point target, float alpha) {
            return new Point(x + alpha * (target.x - x), y + alpha * (target.y - y));
        }
    }

    /**
     * The carriageways a straightened wall keeps off: how far a point on the board plane lies inside one's reserved
     * ground (its course with its shoulder), zero or less outside; and the farthest a wall moves outward,
     * as one straight line, to keep off it ({@link #clearWays}).
     */
    public interface Ways {
        float depth(float x, float y);

        float shift();
    }

    private final int width, height;
    private final List<Cell> cells;
    private final float scale, hexWidth, hexHeight;
    /** The farthest a fitted corner moves: one side of the hex, the lattice's longest (its slanted sides). */
    private final float maxMove;
    private final boolean everywhere;
    /** Null for material boundaries; otherwise the higher owner of a dry concrete level boundary. */
    private final Integer plateau;
    /** Prior accepted plateaus, read only while this temporary level fit is constructed. */
    private final ConcreteFit previous;
    /** While a run of separated sides is fitted, each cell's hand of it by board index: 1 owns the run, -1 lies outside, 0 neither. */
    private final int[] hands;
    /** Hexes that keep their outline because a placed object pins them. */
    private final Set<Coords> pinned;
    /** The footprints of the structures standing on the pavement (walkway and margin included), by hex (#straighten). */
    private final Map<Coords, List<Point>> standing;
    /** Lattice corners ({@link #cornerKey}) that keep their place: where the fit would put them, something stands in the way. */
    private final Set<Long> held;
    /** The carriageways straightened quays keep off; null where none are given ({@link #clearWays}). */
    private final Ways ways;
    /** The largest turn, in degrees, at a quay corner that #straighten takes out: a bend larger than this stays. */
    private static final float RUN_ON = 35;
    /** Moved lattice corners by {@link #slot}; null where a corner keeps its place. */
    private final Shift[] shifts;
    /** The fitted outline (x0, y0 ... x5, y5) of every hex a moved corner touches, by board index; null elsewhere. */
    private final float[][] footprints;

    /**
     * Fits a board {@code width} by {@code height} hexes ({@code cells} in board order, x * height + y, read as given and
     * never changed) at hex {@code scale}. {@code everywhere}: pavement is fitted against every other ground too, not
     * only against water. {@code pinned} hexes keep their outline.
     */
    public ConcreteFit(int width, int height, List<Cell> cells, float scale, boolean everywhere, Set<Coords> pinned) {
        this(width, height, cells, scale, everywhere, pinned, Map.of(), Set.of());
    }

    /**
     * As above, with the {@code standing} structures' footprints by hex, which no straightened quay cuts, and the
     * lattice corners that keep their place ({@code held}, {@link #cornerKey}).
     */
    public ConcreteFit(int width, int height, List<Cell> cells, float scale, boolean everywhere, Set<Coords> pinned,
          Map<Coords, List<Point>> standing, Set<Long> held) {
        this(width, height, cells, scale, everywhere, pinned, standing, held, null);
    }

    /** As above, with the carriageways a straightened quay keeps off ({@code ways}, {@link #clearWays}). */
    public ConcreteFit(int width, int height, List<Cell> cells, float scale, boolean everywhere, Set<Coords> pinned,
          Map<Coords, List<Point>> standing, Set<Long> held, Ways ways) {
        this(width, height, cells, scale, everywhere, pinned, null, null, null, standing, held, ways);
    }

    /** The key of corner k of a hex's outline: the lattice corner its three hexes share ({@link #shift}). */
    public long cornerKey(Coords coords, int k) { return key(original(coords, k)); }

    private ConcreteFit(int width, int height, List<Cell> cells, float scale, boolean everywhere,
          Set<Coords> pinned, Integer plateau, ConcreteFit previous) {
        this(width, height, cells, scale, everywhere, pinned, plateau, previous, null);
    }

    private ConcreteFit(int width, int height, List<Cell> cells, float scale, boolean everywhere,
          Set<Coords> pinned, Integer plateau, ConcreteFit previous, int[] hands) {
        this(width, height, cells, scale, everywhere, pinned, plateau, previous, hands,
              previous != null ? previous.standing : Map.of(), previous != null ? previous.held : Set.of(),
              previous != null ? previous.ways : null);
    }

    private ConcreteFit(int width, int height, List<Cell> cells, float scale, boolean everywhere, Set<Coords> pinned,
          Integer plateau, ConcreteFit previous, int[] hands, Map<Coords, List<Point>> standing, Set<Long> held,
          Ways ways) {
        this.standing = Map.copyOf(standing);
        this.held = Set.copyOf(held);
        this.ways = ways;
        this.hands = hands;
        this.width = width;
        this.height = height;
        this.cells = cells;
        this.scale = scale;
        hexWidth = HexTile.MODEL_WIDTH * scale;
        hexHeight = HexTile.HEIGHT * scale;
        maxMove = Math.max(hexWidth / 2, (float) Math.hypot(hexWidth / 4, hexHeight / 2));
        this.everywhere = everywhere;
        this.plateau = plateau;
        this.previous = previous;
        this.pinned = Set.copyOf(pinned);
        shifts = new Shift[(3 * width + 2) * (2 * height + 2)];
        footprints = new float[width * height][];
        fit();
        if (plateau == null && everywhere) {
            fitLevels();
            terraces();
            fitSeparated();
        }
    }

    /** Reuse the same contour fitter for each plateau, with one owner for every height boundary. */
    private Cell at(int x, int y) {
        int i = index(x, y);
        return i < 0 ? null : cells.get(i);
    }

    private static boolean concrete(Cell tile) { return tile != null && paved(tile); }

    private void terraces() {
        Set<Coords> fitted = new HashSet<>();
        for (Cell cell : cells) {
            if (!paved(cell)) { continue; }
            int left = cell.coords().getX(), top = cell.coords().getY();
            if (concrete(at(left - 1, top)) || concrete(at(left, top - 1))) { continue; }
            int right = left, bottom = top;
            while (concrete(at(right + 1, top))) { right++; }
            while (concrete(at(left, bottom + 1))) { bottom++; }
            if (left == 0 || right == width - 1 || top == 0 && bottom == height - 1 || right <= left || bottom <= top || !terrace(left, top, right, bottom)) { continue; }
            for (int x = left - 1; x <= right + 1; x++) {
                for (int y = top - 1; y <= bottom + 1; y++) {
                    Cell near = at(x, y);
                    if (near != null) { fitted.add(near.coords()); }
                }
            }
            for (int x = left; x <= right; x++) {
                for (int y = top; y <= bottom; y++) {
                    Cell t = at(x,y);
                    Coords c = t.coords();
                    for (int k = 0; k < 6; k++) {
                        boolean west = x == left && k >= 2 && k <= 4;
                        boolean east = x == right && (k <= 1 || k == 5);
                        boolean north = (k == 1 || k == 2) && (y == top || t.level() != at(x, y-1).level());
                        boolean south = (k == 4 || k == 5) && (y == bottom || t.level() != at(x, y+1).level());
                        if (!west && !east && !north && !south) {continue;}
                        if (cell(c.translated(HexTile.edgeDirection(k))) == null
                              || cell(c.translated(HexTile.edgeDirection((k + 5) % 6))) == null) { continue; }
                        Point p = original(c,k);
                        float dx = west || east ? center(c).x() + (west ? -1 : 1) * .375f * hexWidth - p.x() : 0;
                        if (west || east) {
                            if (top == 0) { dx += (west == ((x&1)==0) ? -1 : 1) * hexWidth / 8; }
                            else if (bottom == height-1) { dx -= (west == ((x&1)==0) ? -1 : 1) * hexWidth / 8; }
                        }
                        float dy = north || south ? ((x&1) == 1 ? .25f : -.25f) * hexHeight : 0;
                        if ((east && k == 0 || west && k == 3)) {
                            int q = (x&1)==1 ? 1 : -1;
                            int side=x+(east?1:-1);
                            if (y+q >= top && y+q<=bottom && at(x,y+q).level()!=t.level()
                                  && (at(side,y).level()-at(side,y+q).level()) * Integer.signum(t.level()-at(x,y+q).level())>=3 && at(x,y+q).level() - t.level()>=3) {
                                dy -= q*.1875f*hexHeight;
                            }
                        }
                        shifts[slot(key(p))] = new Shift(dx,dy, west || east || north && y == top || south && y == bottom);
                    }
                }
            }
        }
        footprints(fitted);
    }

    private boolean terrace(int left, int top, int right, int bottom) {
        boolean stepped = false;
        for (int row = top + 1; row <= bottom; row++) {
            stepped |= at(left, top).level() != at(left, row).level();
        }
        if (!stepped) { return false; }
        for (int x=left-1;x<=right+1;x++) {
            for (int y=top-1;y<=bottom+1;y++) {
                Cell t=at(x,y);
                if (t==null) { continue; }
                boolean inside=x>=left && x<=right && y>=top && y<=bottom;
                if (inside && !held.isEmpty()) {
                    for (int k = 0; k < 6; k++) {
                        if (held.contains(cornerKey(t.coords(), k))) { return false; }
                    }
                }
                if (inside!=paved(t) || t.liquid() || t.molten() || t.frozen() || t.ultraSublevel()
                      || fixedFootprint(t) || t.separated()!=0 || t.ramps()!=0 || t.wayExits()!=0
                      || standing.containsKey(t.coords()) || inside && t.level()!=at(left,y).level()) {return false;}
            }
        }
        return true;
    }

    private void fitLevels() {
        Set<Integer> elevations = new TreeSet<>();
        for (Cell tile : cells) {
            if (tile.concrete() && !tile.liquid()) { elevations.add(tile.level()); }
        }
        if (elevations.size() < 2) { return; }
        // The lowest concrete level cannot own a boundary against another concrete level.
        elevations.remove(elevations.iterator().next());
        // A material or water outline has priority; three-level corners are pinned below, so the remaining
        // level runs cannot compete for a lattice corner.
        Set<Coords> fitted = new HashSet<>();
        for (int elevation : elevations) {
            adopt(new ConcreteFit(width, height, cells, scale, everywhere, pinned, elevation, this), fitted);
        }
        footprints(fitted);
    }

    /** Takes the corners of a later pass that no earlier one moved, and those a separated side's end slid on. */
    private void adopt(ConcreteFit next, Set<Coords> fitted) {
        for (int i = 0; i < shifts.length; i++) {
            if ((shifts[i] == null || next.hands != null) && next.shifts[i] != null) { shifts[i] = next.shifts[i]; }
        }
        for (Cell tile : cells) { if (next.footprint(tile.coords()) != null) { fitted.add(tile.coords()); } }
    }

    /**
     * Each run of separated sides between pavement at one level is fitted as any concrete edge is, by the same contour
     * fitter, whether it parts the pavement in two or stops inside it: one hand of the run owns it and the other lies
     * outside. Where three separated sides meet, the two running on nearly straight are one run and the third branches off
     * it ({@link #branch}). A hex on both hands of its run keeps its edges, and a board with no separated side never comes
     * here.
     */
    private void fitSeparated() {
        if (cells.stream().noneMatch(tile -> tile.separated() != 0)) { return; }
        List<Cut> cuts = new ArrayList<>();
        Map<Long, List<Cut>> ends = new HashMap<>();
        for (Cell tile : cells) {
            for (int e = 0; e < 6 && paved(tile); e++) {
                int d = HexTile.edgeDirection(e);
                Cell next = cell(tile.coords().translated(d));
                // Every side once, from the hex to its north, north-east or south-east.
                if (d > 2 || next == null || !paved(next) || next.level() != tile.level() || !apart(tile, next, d)) { continue; }
                Cut cut = new Cut(tile, next, key(original(tile.coords(), e)), key(original(tile.coords(), (e + 1) % 6)));
                cuts.add(cut);
                ends.computeIfAbsent(cut.from, ignored -> new ArrayList<>()).add(cut);
                ends.computeIfAbsent(cut.to, ignored -> new ArrayList<>()).add(cut);
            }
        }
        Map<Long, Cut> branches = new HashMap<>();
        ends.forEach((corner, there) -> {
            Cut branch = there.size() == 3 ? branch(corner, there, ends) : null;
            if (branch != null) { branches.put(corner, branch); }
        });
        Set<Cut> seen = new HashSet<>();
        Set<Coords> fitted = new HashSet<>();
        for (Cut cut : cuts) { fitRun(cut, ends, branches, seen, fitted); }
        // An end sliding along the outline also moves the ground hex beside it.
        for (Cell tile : cells) { if (footprint(tile.coords()) != null) { fitted.add(tile.coords()); } }
        footprints(fitted);
    }

    /** Fits the run holding {@code first}, after the runs it branches off: its end meets their fitted lines. */
    private void fitRun(Cut first, Map<Long, List<Cut>> ends, Map<Long, Cut> branches, Set<Cut> seen, Set<Coords> fitted) {
        if (!seen.add(first)) { return; }
        int[] hands = new int[cells.size()];
        hands[index(first.a)] = 1;
        hands[index(first.b)] = -1;
        boolean twoHanded = true;
        List<Cut> open = new ArrayList<>(List.of(first)), met = new ArrayList<>();
        while (!open.isEmpty()) {
            Cut cut = open.removeLast();
            for (long end : new long[] { cut.from, cut.to }) {
                if (branches.get(end) == cut) { met.add(ends.get(end).get(ends.get(end).get(0) == cut ? 1 : 0)); }
                Cut next = onward(cut, end, ends, branches);
                if (next == null || !seen.add(next)) { continue; }
                // Two sides meeting at a corner share one hex; the other hex lies across the run from it.
                boolean shareA = next.a == cut.a || next.a == cut.b;
                Cell shared = shareA ? next.a : next.b, across = shareA ? next.b : next.a;
                twoHanded &= hands[index(across)] != hands[index(shared)];
                hands[index(across)] = -hands[index(shared)];
                open.add(next);
            }
        }
        for (Cut cut : met) { fitRun(cut, ends, branches, seen, fitted); }
        if (twoHanded) { adopt(new ConcreteFit(width, height, cells, scale, everywhere, pinned, first.a.level(), this, hands), fitted); }
    }

    /** The side that carries a run on from {@code cut} past its corner {@code end}; null where the run ends there. */
    private static Cut onward(Cut cut, long end, Map<Long, List<Cut>> ends, Map<Long, Cut> branches) {
        Cut branch = branches.get(end);
        if (branch == cut) { return null; }
        List<Cut> there = new ArrayList<>(ends.get(end));
        there.remove(cut);
        there.remove(branch);
        return there.size() == 1 ? there.getFirst() : null;
    }

    /** Where the sides from {@code start} along {@code cut} reach their far end, or three sides meeting. */
    private Point reach(Cut cut, long start, Map<Long, List<Cut>> ends) {
        long at = cut.from == start ? cut.to : cut.from;
        Set<Cut> walked = new HashSet<>(Set.of(cut));
        for (Cut next = onward(cut, at, ends, Map.of()); next != null && walked.add(next); next = onward(next, at, ends, Map.of())) {
            at = next.from == at ? next.to : next.from;
        }
        return lattice(at);
    }

    /**
     * Which of the three separated sides meeting at {@code corner} branches off: the one leaving the other two nearest a
     * straight line, judged by where they lead, when they lie over about 140 degrees apart. Null when no two do: a Y.
     */
    private Cut branch(long corner, List<Cut> there, Map<Long, List<Cut>> ends) {
        Cut branch = null;
        float straightest = -.75f;
        Point at = lattice(corner);
        for (int i = 0; i < 3; i++) {
            float cosine = reach(there.get((i + 1) % 3), corner, ends).sub(at).nor().dot(reach(there.get((i + 2) % 3), corner, ends).sub(at).nor());
            if (cosine < straightest) {
                straightest = cosine;
                branch = there.get(i);
            }
        }
        return branch;
    }

    /** Which of a hex's corners (0..5) the {@code corner} is. */
    private int cornerOf(Cell tile, Corner corner) {
        int k = 0;
        while (original(tile.coords(), k).dst2(corner.original) > .001f) { k++; }
        return k;
    }

    /**
     * The straight stretch of the outline a separated side ends on, as its two ends beside {@code corner}; null where the
     * side ends anywhere else. The ground beyond it is one hex, and the run's two hands each have an edge along it.
     */
    private Point[] outlineAt(Corner corner) {
        List<Point> ends = new ArrayList<>(2);
        for (Cell tile : corner.tiles) {
            int k = cornerOf(tile, corner);
            for (int e : new int[] { k, (k + 5) % 6 }) {
                Cell across = cell(tile.coords().translated(HexTile.edgeDirection(e)));
                if (across != null && !across.concrete() && !across.liquid()) {
                    ends.add(previous.corner(tile.coords(), e == k ? (k + 1) % 6 : (k + 5) % 6));
                }
            }
        }
        if (ends.size() != 2) { return null; }
        Point a = ends.get(0), along = ends.get(1).sub(a).nor(), to = corner.point.sub(a);
        return Math.abs(along.x * to.y - along.y * to.x) < .01f * scale ? new Point[] { a, ends.get(1) } : null;
    }

    /** The third hex at {@code corner}, beside the two of a run's open end there; null off the board. */
    private Cell third(Corner corner) {
        Cell tile = corner.tiles.iterator().next();
        int k = cornerOf(tile, corner);
        for (int e : new int[] { k, (k + 5) % 6 }) {
            Cell across = cell(tile.coords().translated(HexTile.edgeDirection(e)));
            if (across == null || !corner.tiles.contains(across)) { return across; }
        }
        return null;
    }

    /**
     * Where a run's end goes for its fitted {@code line}: onto the line if it stops inside the pavement, where the line meets
     * the outline the end lies on, within it; else where it was.
     */
    private static Point slid(Corner corner, Line line, Point point) {
        if (corner.free) { return line.project(point); }
        if (corner.outline == null) { return point; }
        Point a = corner.outline[0], along = corner.outline[1].sub(a), unit = along.nor();
        Point joint = new Line(-unit.y, unit.x, -unit.y * a.x + unit.x * a.y).intersection(line);
        if (joint == null) { return point; }
        float t = joint.sub(a).dot(along) / along.len2();
        return t > .15f && t < .85f ? joint : point;
    }

    private static boolean paved(Cell tile) { return tile.concrete() && !tile.liquid(); }

    /** Whether the author parted {@code tile} from the hex across its side in direction {@code d}, from either hex. */
    private static boolean apart(Cell tile, Cell across, int d) {
        return ((tile.separated() >> d | across.separated() >> (d + 3) % 6) & 1) != 0;
    }

    private int hand(Cell tile) { return hands[index(tile)]; }

    /**
     * The cells of a board as the 3D board captures its hexes, from the hexes alone (what the legacy conversion can read
     * without the views): a structure (building, fuel tank, industrial, bridge) fixes its hex; ground drawn without the
     * fitted relief, bridges' road approaches and the Edges of a hex (a legacy board has none) are not seen.
     */
    public static List<Cell> cells(Board board) {
        int width = board.getWidth(), height = board.getHeight();
        int[] ways = new int[width * height];
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                Hex hex = board.getHex(x, y);
                ways[x * height + y] = (hex.containsTerrain(Terrains.ROAD) ? hex.getTerrain(Terrains.ROAD).getExits() & 63 : 0)
                      | RailRoute.groundSides(hex);
            }
        }
        List<Cell> result = new ArrayList<>(width * height);
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                Coords at = new Coords(x, y);
                Hex hex = board.getHex(x, y);
                boolean liquid = HexTile.liquid(hex), ultra = hex.containsTerrain(Terrains.ULTRA_SUBLEVEL);
                int ramps = 0;
                for (int d = 0; d < 6 && !liquid && !ultra; d++) {
                    Coords next = at.translated(d);
                    if (!board.contains(next)) { continue; }
                    Hex other = board.getHex(next);
                    int levels = Math.abs(hex.getLevel() - other.getLevel());
                    if (levels == 0 || HexTile.liquid(other) || other.containsTerrain(Terrains.ULTRA_SUBLEVEL)) { continue; }
                    boolean exit = (ways[x * height + y] & 1 << d) != 0;
                    boolean continuation = (ways[next.getX() * height + next.getY()] & 1 << (d + 3) % 6) != 0;
                    if (HexTile.roadApproach(exit, continuation, levels)) { ramps |= 1 << d; }
                }
                boolean fixed = hex.containsAnyTerrainOf(Terrains.BUILDING, Terrains.FUEL_TANK, Terrains.INDUSTRIAL, Terrains.BRIDGE);
                result.add(new Cell(at, hex.getLevel(), HexTile.concrete(hex), liquid, hex.terrainLevel(Terrains.MAGMA) == 2,
                      hex.containsTerrain(Terrains.ICE), ultra, fixed, ways[x * height + y], ramps,
                      HexAppearance.separated(hex.getAppearance(), "pavement")));
            }
        }
        return result;
    }

    /** The hexes that keep their outline because a placed object pins them. */
    public Set<Coords> pinned() { return pinned; }

    /** The shift of the lattice corner {@code ((long) column << 32) ^ (row & 0xffffffffL)}. */
    public Shift shift(long corner) {
        int slot = slot(corner);
        Shift shift = slot < 0 ? null : shifts[slot];
        return shift == null ? Shift.ZERO : shift;
    }

    /** The shift of a hex's corner k (0..5). */
    public Shift shift(Coords coords, int k) { return shift(key(original(coords, k))); }

    /** Corner k (0..5) of a hex as fitted. */
    public Point corner(Coords coords, int k) {
        Point point = original(coords, k);
        Shift delta = shift(key(point));
        return new Point(point.x + delta.x(), point.y + delta.y());
    }

    public List<Shift> corners(Coords coords) {
        List<Shift> result = new ArrayList<>(6);
        for (int k = 0; k < 6; k++) { result.add(shift(coords, k)); }
        return List.copyOf(result);
    }

    public boolean sameCorners(ConcreteFit other, Coords coords) {
        if (other == null) { return false; }
        for (int k = 0; k < 6; k++) {
            long key = key(original(coords, k));
            if (!shift(key).equals(other.shift(key))) { return false; }
        }
        return true;
    }

    /** The fitted outline (x0, y0 ... x5, y5) of a hex a moved corner touches; null where the hex keeps its outline. */
    public float[] footprint(Coords coords) {
        int index = index(coords.getX(), coords.getY());
        return index < 0 ? null : footprints[index];
    }

    private int index(Cell tile) { return index(tile.coords().getX(), tile.coords().getY()); }

    /** The unmoved place of a lattice corner by its {@link #key}. */
    private Point lattice(long corner) {
        return new Point((int) (corner >> 32) * hexWidth / 4, (int) corner * hexHeight / 2);
    }

    private int index(int x, int y) {
        return x < 0 || y < 0 || x >= width || y >= height ? -1 : x * height + y;
    }

    private Cell cell(Coords coords) {
        int index = index(coords.getX(), coords.getY());
        return index < 0 ? null : cells.get(index);
    }

    private int slot(long corner) {
        int column = (int) (corner >> 32), row = -(int) corner;
        return column < 0 || row < 0 || column >= 3 * width + 2 || row >= 2 * height + 2 ? -1 : column * (2 * height + 2) + row;
    }

    private long key(Point p) {
        return ((long) Math.round(p.x / (hexWidth / 4)) << 32) ^ (Math.round(p.y / (hexHeight / 2)) & 0xffffffffL);
    }

    private Point original(Coords coords, int k) {
        return new Point(HexTile.cornerX(coords, k, hexWidth), HexTile.cornerY(coords, k, hexHeight));
    }

    private Point center(Coords coords) {
        return new Point(HexTile.centerX(coords, hexWidth), HexTile.centerY(coords, hexHeight));
    }

    /** Construction-only vertices. Each is the same lattice corner seen by its three adjoining hexes. */
    private static final class Corner {
        final Point original;
        Point point;
        final Set<Cell> tiles = new HashSet<>();
        Corner previous, next;
        Line rail;
        /** The straight stretch of the outline a separated side's end may slide along; null elsewhere. */
        Point[] outline;
        /** A run of separated sides stops here inside the pavement: this end follows the fitted line. */
        boolean free;
        /** A run of separated sides meets others here: it is a branch, the straight line from here to its far end. */
        boolean meets;
        boolean pinned, dock, border;
        /** A fitted terrace side already meets its step. Keep its straight runs through the smoothing pass. */
        boolean terrace;

        Corner(Point point) {
            original = point;
            this.point = point;
        }
    }

    /** A separated side between two hexes, and its two lattice corners. */
    private record Cut(Cell a, Cell b, long from, long to) { }

    private void fit() {
        Map<Long, Corner> corners = new TreeMap<>();
        for (Cell land : cells) {
            if (land.liquid() || !land.concrete() || plateau != null && land.level() != plateau
                  || hands != null && hand(land) != 1) { continue; }
            for (int e = 0; e < 6; e++) {
                Cell water = cell(land.coords().translated(HexTile.edgeDirection(e)));
                // A graded opening owns its road plane, not a vertical plateau wall to straighten.
                if (plateau != null && (land.ramps() & 1 << HexTile.edgeDirection(e)) != 0) { continue; }
                if (plateau != null && (water == null || !water.concrete() || water.liquid()
                      || (hands != null ? water.level() != land.level() || !apart(land, water, HexTile.edgeDirection(e))
                            : water.level() >= land.level()))) { continue; }
                if (!outside(water) || water.liquid() && water.level() > land.level()) { continue; }
                Corner a = coastCorner(corners, land.coords(), e);
                Corner b = coastCorner(corners, land.coords(), (e + 1) % 6);
                a.next = b;
                b.previous = a;
                a.rail = dockRail(land, dockLinks(land, water), a.point, b.point);
                a.tiles.add(land);
                a.tiles.add(water);
                b.tiles.add(land);
                b.tiles.add(water);
            }
        }
        for (Corner corner : corners.values()) {
            Integer outsideLevel = null;
            Cell lower = null, upper = null, ground = null;
            corner.border &= corner.tiles.size() == 2 && (corner.previous == null) != (corner.next == null);
            corner.pinned = !corner.border && (corner.tiles.size() != 3 || corner.previous == null || corner.next == null);
            for (Cell tile : corner.tiles) {
                corner.pinned |= fixedBoundary(corner, tile);
                if (outside(tile)) {
                    if (tile.liquid() || plateau != null) {
                        corner.pinned |= tile.frozen() || outsideLevel != null && outsideLevel != tile.level();
                        outsideLevel = tile.level();
                    } else { ground = tile; }
                } else {
                    if (lower == null) { lower = tile; }
                    else if (tile.level() > lower.level()) { upper = tile; }
                    else if (tile.level() < lower.level()) {
                        upper = lower;
                        lower = tile;
                    }
                    corner.pinned |= dockLinks(tile, null) == 0;
                }
            }
            if (previous != null) {
                // Keep the actual junction with an earlier outline. The other corners of a waterfront hex can
                // still follow a straight retaining wall inland. clearFootprints checks the combined outline.
                Shift moved = previous.shift(key(corner.original));
                if (!moved.equals(Shift.ZERO)) {
                    corner.point = corner.original.add(new Point(moved.x(), moved.y()));
                    corner.pinned = true;
                }
                // A fixed hex keeps its corners, so an end beside one moves nowhere.
                if (hands != null && (corner.previous == null || corner.next == null)
                      && corner.tiles.stream().noneMatch(tile -> fixedBoundary(corner, tile))) {
                    corner.outline = outlineAt(corner);
                    Cell third = third(corner);
                    if (third != null && paved(third) && third.level() == plateau) {
                        corner.meets = corner.tiles.stream().anyMatch(tile -> apart(tile, third, tile.coords().direction(third.coords())));
                        // The third hex's corner moves with a free end, so it counts among the hexes the end moves.
                        if (!corner.meets && moved.equals(Shift.ZERO) && !fixedBoundary(corner, third)) {
                            corner.free = true;
                            corner.tiles.add(third);
                        }
                    }
                }
            }
            if (upper != null) {
                if (ground != null && upper.level() == lower.level() + 1 && lower.level() == ground.level()) {
                    fitTerraceEnd(corners, corner, upper, lower, ground);
                }
                corner.pinned = true;
            }
        }
        // A step can also determine the sides of its neighbours. Intersect the rails once all steps are fitted.
        for (Corner corner : corners.values()) {
            if (!corner.pinned) {
                Line before = corner.previous == null ? null : corner.previous.rail, after = corner.rail;
                corner.dock = before != null || after != null;
                if (before != null && after != null && !before.same(after, scale)) {
                    Point joint = before.intersection(after);
                    if (joint != null) { corner.point = joint; corner.pinned = true; }
                } else if (corner.dock) {
                    corner.point = (before != null ? before : after).project(corner.point);
                }
            }
        }
        simplify(corners, null);
        Set<Corner> continued = continueSides(corners.values());
        if (!continued.isEmpty()) { simplify(corners, continued); }
        if (plateau == null && hands == null) {
            straighten(corners);
            fitRoadsides(corners.values());
            clearWays(corners);
        }
        Set<Coords> fitted = new HashSet<>();
        corners.forEach((key, corner) -> {
            Point point = corner.border ? onBoardEdge(corner) : corner.point;
            float dx = point.x - corner.original.x, dy = point.y - corner.original.y;
            // A held corner goes back on its hex; the run it lies on stays as fitted.
            if (Math.hypot(dx, dy) > .001f && !held.contains(key(corner.original))) {
                shifts[slot(key)] = new Shift(dx, dy);
                corner.tiles.forEach(tile -> fitted.add(tile.coords()));
            }
        });
        // Surface blending asks for this polygon repeatedly per vertex: derive it once from the same corner shifts.
        footprints(fitted);
    }

    /**
     * Where the side fitted through a run's end on the board's edge meets that edge. Only two of the corner's three hexes
     * lie on the board, so the board's outline turns inward there: each one's edge on the outline, carried on past the
     * corner, runs into the other hex. The end slides along one of those onto the fitted side, so the side runs straight
     * on to the edge, the hex it moves into loses the sliver beyond, and no hex reaches past the board's outline. The
     * corner keeps its place where the side meets neither within {@link #maxMove}, where its last edge would not clear
     * the hexes' centres, and where the side is not between dry ground at one level (water, a step, a level wall or a
     * separated side), whose board cut stands on the hex corner.
     */
    private Point onBoardEdge(Corner corner) {
        Corner inland = corner.next != null ? corner.next : corner.previous;
        if (plateau != null || hands != null || inland == null || corner.point.dst(corner.original) < .001f * scale
              || corner.tiles.stream().anyMatch(Cell::liquid)
              || corner.tiles.stream().mapToInt(Cell::level).distinct().count() > 1) {
            return corner.original;
        }
        Point along = corner.point.sub(inland.point);
        if (along.len2() < 1e-6f * scale * scale) { return corner.original; }
        along = along.nor();
        Line side = new Line(-along.y, along.x, -along.y * inland.point.x + along.x * inland.point.y);
        Point best = corner.original;
        float nearest = maxMove;
        for (Cell tile : corner.tiles) {
            int k = cornerOf(tile, corner);
            for (int e : new int[] { k, (k + 5) % 6 }) {
                if (cell(tile.coords().translated(HexTile.edgeDirection(e))) != null) { continue; }
                Point far = original(tile.coords(), e == k ? (k + 1) % 6 : (k + 5) % 6);
                Point out = corner.original.sub(far).nor();
                Point joint = new Line(-out.y, out.x, -out.y * far.x + out.x * far.y).intersection(side);
                if (joint == null) { continue; }
                float distance = joint.sub(corner.original).dot(out);
                if (distance > .001f * scale && distance < nearest) {
                    best = joint;
                    nearest = distance;
                }
            }
        }
        if (best == corner.original) { return best; }
        boolean clear = corner.next == inland ? clearEdge(corner, best, inland.point) : clearEdge(inland, inland.point, best);
        return clear ? best : corner.original;
    }

    private void footprints(Set<Coords> fitted) {
        for (Coords coords : fitted) {
            float[] outline = new float[12];
            for (int k = 0; k < 6; k++) {
                Point point = corner(coords, k);
                outline[k * 2] = point.x;
                outline[k * 2 + 1] = point.y;
            }
            footprints[index(coords.getX(), coords.getY())] = outline;
        }
    }

    private void simplify(Map<Long, Corner> corners, Set<Corner> changed) {
        Set<Corner> visited = new HashSet<>();
        // Open chains first; otherwise starting midway would split a continuous quay at an arbitrary hex.
        for (Corner corner : corners.values()) {
            if (corner.previous == null) { simplifyChain(corner, visited, changed, corners); }
        }
        for (Corner corner : corners.values()) { simplifyChain(corner, visited, changed, corners); }
    }

    private Corner coastCorner(Map<Long, Corner> corners, Coords coords, int k) {
        Point point = original(coords, k);
        Corner corner = corners.computeIfAbsent(key(point), ignored -> new Corner(point));
        corner.border |= cell(coords.translated(HexTile.edgeDirection(k))) == null
              || cell(coords.translated(HexTile.edgeDirection((k + 5) % 6))) == null;
        return corner;
    }

    private static int nearest(List<Corner> chain, Point point, int first, int last) {
        int result = first;
        for (int i = first + 1; i <= last; i++) {
            if (point.dst2(chain.get(i).original) < point.dst2(chain.get(result).original)) { result = i; }
        }
        return result;
    }

    /** A broad patch can be one rectangle too. Try the three lattice axes and keep the least displaced safe fit. */
    private boolean fitRectangle(List<Corner> chain, Map<Long, Corner> corners) {
        if (chain.stream().anyMatch(corner -> corner.pinned && !corner.dock)) { return false; }
        float area = 0;
        Set<Cell> land = new HashSet<>();
        for (Corner corner : chain) {
            area += corner.point.x * corner.next.point.y - corner.point.y * corner.next.point.x;
            for (Cell tile : corner.tiles) { if (!outside(tile)) { land.add(tile); } }
        }
        // An inner hole has the reverse winding and must stay open.
        if (area <= 0 || land.size() < 6) { return false; }
        Point[] best = null;
        float bestError = Float.POSITIVE_INFINITY;
        for (float angle : new float[] { 0, (float) Math.atan2(hexHeight / 2, .75f * hexWidth),
              -(float) Math.atan2(hexHeight / 2, .75f * hexWidth) }) {
            float ux = (float) Math.cos(angle), uy = (float) Math.sin(angle), vx = -uy, vy = ux;
            float u0 = Float.POSITIVE_INFINITY, u1 = Float.NEGATIVE_INFINITY;
            float v0 = Float.POSITIVE_INFINITY, v1 = Float.NEGATIVE_INFINITY;
            for (Cell tile : land) {
                float x = HexTile.centerX(tile.coords(), hexWidth), y = HexTile.centerY(tile.coords(), hexHeight);
                u0 = Math.min(u0, ux * x + uy * y);
                u1 = Math.max(u1, ux * x + uy * y);
                v0 = Math.min(v0, vx * x + vy * y);
                v1 = Math.max(v1, vx * x + vy * y);
            }
            if (Math.min(u1 - u0, v1 - v0) < 54 * scale) { continue; }
            float margin = 16 * scale;
            Line[] sides = { new Line(ux, uy, u0 - margin), new Line(vx, vy, v0 - margin),
                  new Line(-ux, -uy, -u1 - margin), new Line(-vx, -vy, -v1 - margin) };
            Line[] edges = new Line[chain.size()];
            int[] starts = new int[4];
            for (int k = 0; k < 4; k++) {
                Point corner = sides[(k + 3) % 4].intersection(sides[k]);
                starts[k] = nearest(chain, corner, 0, chain.size() - 1);
            }
            boolean ordered = true;
            for (int k = 0; k < 4 && ordered; k++) {
                int end = starts[(k + 1) % 4];
                if (starts[k] == end) { ordered = false; break; }
                for (int i = starts[k]; i != end; i = (i + 1) % chain.size()) {
                    if (edges[i] != null) { ordered = false; break; }
                    edges[i] = sides[k];
                }
            }
            if (!ordered) { continue; }
            Point[] points = new Point[chain.size()];
            int turns = 0;
            float error = 0;
            boolean fits = true;
            for (int i = 0; i < chain.size(); i++) {
                Line previous = edges[(i + chain.size() - 1) % chain.size()], next = edges[i];
                if (previous != next) { turns++; }
                Point p = previous == next ? next.project(chain.get(i).original) : previous.intersection(next);
                if (p == null || p.dst(chain.get(i).original) > maxMove) { fits = false; break; }
                points[i] = p;
                error += p.dst2(chain.get(i).original);
            }
            if (!fits || turns != 4) { continue; }
            for (int i = 0; i < chain.size() && fits; i++) {
                fits = clearEdge(chain.get(i), points[i], points[(i + 1) % chain.size()]);
            }
            if (fits && plateau != null) { fits = clearFootprints(chain, 0, chain.size() - 1, points, corners); }
            if (fits && error < bestError) { best = points; bestError = error; }
        }
        if (best == null) { return false; }
        for (int i = 0; i < chain.size(); i++) { chain.get(i).point = best[i]; }
        return true;
    }

    private void simplifyChain(Corner start, Set<Corner> visited, Set<Corner> changed, Map<Long, Corner> corners) {
        if (visited.contains(start)) { return; }
        List<Corner> chain = new ArrayList<>();
        for (Corner at = start; at != null && visited.add(at); at = at.next) {
            chain.add(at);
        }
        if (chain.size() < 3 || changed != null && Collections.disjoint(chain, changed)) { return; }
        if (chain.getLast().next == start && fitRectangle(chain, corners)) { return; }
        if (chain.getLast().next == start) {
            int anchor = 0;
            Point center = new Point(0, 0);
            for (Corner corner : chain) { center = center.add(corner.point); }
            center = center.scl(1f / chain.size());
            for (int i = 0; i < chain.size(); i++) {
                if (chain.get(i).pinned) { anchor = i; break; }
                if (chain.get(i).point.dst2(center) > chain.get(anchor).point.dst2(center)) { anchor = i; }
            }
            List<Corner> ring = new ArrayList<>(chain.size() + 1);
            for (int i = 0; i <= chain.size(); i++) { ring.add(chain.get((anchor + i) % chain.size())); }
            chain = ring;
        }
        int first = 0;
        for (int i = 1; i < chain.size(); i++) {
            if (chain.get(i).pinned || i == chain.size() - 1) {
                fitLanding(chain, first, i, corners);
                first = i;
            }
        }
    }

    /** An inward unit normal and offset. Both sides of a dock come from one axis and one width. */
    private record Line(float nx, float ny, float offset) {
        float side(Point p) { return nx * p.x + ny * p.y - offset; }

        Point project(Point p) { return new Point(p.x - nx * side(p), p.y - ny * side(p)); }

        boolean same(Line other, float scale) {
            return Math.abs(nx - other.nx) + Math.abs(ny - other.ny) < .0001f
                  && Math.abs(offset - other.offset) < .001f * scale;
        }

        Point intersection(Line other) {
            float determinant = nx * other.ny - ny * other.nx;
            return Math.abs(determinant) < .001f ? null : new Point(
                  (offset * other.ny - ny * other.offset) / determinant,
                  (nx * other.offset - offset * other.nx) / determinant);
        }
    }

    private record Run(int first, int last, Line line, boolean rectangle) { }

    /** An established straight side can continue beyond its end across a paved junction. */
    private record Side(Line line, Point a, Point b) { }

    /** Prefer a longer established side across a short paved branch, then refit only the affected chains. */
    private Set<Corner> continueSides(Collection<Corner> corners) {
        Map<Coords, List<Side>> nearby = new HashMap<>();
        Map<Corner, Float> lengths = new HashMap<>();
        Set<Corner> visited = new HashSet<>();
        for (Corner corner : corners) {
            if (corner.next == null || visited.contains(corner)) { continue; }
            if (corner.point.dst2(corner.next.point) < .000001f * scale * scale) { visited.add(corner); continue; }
            Point along = corner.next.point.sub(corner.point).nor();
            Line line = new Line(-along.y, along.x, -along.y * corner.point.x + along.x * corner.point.y);
            Corner first = corner, last = corner.next;
            while (first.previous != null && first.previous != corner && !visited.contains(first.previous)
                  && Math.abs(line.side(first.previous.point)) < .003f * scale) { first = first.previous; }
            while (last.next != null && last != first && !visited.contains(last)
                  && Math.abs(line.side(last.next.point)) < .003f * scale) { last = last.next; }
            float length = first.point.dst(last.point);
            for (Corner at = first; at != last; at = at.next) {
                visited.add(at);
                lengths.put(at, length);
                // Reuse an exact fixed-width rail rather than recovering a slightly different line from float vertices.
                if (at.rail != null && line.same(at.rail, scale)) { line = at.rail; }
            }
            if (length < 1.5f * hexWidth) { continue; }
            Side side = new Side(line, first.point, last.point);
            for (Corner end : List.of(first, last)) {
                for (Cell tile : end.tiles) {
                    nearby.computeIfAbsent(tile.coords(), ignored -> new ArrayList<>()).add(side);
                }
            }
        }
        Set<Corner> changed = new HashSet<>();
        for (Corner corner : corners) {
            if (corner.next == null || corner.rail != null || corner.pinned || corner.next.pinned
                  || lengths.getOrDefault(corner, 0f) == 0) { continue; }
            Point middle = corner.original.lerp(corner.next.original, .5f);
            Cell owner = corner.tiles.stream().filter(tile -> tile.concrete() && !tile.liquid()
                  && corner.next.tiles.contains(tile)).findFirst().orElse(null);
            if (owner == null) { continue; }
            Set<Side> candidates = new LinkedHashSet<>();
            for (Coords at : owner.coords().allAtDistanceOrLess(3)) { candidates.addAll(nearby.getOrDefault(at, List.of())); }
            float error = 24 * scale;
            Point direction = corner.next.point.sub(corner.point).nor();
            for (Side side : candidates) {
                if (side.a.dst(side.b) <= lengths.get(corner) + .001f * scale) { continue; }
                float facing = -direction.y * side.line.nx + direction.x * side.line.ny;
                // A continuation repairs a turn at a branch; it must not shift an already parallel side.
                if (facing <= 0 || facing > .98f) { continue; }
                float distance = Math.abs(side.line.side(middle));
                if (distance >= error) { continue; }
                Point point = side.line.project(middle), along = side.b.sub(side.a);
                float t = point.sub(side.a).dot(along) / along.len2();
                if (t >= 0 && t <= 1) { continue; }
                Point end = t < 0 ? side.a : side.b;
                float gap = end.dst(point);
                if (gap < hexWidth / 2 || gap > 3 * hexWidth) { continue; }
                boolean paved = true;
                int steps = (int) Math.ceil(gap / (hexWidth / 4));
                for (int step = 1; paved && step < steps; step++) {
                    Point p = end.lerp(point, step / (float) steps);
                    int index = HexTile.at(p.x, p.y, hexWidth, hexHeight, width, height);
                    Cell tile = index < 0 ? null : cells.get(index);
                    paved &= tile != null && (corner.tiles.contains(tile) || corner.next.tiles.contains(tile)
                          || tile.concrete() && !tile.liquid() && tile.level() == owner.level());
                }
                if (paved && clearEdge(corner, side.line.project(corner.original), side.line.project(corner.next.original))) {
                    corner.rail = side.line;
                    error = distance;
                    changed.add(corner);
                }
            }
        }
        return changed;
    }

    private boolean terraceCell(Cell tile) {
        return tile != null && !tile.liquid() && !tile.molten() && !protectedLand(tile)
              && tile.wayExits() == 0 && tile.separated() == 0;
    }

    /** A one-hex bend with a step on the outside of the bend, between its two arms. */
    private boolean terraceFork(Cell land, int step, int groundLevel) {
        if (!terraceCell(land)) { return false; }
        for (int i = 1; i < 6; i++) {
            Cell tile = cell(land.coords().translated((step + i) % 6));
            if (!terraceCell(tile) || tile.concrete() != (i == 2 || i == 4)
                  || tile.concrete() && tile.level() != land.level()
                  || (i == 1 || i == 5) && tile.level() != groundLevel) { return false; }
        }
        return true;
    }

    /** Two mirrored bends connected by a one-level step. Meet each arm at the near side of the step. */
    private void terraceJoin(Map<Long, Corner> corners, Corner corner, Cell high, Cell low, int up) {
        boolean descending = corner.previous.tiles.contains(high);
        Cell before = descending ? high : low, after = descending ? low : high;
        int d = descending ? (up + 3) % 6 : up;
        Corner a = corner.previous, b = corner.next;
        Line side = dockRail(before, 1 << d, a.original, corner.original);
        // Split the space between the normal side and the hex tip, leaving half for the slope.
        Line rim = new Line(side.nx, side.ny, side.offset - hexWidth / 16);
        Line base = new Line(side.nx, side.ny, side.offset - 3 * hexWidth / 16);
        a.rail = descending ? rim : base;
        corner.rail = descending ? base : rim;
        corner.point = rim.project(corner.original);
        corner.terrace = true;
        // A one-hex return can face either arm equally. Follow the one reaching this step.
        a.previous.rail = dockRail(before, 1 << (d + 2) % 6, a.previous.original, a.original);
        b.rail = dockRail(after, 1 << (d + 1) % 6, b.original, b.next.original);
        terraceRow(corners, low, up, descending ? -1 : 1);
    }

    /** A one-hex-wide strip that alternates turns between a step and a square return has two parallel sides. */
    private void terraceRow(Map<Long, Corner> corners, Cell foot, int up, int sign) {
        int down = (up + 3) % 6, first = (up + sign * 2 + 6) % 6, second = (up + sign + 6) % 6;
        List<Cell> row = new ArrayList<>();
        row.add(foot);
        int d = first;
        Cell end = cell(foot.coords().translated(d));
        while (end != null) {
            int next = d == first ? second : first;
            if (dockLinks(end, null) != (1 << next | 1 << (d + 3) % 6)) { break; }
            row.add(end);
            d = next;
            end = cell(end.coords().translated(d));
        }
        if (row.size() < 4 || d != second || end == null) { return; }
        Cell cap = cell(end.coords().translated(first)), across = cell(end.coords().translated(second));
        Cell turn = cell(foot.coords().translated((up - sign * 2 + 6) % 6));
        if (!concrete(cap) || !concrete(across) || cap.level() != foot.level() || across.level() != foot.level()
              || dockLinks(cap, null) != (1 << up | 1 << (first + 3) % 6)
              || dockLinks(turn, null) != (1 << (second + 3) % 6 | 1 << second)) { return; }
        row.add(end);
        row.add(cap);
        row.add(turn);
        // Fit the whole run or leave it alone if a road, shore or fixed footprint interrupts it.
        for (Cell tile : row) {
            for (int side = 0; side < 6; side++) {
                if (!terraceCell(cell(tile.coords().translated(side)))) { return; }
            }
        }
        // Centres alternate by half a hex. Give each row a quarter hex of clearance on its exposed side.
        float[] axis = axis(foot.coords(), up);
        Point c = center(foot.coords());
        float mid = c.x * axis[0] + c.y * axis[1];
        Line inner = new Line(-axis[0], -axis[1], -mid - hexHeight / 4);
        Line outer = new Line(axis[0], axis[1], mid - 3 * hexHeight / 4);
        for (Cell tile : row) {
            for (int e = 0; e < 6; e++) {
                int side = HexTile.edgeDirection(e);
                if (tile == foot && side != down || tile == turn && side != first
                      || tile == cap && side != down && side != (down + sign + 6) % 6) { continue; }
                if (cell(tile.coords().translated(side)).concrete()) { continue; }
                Corner corner = corners.get(cornerKey(tile.coords(), e));
                corner.rail = switch (Math.floorMod(side - up, 6)) {
                    case 5, 0, 1 -> inner;
                    default -> outer;
                };
                corner.terrace = corner.next.terrace = true;
            }
        }
    }

    /** Continue a raised bend to the foot of the step without pulling the lower strip out of line. */
    private void fitTerraceEnd(Map<Long, Corner> corners, Corner corner, Cell upper, Cell lower, Cell ground) {
        int up = lower.coords().direction(upper.coords()), down = (up + 3) % 6;
        if (!corner.pinned && terraceFork(upper, down, ground.level()) && terraceFork(lower, up, ground.level())) {
            terraceJoin(corners, corner, upper, lower, up);
            return;
        }
        boolean descending = corner.previous.tiles.contains(upper);
        Corner foot = descending ? corner.next : corner.previous;
        Point end;
        if (corner.pinned) {
            // Only the back of a single ramp may move. Keep its mouth fixed and extend the side to
            // meet the adjoining arm, allowing half of the extension for the taper of the slope.
            if (lower.ramps() != 1 << down || fixedFootprint(lower) || lower.wayExits() != 0 || lower.separated() != 0
                  || !terraceCell(upper) || !terraceCell(ground)) { return; }
            Corner arm = descending ? corner.previous.previous : corner.next;
            if (arm == null || arm.rail == null
                  || Math.abs(arm.rail.side(corner.original.lerp(foot.original, -.5f))) > .001f * scale) { return; }
            end = corner.original.lerp(foot.original, -.25f);
        } else {
            if (!terraceGap(ground)) { return; }
            Line rim = descending ? corner.previous.rail : corner.rail;
            Line side = descending ? foot.rail : foot.previous == null ? null : foot.previous.rail;
            end = rim == null ? null : rim.project(corner.original);
            if (side != null && Math.abs(side.side(foot.original)) < .001f * scale
                  && Math.abs(side.side(corner.original)) <= hexWidth / 4 + .001f * scale) {
                // At a mitre the step runs midway between the tips of the two rows. With only the lower
                // side to follow, average its two aligned corners and the projecting tip of the last hex.
                if (rim == null) {
                    end = corner.original.lerp(side.project(corner.original), 2f / 3);
                } else {
                    Line wall = new Line(side.nx, side.ny, side.offset + side.side(corner.original) / 2);
                    end = wall.intersection(rim);
                }
            }
        }
        if (end != null && end.dst(corner.original) <= maxMove
              && clearEdge(corner.previous, corner.previous.original, end) && clearEdge(corner, end, corner.next.original)) {
            corner.point = end;
            corner.terrace = true;
        }
    }

    private Line dockRail(Cell land, int links, Point a, Point b) {
        if (links <= 0) { return null; } // An isolated concrete tile always keeps its hex footprint.
        Point c = center(land.coords());
        float mx = (a.x + b.x) / 2 - c.x, my = (a.y + b.y) / 2 - c.y;
        int first = Integer.numberOfTrailingZeros(links), direction = first;
        float best = Float.NEGATIVE_INFINITY;
        boolean straight = links == ((1 << first) | (1 << (first + 3) % 6));
        // At a bend, each bank follows the nearest connected arm. Their fixed-width rails meet at a mitre.
        for (int d = 0; d < 6 && !straight; d++) {
            if ((links & 1 << d) == 0) { continue; }
            float[] candidate = axis(land.coords(), d);
            float along = mx * candidate[0] + my * candidate[1];
            if (along > best) { direction = d; best = along; }
        }
        float[] axis = axis(land.coords(), direction);
        float nx = -axis[1], ny = axis[0], half = dockHalf(land, axis);
        float across = mx * nx + my * ny;
        if (Integer.bitCount(links) == 1 && Math.abs(across) < half / 2) {
            // A square end cap, perpendicular to the same axis as the two parallel sides.
            float along = mx * axis[0] + my * axis[1];
            float sign = Math.signum(along);
            nx = -sign * axis[0];
            ny = -sign * axis[1];
            half = center(land.coords().translated(direction)).dst(c) / 2;
        } else {
            float sign = Math.signum(across);
            nx *= -sign;
            ny *= -sign;
        }
        return new Line(nx, ny, nx * c.x + ny * c.y - half);
    }

    /** Fit the quay between fixed rectangle sides, then use their intersections as the landing corners. */
    private void fitLanding(List<Corner> chain, int first, int last, Map<Long, Corner> corners) {
        if (last - first < 2) { return; }
        List<Run> runs = new ArrayList<>();
        for (int i = first; i < last;) {
            Line rail = chain.get(i).rail;
            int end = i + 1;
            while (end < last && (rail == null ? chain.get(end).rail == null
                  : chain.get(end).rail != null && rail.same(chain.get(end).rail, scale))) { end++; }
            if (rail == null) { fitQuay(chain, i, end, runs); }
            else { runs.add(new Run(i, end, rail, true)); }
            i = end;
        }
        // A short, almost-parallel apron belongs to the same rectangular side. Keeping it as a separate line
        // would create either a taper or a distant intersection at the dock root.
        for (int i = 0; i + 1 < runs.size();) {
            Run a = runs.get(i), b = runs.get(i + 1);
            Line rail = a.rectangle ? a.line : b.rectangle ? b.line : null;
            boolean fits = rail != null && a.rectangle != b.rectangle
                  && (a.line.nx * b.line.nx + a.line.ny * b.line.ny > .98f
                        || (a.rectangle ? b.last - b.first : a.last - a.first) <= 2);
            for (int j = a.first; fits && j <= b.last; j++) {
                fits = Math.abs(rail.side(chain.get(j).point)) <= 24 * scale;
            }
            if (fits) {
                runs.set(i, new Run(a.first, b.last, rail, true));
                runs.remove(i + 1);
            } else if (!a.rectangle && !b.rectangle) {
                List<Run> merged = new ArrayList<>();
                fitQuay(chain, a.first, b.last, merged);
                if (merged.size() == 1) {
                    runs.set(i, merged.getFirst());
                    runs.remove(i + 1);
                } else { i++; }
            } else { i++; }
        }
        // A short hex-shaped detour at a junction can hide the intersection of its two longer sides. Extend
        // those sides only if the resulting corner and every adjoining edge still clear their terrain centres.
        for (int i = 0; i + 2 < runs.size();) {
            Run a = runs.get(i), middle = runs.get(i + 1), b = runs.get(i + 2);
            Point joint = a.line.intersection(b.line);
            if (middle.rectangle || joint == null) { i++; continue; }
            int split = nearest(chain, joint, middle.first, middle.last);
            List<Run> candidate = new ArrayList<>(runs);
            candidate.set(i, new Run(a.first, split, a.line, a.rectangle));
            candidate.set(i + 1, new Run(split, b.last, b.line, b.rectangle));
            candidate.remove(i + 2);
            if (landingPoints(chain, first, last, candidate, corners) != null) { runs = candidate; }
            else { i++; }
        }
        Point[] points = landingPoints(chain, first, last, runs, corners);
        if (points == null) { return; }
        boolean terrace = chain.get(first).terrace || chain.get(last).terrace;
        for (int i = first; i <= last; i++) {
            chain.get(i).point = points[i - first];
            if (i > first && i < last) { chain.get(i).terrace |= terrace; }
        }
    }

    private Point[] landingPoints(List<Corner> chain, int first, int last, List<Run> runs,
          Map<Long, Corner> corners) {
        // The fitted intersection may belong to a neighbouring lattice corner. Assign it to the nearest one,
        // instead of pulling the arbitrary subdivision endpoint across a whole hex and rejecting both long sides.
        List<Run> joined = new ArrayList<>(runs);
        for (int i = 0; i + 1 < joined.size(); i++) {
            Run a = joined.get(i), b = joined.get(i + 1);
            Point joint = a.line.intersection(b.line);
            if (joint == null) { continue; }
            int split = nearest(chain, joint, a.first + 1, b.last - 1);
            joined.set(i, new Run(a.first, split, a.line, a.rectangle));
            joined.set(i + 1, new Run(split, b.last, b.line, b.rectangle));
        }
        Point[] points = outlinePoints(chain, first, last, joined, corners);
        return points == null && !joined.equals(runs) ? outlinePoints(chain, first, last, runs, corners) : points;
    }

    private Point[] outlinePoints(List<Corner> chain, int first, int last, List<Run> runs,
          Map<Long, Corner> corners) {
        Point[] points = new Point[last - first + 1];
        points[0] = chain.get(first).point;
        points[points.length - 1] = chain.get(last).point;
        // A run ends where the map ends: fit it on to the map's edge, whose corner then slides along it (#onBoardEdge).
        if (!runs.isEmpty()) {
            if (chain.get(first).border && !chain.get(first).pinned) {
                points[0] = runs.getFirst().line.project(chain.get(first).point);
            }
            if (chain.get(last).border && !chain.get(last).pinned) {
                points[points.length - 1] = runs.getLast().line.project(chain.get(last).point);
            }
            points[0] = slid(chain.get(first), runs.getFirst().line, points[0]);
            points[points.length - 1] = slid(chain.get(last), runs.getLast().line, points[points.length - 1]);
        }
        for (int i = 0; i < runs.size(); i++) {
            Run run = runs.get(i);
            for (int j = run.first + 1; j < run.last; j++) {
                points[j - first] = run.line.project(chain.get(j).point);
            }
            // A fitted terrace can leave the first wall segment shorter than the slope's inset.
            // Space the adjacent vertex along the wall before checking the edges and both footprints.
            if (plateau != null && hands == null && run.last - run.first >= 3) {
                int end = points.length - 1;
                if (run.first == first && chain.get(first).pinned && points[0].dst(points[1]) < hexWidth / 8) {
                    points[1] = run.line.project(points[0].lerp(points[2], .5f));
                }
                if (run.last == last && chain.get(last).pinned && points[end].dst(points[end - 1]) < hexWidth / 8) {
                    points[end - 1] = run.line.project(points[end].lerp(points[end - 2], .5f));
                }
            }
            if (i + 1 < runs.size()) {
                Line next = runs.get(i + 1).line;
                Point joint = run.line.same(next, scale) ? run.line.project(chain.get(run.last).point)
                      : run.line.intersection(next);
                if (joint == null) { return null; }
                points[run.last - first] = joint;
            }
        }
        if (chain.get(first) == chain.get(last) && !chain.get(first).pinned && !runs.isEmpty()) {
            Line before = runs.getLast().line, after = runs.getFirst().line;
            Point joint = before.same(after, scale) ? after.project(chain.get(first).point) : before.intersection(after);
            if (joint == null) { return null; }
            points[0] = joint;
            points[points.length - 1] = joint;
        }
        // A failed fit leaves the original rectangle intact. Never taper a pier to accommodate its landing.
        for (int i = first; i <= last; i++) {
            Point p = points[i - first];
            if (p == null || p.dst(chain.get(i).original) > maxMove + .001f * scale) { return null; }
            if (i < last && points[i + 1 - first] == null) { return null; }
            if (i < last && !clearEdge(chain.get(i), p, points[i + 1 - first])) { return null; }
        }
        return plateau == null || clearFootprints(chain, first, last, points, corners) ? points : null;
    }

    /** A fitted wall also moves the adjoining hexes; none of their edges may turn inside out. */
    private boolean clearFootprints(List<Corner> chain, int first, int last, Point[] candidate,
          Map<Long, Corner> corners) {
        Map<Long, Point> points = new HashMap<>();
        Set<Cell> touched = new HashSet<>();
        for (int i = first; i <= last; i++) {
            points.put(key(chain.get(i).original), candidate[i - first]);
            touched.addAll(chain.get(i).tiles);
        }
        for (Cell tile : touched) {
            Point center = center(tile.coords());
            for (int e = 0; e < 6; e++) {
                Point a = fittedPoint(tile.coords(), e, points, corners);
                Point b = fittedPoint(tile.coords(), (e + 1) % 6, points, corners);
                // Walls mitred round a lattice corner's neighbours meet on that corner, and the edge there collapses.
                if (a.dst2(b) <= .0001f * scale * scale) { continue; }
                float side = (b.x - a.x) * (center.y - a.y) - (b.y - a.y) * (center.x - a.x);
                if (side <= .001f * scale * scale) { return false; }
            }
        }
        return true;
    }

    /** Earlier plateau shifts have the same priority here as when their results are merged. */
    private Point fittedPoint(Coords coords, int k, Map<Long, Point> candidate, Map<Long, Corner> corners) {
        Point original = original(coords, k);
        long key = key(original);
        if (previous != null && !previous.shift(key).equals(Shift.ZERO)) { return previous.corner(coords, k); }
        Point point = candidate.get(key);
        if (point != null) { return point; }
        Corner corner = corners.get(key);
        return corner == null ? original : corner.point;
    }

    /** Straight quay runs use the board's three construction axes or their perpendiculars. */
    private void fitQuay(List<Corner> chain, int first, int last, List<Run> runs) {
        Point a = chain.get(first).point, b = chain.get(last).point;
        float dx = b.x - a.x, dy = b.y - a.y, length = (float) Math.hypot(dx, dy);
        if (length < .001f) {
            if (last - first < 2) { return; }
            int middle = (first + last) / 2;
            fitQuay(chain, first, middle, runs);
            fitQuay(chain, middle, last, runs);
            return;
        }
        boolean branch = chain.get(first).meets || chain.get(last).meets;
        float[] along = branch ? new float[] { dx / length, dy / length } : construction(dx, dy);
        float nx = -along[1], ny = along[0];
        float offset = 0;
        int begin = last - first > 1 ? first + 1 : first, end = last - first > 1 ? last - 1 : last;
        for (int i = begin; i <= end; i++) { offset += nx * chain.get(i).point.x + ny * chain.get(i).point.y; }
        offset /= end - begin + 1;
        float low = Float.NEGATIVE_INFINITY, high = Float.POSITIVE_INFINITY;
        for (int i = begin; i <= end; i++) {
            for (Cell tile : chain.get(i).tiles) {
                float at = nx * HexTile.centerX(tile.coords(), hexWidth) + ny * HexTile.centerY(tile.coords(), hexHeight);
                if (outside(tile)) {
                    low = Math.max(low, at + margin(tile, 18));
                } else {
                    high = Math.min(high, at - margin(tile, 16));
                    // Keep the whole quay or retaining wall clear of the foundations and walkways. Otherwise
                    // each side under a connected building can grow an extension over the same stretch of wall.
                    if (hands == null) {
                        for (Point p : standing.getOrDefault(tile.coords(), List.of())) {
                            high = Math.min(high, nx * p.x + ny * p.y);
                        }
                    }
                }
            }
        }
        if (low <= high) { offset = Math.clamp(offset, low, high); }
        Line line = new Line(nx, ny, offset);
        if (last - first == 1 || branch) {
            // An unsimplifiable single edge, or a branch, retains its endpoints.
            line = new Line(-dy / length, dx / length, (-dy * a.x + dx * a.y) / length);
        }
        int split = (first + last) / 2;
        float error = 0;
        for (int i = first + 1; i < last; i++) {
            float distance = Math.abs(line.side(chain.get(i).point));
            // Corners mirrored across a regular hex lie equally far: the first is split at, never what rounding picks.
            if (distance > error + .01f * scale) { error = distance; split = i; }
        }
        // The run a branch leaves has moved its corner, which a branch of two sides may take up to 40 from a straight line.
        if (last - first > 1 && (error > (branch ? 40 : 24) * scale || low > high)) {
            fitQuay(chain, first, split, runs);
            fitQuay(chain, split, last, runs);
        } else { runs.add(new Run(first, last, line, false)); }
    }

    /**
     * The construction axis nearest a run's direction, as a unit vector: one of the lattice's six edge and six
     * centre-to-centre directions, so walls along it meet the lattice's corners where they should.
     */
    private float[] construction(float dx, float dy) {
        int k = Math.floorMod(Math.round((float) (Math.atan2(dy, dx) / (Math.PI / 6))), 12);
        float[][] axes = { { 1, 0 }, { .75f * hexWidth, hexHeight / 2 }, { hexWidth / 4, hexHeight / 2 }, { 0, 1 },
              { -hexWidth / 4, hexHeight / 2 }, { -.75f * hexWidth, hexHeight / 2 } };
        float[] axis = axes[k % 6];
        float sign = k < 6 ? 1 : -1, length = (float) Math.hypot(axis[0], axis[1]);
        return new float[] { sign * axis[0] / length, sign * axis[1] / length };
    }

    private boolean clearEdge(Corner corner, Point a, Point b) {
        float dx = b.x - a.x, dy = b.y - a.y, length = (float) Math.hypot(dx, dy);
        if (length < .001f) { return false; }
        for (Cell tile : corner.tiles) {
            if (!corner.next.tiles.contains(tile)) { continue; }
            float cx = HexTile.centerX(tile.coords(), hexWidth), cy = HexTile.centerY(tile.coords(), hexHeight);
            float side = (dx * (cy - a.y) - dy * (cx - a.x)) / length;
            if (outside(tile) ? side > -margin(tile, 18) + .001f * scale : side < margin(tile, 16) - .001f * scale) { return false; }
            if (fixedBoundary(corner, tile)) {
                for (int k = 0; k < 6; k++) {
                    Point p = original(tile.coords(), k);
                    float clearance = dx * (p.y - a.y) - dy * (p.x - a.x);
                    if (outside(tile) ? clearance > .001f : clearance < -.001f) { return false; }
                }
            }
        }
        return true;
    }

    private float margin(Cell tile, float minimum) {
        // Unlike a quay, an inland cut can carry the full road/rail corridor. Leave room for its
        // axis-aligned ballast bounds and shoulder; placed-object checks still reject an actual collision.
        float route = RailRoute.BESIDE_RAIL + (float) Math.sqrt(2) * RailRoute.BALLAST_HALF_WIDTH + 1.5f;
        if (plateau != null && tile.wayExits() != 0) { return Math.max(minimum, route) * scale; }
        // A separated side is a narrow gap on one flat ground: the hex's centre only has to stay on its own pavement.
        return (hands != null ? SEPARATED_MARGIN : minimum) * scale;
    }

    /**
     * Takes out a quay's hex corner between two sides that face water or other ground and nearly run on (a turn under
     * {@link #RUN_ON}): the corner moves onto the straight line between its two neighbouring corners, unless that line
     * cuts a hex centre or standing footprint, the corner is fixed (a fixed hex, the board's
     * edge), or it would move farther than {@link #maxMove}. Over a few passes, so the runs join into the longest
     * straight ones.
     */
    private void straighten(Map<Long, Corner> corners) {
        for (int pass = 0; pass < 8; pass++) {
            boolean moved = false;
            for (Corner corner : corners.values()) {
                if (corner.previous == null || corner.next == null || corner.border || held.contains(key(corner.original))
                      || corner.tiles.stream().anyMatch(this::fixedFootprint)) { continue; }
                Point a = corner.previous.point, b = corner.next.point, p = corner.point;
                // Beside a building the run is the building's own side: a corner standing out past the side of a
                // footprint that faces it comes back onto that side's line, no farther (not where a way runs).
                Point back = corner.tiles.stream().anyMatch(tile -> !outside(tile) && tile.wayExits() != 0)
                      ? null : ontoFootprint(corner, p);
                if (back != null && back.dst(corner.original) <= maxMove) {
                    corner.point = back;
                    moved = true;
                    continue;
                }
                if (corner.terrace) { continue; }
                float dx = b.x - a.x, dy = b.y - a.y, length2 = dx * dx + dy * dy;
                if (length2 < 1e-6f * scale * scale) { continue; }
                float t = ((p.x - a.x) * dx + (p.y - a.y) * dy) / length2;
                if (t <= 0 || t >= 1) { continue; }
                Point on = new Point(a.x + t * dx, a.y + t * dy);
                if (on.dst(p) < .001f * scale || on.dst(corner.original) > maxMove) { continue; }
                float ux = p.x - a.x, uy = p.y - a.y, vx = b.x - p.x, vy = b.y - p.y;
                float turn = (float) Math.toDegrees(Math.abs(Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy)));
                if (turn > RUN_ON) { continue; }
                if (!cuts(corner, a, b) && ontoFootprint(corner, on) == null) {
                    corner.point = on;
                    moved = true;
                }
            }
            if (!moved) { return; }
        }
    }

    /**
     * A long outline can fail to fit elsewhere, leaving the original hex steps beside a road. Even a
     * successful fit can pinch a bend during straightening. In either case fit the continuous roadside
     * locally, keeping its joins with the rest of the outline clear.
     */
    private void fitRoadsides(Collection<Corner> corners) {
        for (Corner first : corners) {
            if (!roadVerge(first) || roadVerge(first.previous)) { continue; }
            Corner end = first;
            boolean refit = false;
            while (roadVerge(end)) {
                refit = refit || (end.previous.point.equals(end.previous.original) && end.point.equals(end.original)
                      && end.next.point.equals(end.next.original)) || !clearEdge(end, end.point, end.next.point);
                end = end.next;
            }
            if (!refit || first.next == end || !clearEdge(first.previous, first.previous.point, bevel(first))
                  || !clearEdge(end.previous, bevel(end.previous), end.point)) { continue; }
            for (Corner at = first; at != end; at = at.next) { at.point = bevel(at); }
        }
    }

    // Halfway to the chord, alternate tips line up exactly and bends get a short bevel beside the road.
    private static Point bevel(Corner corner) {
        return corner.original.lerp(corner.previous.original.lerp(corner.next.original, .5f), .5f);
    }

    /** Exposed pavement carrying a through road. Keep crossings, ramps and fixed footprints in place. */
    private boolean roadVerge(Corner corner) {
        if (corner.border || corner.pinned || corner.dock || corner.terrace || held.contains(key(corner.original))) {
            return false;
        }
        for (Cell tile : corner.tiles) {
            if (tile.liquid() || tile.molten() || protectedLand(tile) || tile.separated() != 0
                  || (tile.concrete() ? Integer.bitCount(tile.wayExits()) < 2 : tile.wayExits() != 0)) { return false; }
        }
        return true;
    }

    /**
     * Moves each straight quay or retaining wall that reaches into a carriageway's reserved ground ({@link #ways})
     * outward as one line, just far enough to keep off it. Fixed corners and the limits on wall and corner
     * movement still apply. The caller can hold individual quay corners where a run cannot move clear.
     */
    private void clearWays(Map<Long, Corner> corners) {
        if (ways == null) { return; }
        float sample = hexWidth / 120, step = hexWidth / 300, slack = hexWidth / 600;
        // Measure all runs before moving any joint. Moving one end early can split the next straight
        // run and leave a piece of the shoulder on the low side of its wall.
        Map<Corner, Point> offsets = new HashMap<>();
        for (Corner start : corners.values()) {
            if (start.next == null || !joint(start)) { continue; }
            List<Corner> run = new ArrayList<>(List.of(start));
            for (Corner corner = start.next; corner != null; corner = corner.next) {
                run.add(corner);
                if (corner == start || joint(corner)) { break; }
            }
            Point first = run.get(0).point, along = run.get(run.size() - 1).point.sub(first);
            if (along.len2() < 1e-6f * scale * scale) { continue; }
            Cell outside = null;
            for (int i = 0; i + 1 < run.size(); i++) {
                outside = wallFoot(run.get(i), run.get(i + 1));
                if (outside == null) { break; }
            }
            if (outside == null) { continue; }
            Point normal = new Point(-along.y, along.x).nor();
            if (center(outside.coords()).sub(first).dot(normal) < 0) { normal = normal.scl(-1); }
            float needed = 0;
            for (int i = 0; i + 1 < run.size(); i++) {
                Point a = run.get(i).point, b = run.get(i + 1).point;
                int count = Math.max(1, (int) Math.ceil(a.dst(b) / sample));
                for (int j = 0; j <= count; j++) {
                    Point p = a.lerp(b, j / (float) count);
                    if (ways.depth(p.x, p.y) <= slack) { continue; }
                    float t = 0;
                    while (t <= ways.shift() && ways.depth(p.x + normal.x * t, p.y + normal.y * t) > 0) { t += step; }
                    needed = Math.max(needed, t);
                }
            }
            if (needed == 0 || needed > ways.shift()) { continue; }
            Point offset = normal.scl(needed + slack);
            if (run.stream().anyMatch(corner -> fixed(corner)
                  || corner.point.add(offset).dst(corner.original) > maxMove)) { continue; }
            for (Corner corner : run) {
                offsets.merge(corner, offset, (a, b) -> a.len2() >= b.len2() ? a : b);
            }
        }
        offsets.forEach((corner, offset) -> corner.point = corner.point.add(offset));
    }

    /** Where a straight run of the outline ends: a chain's end, a fixed corner, or a turn of more than a degree. */
    private boolean joint(Corner corner) {
        if (corner.previous == null || corner.next == null || fixed(corner)) { return true; }
        Point u = corner.point.sub(corner.previous.point), v = corner.next.point.sub(corner.point);
        double turn = Math.toDegrees(Math.abs(Math.atan2(u.x * v.y - u.y * v.x, u.x * v.x + u.y * v.y)));
        return turn > 1;
    }

    /** A corner #straighten leaves where it is (besides a chain's ends). */
    private boolean fixed(Corner corner) {
        return corner.border || held.contains(key(corner.original))
              || corner.tiles.stream().anyMatch(this::fixedFootprint);
    }

    /** A quay can move into water, a raised road's wall onto lower ground. Leave roads below and ramp openings alone. */
    private Cell wallFoot(Corner a, Corner b) {
        Cell land = null, foot = null;
        for (Cell tile : a.tiles) {
            if (!b.tiles.contains(tile)) { continue; }
            if (tile.liquid()) { return tile; }
            if (outside(tile)) { foot = tile; } else { land = tile; }
        }
        return land != null && foot != null && land.wayExits() != 0 && foot.wayExits() == 0
              && land.level() > foot.level() && (land.ramps() & 1 << land.coords().direction(foot.coords())) == 0
              ? foot : null;
    }

    /**
     * The point on the line of a standing footprint's side (of a land hex at the corner) that p stands out past, where p
     * projects onto that side; the nearest such; null where p stands past none.
     */
    private Point ontoFootprint(Corner corner, Point p) {
        Point best = null;
        float nearest = Float.MAX_VALUE;
        for (Cell tile : corner.tiles) {
            List<Point> footprint = outside(tile) ? null : standing.get(tile.coords());
            if (footprint == null) { continue; }
            for (int i = 0; i < footprint.size(); i++) {
                Point f = footprint.get(i), g = footprint.get((i + 1) % footprint.size());
                float ex = g.x - f.x, ey = g.y - f.y, length = (float) Math.hypot(ex, ey);
                if (length < .001f * scale) { continue; }
                // The footprint's hull runs counter-clockwise: its outward normal is (ey, -ex).
                float mx = ey / length, my = -ex / length, out = (p.x - f.x) * mx + (p.y - f.y) * my;
                float along = ((p.x - f.x) * ex + (p.y - f.y) * ey) / (length * length);
                if (out <= .001f * scale || along < 0 || along > 1 || out >= nearest) { continue; }
                nearest = out;
                best = new Point(p.x - mx * out, p.y - my * out);
            }
        }
        return best;
    }

    /** Whether straightening the bank from a to b cuts into a hex centre or a standing footprint. */
    private boolean cuts(Corner corner, Point a, Point b) {
        float dx = b.x - a.x, dy = b.y - a.y, length = (float) Math.hypot(dx, dy);
        for (Cell tile : corner.tiles) {
            // Successive passes can walk a whole bank across the centre even when each corner stays
            // within maxMove. Keep the inner third of each hex clear on both sides of the new line.
            boolean outer = outside(tile);
            float side = cross(a, b, center(tile.coords())) / length;
            if ((outer ? -side : side) < hexHeight / 6 - .001f * scale) { return true; }
            List<Point> footprint = outer ? null : standing.get(tile.coords());
            if (footprint == null) { continue; }
            for (Point p : footprint) {
                float along = ((p.x - a.x) * dx + (p.y - a.y) * dy) / (length * length);
                if (along > -.25f && along < 1.25f && cross(a, b, p) / length < -.001f * scale) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean protectedLand(Cell tile) {
        // A road on the pavement pins nothing: its edge to water or other ground is fitted straight like any other.
        return fixedFootprint(tile) || plateau == null && tile.ramps() != 0;
    }

    private boolean fixedFootprint(Cell tile) {
        return tile.fixed() || pinned.contains(tile.coords());
    }

    /**
     * Whether the fit moves a wall or bank of hex {@code at} into a placed object there: an edge toward another level or
     * a liquid ({@link #wall}) whose corners moved sweeps at least 4 px² (at scale 1) of the object's footprint inside
     * its own hex ({@link #cut}). An edge moved away from the object, a touch, or a moved edge between two dry hexes of
     * one level (it only changes the ground beneath the object) does not count.
     */
    public boolean reaches(List<Point> footprint, Coords at) {
        return reaches(footprint, at, 0);
    }

    /** As above, excluding actual route openings whose connected ramp has no wall across that route. */
    public boolean reaches(List<Point> footprint, Coords at, int openings) {
        Cell tile = cell(at);
        for (int k = 0; k < 6; k++) {
            if ((openings & 1 << HexTile.edgeDirection(k)) != 0
                  || shift(at, k).equals(Shift.ZERO) && shift(at, (k + 1) % 6).equals(Shift.ZERO)
                  || !wall(tile, cell(at.translated(HexTile.edgeDirection(k))))) {
                continue;
            }
            if (cut(footprint, at, k) >= 4 * scale * scale) { return true; }
        }
        return false;
    }

    /** Whether the edge between two hexes is a wall or a bank: the levels differ, or one side holds a liquid. */
    public static boolean wall(Cell cell, Cell across) {
        return across != null && (across.level() != cell.level() || across.liquid() != cell.liquid());
    }

    /**
     * The area of a convex counter-clockwise footprint ({@link #hull}) inside its hex {@code at} that the fit sweeps
     * edge k over, from its original to its fitted place.
     */
    public float cut(List<Point> footprint, Coords at, int k) {
        List<Point> own = new ArrayList<>(6);
        for (int j = 0; j < 6; j++) { own.add(original(at, j)); }
        List<Point> inside = clip(footprint, hull(own));
        float cut = 0;
        for (List<Point> piece : sweep(original(at, k), original(at, (k + 1) % 6), corner(at, k), corner(at, (k + 1) % 6))) {
            cut += area(clip(inside, piece));
        }
        return cut;
    }

    /**
     * The shortest move that puts a convex footprint in hex {@code at} on the land side of every fitted wall and bank of
     * its hex ({@link #wall}), half a pixel clear (at scale 1); null when none exists within one side of the hex.
     */
    public Shift clearance(List<Point> footprint, Coords at) {
        Point c = center(at);
        Cell tile = cell(at);
        // Rows (nx, ny, limit): the move t keeps the footprint inside where n.t <= limit, n the fitted edge's outward normal.
        List<float[]> rows = new ArrayList<>();
        for (int k = 0; k < 6; k++) {
            if (!wall(tile, cell(at.translated(HexTile.edgeDirection(k))))) { continue; }
            Point a = corner(at, k), b = corner(at, (k + 1) % 6);
            float dx = b.x - a.x, dy = b.y - a.y, length = (float) Math.hypot(dx, dy);
            if (length < .001f) { continue; }
            float nx = dy / length, ny = -dx / length;
            if (nx * (a.x + b.x - 2 * c.x) + ny * (a.y + b.y - 2 * c.y) < 0) { nx = -nx; ny = -ny; }
            float reach = Float.NEGATIVE_INFINITY;
            for (Point p : footprint) { reach = Math.max(reach, nx * (p.x - c.x) + ny * (p.y - c.y)); }
            rows.add(new float[] { nx, ny, nx * (a.x - c.x) + ny * (a.y - c.y) - .5f * scale - reach });
        }
        if (rows.stream().allMatch(row -> row[2] >= 0)) { return Shift.ZERO; }
        // The shortest feasible move lies on one row's boundary or where two rows' boundaries cross.
        List<float[]> candidates = new ArrayList<>();
        for (float[] row : rows) { candidates.add(new float[] { row[0] * row[2], row[1] * row[2] }); }
        for (int i = 0; i < rows.size(); i++) {
            for (int j = i + 1; j < rows.size(); j++) {
                float[] u = rows.get(i), v = rows.get(j);
                float determinant = u[0] * v[1] - u[1] * v[0];
                if (Math.abs(determinant) < 1e-5f) { continue; }
                candidates.add(new float[] { (u[2] * v[1] - u[1] * v[2]) / determinant, (u[0] * v[2] - u[2] * v[0]) / determinant });
            }
        }
        float[] best = null;
        for (float[] t : candidates) {
            boolean feasible = rows.stream().allMatch(row -> row[0] * t[0] + row[1] * t[1] <= row[2] + 1e-3f);
            if (feasible && (best == null || Math.hypot(t[0], t[1]) < Math.hypot(best[0], best[1]))) { best = t; }
        }
        return best == null || Math.hypot(best[0], best[1]) > maxMove ? null : new Shift(best[0], best[1]);
    }

    /** A convex polygon clipped by a convex polygon, both counter-clockwise (Sutherland-Hodgman). */
    private static List<Point> clip(List<Point> subject, List<Point> clipper) {
        List<Point> out = subject;
        for (int i = 0; i < clipper.size() && !out.isEmpty(); i++) {
            Point a = clipper.get(i), b = clipper.get((i + 1) % clipper.size());
            List<Point> in = out;
            out = new ArrayList<>();
            for (int j = 0; j < in.size(); j++) {
                Point p = in.get(j), q = in.get((j + 1) % in.size());
                float sp = cross(a, b, p), sq = cross(a, b, q);
                if (sp >= 0) { out.add(p); }
                if ((sp >= 0) != (sq >= 0)) {
                    float t = sp / (sp - sq);
                    out.add(new Point(p.x + t * (q.x - p.x), p.y + t * (q.y - p.y)));
                }
            }
        }
        return out;
    }

    /**
     * The region an edge sweeps from (a, b) to its fitted (a2, b2), as convex pieces: two triangles where the fitted
     * edge crosses the original one (one corner moved in, the other out), else the quad's hull.
     */
    private static List<List<Point>> sweep(Point a, Point b, Point a2, Point b2) {
        float d1 = cross(a, b, a2), d2 = cross(a, b, b2);
        if (d1 * d2 < 0) {
            float t = d1 / (d1 - d2);
            Point x = new Point(a2.x + t * (b2.x - a2.x), a2.y + t * (b2.y - a2.y));
            return List.of(hull(List.of(a, x, a2)), hull(List.of(x, b, b2)));
        }
        return List.of(hull(List.of(a, b, b2, a2)));
    }

    private static float area(List<Point> polygon) {
        float sum = 0;
        for (int i = 0; i < polygon.size(); i++) {
            Point p = polygon.get(i), q = polygon.get((i + 1) % polygon.size());
            sum += p.x * q.y - p.y * q.x;
        }
        return Math.abs(sum) / 2;
    }

    /** The convex hull of points on the board plane (monotone chain), counter-clockwise. */
    public static List<Point> hull(List<Point> points) {
        List<Point> sorted = new ArrayList<>(points);
        sorted.sort(Comparator.comparingDouble((Point p) -> p.x).thenComparingDouble(p -> p.y));
        List<Point> result = new ArrayList<>();
        for (int pass = 0; pass < 2 && !sorted.isEmpty(); pass++) {
            int start = result.size();
            for (Point p : sorted) {
                while (result.size() >= start + 2 && cross(result.get(result.size() - 2), result.getLast(), p) <= 0) {
                    result.removeLast();
                }
                result.add(p);
            }
            result.removeLast();
            Collections.reverse(sorted);
        }
        return result;
    }

    private static float cross(Point o, Point a, Point b) {
        return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
    }

    private boolean fixedBoundary(Corner corner, Cell tile) {
        if (plateau != null) {
            // The ramp mesh also owns its level mouths; moving either endpoint would leave its
            // unchanged road corridor unsupported. Unconnected wall runs can still be fitted.
            if (tile.ramps() != 0) {
                for (int e = 0; e < 6; e++) {
                    if (((tile.wayExits() | tile.ramps()) & 1 << HexTile.edgeDirection(e)) != 0
                          && (corner.original.dst2(original(tile.coords(), e)) < .001f
                                || corner.original.dst2(original(tile.coords(), (e + 1) % 6)) < .001f)) { return true; }
                }
            }
            return fixedFootprint(tile) || tile.ultraSublevel();
        }
        // Moving a material boundary on one ground plane preserves the complete neighbouring foundation.
        // Structures on the concrete itself, height changes and road ramps keep their original footprint.
        return !tile.liquid() && protectedLand(tile)
              && (!outside(tile) || tile.ultraSublevel() || tile.ramps() != 0
                    || corner.tiles.stream().anyMatch(other -> other.liquid() || other.level() != tile.level()));
    }

    private boolean outside(Cell tile) {
        return tile != null && !tile.molten() && (tile.liquid() || everywhere && (!tile.concrete()
              || plateau != null && (hands != null ? tile.level() == plateau && hand(tile) < 0 : tile.level() < plateau)));
    }

    private float dockHalf(Cell land, float[] axis) {
        float nx = -axis[1], ny = axis[0], half = Float.POSITIVE_INFINITY;
        float cx = HexTile.centerX(land.coords(), hexWidth), cy = HexTile.centerY(land.coords(), hexHeight);
        // The end edge supplies the dock's width; intermediate hex tips are clipped to its parallel sides.
        for (int k = 0; k < 6; k++) {
            Point corner = original(land.coords(), k);
            half = Math.min(half, Math.abs((corner.x - cx) * nx + (corner.y - cy) * ny));
        }
        return half;
    }

    /** A strip of level ground between two one-hex-wide paved terraces a level apart. */
    private boolean terraceGap(Cell gap) {
        if (!terraceCell(gap)) { return false; }
        int low = 0, high = 0;
        for (int d = 0; d < 6; d++) {
            Cell tile = cell(gap.coords().translated(d));
            if (!terraceCell(tile)) { return false; }
            if (!tile.concrete()) {
                if (tile.level() != gap.level()) { return false; }
                continue;
            }
            if (tile.level() == gap.level()) { low++; }
            else if (tile.level() == gap.level() + 1) { high++; }
            else { return false; }
            int links = 0;
            for (int side = 0; side < 6; side++) {
                Cell other = cell(tile.coords().translated(side));
                if (concrete(other) && other.level() == tile.level()) { links++; }
            }
            if (links != 2) { return false; }
        }
        return low >= 2 && high >= 2 && low + high < 6;
    }

    /** Zero links: platform; one: end; two opposite: span; two others: angle. Other patterns are quay landings. */
    private int dockLinks(Cell land, Cell gap) {
        if (plateau != null) { return -1; }
        if (land.liquid() || !land.concrete() || protectedLand(land)) { return -1; }
        int links = 0, lower = 0;
        Integer waterLevel = null;
        for (int d = 0; d < 6; d++) {
            Cell other = cell(land.coords().translated(d));
            if (other == null) { return -1; }
            if (outside(other)) {
                if (other.liquid()) {
                    if (other.frozen() || other.level() > land.level()
                          || waterLevel != null && waterLevel != other.level()) { return -1; }
                    waterLevel = other.level();
                }
            } else {
                if (!other.concrete() || other.level() > land.level()) { return -1; }
                if (other.level() < land.level()) {
                    if (gap == null || land.level() - other.level() != 1) { return -1; }
                    lower++;
                    continue;
                }
                links |= 1 << d;
            }
        }
        // At a terrace bend, only the two arms at this elevation set its width. The lower pavement
        // behind them belongs to the step. Straight spans and broad landings keep the usual quay fit.
        if (lower > 0 && (lower < 2 || waterLevel != null || Integer.bitCount(links) != 2
              || (links & (links >> 3)) != 0 || !terraceGap(gap))) { return -1; }
        return Integer.bitCount(links) <= 2 ? links : -1;
    }

    private float[] axis(Coords coords, int direction) {
        var next = coords.translated(direction);
        float dx = HexTile.centerX(next, hexWidth) - HexTile.centerX(coords, hexWidth);
        float dy = HexTile.centerY(next, hexHeight) - HexTile.centerY(coords, hexHeight);
        float length = (float) Math.hypot(dx, dy);
        return new float[] { dx / length, dy / length };
    }
}
