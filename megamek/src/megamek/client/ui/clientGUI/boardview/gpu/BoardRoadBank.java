/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import megamek.common.board.Coords;
import megamek.common.board.HexTile;
import org.megamek.render.math.Vector3;

/**
 * Natural ground beside reserved carriageways and building pads (Enhanced). Every relief vertex moves vertically by one
 * field of its position that every hex evaluates alike, so tops, slopes and cliffs stay joined across hexes. Ground
 * within the height range a road spans, or down to the foot of a shallow drop beside it, eases into it as a bank: no
 * higher above, or lower below, the nearest reserved
 * edge than {@link #SLOPE} times its distance, and over the reserved ground it lies on the road. Ground above or below
 * that range keeps its shape, fading in over {@link #RELEASE}. Building pads level the soil under their sidewalks
 * and ease into the same banks, leaving pavement, carriageways, bridge decks and the waterline in place.
 */
final class BoardRoadBank {
    /** The most, in levels, a containment wall retains. */
    static final float WALL = .5f;
    /** The tallest step, in levels, whose toe a containment wall retains; a taller cliff recedes as rock. */
    static final float WALLED_SLOPE = 2;
    /**
     * Width, in tile pixels, of the level verge beside a road before a bank leaves it. Within it ground up to the road's
     * headroom gives way, fading back to the road's own height range across a second verge width; steps recede clear of
     * it (BoardRelief#roadPush).
     */
    static final float VERGE = 3;
    /** Rise per run of the steepest part of a bank. */
    static final float SLOPE = .75f;
    /** Height, in levels, over which a bank rounds into the ground it leaves. */
    private static final float ROUND = .35f;
    /** Height, in levels, past a road's range over which ground fades back to its own shape. */
    private static final float RELEASE = .5f;
    /** Spacing of the world-aligned planes ground near a road is split on, in tile pixels. */
    static final float GRID = 3;
    /** Keep a grid diagonal level beyond the sidewalk, then ease back into the natural bank over six grid cells. */
    static final float PAD_RIM = 1.5f * GRID;
    private static final float PAD_BLEND = 6 * GRID;
    /** How far from a poured or wet hex natural ground fades into its bank, in tile pixels. */
    private static final float FADE = 12;
    /** How far, in hexes, a grade's reserved ground and bank can reach. */
    static final int REACH = 3;

    /** A grade shaping the ground, how far its bank reaches from its outline, and the box that reach spans. */
    private record Bank(BoardRoadGrade grade, int index, float fill, float reach, float minX, float minY, float maxX,
          float maxY) { }

    /** A point cut on an edge between two given vertices; the same edge in two faces gives the same point. */
    private record Cut(Vector3 a, Vector3 b, int axis, float at) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Cut cut && cut.a == a && cut.b == b && cut.axis == axis && cut.at == at;
        }

        @Override
        public int hashCode() {
            return 31 * (31 * System.identityHashCode(a) + System.identityHashCode(b)) + Float.hashCode(at) + axis;
        }
    }

    /** Every grade within reach, in one order on every hex. */
    private final List<BoardRoadGrade> grades = new ArrayList<>();
    private final List<Bank> banks = new ArrayList<>();

    /** A building's ground floor and sidewalk, in board coordinates. */
    private record Pad(float[] outline, float z) { }

    private final List<Pad> pads = new ArrayList<>();
    /**
     * A poured or wet hex within reach, whose ground keeps its shape: its centre, the room its steps keep past its edges,
     * whether it is poured, and by corner, as HexTile's outline runs, the edges it meets natural ground at its own level
     * by, without a step, and those it casts a step down to natural ground from; for a roadless apron a road ramps into,
     * its top (NaN otherwise).
     */
    private record Kept(float x, float y, float room, BoardScene.Tile water, int level, int down, float apron) {
        boolean poured() { return water == null; }
    }

    /** The poured and wet hexes within reach. */
    private final List<Kept> kept = new ArrayList<>();
    private final float level = BoardGeometry.level(), scale = BoardGeometry.hexScale();
    private final float radius = BoardGeometry.width() / 2;
    /**
     * Every point #conform and #split cut on the grid. A face left whole beside one cut there has none of them on their
     * shared edge (BoardSurface#closeTJunctions).
     */
    final Set<Vector3> cut = Collections.newSetFromMap(new IdentityHashMap<>());
    /** The hex's relief, which decides where containment walls retain the slopes beside a road. */
    private final BoardRelief relief;
    /**
     * The grid this hex's level cuts on: GRID's planes every TerrainLod#rowStride, as the relief samples its rows
     * ({@code fine}, every plane, at FULL). Every coarser grid's planes are FULL's, and a face's own edges keep FULL's
     * points (#chain).
     */
    private final float grid, fine;
    /** FULL's cut points along a face's own edge (#chain), by its corners; the chains a point is on. */
    private final Map<Cut, Chain> chains = new HashMap<>();
    private final Map<Vector3, List<Chain>> members = new IdentityHashMap<>();

    /** FULL's cut points along one edge, its corners first and last, in order; by plane (axis, index). */
    private record Chain(List<Vector3> points, Map<Long, Vector3> byPlane) { }

    BoardRoadBank(BoardScene scene, BoardScene.Tile tile, BoardRelief relief) {
        this.relief = relief;
        Coords at = tile.coords();
        fine = GRID * scale;
        grid = fine * relief.detail().rowStride;
        for (int x = at.getX() - REACH; x <= at.getX() + REACH; x++) {
            for (int y = at.getY() - REACH - 1; y <= at.getY() + REACH + 1; y++) {
                var other = scene.tile(x, y);
                if (other == null) { continue; }
                int distance = at.distance(other.coords());
                if (distance > REACH) { continue; }
                var grade = BoardRoadGrade.of(scene, other, true);
                if (grade != null) { grades.add(grade); }
                // A poured hex never eases its own faces, its cast steps included, which reach past its edge into the
                // natural ground beside it; a wet hex's shore eases as that ground does.
                float cx = BoardGeometry.centerX(other.coords()), cy = BoardGeometry.centerY(other.coords());
                if (other.liquid().present()) {
                    kept.add(new Kept(cx, cy, 0, other, 0, 0, Float.NaN));
                } else if (other.surface() == BoardScene.Surface.CONCRETE) {
                    float apron = grade != null && !BoardRoad.carriageway(other) ? other.elevation() * level : Float.NaN;
                    kept.add(new Kept(cx, cy, BoardRelief.stepRoom(), null, edges(scene, other, 0),
                          edges(scene, other, -1), apron));
                } else if (distance <= 2 && other.slab()) {
                    float[] pad = BoardConcrete.pad(scene, other);
                    if (pad != null && !BoardConcrete.contained(other.coords(), pad)) {
                        pads.add(new Pad(pad, BoardGeometry.groundZ(other)));
                    }
                }
            }
        }
        grades.sort(Comparator.comparingInt((BoardRoadGrade grade) -> grade.tile().coords().getX())
              .thenComparingInt(grade -> grade.tile().coords().getY()));
        for (var grade : grades) {
            // Natural ground does not ease down to a road under water: it would lie below the water beside it, dry.
            if (grade.bridgeRamp() || grade.poured() || grade.tile().liquid().present()) { continue; }
            // Above shallow drops the whole bank can fill down to the foot. A deeper drop only supports the verge.
            float floor = grade.low();
            for (int d = 0; d < 6; d++) {
                var next = scene.neighbor(grade.tile(), d);
                if (next != null && !next.liquid().present()) { floor = Math.min(floor, next.elevation() * level); }
            }
            float fill = grade.low() - floor <= BoardRoadGrade.FILL * level ? BoardRoadGrade.FILL * level : 0;
            float reach = (grade.high() - grade.low() + fill + (RELEASE + ROUND) * level) / SLOPE + VERGE * scale;
            float[] box = grade.bounds();
            if (grade.outline().length > 0) {
                banks.add(new Bank(grade, grades.indexOf(grade), fill, reach, box[0] - reach, box[1] - reach, box[2] + reach,
                      box[3] + reach));
            }
        }
    }

    /**
     * The edges a poured hex meets dry natural ground by, at its own level ({@code sign} 0) or below it (-1); by corner,
     * as HexTile's outline runs.
     */
    private int edges(BoardScene scene, BoardScene.Tile poured, int sign) {
        int result = 0;
        for (int d = 0; d < 6; d++) {
            var next = scene.neighbor(poured, d);
            if (next == null || Integer.signum(next.elevation() - poured.elevation()) != sign
                  || next.liquid().present() || next.surface() == BoardScene.Surface.CONCRETE) { continue; }
            // Edge k faces the neighbour whose centre lies at the sum of its two corners' offsets.
            float dx = (BoardGeometry.centerX(next.coords()) - BoardGeometry.centerX(poured.coords())) / scale;
            float dy = (BoardGeometry.centerY(next.coords()) - BoardGeometry.centerY(poured.coords())) / scale;
            for (int k = 0; k < 6; k++) {
                float ex = HexTile.cornerOffsetX(k, BoardGeometry.TILE_WIDTH)
                      + HexTile.cornerOffsetX((k + 1) % 6, BoardGeometry.TILE_WIDTH);
                float ey = HexTile.cornerOffsetY(k, BoardGeometry.TILE_HEIGHT)
                      + HexTile.cornerOffsetY((k + 1) % 6, BoardGeometry.TILE_HEIGHT);
                if (Math.abs(ex - dx) + Math.abs(ey - dy) < .5f) { result |= 1 << k; }
            }
        }
        return result;
    }

    /** Whether any carriageway or building pad reaches this hex's surroundings. */
    boolean active() { return !grades.isEmpty() || !pads.isEmpty(); }

    /**
     * The surface of the carriageway at a point: the highest reserving it, else the nearest's own grade continued; NaN
     * without any.
     */
    float bed(float x, float y) {
        float inside = Float.NaN, nearest = Float.POSITIVE_INFINITY;
        BoardRoadGrade outside = null;
        for (var grade : grades) {
            if (grade.contains(x, y)) {
                inside = Float.isNaN(inside) ? grade.height(x, y) : Math.max(inside, grade.height(x, y));
                continue;
            }
            if (Float.isNaN(inside)) {
                float d = distance(grade.outline(), x, y, null);
                if (d < nearest) {
                    nearest = d;
                    outside = grade;
                }
            }
        }
        return Float.isNaN(inside) && outside != null ? outside.height(x, y) : inside;
    }

    /** Local to one mesh operation. */
    private final class HeightScratch {
        private final boolean[] inside = new boolean[grades.size()];
        private final float[] beds = new float[banks.size()];
        private final float[] limits = new float[banks.size()];
        private final float[] distances = new float[banks.size()];
        private final float[] nearby = new float[2 * banks.size()];
        private final float[] point = new float[2];
    }

    /** The ground height at a point that stood at height z. */
    float height(float x, float y, float z) {
        return height(x, y, z, new HeightScratch());
    }

    private float height(float x, float y, float z, HeightScratch scratch) {
        boolean[] inside = scratch.inside;
        boolean reserved = false;
        for (int i = 0; i < inside.length; i++) { reserved |= inside[i] = grades.get(i).contains(x, y); }
        int count = banks.size();
        float[] beds = scratch.beds, limits = scratch.limits, distances = scratch.distances, nearby = scratch.nearby;
        float[] q = scratch.point;
        // Reserved ground follows only the roads reserving it: a bank beside another road never lifts it over this one.
        float nearest = Float.POSITIVE_INFINITY, lowest = Float.POSITIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            Bank bank = banks.get(i);
            limits[i] = Float.NaN;
            if (x < bank.minX() || x > bank.maxX() || y < bank.minY() || y > bank.maxY()
                  || reserved && !inside[bank.index()]) { continue; }
            BoardRoadGrade grade = bank.grade();
            q[0] = q[1] = 0;
            float d = inside[bank.index()] ? 0 : distance(grade.outline(), x, y, q);
            beds[i] = d == 0 ? grade.height(x, y) : grade.height(q[0], q[1]);
            distances[i] = d;
            limits[i] = 0;
            nearby[2 * i] = q[0];
            nearby[2 * i + 1] = q[1];
            nearest = Math.min(nearest, d);
            lowest = Math.min(lowest, beds[i]);
        }
        float cut = z;
        for (int i = 0; i < count; i++) {
            if (Float.isNaN(limits[i])) { continue; }
            BoardRoadGrade grade = banks.get(i).grade();
            float d = distances[i];
            // A level verge first, so ground cut at the reserved edge lies on the road, not a sliver above it. A road
            // further off than the nearest leaves the ground there to that one: joined grades never step it.
            limits[i] = SLOPE * (Math.max(0, d - VERGE * scale) + d - nearest);
            // Above the road the bank cuts the ground down, over the range the road spans; beside it up to its headroom.
            float release = smooth((z - grade.high() - verge(d) * BoardRoadGrade.CLEARANCE * level) / (RELEASE * level));
            if (release < 1) {
                // Behind a containment wall the slope keeps up to the wall's height over the road; none stands beside
                // a loose road's track (BoardRoadGrade#track).
                float retained = d == 0 || grade.track() ? 0
                      : Math.min(z - beds[i], WALL * level) * relief.walled(nearby[2 * i], nearby[2 * i + 1]);
                cut = Math.min(cut, lerp(beds[i] + settle(z - beds[i], limits[i] + retained), z, release));
            }
        }
        float result = cut;
        for (int i = 0; i < count; i++) {
            if (Float.isNaN(limits[i])) { continue; }
            // Joined grades need the same support at the verge, even when only one borders a deep drop.
            // Beyond it a shallow bank fills to its foot, while a cliff keeps its natural face.
            float fill = banks.get(i).fill();
            if (fill == 0) { fill = verge(distances[i]) * BoardRoadGrade.FILL * level; }
            float release = smooth((beds[i] - cut - fill) / (RELEASE * level));
            if (release < 1) { result = Math.max(result, lerp(beds[i] - settle(beds[i] - cut, limits[i]), cut, release)); }
        }
        // Only a changed height needs the neighbouring quays' and slabs' edge distances.
        float ground = cut == z ? z : lerp(z, cut, weight(x, y, lowest, Float.NaN));
        if (result != cut) { ground += (result - cut) * weight(x, y, Float.NaN, Float.NaN); }
        if (reserved || pads.isEmpty()) { return ground; }

        // Cut the uphill side and fill the downhill side of the same pad, including slopes drawn by a neighbour.
        float distance = (PAD_RIM + PAD_BLEND) * scale, height = ground;
        for (Pad pad : pads) {
            float d = BoardConcrete.signed(pad.outline(), x, y);
            if (d < distance) {
                distance = d;
                height = pad.z();
            }
        }
        if (height == ground) { return ground; }
        float influence = 1 - smooth((distance - PAD_RIM * scale) / (PAD_BLEND * scale));
        // Where there is room between a road and the sidewalk, spread the bank across it. Concentrating the
        // whole drop in the verge can leave even the first triangle at the road edge hanging below its grade.
        influence *= smooth(nearest / Math.max(VERGE * scale, distance)) * weight(x, y, Float.NaN, z);
        // Grade a one-level hillside without pulling a cliff or the cut at the board's edge up to the floor.
        influence *= 1 - smooth(Math.abs(height - ground) / level - 1);
        return lerp(ground, height, influence);
    }

    /** Cuts and fills keep the verge level, then ease back to the bank over a second verge width. */
    private float verge(float distance) {
        float width = VERGE * scale;
        return 1 - smooth((distance - width) / width);
    }

    /** A height difference to a road kept within a bank's limit, rounded where the bank leaves the ground. */
    private float settle(float height, float limit) {
        if (height <= 0) { return height; }
        float round = Math.min(ROUND * level, 2 * limit);
        return round <= 0 ? Math.min(height, limit)
              : Math.min(height, Math.max(0, BoardRelief.smoothMin(height, limit, round)));
    }

    /**
     * One away from poured or wet hexes, fading to none on a wet hex's outline and at the foot of a poured hex's steps:
     * on reserved ground too, whose top gives way to the road anyway (BoardRoadCut#clip), so a step down to the water
     * under a bridge's landing keeps its face. A {@code cut} keeps only the paving's cast steps' room in front of them, and
     * beside its edges at its own level eases into a road nearer than a full fade by the road's verge: ground over the
     * road slopes from the paving's edge down to it instead of standing cut beside it; ground over an apron below the
     * road ramping into it, {@code bed} the lowest road around (NaN for a fill), gives way whatever the apron, which a cut
     * never reaches. A fill keeps the room all round, as cast steps wrap round their corners into the natural slopes
     * beside them. For a building, padGround is the height of the soil before grading, otherwise NaN.
     */
    private float weight(float x, float y, float bed, float padGround) {
        boolean cut = !Float.isNaN(bed);
        float result = 1, fade = FADE * scale, road = Float.NaN;
        for (Kept hex : kept) {
            if (cut && hex.apron() <= bed) { continue; }
            float reachLimit = radius + hex.room() + fade;
            float dx = x - hex.x(), dy = y - hex.y();
            if (Math.abs(dx) >= reachLimit || Math.abs(dy) >= reachLimit
                  || Math.hypot(dx, dy) >= reachLimit) { continue; }
            // A building can terrace the dry bank all the way to its toe. Leave the waterline, bed and deck alone.
            float dry = 0;
            if (!hex.poured() && Float.isFinite(padGround)) {
                if (BoardBridge.feature(hex.water()) != null) {
                    result = Math.min(result, smooth(relief.deckClearance(hex.water(), x, y) / VERGE));
                }
                dry = smooth((padGround - BoardGeometry.waterZ(hex.water())) / (1.75f * scale));
                if (dry >= 1) { continue; }
            }
            boolean inside = true;
            for (int k = 0; k < 6; k++) {
                float ax = hex.x() + HexTile.cornerOffsetX(k, BoardGeometry.TILE_WIDTH) * scale;
                float ay = hex.y() + HexTile.cornerOffsetY(k, BoardGeometry.TILE_HEIGHT) * scale;
                float bx = hex.x() + HexTile.cornerOffsetX((k + 1) % 6, BoardGeometry.TILE_WIDTH) * scale;
                float by = hex.y() + HexTile.cornerOffsetY((k + 1) % 6, BoardGeometry.TILE_HEIGHT) * scale;
                float length = (float) Math.hypot(bx - ax, by - ay);
                float along = ((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / length;
                float out = -((bx - ax) * (y - ay) - (by - ay) * (x - ax)) / length;
                inside &= out <= 0;
                float edge = BoardRelief.distance(x, y, ax, ay, bx, by), away = Math.max(0, edge - hex.room()), reach = fade;
                if (cut && hex.poured() && (hex.level() & 1 << k) != 0) {
                    // No step: the paving's edge itself, which ground beside a road leaves for the road by its verge.
                    away = edge;
                    if (away < fade) {
                        if (Float.isNaN(road)) { road = roadDistance(x, y); }
                        reach = Math.min(fade, away + road);
                    }
                } else if (cut && hex.poured() && (hex.down() & 1 << k) != 0) {
                    // The cast step's room in front of the edge, fading out four times as fast past its ends.
                    away = (float) Math.hypot(4 * Math.max(0, Math.max(-along, along - length)),
                          out < 0 ? -out : Math.max(0, out - hex.room()));
                }
                result = Math.min(result, Math.max(dry, reach <= 0 ? 0 : smooth(away / reach)));
            }
            if (inside) { result = Math.min(result, dry); }
            if (result == 0) { return 0; }
        }
        return result;
    }

    /** How far a point lies past the level verge of the nearest reserved ground; zero on it. */
    private float roadDistance(float x, float y) {
        float nearest = Float.POSITIVE_INFINITY;
        for (Bank bank : banks) {
            BoardRoadGrade grade = bank.grade();
            nearest = Math.min(nearest, grade.contains(x, y) ? 0 : distance(grade.outline(), x, y, null));
        }
        return Math.max(0, nearest - VERGE * scale);
    }

    /** Distance from a point to the nearest of an outline's segments, and that nearest point into q if given. */
    private static float distance(float[] outline, float x, float y, float[] q) {
        float nearest = Float.POSITIVE_INFINITY;
        for (int i = 0; i < outline.length; i += 4) {
            float ax = outline[i], ay = outline[i + 1], dx = outline[i + 2] - ax, dy = outline[i + 3] - ay;
            float t = Math.clamp(((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy), 0, 1);
            float px = ax + dx * t, py = ay + dy * t, d = (x - px) * (x - px) + (y - py) * (y - py);
            if (d < nearest) {
                nearest = d;
                if (q != null) { q[0] = px; q[1] = py; }
            }
        }
        return (float) Math.sqrt(nearest);
    }

    /**
     * The faces with the ground near roads eased into them. Faces the field can move are first split on the world's
     * grid, so neighbouring hexes sample it at the same points; every vertex then moves once, and moved ground takes the
     * field's own normal. A face none of whose pieces moves stays whole. Nothing on the board's {@code floor} moves.
     */
    List<BoardSurface.Face> conform(List<BoardSurface.Face> faces, float floor) {
        if (banks.isEmpty() && pads.isEmpty()) { return faces; }
        // All points of a face already in the common road plane stay there, including every grid intersection.
        // Adjacent faces that do move still generate their own cuts for BoardSurface.closeTJunctions.
        float plane = banks.isEmpty() ? pads.getFirst().z() : banks.getFirst().grade().low();
        for (Pad pad : pads) {
            if (pad.z() != plane) { plane = Float.NaN; break; }
        }
        for (Bank bank : banks) {
            if (bank.grade().low() != plane || bank.grade().high() != plane) {
                plane = Float.NaN;
                break;
            }
        }
        Map<Cut, Vector3> cuts = new HashMap<>();
        Map<Vector3, Vector3> moved = new IdentityHashMap<>();
        var scratch = new HeightScratch();
        Function<Vector3, Vector3> move = p -> {
            // The board's cut stands on the board's floor, which no bank lifts.
            if (p.z <= floor + 1e-4f * scale) { return p; }
            float z = height(p.x, p.y, p.z, scratch);
            return Math.abs(z - p.z) < 1e-4f * scale ? p : new Vector3(p.x, p.y, z);
        };
        List<BoardSurface.Face> result = new ArrayList<>(faces.size());
        List<BoardSurface.Face> pieces = new ArrayList<>();
        for (var face : faces) {
            if ((face.a().z == plane && face.b().z == plane && face.c().z == plane) || !reached(face)) {
                result.add(face);
                continue;
            }
            pieces.clear();
            split(face, cuts, pieces);
            int first = result.size();
            boolean changed = false;
            for (var piece : pieces) {
                Vector3 a = moved.computeIfAbsent(piece.a(), move);
                Vector3 b = moved.computeIfAbsent(piece.b(), move);
                Vector3 c = moved.computeIfAbsent(piece.c(), move);
                boolean shifted = a != piece.a() || b != piece.b() || c != piece.c();
                changed |= shifted;
                float longest = Math.max(a.dst2(b), Math.max(b.dst2(c), c.dst2(a)));
                // A face collapsing onto the road has no plane left; picking needs one.
                if (new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).len2() > 1e-10f * longest * longest) {
                    result.add(shifted ? new BoardSurface.Face(a, b, c, face.finish(), face.landEdge(), face.scatter())
                          : piece);
                }
            }
            // Ground the bank leaves as it was keeps its own face: its cuts lie on its straight, unmoved edges.
            if (!changed) {
                result.subList(first, result.size()).clear();
                result.add(face);
            }
        }
        Map<Vector3, Vector3> normals = null;
        for (var entry : moved.entrySet()) {
            Vector3 from = entry.getKey(), to = entry.getValue();
            if (from == to) { continue; }
            var shade = relief.shade(from);
            boolean ground = shade != null && shade.normal().z > .95f;
            // A poured face and the board's cut keep their own normal (BoardRelief#framed, a shade with a texture
            // frame): the normal averaged over the faces meeting at the point would take the road's above it.
            boolean framed = shade != null && !Float.isNaN(shade.projection());
            Vector3 shading = null;
            if (!framed) {
                if (ground && !nearPad(from.x, from.y, PAD_BLEND * scale)) {
                    shading = normal(from, scratch);
                } else {
                    if (normals == null) { normals = BoardSurface.vertexNormals(result); }
                    shading = normals.get(to);
                }
            }
            relief.reshade(from, to, shading);
        }
        cut.addAll(cuts.values());
        return result;
    }

    /**
     * The faces split on the world's grid where the field can move them, as {@link #conform} splits them, their
     * vertices kept: so ground the field then moves in place ({@link #move}) meets ground beside it that conform eased,
     * vertex for vertex. A bed stays whole: the field leaves a water hex's own cell as it is, so cuts across a floor's
     * long fan triangles would only add triangles, and the shore's cuts lie on the bed's straight edges.
     */
    List<BoardSurface.Face> split(List<BoardSurface.Face> faces) {
        if (banks.isEmpty() && pads.isEmpty()) { return faces; }
        Map<Cut, Vector3> cuts = new HashMap<>();
        List<BoardSurface.Face> result = new ArrayList<>(faces.size());
        for (var face : faces) {
            if (face.finish() != BoardSurface.Finish.BED && reached(face)) {
                split(face, cuts, result);
            } else {
                result.add(face);
            }
        }
        cut.addAll(cuts.values());
        return result;
    }

    /** Moves every vertex of the faces in place by the field, without splitting any face or changing the list. */
    void move(List<BoardSurface.Face> faces, Vector3[] rim) {
        var scratch = new HeightScratch();
        Set<Vector3> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        // The shore can reach inland into a road bank. Its grid cuts along the unsplit bed must stay on
        // the straight edge between the moved endpoints, even where the bank curves between them.
        if (rim != null && !cut.isEmpty()) {
            float tolerance = .001f * scale;
            Vector3 delta = new Vector3(), sample = new Vector3();
            for (int i = 0; i < rim.length; i++) {
                Vector3 a = rim[i], b = rim[(i + 1) % rim.length];
                float length2 = delta.set(b).sub(a).len2();
                if (length2 == 0) { continue; }
                for (Vector3 p : cut) {
                    float t = sample.set(p).sub(a).dot(delta) / length2;
                    if (t > 0 && t < 1 && sample.set(a).mulAdd(delta, t).dst2(p) <= tolerance * tolerance && seen.add(p)) {
                        p.z = lerp(height(a.x, a.y, a.z, scratch), height(b.x, b.y, b.z, scratch), t);
                    }
                }
            }
        }
        boolean graded = false;
        for (var face : faces) {
            for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                if (!seen.add(p)) { continue; }
                float z = height(p.x, p.y, p.z, scratch);
                if (z != p.z && nearPad(p.x, p.y, PAD_BLEND * scale)) { graded = true; }
                p.z = z;
            }
        }
        // The old shore normals would project the level grass texture straight down the new slope.
        if (graded) {
            var normals = BoardSurface.vertexNormals(faces);
            for (Vector3 p : seen) {
                if (nearPad(p.x, p.y, PAD_BLEND * scale)) { relief.reshade(p, p, normals.get(p)); }
            }
        }
    }

    /**
     * Whether the field can move any point of the face: some of it lies within a bank's reach of its outline. Only where
     * it lies, so the faces either side of an edge, top or wall, split it alike; beyond the reach the field is identity.
     */
    private boolean reached(BoardSurface.Face face) {
        Vector3 a = face.a(), b = face.b(), c = face.c();
        float minX = Math.min(a.x, Math.min(b.x, c.x)), maxX = Math.max(a.x, Math.max(b.x, c.x));
        float minY = Math.min(a.y, Math.min(b.y, c.y)), maxY = Math.max(a.y, Math.max(b.y, c.y));
        float mx = (a.x + b.x + c.x) / 3, my = (a.y + b.y + c.y) / 3;
        float radius = (float) Math.sqrt(Math.max(Math.max(dst2(a, mx, my), dst2(b, mx, my)), dst2(c, mx, my)));
        for (var bank : banks) {
            if (maxX >= bank.minX() && minX <= bank.maxX() && maxY >= bank.minY() && minY <= bank.maxY()
                  && (bank.grade().contains(mx, my) || distance(bank.grade().outline(), mx, my, null) <= bank.reach() + radius)) {
                return true;
            }
        }
        return nearPad(mx, my, radius + PAD_BLEND * scale);
    }

    private boolean nearPad(float x, float y, float radius) {
        for (Pad pad : pads) {
            if (BoardConcrete.signed(pad.outline(), x, y) <= radius + PAD_RIM * scale) { return true; }
        }
        return false;
    }

    private static float dst2(Vector3 p, float x, float y) { return (p.x - x) * (p.x - x) + (p.y - y) * (p.y - y); }

    /** The field's normal at a ground point: the gradient of the height it moves level ground to. */
    private Vector3 normal(Vector3 p, HeightScratch scratch) {
        float e = .5f * scale;
        float dx = height(p.x + e, p.y, p.z, scratch) - height(p.x - e, p.y, p.z, scratch);
        float dy = height(p.x, p.y + e, p.z, scratch) - height(p.x, p.y - e, p.z, scratch);
        return new Vector3(-dx / (2 * e), -dy / (2 * e), 1).nor();
    }

    /**
     * A face cut by every plane of this level's grid it crosses, keeping its winding and its shading at the new
     * vertices. Where the level cuts coarser than FULL, its own edges keep FULL's points (#chain): the coarse cuts on
     * them take those, and the pieces take the rest (#refine); a sliver, a face its coarse cuts would leave one in, a
     * wall, or one meeting a road's reserved ground, cuts as at FULL (#sliver, #onRoad).
     */
    private void split(BoardSurface.Face face, Map<Cut, Vector3> cuts, List<BoardSurface.Face> out) {
        List<Vector3[]> pieces = new ArrayList<>();
        Vector3[] corners = { face.a(), face.b(), face.c() };
        pieces.add(corners);
        // A sliver's inside lies on its own edges: it cuts on FULL's grid, where its neighbours' points are (#chain).
        // So does a face the road's clip cuts (#onRoad), and a wall: the bank lifts its top edge's points apart, so a
        // coarse piece fanned across them (#refine) would fold where they no longer lie on one line.
        // A coarse diagonal across a building pad can bridge the level rim and leave a corner unsupported.
        float step = grid > fine && face.finish() != BoardSurface.Finish.WALL && !sliver(corners) && !onRoad(corners)
              && (pads.isEmpty() || !nearPad(face.a().x, face.a().y,
                    Math.max(face.a().dst(face.b()), face.a().dst(face.c()))))
              ? grid : fine;
        boolean chained = false;
        for (int i = 0; step > fine && i < 3; i++) {
            chained |= chain(corners[i], corners[(i + 1) % 3], cuts) != null;
        }
        pieces = cutAll(pieces, corners, step, cuts);
        // So does a face its coarse cuts would leave a sliver in: the sliver's chord would lie along an edge.
        if (step > fine && pieces.stream().anyMatch(this::sliver)) {
            pieces = cutAll(Collections.singletonList(corners), corners, fine, cuts);
            chained = false;
        }
        if (chained) { pieces = refine(pieces); }
        for (Vector3[] piece : pieces) {
            Vector3 a = piece[0], b = piece[1], c = piece[2];
            float longest = Math.max(a.dst2(b), Math.max(b.dst2(c), c.dst2(a)));
            if (new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).len2() > 1e-12f * longest * longest) {
                out.add(new BoardSurface.Face(a, b, c, face.finish(), face.landEdge(), face.scatter()));
            }
        }
    }

    /**
     * A triangle cut by the plane where the axis coordinate is at: itself, or the pieces on both sides. A vertex within a
     * two-hundredth of the grid of the plane counts as on it, so no sliver is cut beside it; every face through it agrees.
     */
    private void cut(Vector3[] piece, int axis, float at, Map<Cut, Vector3> cuts, List<Vector3[]> out, float[] side) {
        float tolerance = tolerance(at);
        for (int i = 0; i < 3; i++) {
            float value = (axis == 0 ? piece[i].x : piece[i].y) - at;
            side[i] = Math.abs(value) <= tolerance ? 0 : value;
        }
        for (int i = 0; i < 3; i++) {
            int j = (i + 1) % 3, k = (i + 2) % 3;
            if (side[i] == 0 && side[j] * side[k] < 0) {
                // Through a vertex and across the opposite edge.
                Vector3 p = point(piece[j], piece[k], axis, at, cuts);
                out.add(new Vector3[] { piece[i], piece[j], p });
                out.add(new Vector3[] { piece[i], p, piece[k] });
                return;
            }
            if (side[i] != 0 && side[j] * side[i] < 0 && side[k] * side[i] < 0) {
                // A lone vertex on one side.
                Vector3 p = point(piece[i], piece[j], axis, at, cuts);
                Vector3 q = point(piece[k], piece[i], axis, at, cuts);
                out.add(new Vector3[] { piece[i], p, q });
                out.add(new Vector3[] { p, piece[j], piece[k] });
                out.add(new Vector3[] { p, piece[k], q });
                return;
            }
        }
        out.add(piece);
    }

    /** The pieces cut by every plane of a grid of this step crossing the corners' box, axis by axis (#cut). */
    private List<Vector3[]> cutAll(List<Vector3[]> pieces, Vector3[] corners, float step, Map<Cut, Vector3> cuts) {
        float[] side = new float[3];
        for (int axis = 0; axis < 2; axis++) {
            float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
            for (Vector3 p : corners) {
                float value = axis == 0 ? p.x : p.y;
                min = Math.min(min, value);
                max = Math.max(max, value);
            }
            // Each plane from its own index, so every face cuts the same plane at the same coordinate.
            for (long k = (long) Math.ceil(min / step); k * step < max; k++) {
                float at = k * step;
                List<Vector3[]> next = new ArrayList<>(pieces.size() + 4);
                for (Vector3[] piece : pieces) { cut(piece, axis, at, cuts, next, side); }
                pieces = next;
            }
        }
        return pieces;
    }

    /**
     * Whether a face meets a road's reserved ground in plan, or comes within a hundredth of FULL's grid of it. The
     * road's clip cuts such a face where it meets the road's surface, in the face's own frame (BoardRoadCut#clip): it
     * cuts FULL's pieces as today, while coarser ones, bent far by the bank, would place the cut on a shared edge apart
     * and open a sliver hole.
     */
    private boolean onRoad(Vector3[] c) {
        float margin = .01f * fine;
        float minX = Math.min(c[0].x, Math.min(c[1].x, c[2].x)) - margin;
        float maxX = Math.max(c[0].x, Math.max(c[1].x, c[2].x)) + margin;
        float minY = Math.min(c[0].y, Math.min(c[1].y, c[2].y)) - margin;
        float maxY = Math.max(c[0].y, Math.max(c[1].y, c[2].y)) + margin;
        for (var bank : banks) {
            BoardRoadGrade grade = bank.grade();
            float[] box = grade.bounds();
            if (maxX < box[0] || maxY < box[1] || minX > box[2] || minY > box[3]) { continue; }
            for (Vector3 p : c) {
                if (grade.contains(p.x, p.y)) { return true; }
            }
            float[] o = grade.outline();
            for (int i = 0; i < o.length; i += 4) {
                float ax = o[i], ay = o[i + 1], bx = o[i + 2], by = o[i + 3];
                if (Math.max(ax, bx) < minX || Math.min(ax, bx) > maxX || Math.max(ay, by) < minY
                      || Math.min(ay, by) > maxY) {
                    continue;
                }
                if (inside(c, ax, ay) || inside(c, bx, by)) { return true; }
                for (int k = 0; k < 3; k++) {
                    Vector3 p = c[k], q = c[(k + 1) % 3];
                    if (segmentDistance(p.x, p.y, q.x, q.y, ax, ay, bx, by) <= margin) { return true; }
                }
            }
        }
        return false;
    }

    /** Whether (x, y) lies in the triangle's plan, edges included; an upright triangle holds no point. */
    private static boolean inside(Vector3[] c, float x, float y) {
        float d0 = cross(c[0], c[1], x, y), d1 = cross(c[1], c[2], x, y), d2 = cross(c[2], c[0], x, y);
        return (d0 >= 0 && d1 >= 0 && d2 >= 0 || d0 <= 0 && d1 <= 0 && d2 <= 0) && (d0 != 0 || d1 != 0 || d2 != 0);
    }

    private static float cross(Vector3 a, Vector3 b, float x, float y) {
        return (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x);
    }

    /** The plan distance between segments pq and ab: zero where they cross. */
    private static float segmentDistance(float px, float py, float qx, float qy, float ax, float ay, float bx,
          float by) {
        float d1 = (qx - px) * (ay - py) - (qy - py) * (ax - px), d2 = (qx - px) * (by - py) - (qy - py) * (bx - px);
        float d3 = (bx - ax) * (py - ay) - (by - ay) * (px - ax), d4 = (bx - ax) * (qy - ay) - (by - ay) * (qx - ax);
        if ((d1 > 0) != (d2 > 0) && (d3 > 0) != (d4 > 0) && d1 != 0 && d2 != 0 && d3 != 0 && d4 != 0) { return 0; }
        float[] pq = { px, py, qx, qy }, ab = { ax, ay, bx, by };
        return Math.min(Math.min(distance(pq, ax, ay, null), distance(pq, bx, by, null)),
              Math.min(distance(ab, px, py, null), distance(ab, qx, qy, null)));
    }

    /** Whether a triangle is narrower than a hundredth of FULL's grid in space, for its longest edge. */
    private boolean sliver(Vector3[] corners) {
        Vector3 ab = new Vector3(corners[1]).sub(corners[0]), ac = new Vector3(corners[2]).sub(corners[0]);
        float longest = Math.max(ab.len2(), Math.max(ac.len2(), corners[2].dst2(corners[1])));
        return ab.crs(ac).len() < .01f * fine * (float) Math.sqrt(longest);
    }

    /** How near a plane a vertex counts as on it: a two-hundredth of FULL's grid, so no sliver is cut beside it. */
    private float tolerance(float at) { return Math.max(1e-5f * Math.max(1, Math.abs(at)), .005f * fine); }

    /**
     * Where an edge crosses a grid plane: on a face's own edge FULL's own point there (#chain), else computed from its
     * ends in one order whichever face asks.
     */
    private Vector3 point(Vector3 a, Vector3 b, int axis, float at, Map<Cut, Vector3> cuts) {
        List<Chain> on = members.get(a), with = on == null ? null : members.get(b);
        for (int i = 0; with != null && i < on.size(); i++) {
            Chain chain = on.get(i);
            if (!with.contains(chain)) { continue; }
            Vector3 p = chain.byPlane().get(plane(axis, at));
            if (p != null) { return p; }
            // FULL left that plane uncut where one of its points lay on it already.
            for (Vector3 q : chain.points()) {
                if (Math.abs((axis == 0 ? q.x : q.y) - at) <= tolerance(at)) { return q; }
            }
        }
        return point(a, b, axis, at, cuts, relief);
    }

    /** A plane's key: its axis and its index on FULL's grid. */
    private long plane(int axis, float at) { return Math.round(at / fine) * 2 + axis; }

    /**
     * FULL's cut points along edge ab (null where it is too short to cross a plane): every plane of FULL's grid
     * crossing it, cut in FULL's order, each from the piece of the edge it crosses (#split, #cut), so the points are
     * FULL's to the last bit. One per edge, whichever face asks.
     */
    private Chain chain(Vector3 a, Vector3 b, Map<Cut, Vector3> cuts) {
        if (Math.hypot(b.x - a.x, b.y - a.y) <= 2 * tolerance(0)) { return null; }
        boolean flip = a.x > b.x || a.x == b.x && (a.y > b.y || a.y == b.y && a.z > b.z);
        Vector3 first = flip ? b : a, second = flip ? a : b;
        Cut key = new Cut(first, second, -1, 0);
        Chain known = chains.get(key);
        if (known != null) { return known; }
        List<Vector3> points = new ArrayList<>(List.of(first, second));
        Map<Long, Vector3> byPlane = new HashMap<>();
        for (int axis = 0; axis < 2; axis++) {
            float from = axis == 0 ? first.x : first.y, to = axis == 0 ? second.x : second.y;
            for (long k = (long) Math.ceil(Math.min(from, to) / fine); k * fine < Math.max(from, to); k++) {
                float at = k * fine, tolerance = tolerance(at);
                for (int i = 0; i + 1 < points.size(); i++) {
                    Vector3 s = points.get(i), t = points.get(i + 1);
                    float ss = (axis == 0 ? s.x : s.y) - at, st = (axis == 0 ? t.x : t.y) - at;
                    if (Math.abs(ss) <= tolerance || Math.abs(st) <= tolerance || ss * st > 0) { continue; }
                    Vector3 p = point(s, t, axis, at, cuts, relief);
                    points.add(i + 1, p);
                    byPlane.put(plane(axis, at), p);
                    break;
                }
            }
        }
        Chain chain = new Chain(List.copyOf(points), byPlane);
        chains.put(key, chain);
        for (Vector3 p : points) { members.computeIfAbsent(p, ignored -> new ArrayList<>()).add(chain); }
        return chain;
    }

    /**
     * The pieces with FULL's points on their edges (#chain) the coarse cuts left out: fanned from the corner across a
     * piece's one such edge, or from its middle where two have some, its winding kept.
     */
    private List<Vector3[]> refine(List<Vector3[]> pieces) {
        List<Vector3[]> out = new ArrayList<>(pieces.size() + 8);
        for (Vector3[] piece : pieces) {
            List<List<Vector3>> extra = new ArrayList<>(3);
            int edges = 0, which = -1;
            for (int i = 0; i < 3; i++) {
                List<Vector3> between = between(piece[i], piece[(i + 1) % 3]);
                extra.add(between);
                if (!between.isEmpty()) {
                    edges++;
                    which = i;
                }
            }
            if (edges == 0) {
                out.add(piece);
                continue;
            }
            List<Vector3> ring = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                ring.add(piece[i]);
                ring.addAll(extra.get(i));
            }
            if (edges == 1) {
                Vector3 apex = piece[(which + 2) % 3];
                List<Vector3> run = new ArrayList<>();
                run.add(piece[which]);
                run.addAll(extra.get(which));
                run.add(piece[(which + 1) % 3]);
                for (int i = 0; i + 1 < run.size(); i++) {
                    out.add(new Vector3[] { run.get(i), run.get(i + 1), apex });
                }
                continue;
            }
            Vector3 middle = new Vector3(piece[0]).add(piece[1]).add(piece[2]).scl(1 / 3f);
            relief.interpolateShade(piece[0], piece[1], piece[2], 1 / 3f, 1 / 3f, 1 / 3f, middle);
            for (int i = 0; i < ring.size(); i++) {
                out.add(new Vector3[] { ring.get(i), ring.get((i + 1) % ring.size()), middle });
            }
        }
        return out;
    }

    /** FULL's points strictly between s and t on the chain both lie on (#chain), in order from s; none elsewhere. */
    private List<Vector3> between(Vector3 s, Vector3 t) {
        List<Chain> on = members.get(s), with = on == null ? null : members.get(t);
        for (int i = 0; with != null && i < on.size(); i++) {
            Chain chain = on.get(i);
            if (!with.contains(chain)) { continue; }
            int from = chain.points().indexOf(s), to = chain.points().indexOf(t);
            if (Math.abs(to - from) < 2) { return List.of(); }
            List<Vector3> run = new ArrayList<>(chain.points().subList(Math.min(from, to) + 1, Math.max(from, to)));
            if (from > to) { Collections.reverse(run); }
            return run;
        }
        return List.of();
    }

    /** Where an edge crosses a grid plane, computed from its ends in one order whichever face asks. */
    private static Vector3 point(Vector3 a, Vector3 b, int axis, float at, Map<Cut, Vector3> cuts, BoardRelief relief) {
        if (a.x > b.x || a.x == b.x && (a.y > b.y || a.y == b.y && a.z > b.z)) {
            Vector3 swap = a;
            a = b;
            b = swap;
        }
        Cut key = new Cut(a, b, axis, at);
        Vector3 known = cuts.get(key);
        if (known != null) { return known; }
        float from = axis == 0 ? a.x : a.y, to = axis == 0 ? b.x : b.y;
        float t = (at - from) / (to - from);
        Vector3 p = new Vector3(a).lerp(b, t);
        if (axis == 0) { p.x = at; } else { p.y = at; }
        relief.interpolateShade(a, b, t, p);
        cuts.put(key, p);
        return p;
    }

    private static float smooth(float t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }
}
